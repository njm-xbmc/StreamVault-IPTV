package com.streamvault.domain.b2b

/**
 * B2B STREAMVAULT: set at start when the build is tied to the provider's panel. Sources and add-ons then come only
 * from the panel, and every screen that adds, edits, shows or exports them is closed.
 */
object B2BManaged {
    @Volatile
    var locked: Boolean = false

    /**
     * The panel line has no movies and series of its own: the Movies/Series tabs then open the panel add-ons'
     * movies and series (Extensions) instead of an empty "Sync needed" library.
     */
    @Volatile
    var addonVodOnly: Boolean = false

    /** Signs out of the panel (Settings → Sources); set by the app. */
    @Volatile
    var signOut: (() -> Unit)? = null
}
