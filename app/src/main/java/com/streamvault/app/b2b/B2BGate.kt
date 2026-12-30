package com.streamvault.app.b2b

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.streamvault.app.R
import com.streamvault.core.ui.components.TvOutlinedTextField
import com.streamvault.core.ui.components.tvOutlinedFieldColors
import com.streamvault.core.ui.design.AppColors
import com.streamvault.core.ui.design.LocalAppSpacing
import com.streamvault.core.ui.design.browsePrimaryButtonColors
import com.streamvault.core.ui.design.secondaryButtonColors
import com.streamvault.core.ui.interaction.TvButton
import kotlinx.coroutines.launch

/**
 * B2B STREAMVAULT: the panel's sign-in before the app, "setting up your channels" while the panel's sources go in the
 * first time, and the "subscription ended" / "device blocked" screens. A build without a panel goes straight on.
 */
@Composable
fun B2BGate(sync: B2BSync, content: @Composable () -> Unit) {
    if (!B2B.enabled) {
        content()
        return
    }
    val signedIn by B2B.signedIn.collectAsState()
    val stopped by B2B.stopped.collectAsState()
    val syncState by sync.state.collectAsState()
    LaunchedEffect(Unit) { sync.start() }
    val stop = stopped
    when {
        stop != null -> StoppedScreen(stop)
        !signedIn -> SignInScreen()
        syncState == B2BSync.State.READY || sync.hasApplied -> content()
        syncState == B2BSync.State.FAILED -> SetupFailedScreen(onRetry = sync::retry)
        else -> SettingUpScreen()
    }
}

@Composable
private fun Backdrop(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(AppColors.Canvas), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Brand() {
    val spacing = LocalAppSpacing.current
    Image(painterResource(R.drawable.b2b_logo), contentDescription = null, modifier = Modifier.size(88.dp))
    Text(
        stringResource(R.string.b2b_app_name),
        style = MaterialTheme.typography.headlineMedium,
        color = AppColors.TextPrimary,
        modifier = Modifier.padding(top = spacing.sm),
    )
}

@Composable
private fun Credit() {
    Text(
        stringResource(R.string.b2b_credit),
        style = MaterialTheme.typography.bodySmall,
        color = AppColors.TextSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = LocalAppSpacing.current.lg),
    )
}

@Composable
private fun SignInScreen() {
    val spacing = LocalAppSpacing.current
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<B2B.Failure?>(null) }
    var missing by remember { mutableStateOf(false) }
    val outMessage by B2B.signedOutMessage.collectAsState()
    val signInFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { signInFocus.requestFocus() } }
    fun go() {
        if (busy) return
        if (user.isBlank() || pass.isEmpty()) {
            missing = true
            return
        }
        missing = false
        busy = true
        failure = null
        scope.launch {
            failure = B2B.login(user, pass)
            busy = false
        }
    }
    val error = when {
        missing -> stringResource(R.string.b2b_enter_details)
        failure is B2B.Failure.Panel -> (failure as B2B.Failure.Panel).text
        failure is B2B.Failure.Local -> stringResource((failure as B2B.Failure.Local).res)
        else -> outMessage
    }
    Backdrop {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Brand()
            Text(
                stringResource(R.string.b2b_sign_in_hint),
                style = MaterialTheme.typography.bodyLarge,
                color = AppColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
            TvOutlinedTextField(
                value = user,
                onValueChange = { user = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.b2b_username)) },
                colors = { focused -> tvOutlinedFieldColors(focused) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next),
            )
            TvOutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(stringResource(R.string.b2b_password)) },
                visualTransformation = PasswordVisualTransformation(),
                colors = { focused -> tvOutlinedFieldColors(focused) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { go() }),
                isError = error != null,
                supportingText = error?.let { message -> { Text(message, maxLines = 3) } },
            )
            TvButton(
                onClick = ::go,
                enabled = !busy,
                colors = browsePrimaryButtonColors(),
                modifier = Modifier.fillMaxWidth().focusRequester(signInFocus),
            ) {
                Text(stringResource(R.string.b2b_sign_in))
            }
            Credit()
        }
    }
}

@Composable
private fun SettingUpScreen() {
    Backdrop {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Brand()
            Text(
                stringResource(R.string.b2b_setting_up),
                style = MaterialTheme.typography.bodyLarge,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = LocalAppSpacing.current.md),
            )
        }
    }
}

@Composable
private fun SetupFailedScreen(onRetry: () -> Unit) {
    val spacing = LocalAppSpacing.current
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { retryFocus.requestFocus() } }
    Backdrop {
        Column(
            Modifier.widthIn(max = 520.dp).padding(spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Brand()
            Text(
                stringResource(R.string.b2b_setup_failed),
                style = MaterialTheme.typography.bodyLarge,
                color = AppColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
            TvButton(onClick = onRetry, colors = browsePrimaryButtonColors(), modifier = Modifier.focusRequester(retryFocus)) {
                Text(stringResource(R.string.b2b_try_again))
            }
            TvButton(onClick = { B2B.signOut() }, colors = secondaryButtonColors()) {
                Text(stringResource(R.string.b2b_other_account))
            }
        }
    }
}

@Composable
private fun StoppedScreen(stop: B2B.Stop) {
    val spacing = LocalAppSpacing.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { retryFocus.requestFocus() } }
    val title = stop.title ?: stringResource(
        if (stop.kind == B2B.Stop.Kind.EXPIRED) R.string.b2b_expired_title else R.string.b2b_blocked_title
    )
    val message = stop.message ?: stringResource(
        if (stop.kind == B2B.Stop.Kind.EXPIRED) R.string.b2b_expired_message else R.string.b2b_blocked_message
    )
    Backdrop {
        Column(
            Modifier.widthIn(max = 560.dp).padding(spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Brand()
            Text(title, style = MaterialTheme.typography.titleLarge, color = AppColors.TextPrimary, textAlign = TextAlign.Center)
            Text(message, style = MaterialTheme.typography.bodyLarge, color = AppColors.TextSecondary, textAlign = TextAlign.Center)
            stop.support?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = AppColors.TextPrimary, textAlign = TextAlign.Center)
            }
            TvButton(
                onClick = {
                    busy = true
                    scope.launch {
                        B2B.check()
                        busy = false
                    }
                },
                enabled = !busy,
                colors = browsePrimaryButtonColors(),
                modifier = Modifier.focusRequester(retryFocus),
            ) {
                Text(stringResource(R.string.b2b_try_again))
            }
            TvButton(onClick = { B2B.signOut() }, colors = secondaryButtonColors()) {
                Text(stringResource(R.string.b2b_other_account))
            }
        }
    }
}
