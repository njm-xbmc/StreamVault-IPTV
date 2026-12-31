package com.streamvault.app.b2b.plugins

import android.content.Context
import android.util.Log
import com.streamvault.app.b2b.B2B
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The provider's Nuvio plugins, run on the device with ARVIO's plugin runtime.
 *
 * The panel lists the plugins (api/nuvio.php, as the signed-in login, so VIP plugins reach VIP logins only); their
 * code is downloaded at every sync. The app finds streams through Stremio add-ons, so the plugins are offered to it as
 * one: a small add-on served by the app itself on 127.0.0.1, installed by B2BSync like the panel's other add-ons.
 */
@Singleton
class B2BPlugins @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val runtime: PluginRuntime,
) {
    data class Scraper(val id: String, val name: String, val url: String, val types: Set<String>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy { context.getSharedPreferences("b2b_plugins", Context.MODE_PRIVATE) }
    private val dir by lazy { File(context.filesDir, "b2b_plugins").apply { mkdirs() } }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    @Volatile private var scrapers: List<Scraper> = emptyList()
    @Volatile private var byQuality = true
    @Volatile private var server: ServerSocket? = null
    private val results = ConcurrentHashMap<String, Pair<Long, String>>()
    private val tmdbIds = ConcurrentHashMap<String, String>()

    // Plugins run on their own low-priority threads (as in ARVIO), away from playback and the UI.
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(6) { r ->
        Thread(r, "b2b-plugin").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
    }.asCoroutineDispatcher()

    val count: Int get() = scrapers.size
    val names: List<String> get() = scrapers.map { it.name }

    /** The add-on's address, once the plugins' server is running. */
    val addonUrl: String get() = "http://127.0.0.1:$PORT/manifest.json"

    init {
        scrapers = load()
        byQuality = prefs.getString("rank", "quality") != "order"
    }

    /**
     * Reads the panel's plugin list and downloads each plugin's code. Returns notes for the sync report.
     * A plugin that can't be downloaded keeps its last copy.
     */
    suspend fun refresh(): List<String> = withContext(Dispatchers.IO) {
        val notes = mutableListOf<String>()
        val cfg = B2B.nuvio(mapOf("action" to "config"))
        if (cfg == null) {
            notes += "Plugins: the panel's plugin list couldn't be read (kept ${scrapers.size})"
            return@withContext notes
        }
        if (!cfg.optBoolean("on")) {
            scrapers = emptyList(); save(); results.clear()
            notes += "Plugins: none switched on for this login on the panel"
            return@withContext notes
        }
        byQuality = cfg.optString("rank") != "order"
        prefs.edit().putString("rank", if (byQuality) "quality" else "order").apply()
        val list = mutableListOf<Scraper>()
        val repos = cfg.optJSONArray("repos") ?: JSONArray()
        for (i in 0 until repos.length()) {
            val r = repos.optJSONObject(i) ?: continue
            val given = r.optJSONArray("scrapers")
            if (given != null) {
                for (k in 0 until given.length()) {
                    val s = given.optJSONObject(k) ?: continue
                    val url = s.optString("file")
                    if (!url.startsWith("http")) continue
                    list += Scraper(s.optString("id").ifBlank { url }, s.optString("name").ifBlank { "Plugin" }, url, types(s.optJSONArray("types")))
                }
            } else {
                // A repo the panel couldn't read itself: the app reads its manifest.
                val manifest = r.optString("manifest")
                if (!manifest.startsWith("http")) continue
                val off = r.optJSONArray("off")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
                val m = runCatching { get(manifest)?.let(::JSONObject) }.getOrNull()
                if (m == null) { notes += "Plugins: a repo's manifest couldn't be read"; continue }
                val arr = m.optJSONArray("scrapers") ?: m.optJSONArray("providers") ?: JSONArray()
                val base = manifest.substringBeforeLast("/")
                for (k in 0 until arr.length()) {
                    val s = arr.optJSONObject(k) ?: continue
                    val id = s.optString("id")
                    if (id in off || (s.has("enabled") && !s.optBoolean("enabled", true))) continue
                    val file = s.optString("filename").ifBlank { s.optString("file") }.ifBlank { s.optString("url") }
                    if (file.isBlank()) continue
                    val url = if (file.startsWith("http")) file else "$base/${file.removePrefix("./")}"
                    list += Scraper(id.ifBlank { url }, s.optString("name").ifBlank { id }, url, types(s.optJSONArray("supportedTypes")))
                }
            }
        }
        val distinct = list.distinctBy { it.url }
        val fresh = java.util.concurrent.atomic.AtomicInteger()
        val failed = java.util.concurrent.atomic.AtomicInteger()
        coroutineScope {
            distinct.map { s ->
                async {
                    val code = runCatching { get(s.url) }.getOrNull()
                    if (code != null && code.isNotBlank()) { file(s).writeText(code); fresh.incrementAndGet() }
                    else if (!file(s).exists()) failed.incrementAndGet()
                }
            }.awaitAll()
        }
        scrapers = distinct.filter { file(it).exists() }
        save()
        results.clear()
        notes += "Plugins: ${scrapers.size} ready (${fresh.get()} downloaded now${if (failed.get() > 0) ", ${failed.get()} couldn't be downloaded" else ""})" +
            (if (scrapers.isNotEmpty()) ": " + scrapers.joinToString(", ") { it.name } else "")
        if (B2B.tmdbKey.isEmpty()) notes += "Plugins: the panel has no TMDB key; plugins that need one may find nothing"
        notes
    }

    /** Starts the add-on server on 127.0.0.1 (once; safe to call again). */
    fun start() {
        if (server != null) return
        synchronized(this) {
            if (server != null) return
            val s = runCatching { ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.1")) }
                .onFailure { Log.w(TAG, "Plugin server not started: ${it.message}") }
                .getOrNull() ?: return
            server = s
            Thread({
                while (!s.isClosed) {
                    val c = runCatching { s.accept() }.getOrNull() ?: continue
                    scope.launch { runCatching { serve(c) } ; runCatching { c.close() } }
                }
            }, "b2b-plugins").apply { isDaemon = true }.start()
        }
    }

    private suspend fun serve(c: Socket) {
        c.soTimeout = 10_000
        val reader = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.UTF_8))
        val line = reader.readLine() ?: return
        while (true) { val h = reader.readLine() ?: break; if (h.isEmpty()) break }
        val path = line.split(" ").getOrNull(1)?.substringBefore("?") ?: "/"
        val body: String? = when {
            path == "/manifest.json" -> manifest()
            path.startsWith("/stream/") -> {
                val parts = path.removePrefix("/stream/").removeSuffix(".json").split("/", limit = 2)
                if (parts.size != 2) null else try {
                    streams(parts[0], URLDecoder.decode(parts[1], "UTF-8"))
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "streams: ${e.message}"); "{\"streams\":[]}"
                }
            }
            else -> null
        }
        val out = c.getOutputStream()
        val bytes = (body ?: "{\"error\":\"not found\"}").toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 ${if (body != null) "200 OK" else "404 Not Found"}\r\n" +
            "Content-Type: application/json; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }

    private fun manifest(): String = JSONObject()
        .put("id", "uk.co.schumway.b2b.plugins")
        .put("version", "1.0.0")
        .put("name", "Plugins")
        .put("description", "Your provider's plugins")
        .put("types", JSONArray(listOf("movie", "series")))
        .put("catalogs", JSONArray())
        .put("resources", JSONArray().put(JSONObject()
            .put("name", "stream")
            .put("types", JSONArray(listOf("movie", "series")))
            .put("idPrefixes", JSONArray(listOf("b2b:", "tt", "tmdb:")))))
        .put("idPrefixes", JSONArray(listOf("b2b:", "tt", "tmdb:")))
        .toString()

    /** One title's plugin run: shared by every request for that title while it runs. */
    private class Run(val started: Long) {
        val found = ConcurrentLinkedQueue<Pair<Int, LocalScraperResult>>()
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        val report = ConcurrentLinkedQueue<String>()
    }
    private val runs = ConcurrentHashMap<String, Run>()

    /**
     * Streams for one title, as a Stremio stream response. The app gives an add-on 30 seconds, so this answers within
     * [WAIT_MS] with what the plugins have found by then; slower plugins carry on, and their links are there on Retry.
     */
    private suspend fun streams(type: String, id: String): String {
        val tv = type == "series" || type == "tv"
        val empty = "{\"streams\":[]}"
        val (tmdb, season, episode) = title(id, tv) ?: return empty
        val key = "${if (tv) "tv" else "movie"}:$tmdb:$season:$episode"
        results[key]?.let { (at, json) -> if (System.currentTimeMillis() - at < CACHE_MS) return json }
        val mediaType = if (tv) "tv" else "movie"
        val todo = scrapers.filter { mediaType in it.types }
        if (todo.isEmpty()) return empty
        val run = runs.compute(key) { _, old ->
            if (old != null && System.currentTimeMillis() - old.started < PLUGIN_MS + 15_000) old else Run(System.currentTimeMillis()).also { start(it, key, id, todo, tmdb, mediaType, season, episode) }
        }!!
        withTimeoutOrNull(WAIT_MS) { run.done.await() }
        return json(run)
    }

    private fun start(run: Run, key: String, id: String, todo: List<Scraper>, tmdb: String, mediaType: String, season: Int?, episode: Int?) {
        scope.launch {
            todo.mapIndexed { i, s ->
                launch(pool) {
                    val t0 = System.currentTimeMillis()
                    val line = try {
                        val code = file(s).readText()
                        val list = withTimeoutOrNull(PLUGIN_MS) {
                            runtime.executePlugin(code, tmdb, mediaType, season, episode, s.id)
                        }
                        if (list == null) "timed out" else {
                            list.forEach { run.found += i to it.copy(provider = s.name) }
                            "${list.size} links"
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        "failed: ${e::class.simpleName}: ${B2B.scrub(e.message).take(160)}"
                    }
                    run.report += "  ${s.name}: $line (${(System.currentTimeMillis() - t0) / 100 / 10.0}s)"
                }
            }.forEach { it.join() }
            val json = json(run)
            if (run.found.isNotEmpty()) results[key] = System.currentTimeMillis() to json
            run.done.complete(Unit)
            runs.remove(key, run)
            // What each plugin did, on the panel's app log (STREAMVAULT app page), for a title with no links.
            if (run.found.none { it.second.url.startsWith("http") }) {
                runCatching {
                    B2B.sendLog("B2B STREAMVAULT plugins for $id (TMDB $mediaType $tmdb" +
                        (if (season != null) " S${season}E$episode" else "") + ")\n" +
                        (if (B2B.tmdbKey.isEmpty()) "No TMDB key on the panel\n" else "") +
                        run.report.joinToString("\n"))
                }
            }
        }
    }

    private fun json(run: Run): String {
        val sorted = run.found.toList()
            .filter { it.second.url.startsWith("http") }
            .distinctBy { it.second.url }
            .sortedWith(if (byQuality) compareByDescending<Pair<Int, LocalScraperResult>> { rank(it.second) }.thenBy { it.first }
                        else compareBy<Pair<Int, LocalScraperResult>> { it.first }.thenByDescending { rank(it.second) })
        val arr = JSONArray()
        for ((_, r) in sorted) {
            val provider = r.provider ?: "Plugin"
            val q = r.quality?.takeIf { it.isNotBlank() }
            val lines = listOfNotNull(r.title.takeIf { it.isNotBlank() } ?: r.name, listOfNotNull(r.size, r.language).joinToString(" · ").takeIf { it.isNotBlank() })
            val hints = JSONObject().put("bingeGroup", "b2b-plugin-$provider")
            r.headers?.takeIf { it.isNotEmpty() }?.let { h ->
                hints.put("notWebReady", true)
                hints.put("proxyHeaders", JSONObject().put("request", JSONObject(h as Map<*, *>)))
            }
            arr.put(JSONObject()
                .put("name", if (q != null) "$provider\n$q" else provider)
                .put("title", lines.joinToString("\n"))
                .put("url", r.url)
                .put("behaviorHints", hints))
        }
        return JSONObject().put("streams", arr).toString()
    }

    /** TMDB id, season and episode for a stream id: "b2b:tv:123:1:2", "tt123:1:2", "tmdb:123:1:2". */
    private suspend fun title(id: String, tv: Boolean): Triple<String, Int?, Int?>? {
        val p = id.split(":")
        fun se(from: Int) = if (tv) Pair(p.getOrNull(from)?.toIntOrNull(), p.getOrNull(from + 1)?.toIntOrNull()) else Pair(null, null)
        return when {
            p.size >= 3 && p[0] == "b2b" -> {
                val n = p[2].toLongOrNull() ?: return null
                if (n <= 0) return null   // B2B Vod items not from TMDB
                val (s, e) = se(3); Triple(n.toString(), s, e)
            }
            p[0] == "tmdb" && p.size >= 2 -> { val (s, e) = se(2); Triple(p[1], s, e) }
            p[0].startsWith("tt") -> {
                val imdb = p[0]
                val k = "$imdb:${if (tv) "tv" else "movie"}"
                val t = tmdbIds[k] ?: B2B.nuvio(mapOf("action" to "tmdb", "imdb" to imdb, "type" to if (tv) "tv" else "movie"))
                    ?.optLong("tmdb")?.takeIf { it > 0 }?.toString()?.also { tmdbIds[k] = it } ?: return null
                val (s, e) = se(1); Triple(t, s, e)
            }
            else -> null
        }
    }

    private fun rank(r: LocalScraperResult): Int {
        val q = ((r.quality ?: "") + " " + r.title + " " + (r.name ?: "")).lowercase()
        return when {
            "2160" in q || "4k" in q || "uhd" in q -> 4
            "1440" in q -> 3
            "1080" in q -> 2
            "720" in q -> 1
            else -> 0
        }
    }

    private fun types(a: JSONArray?): Set<String> {
        val t = a?.let { (0 until it.length()).map { i -> it.optString(i).lowercase() } }.orEmpty()
            .map { if (it == "series" || it == "show") "tv" else it }.filter { it == "movie" || it == "tv" }.toSet()
        return t.ifEmpty { setOf("movie", "tv") }
    }

    private fun get(url: String): String? =
        http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android) B2B").build()).execute().use { r ->
            if (!r.isSuccessful) null else r.body?.string()
        }

    private fun file(s: Scraper) = File(dir, sha(s.url) + ".js")

    private fun sha(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

    private fun save() {
        val a = JSONArray()
        scrapers.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("types", JSONArray(it.types.toList()))) }
        prefs.edit().putString("list", a.toString()).apply()
    }

    private fun load(): List<Scraper> = runCatching {
        val a = JSONArray(prefs.getString("list", "[]"))
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Scraper(o.optString("id"), o.optString("name"), o.optString("url"), types(o.optJSONArray("types")))
        }
    }.getOrDefault(emptyList())

    /** Signed out: no plugins kept. */
    fun clear() {
        scrapers = emptyList(); save(); results.clear(); tmdbIds.clear()
        dir.listFiles()?.forEach { it.delete() }
    }

    private companion object {
        const val TAG = "B2BPlugins"
        const val PORT = 11471
        const val WAIT_MS = 22_000L
        const val PLUGIN_MS = 45_000L
        const val CACHE_MS = 10 * 60_000L
    }
}
