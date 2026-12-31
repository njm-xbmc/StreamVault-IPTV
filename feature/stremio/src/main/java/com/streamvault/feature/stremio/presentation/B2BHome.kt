package com.streamvault.feature.stremio.presentation

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.streamvault.core.navigation.AppDestination
import com.streamvault.core.ui.design.BrowseColors
import com.streamvault.core.ui.design.BrowseShapes
import com.streamvault.core.ui.design.FocusSafeLazyRow
import com.streamvault.core.ui.design.LocalAppSpacing
import com.streamvault.core.ui.interaction.TvButton
import com.streamvault.core.ui.interaction.TvClickableSurface
import com.streamvault.core.ui.interaction.TvPrimaryButton
import com.streamvault.core.ui.layout.currentAppLayout
import com.streamvault.domain.model.stremio.StremioMediaType
import com.streamvault.domain.model.stremio.StremioMetaPreview
import com.streamvault.feature.stremio.R
import com.streamvault.feature.stremio.api.StremioScaffoldContent
import kotlinx.coroutines.delay

private const val HOME_ROWS = 10
private const val HERO_ITEMS = 6
private const val HERO_ROTATE_MS = 8_000L

/** Catalogue names that mean "newest first": these rows come first on Home and feed the hero. */
private val LATEST_WORDS = listOf("latest", "new", "recent", "now playing", "in cinemas", "airing", "added", "release")

private fun isLatest(row: StremioCatalogRowState): Boolean {
    val n = (row.catalog.name ?: row.catalog.id).lowercase()
    return LATEST_WORDS.any { it in n }
}

/**
 * B2B STREAMVAULT Home, on a line without movies and series of its own: a hero of the newest films and series
 * (backdrop, title, a short description, Play now / Details), then Continue watching and rows of the panel
 * add-ons' catalogues, newest first. Every tile opens the title's page.
 */
@Composable
internal fun B2BHomeScreen(
    title: String,
    scaffold: StremioScaffoldContent,
    browseViewModel: StremioCatalogBrowseViewModel,
    viewingViewModel: StremioViewingViewModel,
    onOpenItem: (Long, StremioMetaPreview) -> Unit,
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewingViewModel.refreshIfStale() }
    val browse by browseViewModel.state.collectAsStateWithLifecycle()
    val viewing by viewingViewModel.state.collectAsStateWithLifecycle()
    val phone = currentAppLayout().isPhone
    val spacing = LocalAppSpacing.current

    // Rows: the newest movies and series first (alternating), then the panel's other catalogues in its order.
    val usable = remember(browse.rows) {
        browse.rows.filter {
            !it.searchRequired && !it.isLocked && it.blockedReason == null &&
                it.catalog.type in setOf(StremioMediaType.MOVIE, StremioMediaType.SERIES)
        }
    }
    // The panel's choice of hero rows (STREAMVAULT app page > Home page), in the panel's order.
    val panelHero = com.streamvault.domain.b2b.B2BManaged.homeHero
    val heroRows = remember(usable, panelHero) {
        panelHero.mapNotNull { key -> usable.firstOrNull { it.catalog.type.typeName + ":" + it.catalog.id == key } }
    }
    val rows = remember(usable, heroRows) {
        if (heroRows.isNotEmpty() && com.streamvault.domain.b2b.B2BManaged.homeRowsFirst) {
            return@remember (heroRows + usable.filterNot { it in heroRows }).take(HOME_ROWS)
        }
        val latestMovies = usable.filter { isLatest(it) && it.catalog.type == StremioMediaType.MOVIE }
        val latestSeries = usable.filter { isLatest(it) && it.catalog.type == StremioMediaType.SERIES }
        val latest = buildList {
            val n = maxOf(latestMovies.size, latestSeries.size)
            for (i in 0 until n) { latestMovies.getOrNull(i)?.let(::add); latestSeries.getOrNull(i)?.let(::add) }
        }
        (latest + usable.filterNot { it in latest }).take(HOME_ROWS)
    }
    LaunchedEffect((rows + heroRows).map { it.key }) { (rows + heroRows).forEach { browseViewModel.ensureLoaded(it.key) } }

    // Hero: the panel's rows, or else the newest movie and series rows; their first titles with artwork, in turn.
    val heroSource = heroRows.ifEmpty { rows.filter(::isLatest).ifEmpty { rows.take(2) } }
    val heroCount = if (heroRows.isNotEmpty()) com.streamvault.domain.b2b.B2BManaged.homeHeroCount else HERO_ITEMS
    val hero = remember(heroSource.map { it.key to it.metas.size }, heroCount) {
        val lists = heroSource.map { r -> r.metas.filter { it.background != null || it.poster != null }.map { r.key.addonId to it } }
        buildList {
            var i = 0
            while (size < heroCount * 2 && lists.any { i < it.size }) { lists.forEach { l -> l.getOrNull(i)?.let(::add) }; i++ }
        }.distinctBy { it.second.id }.take(heroCount)
    }

    // A watching tile held down (or long-pressed on a phone): Details or Dismiss from the row.
    var menuCard by remember { mutableStateOf<ViewingCard?>(null) }
    menuCard?.let { card ->
        com.streamvault.core.ui.components.dialogs.PremiumDialog(
            title = card.preview.name,
            onDismissRequest = { menuCard = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvPrimaryButton(onClick = { menuCard = null; onOpenItem(card.addonId, card.preview) }, modifier = Modifier.stremioPhoneTouchHeight()) {
                        Text(stringResource(R.string.stremio_details))
                    }
                    TvButton(onClick = { menuCard = null; viewingViewModel.dismiss(card) }, modifier = Modifier.stremioPhoneTouchHeight()) {
                        Text(stringResource(R.string.stremio_dismiss))
                    }
                }
            },
            footer = {
                com.streamvault.core.ui.components.dialogs.PremiumDialogFooterButton(
                    label = stringResource(R.string.stremio_cancel), onClick = { menuCard = null })
            }
        )
    }

    scaffold(AppDestination.Home, title, null, true, false, true) {
        val heroFocus = remember { FocusRequester() }
        var heroIndex by remember { mutableIntStateOf(0) }
        var heroFocused by remember { mutableStateOf(false) }
        LaunchedEffect(hero.size, heroFocused) {
            while (hero.size > 1 && !heroFocused) {
                delay(HERO_ROTATE_MS)
                heroIndex = (heroIndex + 1) % hero.size
            }
        }
        val listState = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(hero.isNotEmpty()) {
            if (hero.isNotEmpty() && !phone) {
                runCatching { heroFocus.requestFocus() }
                listState.scrollToItem(0)
            }
        }
        // On the hero's buttons the whole hero shows: the page goes back to the top (the TV's focus scrolling
        // would otherwise leave the hero half off the screen).
        LaunchedEffect(heroFocused) { if (heroFocused) listState.animateScrollToItem(0) }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (phone) spacing.md else 20.dp)
        ) {
            if (hero.isNotEmpty()) {
                item(key = "hero") {
                    val (addonId, meta) = hero[heroIndex.coerceIn(0, hero.lastIndex)]
                    B2BHero(
                        meta = meta,
                        index = heroIndex.coerceIn(0, hero.lastIndex),
                        count = hero.size,
                        phone = phone,
                        primaryFocus = heroFocus,
                        onFocusChanged = { heroFocused = it },
                        onPlay = {
                            com.streamvault.domain.b2b.B2BManaged.playNowOnOpen = meta.id
                            onOpenItem(addonId, meta)
                        },
                        onDetails = { onOpenItem(addonId, meta) }
                    )
                }
            }
            val watching = viewing.watching.ifEmpty { viewing.history.take(10) }
            if (watching.isNotEmpty()) {
                item(key = "watching") {
                    B2BHomeRow(
                        title = stringResource(if (viewing.watching.isEmpty()) R.string.stremio_recently_watched else R.string.stremio_continue_watching),
                        phone = phone
                    ) {
                        items(watching, key = { "w:" + it.history.contentKey }) { card ->
                            val progress = if (card.history.totalDurationMs > 0 && !card.history.watched)
                                (card.history.resumePositionMs.toFloat() / card.history.totalDurationMs).coerceIn(0f, 1f) else null
                            B2BPosterTile(
                                meta = card.preview.copy(poster = card.preview.poster ?: card.history.posterUrl),
                                caption = card.history.title,
                                progress = progress,
                                phone = phone,
                                onClick = { onOpenItem(card.addonId, card.preview) },
                                onLongClick = { menuCard = card }
                            )
                        }
                    }
                }
            }
            items(rows, key = { "r:" + it.key.addonId + ":" + it.key.catalogKey }) { row ->
                if (row.metas.isEmpty() && !row.loading) return@items
                val name = catalogLabel(row, showAddon = false)
                val type = stringResource(if (row.catalog.type == StremioMediaType.SERIES) R.string.stremio_media_series else R.string.stremio_media_movies)
                B2BHomeRow(title = if (name.contains(type, ignoreCase = true)) name else "$name \u00b7 $type", phone = phone) {
                    items(row.metas.take(30), key = { "m:" + it.id }) { meta ->
                        B2BPosterTile(meta = meta, caption = meta.name, progress = null, phone = phone,
                            onClick = { onOpenItem(row.key.addonId, meta) })
                    }
                }
            }
            item(key = "end") { Spacer(Modifier.height(spacing.lg)) }
        }
    }
}

@Composable
private fun B2BHero(
    meta: StremioMetaPreview,
    index: Int,
    count: Int,
    phone: Boolean,
    primaryFocus: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
) {
    val spacing = LocalAppSpacing.current
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (phone) 260.dp else 290.dp)
            .clip(BrowseShapes.Panel)
            .background(BrowseColors.SurfaceEmphasis)
    ) {
        Crossfade(targetState = meta.background ?: meta.poster, label = "hero") { art ->
            AsyncImage(model = art, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        // Rule 9: the text sits on a scrim of at least 55% black.
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.88f), 0.55f to Color.Black.copy(alpha = 0.6f), 1f to Color.Transparent)
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))
            )
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(if (phone) 1f else 0.6f)
                .padding(if (phone) spacing.md else 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (phone) spacing.xs else 10.dp)
        ) {
            Text(
                meta.name,
                style = if (phone) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val facts = listOfNotNull(
                meta.releaseInfo?.takeIf(String::isNotBlank),
                stringResource(if (meta.type == StremioMediaType.SERIES) R.string.stremio_media_series else R.string.stremio_media_movies),
                meta.genres.take(3).joinToString(", ").takeIf(String::isNotBlank),
                meta.imdbRating?.takeIf(String::isNotBlank)?.let { "\u2605 $it" }
            ).joinToString(" \u00b7 ")
            Text(facts, style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            meta.description?.takeIf(String::isNotBlank)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (meta.type == StremioMediaType.MOVIE) {
                    TvPrimaryButton(
                        onClick = onPlay,
                        modifier = Modifier.focusRequester(primaryFocus).onFocusChanged { onFocusChanged(it.hasFocus) }
                    ) { Text(stringResource(R.string.b2b_play_now)) }
                    TvButton(onClick = onDetails, modifier = Modifier.onFocusChanged { onFocusChanged(it.hasFocus) }) {
                        Text(stringResource(R.string.stremio_details))
                    }
                } else {
                    TvPrimaryButton(
                        onClick = onDetails,
                        modifier = Modifier.focusRequester(primaryFocus).onFocusChanged { onFocusChanged(it.hasFocus) }
                    ) { Text(stringResource(R.string.stremio_details)) }
                }
                if (count > 1) {
                    Spacer(Modifier.width(8.dp))
                    // Which of the hero's titles is showing: a filled dot (and a larger one) for the current one.
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        repeat(count) { i ->
                            Box(
                                Modifier.size(if (i == index) 10.dp else 6.dp).clip(CircleShape)
                                    .background(Color.White.copy(alpha = if (i == index) 1f else 0.5f))
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun B2BHomeRow(title: String, phone: Boolean, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val spacing = LocalAppSpacing.current
    Column(verticalArrangement = Arrangement.spacedBy(if (phone) spacing.xs else 10.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = BrowseColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = spacing.xs)
        )
        FocusSafeLazyRow(
            horizontalArrangement = Arrangement.spacedBy(if (phone) spacing.sm else 14.dp),
            edgeGutterStart = spacing.xs,
            edgeGutterEnd = spacing.xs,
            content = content
        )
    }
}

@Composable
private fun B2BPosterTile(meta: StremioMetaPreview, caption: String, progress: Float?, phone: Boolean, onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null) {
    val spacing = LocalAppSpacing.current
    val description = stringResource(R.string.stremio_catalog_item_a11y, meta.name, meta.releaseInfo.orEmpty())
    Column(Modifier.width(if (phone) 112.dp else 132.dp), verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
        TvClickableSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
            shape = ClickableSurfaceDefaults.shape(BrowseShapes.Artwork)
        ) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(BrowseShapes.Artwork).background(BrowseColors.SurfaceEmphasis),
                contentAlignment = Alignment.Center
            ) {
                Text(meta.name.take(1).uppercase(), color = BrowseColors.BrandStrong, style = MaterialTheme.typography.displaySmall)
                AsyncImage(model = meta.poster, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (progress != null) {
                    // Watched so far: a bar along the bottom of the poster, on a dark track.
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color.Black.copy(alpha = 0.7f))) {
                        Box(Modifier.fillMaxWidth(progress).height(5.dp).background(BrowseColors.BrandStrong))
                    }
                }
            }
        }
        Text(
            caption,
            style = MaterialTheme.typography.bodyMedium,
            color = BrowseColors.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
