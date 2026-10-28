package heycam.feature.account

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import heycam.core.account.AuthError
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.HeycamTextField
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PasswordField
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.StatusBanner
import heycam.core.designsystem.TextButton

/** SignInRoute: email and password (design §4.2, §4.6). A verified account goes back to the account screen. */
@Composable
internal fun SignInRouteScreen(navigator: AccountNavigator, viewModel: SignInViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val connecting by viewModel.connecting.collectAsStateWithLifecycle()
    AttachPromptHost(viewModel.host)
    val autofill = LocalAutofillManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.signedIn.collect { done ->
                // The phone's password manager may offer to save the password that worked, never one Google replaced.
                if (done.withPassword) autofill?.commit() else autofill?.cancel()
                when {
                    !done.verified -> navigator.toVerifyEmail()
                    done.googleNotConnected -> navigator.toAccount(AccountNotice.GOOGLE_NOT_CONNECTED)
                    else -> navigator.toAccount()
                }
            }
        }
    }
    SignInScreen(
        state = state,
        connectingGoogle = connecting != null,
        onBack = navigator::back,
        onEmail = viewModel::setEmail,
        onPassword = viewModel::setPassword,
        onSignIn = viewModel::signIn,
        onForgotPassword = navigator::toResetPassword,
        onCreateAccount = navigator::toCreateAccount,
        onGoogle = viewModel::continueWithGoogle,
    )
}

/**
 * [connectingGoogle]: Google waits for this address's password (design §4.4), and the screen says so first. After a
 * wrong password ([EmailFormState.offerGoogle]) "Continue with Google" joins "Forgot password?", with the Terms note,
 * for an address that signed up with Google (design §4.4).
 */
@Composable
internal fun SignInScreen(
    state: EmailFormState,
    connectingGoogle: Boolean,
    onBack: () -> Unit,
    onEmail: (String) -> Unit,
    onPassword: (String) -> Unit,
    onSignIn: () -> Unit,
    onForgotPassword: () -> Unit,
    onCreateAccount: () -> Unit,
    onGoogle: () -> Unit,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    AccountPage(title = stringResource(R.string.account_sign_in_title), onBack = onBack, windowInsets = windowInsets) {
        Spacer(Modifier.height(20.dp))
        if (connectingGoogle) {
            StatusBanner(stringResource(R.string.account_error_link_google), icon = HeycamIcons.Info)
            Spacer(Modifier.height(20.dp))
        }
        Column(verticalArrangement = FieldGap) {
            EmailField(state.email, onEmail, state.error, enabled = !state.busy, newAccount = false)
            PasswordField(
                value = state.password,
                onValueChange = onPassword,
                label = stringResource(R.string.account_password),
                error = state.error?.takeIf { it.isPasswordError }?.let { authErrorText(it) },
                enabled = !state.busy,
                keyboardActions = KeyboardActions(onDone = { onSignIn() }),
            )
        }
        FormStatus(state, failed = R.string.account_error_sign_in_failed)
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = stringResource(R.string.account_sign_in),
            onClick = onSignIn,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy && state.email.isNotBlank() && state.password.isNotEmpty(),
        )
        val offerGoogle = state.offerGoogle && !connectingGoogle
        if (offerGoogle) {
            Spacer(Modifier.height(10.dp))
            GoogleButton(onGoogle, Modifier.fillMaxWidth(), enabled = !state.busy)
        }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            TextButton(stringResource(R.string.account_forgot_password), onForgotPassword, enabled = !state.busy)
            TextButton(stringResource(R.string.account_create), onCreateAccount, enabled = !state.busy)
        }
        if (offerGoogle) {
            // Google can make a new account: the Terms come with its button (design §10.4).
            Spacer(Modifier.height(20.dp))
            HorizontalDivider(thickness = HeycamSize.hair, color = Heycam.colors.rule)
            Spacer(Modifier.height(12.dp))
            TermsNote()
        }
    }
}

/** The email field of the forms: an email keyboard, no autocorrect, and the autofill type for an account. */
@Composable
internal fun EmailField(
    value: String,
    onValueChange: (String) -> Unit,
    error: AuthError?,
    enabled: Boolean,
    newAccount: Boolean,
    imeAction: ImeAction = ImeAction.Next,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    HeycamTextField(
        value = value,
        onValueChange = onValueChange,
        label = stringResource(R.string.account_email),
        error = if (error == AuthError.InvalidEmail) authErrorText(error) else null,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false, imeAction = imeAction),
        keyboardActions = keyboardActions,
        contentType = remember(newAccount) { (if (newAccount) ContentType.NewUsername else ContentType.Username) + ContentType.EmailAddress },
    )
}

/** Errors the password field prints under itself; the rest go under the form. */
internal val AuthError.isPasswordError: Boolean
    get() = this == AuthError.WrongCredentials || this == AuthError.WeakPassword

/** The busy bar, or the form's error line when no field shows it; [failed] says what failed for anything else. */
@Composable
internal fun FormStatus(state: EmailFormState, @StringRes failed: Int) {
    if (state.busy) LoadBar(Modifier.padding(top = 16.dp))
    val error = state.error?.takeUnless { it.isPasswordError || it == AuthError.InvalidEmail }
    error?.let { authErrorText(it, failed) }?.let { ErrorLine(it, Modifier.padding(top = 12.dp)) }
}
