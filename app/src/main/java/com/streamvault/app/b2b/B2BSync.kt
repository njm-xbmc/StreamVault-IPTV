package com.streamvault.app.b2b

import android.content.Context
import com.streamvault.domain.model.Result
import com.streamvault.domain.repository.ProviderRepository
import com.streamvault.domain.repository.StremioAddonRepository
import com.streamvault.domain.usecase.M3uProviderSetupCommand
import com.streamvault.domain.usecase.ValidateAndAddProvider
import com.streamvault.domain.usecase.ValidateAndAddProviderResult
import com.streamvault.domain.usecase.XtreamProviderSetupCommand
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * B2B STREAMVAULT: puts the panel's answer into the app. Its Xtream login (or M3U line) and extra playlists become
 * the app's providers, its add-ons the app's Stremio add-ons; anything else (left from before, or taken off in the
 * panel) is removed. Runs after sign-in (the app waits for the first time) and whenever the panel's answer changes.
 */
@Singleton
class B2BSync @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val validateAndAddProvider: ValidateAndAddProvider,
    private val providers: ProviderRepository,
    private val addons: StremioAddonRepository,
    private val sections: com.streamvault.domain.settings.SettingsOperations,
    private val movies: com.streamvault.domain.repository.MovieRepository,
    private val series: com.streamvault.domain.repository.SeriesRepository,
    private val plugins: com.streamvault.app.b2b.plugins.B2BPlugins,
    private val settings: com.streamvault.domain.settings.SettingsPreferences,
) {
    enum class State { IDLE, WORKING, READY, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val prefs get() = context.getSharedPreferences("b2b_sync", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()

    /** True once this sign-in's sources are in the app (the app opens straight away from then on). */
    val hasApplied: Boolean get() = prefs.getString("applied_for", null) == B2B.user

    @Volatile private var started = false

    fun start() {
        if (!B2B.enabled || started) return
        started = true
        if (hasApplied) _state.value = State.READY
        // The plugins' add-on answers from the last sync's plugins until this sync has read the panel again.
        if (plugins.count > 0) plugins.start()
        scope.launch {
            // One sync after another (a newer answer from the panel waits for the running sync, never cancels it).
            B2B.payload.collect { payload ->
                if (payload == null) {
                    if (!B2B.signedIn.value) clearAll()
                    return@collect
                }
                apply(payload)
            }
        }
    }

    fun retry() {
        val payload = B2B.payload.value ?: return
        scope.launch { apply(payload) }
    }

    /** What happened in this sync, sent to the panel's app log (addresses and logins scrubbed). */
    private val report = mutableListOf<String>()

    private fun note(line: String) {
        report += line
        android.util.Log.i(TAG, line)
    }

    private suspend fun apply(payload: JSONObject) = mutex.withLock {
        val user = B2B.user ?: return@withLock
        val pass = B2B.pass ?: return@withLock
        if (!hasApplied) _state.value = State.WORKING
        report.clear()
        note("Panel sync: source ${if (payload.optString("server").isBlank()) "MISSING" else payload.optString("type").ifBlank { "xtream" }}, " +
            "${payload.optJSONArray("extras")?.length() ?: 0} extra playlists, B2B Vod ${if (payload.optJSONObject("vod")?.optBoolean("on") == true) "on" else "off"}, " +
            "${payload.optJSONObject("vod")?.optJSONArray("addons")?.length() ?: 0} add-ons, ${payload.optJSONArray("live_addons")?.length() ?: 0} Live TV add-ons")
        val failure = attempt { applySources(payload, user, pass) }
        failure?.let { note("Sources failed: ${it::class.simpleName}: ${it.message}") }
        attempt { applyAddons(payload) }?.let { note("Add-ons failed: ${it::class.simpleName}: ${it.message}") }
        attempt { applyPlayer(payload) }?.let { note("Player settings failed: ${it::class.simpleName}: ${it.message}") }
        payload.optJSONObject("home")?.let { h ->
            val hero = h.optJSONArray("hero")
            com.streamvault.domain.b2b.B2BManaged.homeHero = (0 until (hero?.length() ?: 0)).mapNotNull { i ->
                hero?.optJSONObject(i)?.let { o -> o.optString("type") + ":" + o.optString("id") }
            }
            com.streamvault.domain.b2b.B2BManaged.homeHeroCount = h.optInt("hero_count", 6).coerceIn(1, 12)
            com.streamvault.domain.b2b.B2BManaged.homeRowsFirst = h.optBoolean("rows_first")
            note("Home hero: ${com.streamvault.domain.b2b.B2BManaged.homeHero.size} rows from the panel" +
                if (com.streamvault.domain.b2b.B2BManaged.homeHero.isEmpty()) " (rows named latest/new are used)" else "")
        }
        attempt {
            val list = addons.observeAddons().first()
            note("Now on the device: ${providers.getProviders().first().size} providers, ${list.size} add-ons")
            for (a in list) {
                val m = addons.getManifest(a.id)
                val kinds = m?.resources?.joinToString(", ") { r ->
                    r.kind.name.lowercase() + ((r.idPrefixes ?: m.idPrefixes)?.let { p -> " " + p.joinToString("/") } ?: "")
                }.orEmpty()
                note("  ${a.name}: ${if (a.enabled) "on" else "off"}, offers [$kinds], ${m?.catalogs?.size ?: 0} catalogues")
            }
        }
        val ok = failure == null
        // Every first set-up and every problem goes to the panel's app log (STREAMVAULT app page).
        run {
            val text = report.joinToString("\n")
            scope.launch { B2B.sendLog("B2B STREAMVAULT sync report\n\n$text") }
        }
        if (ok) {
            prefs.edit().putString("applied_for", user).apply()
            _state.value = State.READY
            scope.launch { importNew() }
        } else {
            _state.value = if (hasApplied) State.READY else State.FAILED
        }
    }

    /** What the panel wants as providers: a stable key, so an unchanged source isn't set up again. */
    private data class Wanted(val key: String, val name: String, val xtream: Boolean, val url: String)

    /**
     * The panel's player buffer (STREAMVAULT app page). Set when the panel's choice changes, so a viewer's own
     * choice in Playback settings stays until the panel changes it again.
     */
    private suspend fun applyPlayer(j: JSONObject) {
        val want = when (j.optJSONObject("player")?.optString("buffer")) {
            "auto" -> com.streamvault.domain.model.PlaybackBufferMode.AUTO
            "medium" -> com.streamvault.domain.model.PlaybackBufferMode.MEDIUM
            "large" -> com.streamvault.domain.model.PlaybackBufferMode.LARGE
            else -> return
        }
        if (prefs.getString("buffer_applied", null) == want.name) return
        settings.setPlayerPlaybackBufferMode(want)
        prefs.edit().putString("buffer_applied", want.name).apply()
        note("Player buffer set to ${want.name.lowercase()} from the panel")
    }

    private suspend fun applySources(j: JSONObject, user: String, pass: String) {
        val wanted = buildList {
            val server = j.optString("server").trim()
            val name = j.optString("name").ifBlank { "TV" }
            if (server.isNotEmpty()) {
                val xtream = j.optString("type") != "m3u"
                add(Wanted(if (xtream) "main:x:$server|$user" else "main:m:$server", name, xtream, server))
            }
            j.optJSONArray("extras")?.objects()?.forEach { e ->
                val url = e.optString("url").trim()
                if (url.startsWith("http")) {
                    add(Wanted("extra:$url", e.optString("name").ifBlank { name }, false, url))
                }
            }
        }
        val known = providers.getProviders().first()
        val keep = mutableMapOf<String, Long>()
        var mainId: Long? = null
        for (w in wanted) {
            val stored = prefs.getLong("p:${w.key}", -1L).takeIf { id -> id > 0 && known.any { it.id == id } }
            val id = stored ?: add(w, user, pass)
            if (stored != null) note("Source already set up: ${w.name}")
            if (id != null) {
                if (stored == null) note("Source added: ${w.name}")
                keep[w.key] = id
                if (w.key.startsWith("main:")) mainId = id
            } else if (w.key.startsWith("main:")) {
                error("The main source couldn't be set up")
            }
        }
        // Anything not from the panel goes: older sources, ones taken off in the panel, or anything restored.
        val keepIds = keep.values.toSet()
        for (p in providers.getProviders().first()) {
            if (p.id !in keepIds) providers.deleteProvider(p.id)
        }
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("p:") }.forEach { edit.remove(it) }
        keep.forEach { (k, id) -> edit.putLong("p:$k", id) }
        edit.apply()
        mainId?.let { providers.setActiveProvider(it) }
    }

    /**
     * A new source only has its channel list at first: Live TV, movies and series are imported section by section,
     * exactly as Settings → Sources → Refresh does (that page is closed in B2B), and the guide is queued. Once per
     * source; a section that fails is tried again at the next start.
     */
    private suspend fun importNew() {
        val known = providers.getProviders().first().associateBy { it.id }
        val ids = prefs.all.filterKeys { it.startsWith("p:") }.values.mapNotNull { it as? Long }
        for (id in ids) {
            val provider = known[id] ?: continue
            val movieCount = runCatching { movies.getLibraryCount(id).first() }.getOrDefault(-1)
            val seriesCount = runCatching { series.getLibraryCount(id).first() }.getOrDefault(-1)
            // Done before and the library is there: nothing to do. An empty library is imported again.
            if (prefs.getBoolean("sections:$id", false) && (movieCount > 0 || prefs.getBoolean("addon_vod_only", false))) continue
            val active = runCatching { providers.getActiveProvider().first()?.id }.getOrNull()
            val lines = mutableListOf(
                "Importing ${provider.name} (${provider.type}, id $id, active ${active == id}, " +
                    "before: $movieCount movies, $seriesCount series)"
            )
            var allOk = true
            val m3u = provider.type == com.streamvault.domain.model.ProviderType.M3U
            val plan = if (m3u) listOf(com.streamvault.domain.settings.SettingsSyncSection.LIVE)
            else listOf(
                com.streamvault.domain.settings.SettingsSyncSection.LIVE,
                com.streamvault.domain.settings.SettingsSyncSection.MOVIES,
                com.streamvault.domain.settings.SettingsSyncSection.SERIES,
            )
            for (section in plan) {
                val r = runCatching {
                    if (m3u) sections.syncPlaylistCatalog(id) else sections.syncProviderSection(id, section)
                }.getOrElse { Result.Error(it.message ?: it::class.simpleName.orEmpty()) }
                when (r) {
                    is Result.Success -> lines += "${section.name}: done" +
                        (if (r.data.queued) ", queued to finish in the background" else "") +
                        (if (r.data.partial) ", partial" else "") +
                        (r.data.warnings.takeIf { it.isNotEmpty() }?.let { ", warnings: " + it.take(3).joinToString("; ") } ?: "")
                    is Result.Error -> { allOk = false; lines += "${section.name}: failed: ${r.message}" }
                    Result.Loading -> { allOk = false; lines += "${section.name}: no answer" }
                }
            }
            runCatching { sections.scheduleBackgroundEpgSync(id) }
            val moviesAfter = runCatching { movies.getLibraryCount(id).first() }.getOrDefault(-1)
            val seriesAfter = runCatching { series.getLibraryCount(id).first() }.getOrDefault(-1)
            lines += "After: $moviesAfter movies, $seriesAfter series"
            // The main line has no movies or series: Movies/Series open the panel add-ons' ones (next start).
            if (prefs.all.any { (k, v) -> k.startsWith("p:main:") && v == id }) {
                val only = moviesAfter == 0 && seriesAfter == 0
                prefs.edit().putBoolean("addon_vod_only", only).apply()
                com.streamvault.domain.b2b.B2BManaged.addonVodOnly = only
                if (only) lines += "No movies or series on the line: Movies and Series open Extensions"
            }
            if (allOk) prefs.edit().putBoolean("sections:$id", true).apply()
            android.util.Log.i(TAG, lines.joinToString(" | "))
            B2B.sendLog("B2B STREAMVAULT sync report\n\n" + lines.joinToString("\n"))
        }
    }

    private suspend fun add(w: Wanted, user: String, pass: String): Long? {
        val result = if (w.xtream) {
            validateAndAddProvider.loginXtream(
                XtreamProviderSetupCommand(serverUrl = w.url, username = user, password = pass, name = w.name)
            )
        } else {
            validateAndAddProvider.addM3u(M3uProviderSetupCommand(url = w.url, name = w.name))
        }
        return when (result) {
            is ValidateAndAddProviderResult.Success -> result.provider.id
            is ValidateAndAddProviderResult.SavedWithWarning -> result.provider.id
            is ValidateAndAddProviderResult.ValidationError -> {
                note("Source not added (${w.name}): ${result.message}")
                null
            }
            is ValidateAndAddProviderResult.Error -> {
                note("Source not added (${w.name}): ${result.message} ${result.exception?.let { it::class.simpleName + ": " + it.message }.orEmpty()}")
                null
            }
            is ValidateAndAddProviderResult.VerificationInconclusive -> {
                note("Source not added (${w.name}): couldn't verify: ${result.message}")
                null
            }
            is ValidateAndAddProviderResult.TransportConsentRequired -> {
                note("Source not added (${w.name}): the app asked for consent to use this connection")
                null
            }
        }
    }

    /** B2B Vod first (lists, VIP, Plex/Jellyfin), then the panel's stream add-ons, then its Live TV add-ons. */
    private suspend fun applyAddons(j: JSONObject) {
        val wanted = buildList {
            val v = j.optJSONObject("vod")
            if (v != null && v.optBoolean("on")) v.optString("url").takeIf { it.startsWith("http") }?.let { add(it) }
            v?.optJSONArray("addons")?.objects()?.forEach { a -> a.optString("url").takeIf { it.startsWith("http") }?.let { add(it) } }
            j.optJSONArray("live_addons")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.startsWith("http") }.forEach { add(it) }
            }
            // The panel's Nuvio plugins, run on this device and offered to the app as its own stream add-on.
            plugins.refresh().forEach { note(it) }
            if (plugins.count > 0) {
                plugins.start()
                add(plugins.addonUrl)
            }
        }.distinct()
        val installed = addons.observeAddons().first()
        for (a in installed) {
            if (a.installUrl !in wanted) addons.removeAddon(a.id)
        }
        // The panel's add-ons change on the panel (B2B Vod gaining streams, new lists): their manifests are read again
        // at every sync, so the app never keeps asking with an old one.
        for (a in installed) {
            if (a.installUrl !in wanted) continue
            val r = addons.refreshAddon(a.id)
            if (r is Result.Error) note("Add-on not refreshed: ${r.message}")
            if (!a.enabled) addons.setAddonEnabled(a.id, true)
        }
        val have = installed.map { it.installUrl }.toSet()
        for (url in wanted) {
            if (url in have) continue
            val r = addons.installAddon(url)
            if (r is Result.Error) note("Add-on not installed: ${r.message}") else note("Add-on installed")
        }
    }

    /** Signed out: the panel's sources and add-ons leave the device. */
    private suspend fun clearAll() = mutex.withLock {
        runCatching {
            for (p in providers.getProviders().first()) providers.deleteProvider(p.id)
            for (a in addons.observeAddons().first()) addons.removeAddon(a.id)
        }
        prefs.edit().clear().apply()
        plugins.clear()
        _state.value = State.IDLE
    }

    /** Runs a step; its error (never a cancellation, which goes on up) comes back for the report. */
    private suspend fun attempt(block: suspend () -> Unit): Throwable? = try {
        block(); null
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (t: Throwable) {
        t
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    private companion object {
        const val TAG = "B2BSync"
    }
}
