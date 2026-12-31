package com.streamvault.feature.stremio.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.streamvault.core.ui.design.BrowseColors
import com.streamvault.core.ui.design.BrowseShapes
import com.streamvault.core.ui.design.FocusSafeLazyRow
import com.streamvault.core.ui.interaction.TvClickableSurface
import com.streamvault.domain.model.stremio.StremioCastMember
import com.streamvault.domain.model.stremio.StremioMetaDetail
import com.streamvault.feature.stremio.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * B2B Vod title extras (from TMDB, when the panel has a key): rating, running time and director or creator on one
 * line, the cast with photos, and episode stills and air dates.
 */
@Composable
internal fun B2BMetaFacts(meta: StremioMetaDetail?, series: Boolean) {
    meta ?: return
    val people = meta.director.take(3).joinToString(", ")
    val parts = listOfNotNull(
        meta.imdbRating?.let { stringResource(R.string.b2b_rating, it) },
        meta.runtime,
        people.takeIf { it.isNotBlank() }?.let { stringResource(if (series) R.string.b2b_creator else R.string.b2b_director, it) }
    )
    if (parts.isEmpty() && meta.tagline == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        meta.tagline?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = BrowseColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (parts.isNotEmpty()) {
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = BrowseColors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The cast row: photo, name and role. On TV each card takes focus so the row can be moved along with the remote. */
@Composable
internal fun B2BCastRow(members: List<StremioCastMember>, tv: Boolean, edgeGutter: Dp = 0.dp) {
    if (members.isEmpty()) return
    val photo = if (tv) 88.dp else 72.dp
    val width = if (tv) 120.dp else 92.dp
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.b2b_cast),
            style = MaterialTheme.typography.titleMedium,
            color = BrowseColors.TextPrimary,
            modifier = Modifier.padding(start = edgeGutter)
        )
        FocusSafeLazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            edgeGutterStart = edgeGutter,
            edgeGutterEnd = edgeGutter
        ) {
            items(members, key = { it.name + "|" + (it.role ?: "") }) { member ->
                TvClickableSurface(
                    onClick = {},
                    modifier = Modifier.width(width),
                    shape = ClickableSurfaceDefaults.shape(BrowseShapes.Control),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        focusedContainerColor = BrowseColors.SurfaceEmphasis,
                        contentColor = BrowseColors.TextPrimary,
                        focusedContentColor = BrowseColors.TextPrimary
                    )
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(Modifier.size(photo).clip(CircleShape).background(BrowseColors.SurfaceElevated), contentAlignment = Alignment.Center) {
                            if (member.photo != null) {
                                AsyncImage(model = member.photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(photo))
                            } else {
                                Text(member.name.take(1), style = MaterialTheme.typography.titleLarge, color = BrowseColors.TextSecondary)
                            }
                        }
                        Text(member.name, style = MaterialTheme.typography.bodyMedium, color = BrowseColors.TextPrimary,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        member.role?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = BrowseColors.TextSecondary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

/** An episode's still, 16:9. */
@Composable
internal fun B2BEpisodeStill(url: String?, width: Dp) {
    url ?: return
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.width(width).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(BrowseColors.SurfaceElevated)
    )
}

/** "Aired 3 Nov 2025" / "Airs 10 Jan 2027" in the device's language, or null without a date. */
@Composable
internal fun b2bAiredLabel(released: String?): String? {
    val date = released?.let { r ->
        runCatching { Instant.parse(r).atZone(ZoneId.of("UTC")).toLocalDate() }.getOrNull()
            ?: runCatching { LocalDate.parse(r.take(10)) }.getOrNull()
    } ?: return null
    val text = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    return stringResource(if (date.isAfter(LocalDate.now())) R.string.b2b_airs else R.string.b2b_aired, text)
}
