package com.streamvault.app.b2b

import android.content.Context
import android.util.Base64
import android.util.Log
import com.streamvault.domain.b2b.B2BBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The panel's badge pack (STREAMVAULT app page > Stream badges): a pack made for Nuvio or Fusion — `groups` and
 * `filters`, each filter a Java regex on the stream's text with a picture or a coloured text tag. Every enabled
 * filter that matches puts its badge on the link, in group order. The pack is kept on the device and read again
 * once a day; a pattern that runs too long is switched off, so a bad pack can't freeze the app.
 */
object B2BBadges {
    private const val TAG = "B2BBadges"
    private const val REFRESH_MS = 24 * 3600_000L
    private const val MAX_BYTES = 12 * 1024 * 1024
    private const val PATTERN_BUDGET_MS = 60L

    private class Filter(val badge: B2BBadge, val regex: Regex) {
        @Volatile var off = false
    }

    private class Deadline : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** Text that gives up when its time is out, so a backtracking pattern stops. */
    private class Timed(private val text: CharSequence, private val until: Long) : CharSequence {
        override val length: Int get() = text.length
        override fun get(index: Int): Char {
            if (System.nanoTime() > until) throw Deadline()
            return text[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = Timed(text.subSequence(startIndex, endIndex), until)
        override fun toString(): String = text.toString()
    }

    private lateinit var context: Context
    private val lock = Mutex()
    @Volatile private var url: String? = null
    @Volatile private var filters: List<Filter> = emptyList()
    private val cache = object : LinkedHashMap<String, List<B2BBadge>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<B2BBadge>>?) = size > 600
    }
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    fun init(context: Context) {
        this.context = context.applicationContext
        com.streamvault.domain.b2b.B2BManaged.badges = { text -> forText(text) }
    }

    private val file get() = File(context.filesDir, "b2b_badges.json")
    private val meta get() = context.getSharedPreferences("b2b_badges", Context.MODE_PRIVATE)

    private fun wanted(): String = B2B.payload.value?.optJSONObject("vod")?.optString("badges")?.trim().orEmpty()

    private suspend fun ensure() {
        val want = wanted()
        if (want == url && (want.isEmpty() || System.currentTimeMillis() - meta.getLong("at", 0) < REFRESH_MS)) return
        lock.withLock {
            val now = wanted()
            if (now == url && (now.isEmpty() || System.currentTimeMillis() - meta.getLong("at", 0) < REFRESH_MS)) return
            if (now.isEmpty()) { url = now; filters = emptyList(); synchronized(cache) { cache.clear() }; return }
            withContext(Dispatchers.IO) {
                var body: String? = null
                val fresh = meta.getString("url", null) == now && file.exists() &&
                    System.currentTimeMillis() - meta.getLong("at", 0) < REFRESH_MS
                if (!fresh) {
                    body = runCatching {
                        http.newCall(Request.Builder().url(now).build()).execute().use { r ->
                            val b = r.body
                            if (!r.isSuccessful || b == null || b.contentLength() > MAX_BYTES) null else b.string()
                        }
                    }.onFailure { Log.w(TAG, "Badge pack not downloaded: ${it.message}") }.getOrNull()
                    if (body != null && runCatching { parse(body) }.getOrNull()?.isNotEmpty() == true) {
                        file.writeText(body)
                        meta.edit().putString("url", now).putLong("at", System.currentTimeMillis()).apply()
                    } else body = null
                }
                if (body == null && meta.getString("url", null) == now && file.exists()) body = runCatching { file.readText() }.getOrNull()
                filters = body?.let { runCatching { parse(it) }.getOrNull() }.orEmpty()
                synchronized(cache) { cache.clear() }
                url = now
                // Not reachable now: try again in a few minutes rather than a day.
                if (body == null) meta.edit().putLong("at", System.currentTimeMillis() - REFRESH_MS + 5 * 60_000L).apply()
            }
        }
    }

    private fun parse(body: String): List<Filter> {
        val trimmed = body.trim()
        val root = if (trimmed.startsWith("[")) JSONObject().put("filters", JSONArray(trimmed)) else JSONObject(trimmed)
        val raw = root.optJSONArray("filters") ?: root.optJSONArray("badges") ?: return emptyList()
        val groups = root.optJSONArray("groups")
        val order = HashMap<String, Int>()
        if (groups != null) for (i in 0 until groups.length()) groups.optJSONObject(i)?.optString("id")?.let { order[it] = i }
        val out = mutableListOf<Triple<Int, Int, Filter>>()
        for (i in 0 until raw.length()) {
            val f = raw.optJSONObject(i) ?: continue
            if (f.has("isEnabled") && !f.optBoolean("isEnabled", true)) continue
            if (f.has("enabled") && !f.optBoolean("enabled", true)) continue
            val pattern = f.optString("pattern").trim()
            if (pattern.isEmpty()) continue
            val regex = runCatching { Regex(pattern) }.getOrNull() ?: continue
            val image = (f.optString("imageURL").ifBlank { f.optString("imageUrl") }.ifBlank { f.optString("image") }).trim()
            var bytes: ByteArray? = null
            var link: String? = null
            if (image.startsWith("data:")) {
                val comma = image.indexOf(',')
                if (comma > 0 && image.substring(0, comma).contains(";base64")) {
                    bytes = runCatching { Base64.decode(image.substring(comma + 1).trim(), Base64.DEFAULT) }.getOrNull()
                }
            } else if (image.startsWith("http://") || image.startsWith("https://")) link = image
            val name = f.optString("name").trim()
            if (bytes == null && link == null && name.isEmpty()) continue
            val badge = B2BBadge(name, link, bytes, color(f.opt("tagColor")), color(f.opt("textColor")), color(f.opt("borderColor")))
            out += Triple(order[f.optString("groupId")] ?: (groups?.length() ?: 0), i, Filter(badge, regex))
        }
        return out.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
    }

    /** `#AARRGGBB` (as Nuvio writes it), `#RRGGBB` or `#RGB`; null when missing or fully transparent. */
    private fun color(v: Any?): Int? {
        var hex = (v as? String)?.trim() ?: return null
        if (!hex.startsWith("#")) return null
        hex = hex.substring(1)
        if (hex.length == 3) hex = hex.map { "$it$it" }.joinToString("")
        if (hex.length == 6) hex = "FF$hex"
        if (hex.length != 8) return null
        val argb = hex.toLongOrNull(16)?.toInt() ?: return null
        return if ((argb ushr 24) == 0) null else argb
    }

    /** The badges for one stream's text (its name, title, description and file name on one line). */
    suspend fun forText(text: String): List<B2BBadge> {
        ensure()
        val list = filters
        if (list.isEmpty() || text.isBlank()) return emptyList()
        val line = text.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        synchronized(cache) { cache[line] }?.let { return it }
        val found = withContext(Dispatchers.Default) {
            list.filter { f ->
                if (f.off) return@filter false
                try {
                    f.regex.containsMatchIn(Timed(line, System.nanoTime() + PATTERN_BUDGET_MS * 1_000_000))
                } catch (_: Deadline) {
                    f.off = true
                    Log.w(TAG, "Badge '${f.badge.name}' took too long and is off")
                    false
                } catch (_: Exception) { false }
            }.map { it.badge }
        }
        synchronized(cache) { cache[line] = found }
        return found
    }
}
