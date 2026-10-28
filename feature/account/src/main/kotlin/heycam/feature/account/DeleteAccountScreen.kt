package heycam.feature.account

import androidx.activity.compose.BackHandler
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
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.StackedRow
import heycam.core.designsystem.TextButton
import heycam.core.sync.BackupError

/**
 * DeleteAccountRoute (design §8.1): "Delete account" asks "Confirm it's you" first, and deletion starts only when
 * that succeeds. A server that wants a fresher sign-in asks again. Done: back to the account page, "Account deleted."
 * While it runs, Back waits too: the screen stays until the answer is in.
 */
@Composable
internal fun DeleteAccountRouteScreen(navigator: AccountNavigator, viewModel: DeleteAccountViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val reauthenticated = navigator.reauthenticated()
    LaunchedEffect(reauthenticated) {
        if (reauthenticated == ReauthReason.DELETE_ACCOUNT) {
            navigator.consumeReauth()
            viewModel.delete()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.events.collect { event ->
                when (event) {
                    DeleteAccountEvent.DELETED -> navigator.toAccount(AccountNotice.ACCOUNT_DELETED)
                    DeleteAccountEvent.REAUTHENTICATE -> navigator.toReauth(ReauthReason.DELETE_ACCOUNT)
                }
            }
        }
    }
    DeleteAccountScreen(
        state = state,
        onBack = navigator::back,
        onDelete = { navigator.toReauth(ReauthReason.DELETE_ACCOUNT) },
    )
}

/**
 * The account to delete and the button, printed in accent: it cannot be undone. With backup, one line says the backup
 * goes too; without, the title and the button say it all. Busy, there is no way back (no back arrow, Back waits).
 */
@Composable
internal fun DeleteAccountScreen(
    state: DeleteAccountUiState,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    val c = Heycam.colors
    BackHandler(enabled = state.busy) {}
    AccountPage(
        title = stringResource(R.string.account_delete_title),
        onBack = onBack.takeUnless { state.busy },
        windowInsets = windowInsets,
    ) {
        Spacer(Modifier.height(20.dp))
        if (state.backupAvailable) {
            Text(stringResource(R.string.account_delete_line_backup), style = Heycam.type.lede, color = c.ink2)
            Spacer(Modifier.height(8.dp))
        }
        if (state.email.isNotEmpty()) {
            StackedRow(stringResource(R.string.account_title)) { AddressText(state.email) }
            HorizontalDivider(thickness = HeycamSize.hair, color = c.rule)
        }
        if (state.busy) LoadBar(Modifier.padding(top = 16.dp))
        state.error?.let { ErrorLine(deleteErrorText(it), Modifier.padding(top = 12.dp)) }
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            text = stringResource(R.string.account_delete),
            onClick = onDelete,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
            destructive = true,
        )
        TextButton(stringResource(R.string.account_cancel), onBack, Modifier.padding(top = 6.dp), enabled = !state.busy, color = c.ink)
    }
}

/**
 * Offline and the account's own states keep their lines; anything else is "Couldn't delete account. Try again."
 * (design §4.6, §8.1), and nothing on the phone was deleted.
 */
@Composable
private fun deleteErrorText(error: BackupError): String {
    val auth = (error as? BackupError.Auth)?.error
    return when {
        error == BackupError.Offline || auth == AuthError.Offline -> stringResource(R.string.account_error_offline)
        auth == AuthError.TooManyRequests || auth == AuthError.AccountDisabled || auth == AuthError.AccountGone ||
            auth == AuthError.SignInAgain -> authErrorText(auth) ?: stringResource(R.string.account_delete_failed)
        else -> stringResource(R.string.account_delete_failed)
    }
}
