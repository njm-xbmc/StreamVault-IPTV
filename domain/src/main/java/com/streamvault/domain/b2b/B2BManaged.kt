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

    /**
     * The panel's stream scoring (STREAMVAULT app page): points for a stream's name and description, higher is better.
     * Used to pick the best link for Play now and to order the plugins' links. Set by the app.
     */
    @Volatile
    var score: ((String, String?) -> Int)? = null

    /** Starts the provider's plugins looking for a title's links as soon as it opens (type, video id). Set by the app. */
    @Volatile
    var prefetch: ((String, String) -> Unit)? = null

    /**
     * The panel's points for a stream (its text and link) and the names of the rules that gave them, to show beside
     * each link. A plugin's own points (Nuvio tab) count too, by the link it gave.
     */
    @Volatile
    var scoreInfo: ((String, String?) -> Pair<Int, List<String>>)? = null

    /** Home's Play now: the movie (item id) whose best link plays as soon as its page opens. */
    @Volatile
    var playNowOnOpen: String? = null

    /** Home's hero from the panel (STREAMVAULT app page > Home page): B2B Vod rows as "movie:id" / "series:id". */
    @Volatile var homeHero: List<String> = emptyList()
    @Volatile var homeHeroCount: Int = 6
    /** The hero's rows also come first on Home. */
    @Volatile var homeRowsFirst: Boolean = false

    /** The panel's badge pack (Nuvio / Fusion format): the badges for a stream's text, in the pack's order. */
    @Volatile
    var badges: (suspend (String) -> List<B2BBadge>)? = null
}

/** One badge from the panel's badge pack: a picture ([image] link or [imageBytes]) or a coloured text tag. */
class B2BBadge(
    val name: String,
    val image: String?,
    val imageBytes: ByteArray?,
    /** ARGB, or null for none. */
    val tagColor: Int?,
    val textColor: Int?,
    val borderColor: Int?,
)
