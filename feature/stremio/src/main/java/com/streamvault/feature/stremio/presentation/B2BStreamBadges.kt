package com.streamvault.feature.stremio.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.streamvault.core.ui.design.BrowseColors
import com.streamvault.domain.b2b.B2BBadge
import com.streamvault.domain.model.stremio.StremioStream

/**
 * B2B: the panel's badge pack (Nuvio / Fusion format) on a link: 4K, Dolby Vision, Atmos, languages... as the
 * pack's pictures or coloured tags, in the pack's order. Colours come from the pack itself (provider data).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun B2BStreamBadges(stream: StremioStream, tv: Boolean) {
    val hook = com.streamvault.domain.b2b.B2BManaged.badges ?: return
    val text = listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints?.filename).joinToString(" ")
    val badges by produceState(initialValue = emptyList<B2BBadge>(), text) {
        value = runCatching { hook(text) }.getOrDefault(emptyList())
    }
    if (badges.isEmpty()) return
    val height = if (tv) 22.dp else 18.dp
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        badges.forEach { b ->
            val model: Any? = b.imageBytes ?: b.image
            if (model != null) {
                AsyncImage(
                    model = model,
                    contentDescription = b.name.ifBlank { null },
                    contentScale = ContentScale.FillHeight,
                    modifier = Modifier.height(height).widthIn(max = 140.dp)
                )
            } else {
                val shape = RoundedCornerShape(4.dp)
                Box(
                    Modifier
                        .height(height)
                        .clip(shape)
                        .background(b.tagColor?.let { Color(it) } ?: BrowseColors.BrandMuted)
                        .then(b.borderColor?.let { Modifier.border(1.dp, Color(it), shape) } ?: Modifier)
                        .padding(horizontal = 6.dp)
                        .semantics { contentDescription = b.name },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        b.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = b.textColor?.let { Color(it) } ?: BrowseColors.TextPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
