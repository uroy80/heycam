package heycam.feature.account

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.TextButton

/** VerifyEmailRoute (design §4.2, §4.6): verified goes back to the account screen, as does a different email. */
@Composable
internal fun VerifyEmailRouteScreen(navigator: AccountNavigator, viewModel: VerifyEmailViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.events.collect { navigator.toAccount() }
        }
    }
    VerifyEmailScreen(
        state = state,
        onBack = navigator::back,
        onVerified = viewModel::checkVerified,
        onSendAgain = viewModel::sendAgain,
        onUseDifferentEmail = viewModel::useDifferentEmail,
    )
}

@Composable
internal fun VerifyEmailScreen(
    state: VerifyEmailUiState,
    onBack: () -> Unit,
    onVerified: () -> Unit,
    onSendAgain: () -> Unit,
    onUseDifferentEmail: () -> Unit,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    val c = Heycam.colors
    AccountPage(title = stringResource(R.string.account_verify_title), onBack = onBack, windowInsets = windowInsets) {
        Spacer(Modifier.height(20.dp))
        Text(sentLine(state.email), style = Heycam.type.lede, color = c.ink2)
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = stringResource(R.string.account_verified),
            onClick = onVerified,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
        )
        ResendButton(state.resendIn, enabled = !state.busy, onClick = onSendAgain, modifier = Modifier.padding(top = 6.dp))
        if (state.busy) LoadBar(Modifier.padding(top = 12.dp))
        if (state.notVerifiedYet) ErrorLine(stringResource(R.string.account_verify_not_yet), Modifier.padding(top = 8.dp))
        state.error?.let { authErrorText(it) }?.let { ErrorLine(it, Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(20.dp))
        HorizontalDivider(thickness = HeycamSize.hair, color = c.rule)
        Spacer(Modifier.height(4.dp))
        TextButton(stringResource(R.string.account_use_other_email), onUseDifferentEmail, enabled = !state.busy, color = c.ink)
    }
}

/** "We sent a link to ada@example.com.", the address in mono. */
@Composable
private fun sentLine(email: String) = stringResource(R.string.account_verify_line, email).let { line ->
    val start = line.indexOf(email)
    val mono = Heycam.type.figureStrong
    buildAnnotatedString {
        if (email.isEmpty() || start < 0) {
            append(line)
        } else {
            append(line.substring(0, start))
            withStyle(SpanStyle(fontFamily = mono.fontFamily, fontWeight = mono.fontWeight, fontStyle = FontStyle.Normal, color = Heycam.colors.ink)) {
                append(email)
            }
            append(line.substring(start + email.length))
        }
    }
}
