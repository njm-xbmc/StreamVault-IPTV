// From ARVIO (github.com/ProdigyV21/ARVIO), Apache License 2.0: what a plugin returns for a title.
package com.streamvault.app.b2b.plugins

data class LocalScraperResult(
    val title: String,
    val name: String? = null,
    val url: String,
    val quality: String? = null,
    val size: String? = null,
    val language: String? = null,
    val provider: String? = null,
    val type: String? = null,
    val seeders: Int? = null,
    val peers: Int? = null,
    val infoHash: String? = null,
    val headers: Map<String, String>? = null
)
