package com.streamvault.feature.stremio.navigation

import androidx.navigation.NavHostController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.navArgument
import androidx.compose.ui.res.stringResource
import com.streamvault.core.navigation.AppDestination
import com.streamvault.core.navigation.NavigationActions
import com.streamvault.core.navigation.PlayerNavigationRequest
import com.streamvault.feature.stremio.api.StremioScaffoldContent
import com.streamvault.feature.stremio.presentation.AddonsScreen
import com.streamvault.feature.stremio.presentation.StremioItemDetailScreen
import com.streamvault.feature.stremio.presentation.StremioVisibilityHost
import com.streamvault.feature.stremio.presentation.StremioBrowseScreen
import com.streamvault.feature.stremio.presentation.AddonsViewModel
import com.streamvault.feature.stremio.presentation.StremioCatalogBrowseViewModel
import com.streamvault.feature.stremio.R

fun NavGraphBuilder.registerStremioGraph(
    navController: NavHostController,
    actions: NavigationActions,
    onTopLevelDestinationRequested: (AppDestination) -> Unit,
    scaffold: StremioScaffoldContent
) {
    composable(StremioRoutePatterns.ADDONS) { addonsEntry ->
        // B2B STREAMVAULT: the add-ons come from the provider's panel, so this tab opens straight on their
        // movies and series (browse); the add-on list, install, set-up and accounts stay closed.
        if (com.streamvault.domain.b2b.B2BManaged.locked) {
            val addonsViewModel: AddonsViewModel = hiltViewModel(viewModelStoreOwner = addonsEntry)
            val browseViewModel: StremioCatalogBrowseViewModel = hiltViewModel(viewModelStoreOwner = addonsEntry)
            StremioVisibilityHost(
                scaffold = scaffold,
                onOpenSettings = { actions.navigate(AppDestination.Settings()) },
                title = stringResource(R.string.stremio_browse_title),
                content = { accessState ->
                    StremioBrowseScreen(
                        scaffold = scaffold,
                        showContinueWatching = accessState.showContinueWatching,
                        addonsViewModel = addonsViewModel,
                        browseViewModel = browseViewModel,
                        onManageAddons = {},
                        onOpenItem = { addonId, preview ->
                            navController.navigate(StremioRoutePatterns.itemRoute(addonId, preview))
                        },
                        onOpenHistory = { history, originAddonId ->
                            navController.navigate(StremioRoutePatterns.historyRoute(originAddonId, history))
                        }
                    )
                }
            )
            return@composable
        }
        StremioVisibilityHost(
            scaffold = scaffold,
            onOpenSettings = { actions.navigate(AppDestination.Settings()) },
            title = stringResource(R.string.extensions_title),
            showExtensionsTabs = true,
            onNavigateToPlugins = { onTopLevelDestinationRequested(AppDestination.Plugins) },
            content = {
                AddonsScreen(
                    scaffold = scaffold,
                    onNavigateToPlugins = { onTopLevelDestinationRequested(AppDestination.Plugins) },
                    onOpenBrowse = { navController.navigate(StremioRoutePatterns.BROWSE) }
                )
            }
        )
    }
    composable(StremioRoutePatterns.BROWSE) { backStackEntry ->
        val addonsEntry = remember(backStackEntry) {
            navController.getBackStackEntry(StremioRoutePatterns.ADDONS)
        }
        val addonsViewModel: AddonsViewModel = hiltViewModel(viewModelStoreOwner = addonsEntry)
        val browseViewModel: StremioCatalogBrowseViewModel = hiltViewModel(viewModelStoreOwner = addonsEntry)
        StremioVisibilityHost(
            scaffold = scaffold,
            onOpenSettings = { actions.navigate(AppDestination.Settings()) },
            title = stringResource(R.string.stremio_browse_title),
            content = { accessState ->
                StremioBrowseScreen(
                    scaffold = scaffold,
                    showContinueWatching = accessState.showContinueWatching,
                    addonsViewModel = addonsViewModel,
                    browseViewModel = browseViewModel,
                    onManageAddons = { navController.popBackStack(StremioRoutePatterns.ADDONS, false) },
                    onOpenItem = { addonId, preview ->
                        navController.navigate(StremioRoutePatterns.itemRoute(addonId, preview))
                    },
                    onOpenHistory = { history, originAddonId ->
                        navController.navigate(StremioRoutePatterns.historyRoute(originAddonId, history))
                    }
                )
            }
        )
    }
    composable(
        route = StremioRoutePatterns.ITEM,
        arguments = listOf(
            navArgument("originAddonId") { type = NavType.LongType },
            navArgument("type") { type = NavType.StringType },
            navArgument("exactId") { type = NavType.StringType },
            navArgument("name") { type = NavType.StringType },
            navArgument("poster") { type = NavType.StringType; defaultValue = "" },
            navArgument("description") { type = NavType.StringType; defaultValue = "" },
            navArgument("releaseInfo") { type = NavType.StringType; defaultValue = "" },
            navArgument("replayVideoId") { type = NavType.StringType; defaultValue = "" },
            navArgument("replayOriginKey") { type = NavType.StringType; defaultValue = "" },
            navArgument("replayRequiresOrigin") { type = NavType.BoolType; defaultValue = false }
        )
    ) {
        StremioVisibilityHost(
            scaffold = scaffold,
            onOpenSettings = { actions.navigate(AppDestination.Settings()) },
            title = stringResource(R.string.stremio_title),
            content = {
                StremioItemDetailScreen(
                    scaffold = scaffold,
                    onBack = { navController.popBackStack() },
                    onPlay = { handoff ->
                        actions.openPlayer(
                            PlayerNavigationRequest(
                                streamUrl = handoff.streamUrl,
                                title = handoff.title,
                                contentType = handoff.contentType,
                                artworkUrl = handoff.artworkUrl,
                                returnDestination = null,
                                stremioPlaybackReference = handoff.reference,
                                stremioMediaRequestHeaders = handoff.mediaRequestHeaders,
                                stremioInlineSubtitles = handoff.inlineSubtitles
                            )
                        )
                    }
                )
            }
        )
    }
}

/**
 * B2B STREAMVAULT: on a line without movies and series of its own, the Movies and Series tabs show the panel
 * add-ons' catalogues of that type only (movies under Movies, series under Series), with Movies or Series selected
 * in the menu. Extensions still shows every catalogue.
 */
@androidx.compose.runtime.Composable
fun B2BVodBrowse(
    series: Boolean,
    navController: NavHostController,
    actions: NavigationActions,
    scaffold: StremioScaffoldContent
) {
    val addonsViewModel: AddonsViewModel = hiltViewModel()
    val browseViewModel: StremioCatalogBrowseViewModel = hiltViewModel()
    androidx.compose.runtime.LaunchedEffect(series) {
        browseViewModel.setTypeFilter(
            if (series) com.streamvault.domain.model.stremio.StremioMediaType.SERIES
            else com.streamvault.domain.model.stremio.StremioMediaType.MOVIE
        )
    }
    val destination = if (series) AppDestination.Series else AppDestination.Movies
    val tabScaffold: StremioScaffoldContent = { _, title, subtitle, compact, header, topBar, content ->
        scaffold(destination, title, subtitle, compact, header, topBar, content)
    }
    StremioVisibilityHost(
        scaffold = tabScaffold,
        onOpenSettings = { actions.navigate(AppDestination.Settings()) },
        title = stringResource(R.string.stremio_browse_title),
        content = { accessState ->
            StremioBrowseScreen(
                scaffold = tabScaffold,
                showContinueWatching = accessState.showContinueWatching,
                addonsViewModel = addonsViewModel,
                browseViewModel = browseViewModel,
                onManageAddons = {},
                onOpenItem = { addonId, preview ->
                    navController.navigate(StremioRoutePatterns.itemRoute(addonId, preview))
                },
                onOpenHistory = { history, originAddonId ->
                    navController.navigate(StremioRoutePatterns.historyRoute(originAddonId, history))
                }
            )
        }
    )
}

/**
 * B2B STREAMVAULT Home, on a line without movies and series of its own: a hero of the newest films and series,
 * Continue watching and the panel add-ons' catalogues, newest first. Tiles open the title's page.
 */
@androidx.compose.runtime.Composable
fun B2BHome(
    title: String,
    navController: NavHostController,
    scaffold: StremioScaffoldContent
) {
    val browseViewModel: StremioCatalogBrowseViewModel = hiltViewModel()
    val viewingViewModel: com.streamvault.feature.stremio.presentation.StremioViewingViewModel = hiltViewModel()
    com.streamvault.feature.stremio.presentation.B2BHomeScreen(
        title = title,
        scaffold = scaffold,
        browseViewModel = browseViewModel,
        viewingViewModel = viewingViewModel,
        onOpenItem = { addonId, preview -> navController.navigate(StremioRoutePatterns.itemRoute(addonId, preview)) }
    )
}
