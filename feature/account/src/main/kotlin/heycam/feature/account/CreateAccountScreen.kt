package heycam.feature.account

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAutofillManager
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
import heycam.core.designsystem.PasswordField
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.TextButton

/** CreateAccountRoute (design §4.2, §4.6): then the verify screen. */
@Composable
internal fun CreateAccountRouteScreen(navigator: AccountNavigator, viewModel: CreateAccountViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val autofill = LocalAutofillManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.created.collect {
                autofill?.cancel() // Credential Manager has already offered to save the new password
                navigator.toVerifyEmail()
            }
        }
    }
    CreateAccountScreen(
        state = state,
        onBack = navigator::back,
        onEmail = viewModel::setEmail,
        onPassword = viewModel::setPassword,
        onCreate = { viewModel.create(activity) },
        onSignIn = navigator::toSignIn,
    )
}

@Composable
internal fun CreateAccountScreen(
    state: EmailFormState,
    onBack: () -> Unit,
    onEmail: (String) -> Unit,
    onPassword: (String) -> Unit,
    onCreate: () -> Unit,
    onSignIn: () -> Unit,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    AccountPage(title = stringResource(R.string.account_create_title), onBack = onBack, windowInsets = windowInsets) {
        Spacer(Modifier.height(20.dp))
        Column(verticalArrangement = FieldGap) {
            EmailField(state.email, onEmail, state.error, enabled = !state.busy, newAccount = true)
            PasswordField(
                value = state.password,
                onValueChange = onPassword,
                label = stringResource(R.string.account_password),
                newPassword = true,
                hint = stringResource(R.string.account_password_hint),
                error = state.error?.takeIf { it.isPasswordError }?.let { authErrorText(it) },
                enabled = !state.busy,
                keyboardActions = KeyboardActions(onDone = { onCreate() }),
            )
        }
        FormStatus(state)
        // "This email has an account. Sign in instead.": the way there.
        if (state.error == AuthError.EmailInUse) TextButton(stringResource(R.string.account_sign_in), onSignIn)
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = stringResource(R.string.account_create),
            onClick = onCreate,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy && CreateAccountViewModel.canCreate(state),
        )
        Spacer(Modifier.height(20.dp))
        HorizontalDivider(thickness = HeycamSize.hair, color = Heycam.colors.rule)
        Spacer(Modifier.height(12.dp))
        TermsNote()
    }
}
