package com.streamvault.app.b2b

import org.json.JSONArray

/**
 * The panel's stream scoring (STREAMVAULT app page > Stream scoring): rules of words and points, added up for a
 * stream's name and description, as in the provider's other apps. Words of letters and digits match whole words
 * ("cam" doesn't match "camera"); anything else (emoji, "rd+") matches anywhere. Quality breaks ties.
 */
object B2BScore {
    private class Word(val word: String) {
        private val re = if (Regex("^[a-z0-9.]+$").matches(word))
            Regex("(?<![a-z0-9])${Regex.escape(word)}(?![a-z0-9])") else null
        fun foundIn(text: String) = re?.containsMatchIn(text) ?: text.contains(word)
    }
    private class Rule(val name: String, val words: List<Word>, val points: Int)

    @Volatile private var source: String? = null
    @Volatile private var rules: List<Rule> = emptyList()

    private fun current(): List<Rule> {
        val a = B2B.payload.value?.optJSONArray("score")
        val key = a?.toString()
        if (key != source) {
            rules = parse(a)
            source = key
        }
        return rules
    }

    private fun parse(a: JSONArray?): List<Rule> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val m = o.optJSONArray("match") ?: return@mapNotNull null
            val words = (0 until m.length()).map { m.optString(it).trim().lowercase() }.filter { it.isNotEmpty() }.map(::Word)
            if (words.isEmpty()) null else Rule(o.optString("name"), words, o.optInt("points"))
        }
    }

    /** The panel's points for [text] and the names of the rules that gave them (shown beside each link). */
    fun info(text: String, url: String? = null): Pair<Int, List<String>> {
        val t = text.lowercase()
        val hit = current().filter { r -> r.words.any { it.foundIn(t) } }
        val plugin = url?.let { pluginPoints[it] }?.takeIf { it.second != 0 }
        return (hit.sumOf { it.points } + (plugin?.second ?: 0)) to
            (hit.map { it.name }.filter { it.isNotBlank() } + listOfNotNull(plugin?.first))
    }

    /** Links the plugins gave, with the plugin's name and its own points from the panel (Nuvio tab). */
    val pluginPoints = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int>>()

    /** Points from the panel's rules, times ten, plus a quality bonus (0–4) that only breaks ties. */
    fun of(text: String, url: String? = null): Int {
        val t = text.lowercase()
        val points = current().sumOf { r -> if (r.words.any { it.foundIn(t) }) r.points else 0 } +
            (url?.let { pluginPoints[it]?.second } ?: 0)
        return points * 10 + quality(t)
    }

    fun quality(t: String): Int = when {
        "2160" in t || "4k" in t || "uhd" in t -> 4
        "1440" in t -> 3
        "1080" in t -> 2
        "720" in t -> 1
        else -> 0
    }
}
