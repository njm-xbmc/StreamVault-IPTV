package com.streamvault.feature.settings.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.streamvault.core.ui.design.AppColors
import com.streamvault.core.ui.design.LocalAppSpacing
import com.streamvault.core.ui.design.secondaryButtonColors
import com.streamvault.core.ui.interaction.TvButton
import com.streamvault.feature.settings.R

/** B2B STREAMVAULT: Settings → Sources when the provider's panel manages them. */
@Composable
internal fun B2BManagedSourcesCard(modifier: Modifier = Modifier) {
    val spacing = LocalAppSpacing.current
    Column(
        modifier = Modifier.fillMaxWidth().background(AppColors.SurfaceElevated, MaterialTheme.shapes.medium)
            .padding(spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.xs),
    ) {
        Text(
            stringResource(R.string.settings_b2b_managed_title),
            style = MaterialTheme.typography.titleMedium,
            color = AppColors.TextPrimary,
        )
        Text(
            stringResource(R.string.settings_b2b_managed_detail),
            style = MaterialTheme.typography.bodyMedium,
            color = AppColors.TextSecondary,
        )
        TvButton(
            onClick = { com.streamvault.domain.b2b.B2BManaged.signOut?.invoke() },
            colors = secondaryButtonColors(),
            modifier = modifier.padding(top = spacing.xs),
        ) {
            Text(stringResource(R.string.settings_b2b_sign_out))
        }
    }
}
