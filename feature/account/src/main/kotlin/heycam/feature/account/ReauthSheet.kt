package heycam.feature.account

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import heycam.core.account.AuthError
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PasswordField
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.SheetFrame
import heycam.core.designsystem.TextButton

/**
 * ReauthRoute: "Confirm it's you" for [reason], a sheet at the bottom of the screen that asked (design §4.5, §4.6).
 * Success calls [AccountNavigator.reauthenticated]; Cancel, Back or a tap above the sheet starts nothing.
 */
@Composable
internal fun ReauthRouteSheet(reason: ReauthReason, navigator: AccountNavigator, viewModel: ReauthViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    AttachPromptHost(viewModel.host)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.done.collect { navigator.reauthenticated(reason) }
        }
    }
    ReauthSheet(
        state = state,
        onPassword = viewModel::setPassword,
        onContinue = viewModel::continueWithPassword,
        onGoogle = viewModel::continueWithGoogle,
        onCancel = navigator::back,
    )
}

/**
 * The account's address in mono, then its password or "Continue with Google", then Cancel. The sheet is as tall as
 * it needs, up to the status bar, which stays under the dim; past that (large text, landscape, the keyboard) its
 * content scrolls under a top rule that stays put, so Continue and Cancel can always be reached.
 */
@Composable
internal fun ReauthSheet(
    state: ReauthUiState,
    onPassword: (String) -> Unit,
    onContinue: () -> Unit,
    onGoogle: () -> Unit,
    onCancel: () -> Unit,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    val c = Heycam.colors
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Top)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The dimmed screen above the sheet: a tap there is Cancel. No semantics; Back and Cancel do the same.
        Spacer(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(onCancel) { detectTapGestures { onCancel() } },
        )
        // Measured before the gap above it, so it takes the height it needs. Paper runs on under the navigation bar
        // and the keyboard; the content scrolls above them.
        SheetFrame(
            title = stringResource(R.string.account_reauth_title),
            modifier = Modifier
                .widthIn(max = HeycamSize.maxContentWidth)
                .background(c.paper)
                .drawWithContent {
                    drawContent()
                    val rule = HeycamSize.ruleThick.toPx()
                    drawLine(c.ink, Offset(0f, rule / 2), Offset(size.width, rule / 2), rule)
                }
                .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .verticalScroll(rememberScrollState()),
        ) {
            AddressText(state.email)
            Spacer(Modifier.height(16.dp))
            if (state.usesPassword) {
                PasswordField(
                    value = state.password,
                    onValueChange = onPassword,
                    label = stringResource(R.string.account_password),
                    error = state.error?.takeIf { it == AuthError.WrongCredentials }?.let { passwordErrorText(it) },
                    enabled = !state.busy,
                    keyboardActions = KeyboardActions(onDone = { onContinue() }),
                )
                Spacer(Modifier.height(16.dp))
                PrimaryButton(
                    text = stringResource(R.string.account_continue),
                    onClick = onContinue,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !state.busy && state.password.isNotEmpty(),
                )
            }
            if (state.usesGoogle) {
                if (state.usesPassword) Spacer(Modifier.height(10.dp))
                GoogleButton(onGoogle, Modifier.fillMaxWidth(), enabled = !state.busy)
            }
            if (state.busy) LoadBar(Modifier.padding(top = 12.dp))
            state.error?.takeUnless { it == AuthError.WrongCredentials }?.let { reauthErrorText(it) }?.let {
                ErrorLine(it, Modifier.padding(top = 8.dp))
            }
            TextButton(stringResource(R.string.account_cancel), onCancel, Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * Re-authentication's lines (design §4.6): the wrong Google account, offline, too many tries, or "Couldn't sign in.
 * Try again." for anything else. That includes Google being unavailable: "Use email" would be wrong advice to an
 * account that has only Google. Cancelling Google's picker shows nothing.
 */
@Composable
private fun reauthErrorText(error: AuthError): String? = when (error) {
    AuthError.Cancelled -> null
    is AuthError.WrongAccount, AuthError.Offline, AuthError.TooManyRequests, AuthError.AccountDisabled,
    AuthError.AccountGone, AuthError.SignInAgain, AuthError.NoGoogleAccount,
    -> authErrorText(error)
    else -> stringResource(R.string.account_error_sign_in_failed)
}
