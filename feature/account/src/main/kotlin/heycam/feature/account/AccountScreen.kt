package heycam.feature.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import heycam.core.account.AuthError
import heycam.core.designsystem.Avatar
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamDialog
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.HeycamSnackbarHost
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.PrintedCheckboxRow
import heycam.core.designsystem.RowCard
import heycam.core.designsystem.SecondaryButton
import heycam.core.designsystem.StackedRow
import heycam.core.designsystem.StatusBanner
import heycam.core.designsystem.TextButton
import heycam.core.designsystem.showHeycamSnackbar
import heycam.core.domain.account.AccountState

/** AccountRoute: signed out, unverified and signed in, with the backup rows and banners when signed in (design §4.6). */
@Composable
internal fun AccountRouteScreen(
    navigator: AccountNavigator,
    viewModel: AccountViewModel = hiltViewModel(),
    backupViewModel: BackupViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val backup = backupPart(navigator, backupViewModel)
    AttachPromptHost(viewModel.host)
    val snackbar = remember { SnackbarHostState() }
    val notice = navigator.notice()
    val noticeText = when (notice) {
        AccountNotice.ACCOUNT_DELETED -> stringResource(R.string.account_deleted)
        AccountNotice.GOOGLE_NOT_CONNECTED -> stringResource(R.string.account_google_not_connected)
        null -> null
    }
    LaunchedEffect(notice) {
        if (noticeText != null) {
            navigator.consumeNotice()
            snackbar.showHeycamSnackbar(noticeText)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.connectWithPassword.collect { navigator.toSignIn() }
        }
    }
    AccountScreen(
        state = state,
        snackbar = snackbar,
        actions = AccountActions(
            onBack = navigator::back,
            onGoogle = viewModel::continueWithGoogle,
            onSignInWithEmail = navigator::toSignIn,
            onCreateAccount = navigator::toCreateAccount,
            onCheckVerified = viewModel::checkVerified,
            onSendAgain = viewModel::sendAgain,
            onSignOut = viewModel::askSignOut,
            onConfirmSignOut = viewModel::signOut,
            onDismissSignOut = viewModel::dismissSignOut,
            onDeleteAccount = navigator::toDeleteAccount,
        ),
        backup = backup,
        backupActions = backupActions(navigator, backupViewModel),
    )
}

internal class AccountActions(
    val onBack: () -> Unit,
    val onGoogle: () -> Unit,
    val onSignInWithEmail: () -> Unit,
    val onCreateAccount: () -> Unit,
    val onCheckVerified: () -> Unit,
    val onSendAgain: () -> Unit,
    /** Opens the sign-out dialog. */
    val onSignOut: () -> Unit,
    /** The dialog's "Sign out", with "Remove the backup key" and "Remove scans restored from backup". */
    val onConfirmSignOut: (removeKey: Boolean, removeRestoredScans: Boolean) -> Unit,
    val onDismissSignOut: () -> Unit,
    val onDeleteAccount: () -> Unit,
)

/**
 * The account page. Signed out, a front page: a headline, Google and email, and the Terms note under both, so it is
 * read before any account exists. Signed in (design §4.6): the address; the Backup part when this build has backup
 * ([backup]: its banner, switch and rows); [Sign out]; then "Delete backup" and "Delete account" together. An
 * unverified address gets its banner and two actions first, and nothing of backup: backup waits for the verified
 * address (design §4.3).
 *
 * One call at a time on the whole page: while the account's call ([AccountUiState.busy]) or a backup action
 * ([BackupUiState.busy]) runs, the other's actions wait too.
 */
@Composable
internal fun AccountScreen(
    state: AccountUiState,
    actions: AccountActions,
    snackbar: SnackbarHostState,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
    backup: BackupUiState = BackupUiState(),
    backupActions: BackupActions = BackupActions(),
) {
    Box(Modifier.fillMaxSize()) {
        AccountPage(title = stringResource(R.string.account_title), onBack = actions.onBack, windowInsets = windowInsets) {
            when (val account = state.account) {
                AccountState.Loading -> LoadBar(Modifier.padding(vertical = 24.dp))
                AccountState.SignedOut -> SignedOut(state, actions)
                is AccountState.SignedIn -> SignedIn(
                    name = account.account.name,
                    email = account.account.email.orEmpty(),
                    unverified = !account.account.emailVerified,
                    state = state,
                    actions = actions,
                    backup = backup,
                    backupActions = backupActions,
                )
            }
        }
        HeycamSnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        )
    }
    state.signOut?.let { SignOutDialog(it, state.backupAvailable, actions) }
}

@Composable
private fun ColumnScope.SignedOut(state: AccountUiState, actions: AccountActions) {
    val c = Heycam.colors
    Spacer(Modifier.height(28.dp))
    Text(
        text = stringResource(if (state.backupAvailable) R.string.account_headline_backup else R.string.account_headline),
        style = Heycam.type.display.copy(fontSize = 34.sp, lineHeight = 37.sp),
        color = c.ink,
        modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.height(28.dp))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.googleAvailable) GoogleButton(actions.onGoogle, Modifier.fillMaxWidth(), enabled = !state.busy)
        PrimaryButton(
            text = stringResource(R.string.account_sign_in_email),
            onClick = actions.onSignInWithEmail,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
        )
    }
    TextButton(stringResource(R.string.account_create), actions.onCreateAccount, Modifier.padding(top = 6.dp), enabled = !state.busy)
    Status(state)
    Spacer(Modifier.height(20.dp))
    HorizontalDivider(thickness = HeycamSize.hair, color = c.rule)
    Spacer(Modifier.height(12.dp))
    TermsNote()
}

@Composable
private fun ColumnScope.SignedIn(
    name: String?,
    email: String,
    unverified: Boolean,
    state: AccountUiState,
    actions: AccountActions,
    backup: BackupUiState,
    backupActions: BackupActions,
) {
    val c = Heycam.colors
    // A build with backup and a verified address; BackupViewModel already hides it otherwise.
    val withBackup = backup.visible && !unverified
    val busy = state.busy || (withBackup && backup.busy)
    if (unverified) {
        Spacer(Modifier.height(16.dp))
        StatusBanner(stringResource(R.string.account_not_verified), icon = HeycamIcons.Warning)
        Spacer(Modifier.height(12.dp))
        PrimaryButton(
            text = stringResource(R.string.account_verified),
            onClick = actions.onCheckVerified,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.busy,
        )
        ResendButton(state.resendIn, enabled = !state.busy, onClick = actions.onSendAgain)
        if (state.notVerifiedYet) ErrorLine(stringResource(R.string.account_verify_not_yet))
    }
    Spacer(Modifier.height(12.dp))
    RowCard {
        StackedRow(stringResource(R.string.account_signed_in_as)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (name != null || state.photo != null) {
                    Avatar(remember(state.photo) { state.photo?.asImageBitmap() }, name, size = 56.dp, modifier = Modifier.padding(end = 14.dp))
                }
                Column {
                    if (name != null) Text(name, style = Heycam.type.title, color = c.ink, modifier = Modifier.padding(bottom = 4.dp))
                    AddressText(email)
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    if (withBackup) BackupContent(backup, backupActions, enabled = !state.busy)
    Status(state)
    Spacer(Modifier.height(24.dp))
    SecondaryButton(
        text = stringResource(R.string.account_sign_out),
        onClick = actions.onSignOut,
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
    )
    Spacer(Modifier.height(8.dp))
    if (withBackup) DeleteBackupButton(backup, backupActions.onDeleteBackup, enabled = !busy)
    TextButton(stringResource(R.string.account_delete), actions.onDeleteAccount, enabled = !busy)
}

/** The busy bar or the error line under the actions: signed out, a failed sign-in; signed in, the account's calls. */
@Composable
private fun Status(state: AccountUiState) {
    if (state.busy) LoadBar(Modifier.padding(top = 12.dp))
    val failed = if (state.account is AccountState.SignedIn) R.string.account_error_failed else R.string.account_error_sign_in_failed
    state.error?.let { authErrorText(it, failed) }?.let { ErrorLine(it, Modifier.padding(top = 8.dp)) }
}

/** An email address as heycam prints it: IBM Plex Mono (design §4). */
@Composable
internal fun AddressText(email: String, modifier: Modifier = Modifier) {
    Text(email, style = Heycam.type.figureStrong.copy(fontSize = 15.sp, lineHeight = 20.sp), color = Heycam.colors.ink, modifier = modifier)
}

/** "Send again", or "Send again in 0:42" (disabled) while the last link is fresh (design §4.2). */
@Composable
internal fun ResendButton(secondsLeft: Int, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = if (secondsLeft > 0) {
        stringResource(R.string.account_send_again_in, cooldownText(secondsLeft))
    } else {
        stringResource(R.string.account_send_again)
    }
    TextButton(label, onClick, modifier, enabled = enabled && secondsLeft == 0)
}

/** "Sign out?" (design §4.5): the changes not backed up yet, and with backup, its two choices (both off). */
@Composable
private fun SignOutDialog(prompt: SignOutPrompt, backupAvailable: Boolean, actions: AccountActions) {
    var removeKey by rememberSaveable { mutableStateOf(false) }
    var removeScans by rememberSaveable { mutableStateOf(false) }
    HeycamDialog(
        title = stringResource(R.string.account_sign_out_title),
        text = if (prompt.unsyncedChanges > 0) {
            pluralStringResource(R.plurals.account_sign_out_unsynced, prompt.unsyncedChanges, prompt.unsyncedChanges)
        } else {
            null
        },
        confirmLabel = stringResource(R.string.account_sign_out),
        onConfirm = { actions.onConfirmSignOut(removeKey, removeScans) },
        onDismissRequest = actions.onDismissSignOut,
        dismissLabel = stringResource(R.string.account_cancel),
        content = if (backupAvailable) {
            {
                PrintedCheckboxRow(removeKey, { removeKey = it }, stringResource(R.string.account_sign_out_remove_key))
                PrintedCheckboxRow(removeScans, { removeScans = it }, stringResource(R.string.account_sign_out_remove_scans))
            }
        } else {
            null
        },
    )
}

/**
 * The line under a password field when the password itself is the problem: "Password is wrong. Try again." where
 * the address is already known (re-authentication), otherwise the usual line.
 */
@Composable
internal fun passwordErrorText(error: AuthError): String? =
    if (error == AuthError.WrongCredentials) stringResource(R.string.account_reauth_wrong_password) else authErrorText(error)
