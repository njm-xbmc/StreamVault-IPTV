package com.streamvault.app.b2b

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * B2B STREAMVAULT: the provider's panel (schumway.co.uk/b2b_streamvault). The viewer signs in with their line; the
 * panel gives the app its source (Xtream login or M3U line, extra playlists) and its Stremio add-ons (B2B Vod with the
 * VIP list, Plex and Jellyfin, the panel's stream add-ons and Live TV add-ons). [B2BSync] puts them into the app and
 * [com.streamvault.domain.b2b.B2BManaged] closes every screen that adds, edits, shows or exports them.
 *
 * The panel's address and key come from assets/b2b/panel.json, put in when the APK is signed (never in the source).
 */
object B2B {
    private data class Config(val url: String, val key: String)

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS).build()
    }

    private val config: Config? by lazy {
        runCatching {
            val o = JSONObject(app.assets.open("b2b/panel.json").bufferedReader().use { it.readText() })
            Config(o.getString("url").trim().trimEnd('/'), o.getString("key").trim())
                .takeIf { it.url.startsWith("http") && it.key.isNotEmpty() }
        }.getOrNull()
    }

    private val prefs get() = app.getSharedPreferences("b2b_panel", Context.MODE_PRIVATE)

    /** This build is tied to a panel: lines and add-ons come only from it. */
    val enabled: Boolean get() = ::app.isInitialized && config != null

    /** Shown instead of the app when the subscription has ended or the device was blocked. */
    data class Stop(val kind: Kind, val title: String?, val message: String?, val support: String? = null) {
        enum class Kind { EXPIRED, BLOCKED }
    }

    private val _signedIn = MutableStateFlow(false)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()
    private val _stopped = MutableStateFlow<Stop?>(null)
    val stopped: StateFlow<Stop?> = _stopped.asStateFlow()
    private val _signedOutMessage = MutableStateFlow<String?>(null)
    val signedOutMessage: StateFlow<String?> = _signedOutMessage.asStateFlow()

    /** The panel's last answer (lines, add-ons, key), kept so the app still works offline. */
    private val _payload = MutableStateFlow<JSONObject?>(null)
    val payload: StateFlow<JSONObject?> = _payload.asStateFlow()

    val user: String? get() = if (::app.isInitialized) prefs.getString("user", null) else null
    /** The panel's TMDB key, for the Nuvio plugins (which look titles up on TMDB). */
    val tmdbKey: String get() = _payload.value?.optString("tmdb")?.trim().orEmpty()

    /**
     * The panel's Nuvio plugin API (api/nuvio.php) as the signed-in login, so VIP-only plugins reach VIP logins only.
     * Null when it couldn't be reached.
     */
    suspend fun nuvio(query: Map<String, String>): JSONObject? = withContext(Dispatchers.IO) {
        val c = config ?: return@withContext null
        val base = "${c.url}/api/nuvio.php".toHttpUrlOrNull() ?: return@withContext null
        val url = base.newBuilder().apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
            user?.let { addQueryParameter("login", it) }
            pass?.let { addQueryParameter("lpass", it) }
        }.build()
        runCatching {
            http.newCall(Request.Builder().url(url).header("X-Forge-Key", c.key).build()).execute().use { r ->
                if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    /** Sends JSON to the panel's Nuvio plugin API (plugin health, test results). */
    suspend fun nuvioPost(query: Map<String, String>, body: JSONObject): Boolean = withContext(Dispatchers.IO) {
        val c = config ?: return@withContext false
        val base = "${c.url}/api/nuvio.php".toHttpUrlOrNull() ?: return@withContext false
        val url = base.newBuilder().apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
            user?.let { addQueryParameter("login", it) }
            pass?.let { addQueryParameter("lpass", it) }
        }.build()
        runCatching {
            http.newCall(Request.Builder().url(url).header("X-Forge-Key", c.key)
                .post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    internal val pass: String? get() = if (::app.isInitialized) prefs.getString("pass", null) else null

    fun init(context: Context) {
        app = context.applicationContext
        if (!enabled) return
        com.streamvault.domain.b2b.B2BManaged.locked = true
        com.streamvault.domain.b2b.B2BManaged.signOut = { signOut() }
        com.streamvault.domain.b2b.B2BManaged.score = { text, url -> B2BScore.of(text, url) }
        com.streamvault.domain.b2b.B2BManaged.scoreInfo = { text, url -> B2BScore.info(text, url) }
        B2BBadges.init(context)
        // Set before the first screen: a line without movies/series opens the add-ons' ones (see B2BSync).
        com.streamvault.domain.b2b.B2BManaged.addonVodOnly =
            app.getSharedPreferences("b2b_sync", Context.MODE_PRIVATE).getBoolean("addon_vod_only", false)
        val u = prefs.getString("user", null)
        val p = prefs.getString("pass", null)
        if (u != null && p != null) {
            _payload.value = prefs.getString("payload", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            _signedIn.value = true
            scope.launch { runCatching { check() } }
        }
    }

    private fun deviceId(): String = prefs.getString("device", null)
        ?: java.util.UUID.randomUUID().toString().replace("-", "").also { prefs.edit().putString("device", it).apply() }

    private val version: String get() = com.streamvault.app.BuildConfig.VERSION_NAME

    private suspend fun post(path: String, fields: Map<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val c = config ?: error("No panel")
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url("${c.url}/api/$path").post(body).header("X-Forge-Key", c.key)
            .header("User-Agent", "B2BStreamVault/$version").build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            runCatching { JSONObject(text) }.getOrElse { throw java.io.IOException("The service answered HTTP ${r.code}") }
        }
    }

    private fun fields(user: String, pass: String) = mapOf(
        "user" to user, "pass" to pass, "device" to deviceId(),
        "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80), "version" to version,
    )

    /** Why sign-in didn't work: the panel's own words, or one of the app's (localized) messages. */
    sealed interface Failure {
        data class Panel(val text: String) : Failure
        data class Local(val res: Int) : Failure
    }

    /** Signs in; null when it worked. */
    suspend fun login(user: String, pass: String): Failure? {
        val u = user.trim()
        val j = runCatching { post("login.php", fields(u, pass)) }
            .getOrElse { return Failure.Local(com.streamvault.app.R.string.b2b_unreachable) }
        if (!j.optBoolean("ok")) return j.optString("message").takeIf { it.isNotBlank() }?.let { Failure.Panel(it) }
            ?: Failure.Local(com.streamvault.app.R.string.b2b_sign_in_failed)
        prefs.edit().putString("user", u).putString("pass", pass).apply()
        keep(j)
        _stopped.value = null
        _signedOutMessage.value = null
        _signedIn.value = true
        return null
    }

    @Volatile private var lastCheck = 0L

    /** When the app comes back: the panel's current lines, at most every 10 minutes. */
    fun checkSoon() {
        if (!enabled || !_signedIn.value) return
        val now = System.currentTimeMillis()
        if (now - lastCheck < 10 * 60_000L) return
        scope.launch { runCatching { check() } }
    }

    /** At start and when coming back: the panel's current lines and add-ons, or whether the line has ended. */
    suspend fun check() {
        val u = prefs.getString("user", null) ?: return
        val p = prefs.getString("pass", null) ?: return
        lastCheck = System.currentTimeMillis()
        val j = runCatching { post("check.php", fields(u, p)) }.getOrNull() ?: return   // offline: keep what's stored
        when (j.optString("status")) {
            "ok" -> { _stopped.value = null; if (j.has("server")) keep(j) }
            "expired" -> _stopped.value = Stop(Stop.Kind.EXPIRED, j.optString("title").ifBlank { null },
                j.optString("message").ifBlank { null }, j.optString("support").ifBlank { null })
            "blocked" -> _stopped.value = Stop(Stop.Kind.BLOCKED, null, j.optString("message").ifBlank { null })
            "signed_out" -> signOut(j.optString("message").ifBlank { null })
        }
    }

    private fun keep(j: JSONObject) {
        // Only what the app uses is kept (the panel also sends things meant for its other apps).
        val keep = JSONObject()
        for (k in listOf("server", "type", "name", "epg", "extras", "vod", "live_addons", "tmdb", "score", "player", "home", "account")) {
            if (j.has(k)) keep.put(k, j.get(k))
        }
        prefs.edit().putString("payload", keep.toString()).apply()
        _payload.value = keep
    }

    fun signOut(message: String? = null) {
        prefs.edit().remove("user").remove("pass").remove("payload").apply()
        _payload.value = null
        _signedOutMessage.value = message
        _stopped.value = null
        _signedIn.value = false
    }

    /** Server addresses, logins and add-on links taken out of anything shown or sent (errors, logs, reports). */
    fun scrub(text: String?): String {
        if (text.isNullOrEmpty() || !enabled) return text.orEmpty()
        var t: String = text
        val j = _payload.value
        val secrets = buildList {
            j?.optString("server")?.trim()?.takeIf { it.isNotEmpty() }?.let { s ->
                add(s); s.toHttpUrlOrNull()?.host?.let { add(it) }
            }
            j?.optJSONArray("extras")?.objects()?.forEach { e -> e.optString("url").toHttpUrlOrNull()?.host?.let { add(it) } }
            user?.takeIf { it.length >= 3 }?.let { add(it) }
            prefs.getString("pass", null)?.takeIf { it.length >= 3 }?.let { add(it) }
            config?.url?.toHttpUrlOrNull()?.host?.let { add(it) }
        }.sortedByDescending { it.length }
        for (s in secrets) t = t.replace(s, "•••", ignoreCase = true)
        // Any other web address (add-on links carry personal codes): only "a server" is said.
        t = t.replace(Regex("https?://[^\\s\"'<>]+"), "(server)")
        return t
    }

    /** Problem reports go to the panel's app log. */
    suspend fun sendLog(text: String): String? = withContext(Dispatchers.IO) {
        val c = config ?: return@withContext null
        val code = "LOG-" + (1..6).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".random() }.joinToString("")
        runCatching {
            val text2 = "# ${Build.MANUFACTURER} ${Build.MODEL} · B2B STREAMVAULT $version\n\n" + scrub(text).takeLast(500_000)
            val req = Request.Builder().url("${c.url}/api/applog.php").header("X-Forge-Key", c.key).header("X-Log-Code", code)
                .header("X-Log-User", user.orEmpty()).post(text2.toRequestBody("text/plain".toMediaType())).build()
            http.newCall(req).execute().use { if (it.isSuccessful) code else null }
        }.getOrNull()
    }

    /** Where updates come from: the panel's releases (GitHub's format), never StreamVault's own releases. */
    val releasesUrl: String? get() = config?.let { "${it.url}/api/releases.php" }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
}
