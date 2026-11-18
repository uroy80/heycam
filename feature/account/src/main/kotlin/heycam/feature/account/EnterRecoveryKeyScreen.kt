package heycam.feature.account

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.designsystem.HeycamDialog
import heycam.core.designsystem.HeycamTextField
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.StatusBanner
import heycam.core.designsystem.TextButton
import heycam.core.sync.BackupController
import heycam.core.sync.BackupError
import heycam.core.sync.BackupResult
import heycam.core.sync.KeyEntryResult
import heycam.core.sync.TypedRecoveryKey
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * EnterRecoveryKeyRoute's state. The typed key lives in this view model only: never in saved state, so it is not
 * written to disk when the app goes to the background.
 */
internal data class EnterKeyUiState(
    val typed: String = "",
    val read: TypedRecoveryKey = TypedRecoveryKey.Partial(0),
    val busy: Boolean = false,
    val problem: EnterKeyProblem? = null,
    /** Start over went through: the old backup is being deleted, and the new key opens when it is gone. */
    val startingOver: Boolean = false,
) {
    /** Unlock waits for a whole key whose checksum matches. */
    val canUnlock: Boolean get() = !busy && !startingOver && read is TypedRecoveryKey.Complete
}

internal sealed interface EnterKeyProblem {
    /** "That key has a typo. Check each group.": the checksum, a character a key never has, or too many characters. */
    data object Typo : EnterKeyProblem

    /** "That key doesn't open this backup. Try your newest key." */
    data object WrongKey : EnterKeyProblem

    data class Failed(val error: BackupError) : EnterKeyProblem
}

internal sealed interface EnterKeyMove {
    data object Unlocked : EnterKeyMove

    /** The old backup is gone and the new key is ready: RecoveryKeyRoute (design §4.6 Start over). */
    data object NewKey : EnterKeyMove

    data object Reauthenticate : EnterKeyMove
}

/** The recovery key on a new phone (design §4.6, §6.2), read as it is typed with :core:crypto's rules. */
@HiltViewModel
internal class EnterRecoveryKeyViewModel @Inject constructor(private val backup: BackupController) : ViewModel() {
    private val _state = MutableStateFlow(EnterKeyUiState())
    val state: StateFlow<EnterKeyUiState> = _state.asStateFlow()

    private val events = Channel<EnterKeyMove>(Channel.BUFFERED)
    val moves: Flow<EnterKeyMove> = events.receiveAsFlow()

    fun type(text: String) {
        val read = TypedRecoveryKey.read(text)
        // A typo shows as soon as it is certain; a key still being typed shows only its count.
        _state.update { it.copy(typed = text, read = read, problem = if (read == TypedRecoveryKey.Typo) EnterKeyProblem.Typo else null) }
    }

    fun unlock() {
        val current = _state.value
        if (!current.canUnlock) return
        _state.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            val result = try {
                finishing { backup.enterRecoveryKey(current.typed) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
            when (result) {
                KeyEntryResult.Unlocked -> events.send(EnterKeyMove.Unlocked)
                KeyEntryResult.Typo -> _state.update { it.copy(problem = EnterKeyProblem.Typo) }
                KeyEntryResult.WrongKey -> _state.update { it.copy(problem = EnterKeyProblem.WrongKey) }
                is KeyEntryResult.Failed -> _state.update { it.copy(problem = EnterKeyProblem.Failed(result.error)) }
            }
        }
    }

    /**
     * "Start over", after re-authentication: deletes the backup, to the end even if the screen goes away, then waits
     * here for the new key (design §5.10, §6.2). Back meanwhile leaves it to the Account screen, which says "Deleting
     * backup…" and then "Save your new recovery key.".
     */
    fun startOver() {
        if (_state.value.busy || _state.value.startingOver) return
        _state.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            val result = try {
                finishing { backup.startOver() }
            } finally {
                _state.update { it.copy(busy = false) }
            }
            when {
                result is BackupResult.Done -> {
                    _state.update { it.copy(startingOver = true) }
                    backup.keyToShow.first { it != null }
                    events.send(EnterKeyMove.NewKey)
                }
                result is BackupResult.Failed && result.error.needsSignIn -> events.send(EnterKeyMove.Reauthenticate)
                result is BackupResult.Failed -> _state.update { it.copy(problem = EnterKeyProblem.Failed(result.error)) }
            }
        }
    }
}

@Composable
internal fun EnterRecoveryKeyRouteScreen(navigator: AccountNavigator, viewModel: EnterRecoveryKeyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SecureWindow() // the typed key stays out of screenshots and Recents, as on RecoveryKeyRoute
    val reauthenticated = navigator.reauthenticated()
    LaunchedEffect(reauthenticated) {
        if (reauthenticated == ReauthReason.START_OVER) {
            navigator.consumeReauth()
            viewModel.startOver()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.moves.collect { move ->
                when (move) {
                    EnterKeyMove.Unlocked -> navigator.toAccount()
                    EnterKeyMove.NewKey -> navigator.toRecoveryKey()
                    EnterKeyMove.Reauthenticate -> navigator.toReauth(ReauthReason.START_OVER)
                }
            }
        }
    }
    EnterRecoveryKeyScreen(
        state = state,
        onBack = navigator::back,
        onType = viewModel::type,
        onUnlock = viewModel::unlock,
        onStartOver = { navigator.toReauth(ReauthReason.START_OVER) },
    )
}

@Composable
internal fun EnterRecoveryKeyScreen(
    state: EnterKeyUiState,
    onBack: () -> Unit,
    onType: (String) -> Unit,
    onUnlock: () -> Unit,
    onStartOver: () -> Unit,
) {
    var askingStartOver by rememberSaveable { mutableStateOf(false) }
    AccountPage(title = stringResource(R.string.account_enter_key_title), onBack = onBack) {
        if (state.startingOver) {
            StatusBanner(stringResource(R.string.backup_deleting), Modifier.padding(top = 12.dp), busy = true)
        }
        Spacer(Modifier.height(16.dp))
        HeycamTextField(
            value = state.typed,
            onValueChange = onType,
            label = stringResource(R.string.backup_key_field),
            mono = true,
            singleLine = false,
            // "12/32": how far along, in the key's own characters (spaces and hyphens do not count).
            suffix = (state.read as? TypedRecoveryKey.Partial)?.let { "${it.characters}/${TypedRecoveryKey.LENGTH}" },
            error = when (val problem = state.problem) {
                EnterKeyProblem.Typo -> stringResource(R.string.backup_key_typo)
                EnterKeyProblem.WrongKey -> stringResource(R.string.backup_key_wrong)
                is EnterKeyProblem.Failed -> backupErrorText(problem.error)
                null -> null
            },
            // A password field to the keyboard: no suggestions, nothing learned.
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onUnlock() }),
            enabled = !state.startingOver,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        PrimaryButton(
            stringResource(R.string.backup_unlock),
            onClick = onUnlock,
            modifier = Modifier.fillMaxWidth(),
            large = true,
            enabled = state.canUnlock,
        )
        if (state.busy) LoadBar(Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        TextButton(stringResource(R.string.backup_lost_key), onClick = { askingStartOver = true }, enabled = !state.busy && !state.startingOver)
    }
    if (askingStartOver) {
        HeycamDialog(
            title = stringResource(R.string.backup_start_over_title),
            text = stringResource(R.string.backup_start_over_text),
            confirmLabel = stringResource(R.string.backup_start_over),
            onConfirm = { askingStartOver = false; onStartOver() },
            onDismissRequest = { askingStartOver = false },
        )
    }
}
