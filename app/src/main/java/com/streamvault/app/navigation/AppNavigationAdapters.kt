package com.streamvault.app.navigation

import com.streamvault.domain.model.AppLandingDestination
import com.streamvault.domain.model.AppTopLevelDestination

internal fun AppLandingDestination.toAppRoute(): String = when (this) {
    AppLandingDestination.HOME -> Routes.HOME
    AppLandingDestination.LIVE_TV -> Routes.LIVE_TV
    AppLandingDestination.SPORTS -> Routes.SPORTS
    AppLandingDestination.FIRST_FAVORITE_LIVE -> Routes.LIVE_TV
    AppLandingDestination.LAST_WATCHED_LIVE -> Routes.LIVE_TV
    AppLandingDestination.MOVIES -> Routes.MOVIES
    AppLandingDestination.SERIES -> Routes.SERIES
    AppLandingDestination.GUIDE -> Routes.EPG
    AppLandingDestination.DOWNLOADS -> Routes.DOWNLOADS
    AppLandingDestination.PLUGINS -> Routes.PLUGINS
    AppLandingDestination.ADDONS -> Routes.ADDONS
    AppLandingDestination.SETTINGS -> Routes.SETTINGS
}

internal fun AppTopLevelDestination.toAppRoute(): String = when (this) {
    AppTopLevelDestination.HOME -> Routes.HOME
    AppTopLevelDestination.LIVE_TV -> Routes.LIVE_TV
    AppTopLevelDestination.SPORTS -> Routes.SPORTS
    // B2B STREAMVAULT: a line without movies and series opens the panel add-ons' ones (Extensions).
    AppTopLevelDestination.MOVIES -> if (com.streamvault.domain.b2b.B2BManaged.locked && com.streamvault.domain.b2b.B2BManaged.addonVodOnly) Routes.ADDONS else Routes.MOVIES
    AppTopLevelDestination.SERIES -> if (com.streamvault.domain.b2b.B2BManaged.locked && com.streamvault.domain.b2b.B2BManaged.addonVodOnly) Routes.ADDONS else Routes.SERIES
    AppTopLevelDestination.DOWNLOADS -> Routes.DOWNLOADS
    AppTopLevelDestination.GUIDE -> Routes.EPG
    AppTopLevelDestination.SEARCH -> Routes.SEARCH
    AppTopLevelDestination.EXTENSIONS -> if (com.streamvault.domain.b2b.B2BManaged.locked) Routes.ADDONS else Routes.PLUGINS
    AppTopLevelDestination.SETTINGS -> Routes.SETTINGS
}
