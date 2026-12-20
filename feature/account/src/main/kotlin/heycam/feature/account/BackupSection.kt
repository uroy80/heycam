package heycam.feature.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamDialog
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.LinkRow
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.Note
import heycam.core.designsystem.PrintedSwitchRow
import heycam.core.designsystem.RowCard
import heycam.core.designsystem.StatusBanner
import heycam.core.designsystem.TextButton
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.isOn
import heycam.core.sync.BackupQuestion

/**
 * The Backup part of AccountRoute (account-sync design §4.6, §5.11): its state, for [AccountScreen] to draw with
 * [BackupContent] and [DeleteBackupButton], and its moves. The state is not [BackupUiState.visible] in a build
 * without backup, signed out, or before the email is verified.
 *
 * Re-authentication results for [ReauthReason.DELETE_BACKUP], [ReauthReason.NEW_KEY] and [ReauthReason.START_OVER]
 * that arrive on AccountRoute are this part's: it starts the action and consumes them.
 */
@Composable
internal fun backupPart(navigator: AccountNavigator, viewModel: BackupViewModel): BackupUiState {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshClock()
        onPauseOrDispose {}
    }
    val reauthenticated = navigator.reauthenticated()
    LaunchedEffect(reauthenticated) {
        val action: (() -> Unit)? = when (reauthenticated) {
            ReauthReason.DELETE_BACKUP -> viewModel::deleteBackup
            ReauthReason.NEW_KEY -> viewModel::newRecoveryKey
            ReauthReason.START_OVER -> viewModel::startOver
            ReauthReason.DELETE_ACCOUNT, null -> null
        }
        if (action != null) {
            navigator.consumeReauth()
            action()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.moves.collect { move ->
                when (move) {
                    BackupEvent.OpenRecoveryKey -> navigator.toRecoveryKey()
                    BackupEvent.OpenEnterKey -> navigator.toEnterRecoveryKey()
                    is BackupEvent.Reauthenticate -> navigator.toReauth(move.reason)
                }
            }
        }
    }
    // The key-changed note is one-time: it counts as seen only once it was on screen.
    val noteOnScreen = state.banner == BackupBanner.KeyChangedNote
    LaunchedEffect(noteOnScreen) { if (noteOnScreen) viewModel.keyChangedNoteShown() }
    return state
}

/** What the Backup part's controls do on AccountRoute. */
internal fun backupActions(navigator: AccountNavigator, viewModel: BackupViewModel) = BackupActions(
    onTurnOn = navigator::toBackupDisclosure,
    onTurnOff = viewModel::turnOff,
    onEnterKey = navigator::toEnterRecoveryKey,
    onShowKey = navigator::toRecoveryKey,
    onNewKey = { navigator.toReauth(ReauthReason.NEW_KEY) },
    onDevices = navigator::toDevices,
    onCheck = viewModel::checkBackup,
    onDiagnostics = navigator::toBackupDiagnostics,
    onUseMobileData = viewModel::setUseMobileData,
    onOnlyWhileCharging = viewModel::setOnlyWhileCharging,
    onDeleteBackup = { navigator.toReauth(ReauthReason.DELETE_BACKUP) },
    onAnswer = viewModel::answer,
)

/** Everything the Backup part can ask for; the confirmations are its own. */
internal class BackupActions(
    val onTurnOn: () -> Unit = {},
    val onTurnOff: () -> Unit = {},
    val onEnterKey: () -> Unit = {},
    val onShowKey: () -> Unit = {},
    /** After "Make new key": re-authentication, then the key. */
    val onNewKey: () -> Unit = {},
    val onDevices: () -> Unit = {},
    val onCheck: () -> Unit = {},
    val onDiagnostics: () -> Unit = {},
    val onUseMobileData: (Boolean) -> Unit = {},
    val onOnlyWhileCharging: (Boolean) -> Unit = {},
    /** After "Delete backup" in the question: re-authentication, then the deletion. */
    val onDeleteBackup: () -> Unit = {},
    val onAnswer: (BackupQuestion, Boolean) -> Unit = { _, _ -> },
)

private enum class Asking { TURN_OFF, NEW_KEY }

/**
 * One banner at a time, the Backup switch with its status line, and while it is on the rows and switches under it.
 * It draws nothing unless [BackupUiState.visible]. [enabled] false (the account's own call runs) holds the switch,
 * "Recovery key" and "Check backup" as a backup action of its own does. "Delete backup" is [DeleteBackupButton],
 * which the page places after [Sign out].
 */
@Composable
internal fun BackupContent(
    state: BackupUiState,
    actions: BackupActions,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!state.visible) return
    var asking by rememberSaveable { mutableStateOf<Asking?>(null) }
    val backup = state.backup
    Column(modifier.fillMaxWidth()) {
        Banner(state, actions)
        if (state.banner != null) Spacer(Modifier.height(12.dp))
        RowCard {
            PrintedSwitchRow(
                checked = backup.isOn,
                onCheckedChange = { on -> if (on) actions.onTurnOn() else asking = Asking.TURN_OFF },
                label = stringResource(R.string.backup_switch),
                hint = backupLine(backup, state.now),
                enabled = enabled && state.canSwitch,
            )
            // An action is under way (up to 20 s on a slow network): the controls wait, and this says so.
            if (state.busy) LoadBar(Modifier.fillMaxWidth())
            if (backup.isOn) {
                Rule()
                LinkRow(
                    stringResource(R.string.backup_recovery_key),
                    onClick = { asking = Asking.NEW_KEY },
                    enabled = enabled && state.canUseKeys,
                )
                Rule()
                LinkRow(stringResource(R.string.account_devices_title), onClick = actions.onDevices)
                Rule()
                LinkRow(
                    stringResource(R.string.backup_check),
                    onClick = actions.onCheck,
                    enabled = enabled && state.canUseKeys && backup !is BackupState.Checking,
                )
                Rule()
                LinkRow(stringResource(R.string.account_diagnostics_title), onClick = actions.onDiagnostics)
                Rule()
                PrintedSwitchRow(
                    checked = state.options.useMobileData,
                    onCheckedChange = actions.onUseMobileData,
                    label = stringResource(R.string.backup_mobile_data),
                )
                Rule()
                PrintedSwitchRow(
                    checked = state.options.onlyWhileCharging,
                    onCheckedChange = actions.onOnlyWhileCharging,
                    label = stringResource(R.string.backup_only_charging),
                )
            }
        }
    }

    when (asking) {
        Asking.TURN_OFF -> HeycamDialog(
            title = stringResource(R.string.backup_turn_off_title),
            confirmLabel = stringResource(R.string.backup_turn_off),
            onConfirm = { asking = null; actions.onTurnOff() },
            onDismissRequest = { asking = null },
        )
        Asking.NEW_KEY -> HeycamDialog(
            title = stringResource(R.string.backup_new_key_title),
            text = stringResource(R.string.backup_new_key_text),
            confirmLabel = stringResource(R.string.backup_new_key),
            onConfirm = { asking = null; actions.onNewKey() },
            onDismissRequest = { asking = null },
        )
        null -> Unit
    }
    // The controller's questions wait for an answer: Back and a tap outside leave them open. An answer that is under
    // way or failed shows in the question, which stays on top until the answer goes through.
    when (val question = state.question) {
        is BackupQuestion.DeleteFromBackup -> HeycamDialog(
            title = pluralStringResource(R.plurals.backup_reattach_title, question.documents, question.documents),
            text = stringResource(R.string.backup_reattach_text),
            confirmLabel = stringResource(R.string.backup_delete_from_backup),
            onConfirm = { actions.onAnswer(question, true) },
            dismissLabel = stringResource(R.string.backup_keep_in_backup),
            onDismiss = { actions.onAnswer(question, false) },
            onDismissRequest = {},
            content = if (state.busy || state.error != null) ({ AnswerStatus(state) }) else null,
        )
        is BackupQuestion.AddScans -> HeycamDialog(
            title = pluralStringResource(R.plurals.backup_add_scans_title, question.scans, question.scans),
            confirmLabel = stringResource(R.string.backup_add_scans),
            onConfirm = { actions.onAnswer(question, true) },
            dismissLabel = stringResource(R.string.backup_not_now),
            onDismiss = { actions.onAnswer(question, false) },
            onDismissRequest = {},
        ) {
            Address(question.email)
            AnswerStatus(state)
        }
        null -> Unit
    }
}

/**
 * "Delete backup" (design §4.6), which the page places after [Sign out] with "Delete account": asked for first, then
 * re-authentication ([BackupActions.onDeleteBackup]), then the deletion. Not drawn without [BackupUiState.visible],
 * nor while the backup is being deleted.
 */
@Composable
internal fun DeleteBackupButton(
    state: BackupUiState,
    onDeleteBackup: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!state.visible || state.backup is BackupState.Deleting) return
    var asking by rememberSaveable { mutableStateOf(false) }
    TextButton(stringResource(R.string.backup_delete), onClick = { asking = true }, modifier = modifier, enabled = enabled)
    if (asking) {
        HeycamDialog(
            title = stringResource(R.string.backup_delete_title),
            confirmLabel = stringResource(R.string.backup_delete),
            onConfirm = { asking = false; onDeleteBackup() },
            onDismissRequest = { asking = false },
        )
    }
}

/** The account a question is about, in mono on a line of its own; a long address wraps only after "@" or ".". */
@Composable
private fun Address(email: String) {
    Text(
        breakableAddress(email),
        style = Heycam.type.figureStrong.copy(fontSize = 15.sp, lineHeight = 20.sp),
        color = Heycam.colors.ink,
        modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(email) },
    )
}

/** [email] with a zero-width space after each "@" and ".", the only places a line may break. */
internal fun breakableAddress(email: String): String = email.replace("@", "@\u200B").replace(".", ".\u200B")

/** Under a question: the answer under way, or why it did not go through. */
@Composable
private fun ColumnScope.AnswerStatus(state: BackupUiState) {
    if (state.busy) LoadBar(Modifier.padding(top = 12.dp))
    state.error?.let { backupErrorText(it) }?.let { text ->
        StatusBanner(text, Modifier.padding(top = 12.dp), isError = true)
    }
}

/** The one banner above the switch ([BackupUiState.banner]). */
@Composable
private fun Banner(state: BackupUiState, actions: BackupActions) {
    val top = Modifier.padding(top = 12.dp)
    when (val banner = state.banner) {
        is BackupBanner.Error -> backupErrorText(banner.error)?.let { StatusBanner(it, top, isError = true) }
        BackupBanner.State -> StateBanner(state, actions, top)
        BackupBanner.KeyWaiting -> StatusBanner(
            text = stringResource(R.string.backup_key_not_saved),
            modifier = top,
            icon = HeycamIcons.Info,
            actionLabel = stringResource(R.string.backup_show_key),
            onAction = actions.onShowKey,
        )
        BackupBanner.KeyChangedNote -> Note(stringResource(R.string.backup_key_changed_note), top, icon = HeycamIcons.Info)
        null -> Unit
    }
}

/** The banner of a state the switch's line leaves to it. */
@Composable
private fun StateBanner(state: BackupUiState, actions: BackupActions, modifier: Modifier = Modifier) {
    when (val backup = state.backup) {
        is BackupState.Deleting -> StatusBanner(
            text = stringResource(if (state.stillDeleting) R.string.backup_still_deleting else R.string.backup_deleting),
            busy = !state.stillDeleting,
            modifier = modifier,
        )
        BackupState.Frozen -> StatusBanner(stringResource(R.string.backup_frozen), modifier, isError = true)
        is BackupState.Unavailable -> StatusBanner(unavailableText(backup.reason), modifier, icon = HeycamIcons.Info)
        BackupState.Removed, BackupState.ResetElsewhere -> StatusBanner(
            text = stringResource(if (backup == BackupState.Removed) R.string.backup_removed else R.string.backup_reset_elsewhere),
            modifier = modifier,
            icon = HeycamIcons.Info,
            actionLabel = stringResource(R.string.backup_turn_on),
            onAction = actions.onTurnOn,
        )
        is BackupState.NeedsKey -> StatusBanner(
            text = stringResource(if (backup.changedElsewhere) R.string.backup_key_changed_unverified else R.string.backup_needs_key),
            modifier = modifier,
            isError = true,
            actionLabel = stringResource(R.string.backup_enter_key),
            onAction = actions.onEnterKey,
        )
        else -> Unit
    }
}

@Composable
private fun Rule() = HorizontalDivider(thickness = HeycamSize.hair, color = Heycam.colors.rule)
