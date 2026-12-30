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
import kotlinx.coroutines.flow.collectLatest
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
        scope.launch {
            B2B.payload.collectLatest { payload ->
                if (payload == null) {
                    if (!B2B.signedIn.value) clearAll()
                    return@collectLatest
                }
                apply(payload)
            }
        }
    }

    fun retry() {
        val payload = B2B.payload.value ?: return
        scope.launch { apply(payload) }
    }

    private suspend fun apply(payload: JSONObject) = mutex.withLock {
        val user = B2B.user ?: return@withLock
        val pass = B2B.pass ?: return@withLock
        if (!hasApplied) _state.value = State.WORKING
        val ok = runCatching { applySources(payload, user, pass); applyAddons(payload) }
            .onFailure { android.util.Log.w(TAG, "Panel sources not applied: ${B2B.scrub(it.message)}") }
            .isSuccess
        if (ok) {
            prefs.edit().putString("applied_for", user).apply()
            _state.value = State.READY
        } else {
            _state.value = if (hasApplied) State.READY else State.FAILED
        }
    }

    /** What the panel wants as providers: a stable key, so an unchanged source isn't set up again. */
    private data class Wanted(val key: String, val name: String, val xtream: Boolean, val url: String)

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
            if (id != null) {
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
            else -> {
                android.util.Log.w(TAG, "Panel source not added (${result::class.simpleName})")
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
        }.distinct()
        val installed = addons.observeAddons().first()
        for (a in installed) {
            if (a.installUrl !in wanted) addons.removeAddon(a.id)
        }
        val have = installed.map { it.installUrl }.toSet()
        for (url in wanted) {
            if (url in have) continue
            val r = addons.installAddon(url)
            if (r is Result.Error) android.util.Log.w(TAG, "Panel add-on not installed: ${B2B.scrub(r.message)}")
        }
    }

    /** Signed out: the panel's sources and add-ons leave the device. */
    private suspend fun clearAll() = mutex.withLock {
        runCatching {
            for (p in providers.getProviders().first()) providers.deleteProvider(p.id)
            for (a in addons.observeAddons().first()) addons.removeAddon(a.id)
        }
        prefs.edit().clear().apply()
        _state.value = State.IDLE
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    private companion object {
        const val TAG = "B2BSync"
    }
}
