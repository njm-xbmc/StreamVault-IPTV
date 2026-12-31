package com.streamvault.feature.stremio.presentation

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.streamvault.core.ui.design.BrowseColors
import com.streamvault.domain.model.stremio.StremioStream
import com.streamvault.feature.stremio.R

/**
 * B2B: the link's points from the panel's stream scoring and the rules that gave them (e.g. "+35 pts · 1080p,
 * Cached"), so the provider can see the scoring at work. Shown only in the B2B build.
 */
@Composable
internal fun B2BStreamScore(stream: StremioStream) {
    val info = com.streamvault.domain.b2b.B2BManaged.scoreInfo ?: return
    val (points, rules) = info(listOfNotNull(stream.name, stream.title, stream.description).joinToString(" "), stream.url)
    val signed = if (points > 0) "+$points" else points.toString()
    val label = stringResource(R.string.b2b_score_points, signed) + if (rules.isNotEmpty()) " · " + rules.joinToString(", ") else ""
    Text(
        label,
        style = MaterialTheme.typography.bodyMedium,
        color = BrowseColors.TextSecondary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
