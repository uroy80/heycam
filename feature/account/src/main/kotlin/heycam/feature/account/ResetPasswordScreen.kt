package heycam.feature.account

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.StatusBanner

/** ResetPasswordRoute (design §4.2, §4.6): the address, then the same line whether or not it has an account. */
@Composable
internal fun ResetPasswordRouteScreen(navigator: AccountNavigator, viewModel: ResetPasswordViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sent by viewModel.sent.collectAsStateWithLifecycle()
    ResetPasswordScreen(
        state = state,
        sent = sent,
        onBack = navigator::back,
        onEmail = viewModel::setEmail,
        onSend = viewModel::send,
    )
}

@Composable
internal fun ResetPasswordScreen(
    state: EmailFormState,
    sent: Boolean,
    onBack: () -> Unit,
    onEmail: (String) -> Unit,
    onSend: () -> Unit,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    AccountPage(title = stringResource(R.string.account_reset_title), onBack = onBack, windowInsets = windowInsets) {
        Spacer(Modifier.height(20.dp))
        if (sent) {
            StatusBanner(stringResource(R.string.account_reset_sent), icon = HeycamIcons.Check)
            Spacer(Modifier.height(24.dp))
            PrimaryButton(stringResource(R.string.account_back_to_sign_in), onBack, Modifier.fillMaxWidth())
        } else {
            EmailField(
                value = state.email,
                onValueChange = onEmail,
                error = state.error,
                enabled = !state.busy,
                newAccount = false,
                imeAction = ImeAction.Send,
                keyboardActions = KeyboardActions(onSend = { onSend() }),
            )
            FormStatus(state, failed = R.string.account_error_send_failed)
            Spacer(Modifier.height(24.dp))
            PrimaryButton(
                text = stringResource(R.string.account_send_link),
                onClick = onSend,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.busy && state.email.isNotBlank(),
            )
        }
    }
}
