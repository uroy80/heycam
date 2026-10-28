package heycam.feature.account

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.common.SiteLinks
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.Note
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.StatusBanner
import heycam.core.designsystem.TextButton
import heycam.core.sync.BackupController
import heycam.core.sync.BackupError
import heycam.core.sync.TurnOnResult
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class DisclosureUiState(val busy: Boolean = false, val error: BackupError? = null)

/** Where "Turn on backup" leads (design §5.10). */
internal enum class TurnOnMove { ACCOUNT, RECOVERY_KEY, ENTER_KEY }

/**
 * BackupDisclosureRoute (design §4.6): the prominent disclosure. Only "Turn on backup" is consent; Back and
 * "Not now" start nothing (https://support.google.com/googleplay/android-developer/answer/10144311).
 */
@HiltViewModel
internal class BackupDisclosureViewModel @Inject constructor(private val backup: BackupController) : ViewModel() {
    private val _state = MutableStateFlow(DisclosureUiState())
    val state: StateFlow<DisclosureUiState> = _state.asStateFlow()

    private val events = Channel<TurnOnMove>(Channel.BUFFERED)
    val moves: Flow<TurnOnMove> = events.receiveAsFlow()

    /** Consent: turns backup on, to the end even if Back leaves the screen meanwhile (a new key then waits on Account). */
    fun turnOn() {
        if (_state.value.busy) return
        _state.value = DisclosureUiState(busy = true)
        viewModelScope.launch {
            val result = try {
                finishing { backup.turnOn() }
            } finally {
                _state.update { it.copy(busy = false) }
            }
            when (result) {
                // A question to answer first ("Add this phone's scans?") is asked on the Account screen.
                TurnOnResult.On, TurnOnResult.Ask -> events.send(TurnOnMove.ACCOUNT)
                TurnOnResult.ShowRecoveryKey -> events.send(TurnOnMove.RECOVERY_KEY)
                TurnOnResult.EnterRecoveryKey -> events.send(TurnOnMove.ENTER_KEY)
                is TurnOnResult.Failed -> _state.update { it.copy(error = result.error) }
            }
        }
    }
}

@Composable
internal fun BackupDisclosureRouteScreen(navigator: AccountNavigator, viewModel: BackupDisclosureViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.moves.collect { move ->
                when (move) {
                    TurnOnMove.ACCOUNT -> navigator.toAccount()
                    TurnOnMove.RECOVERY_KEY -> navigator.toRecoveryKey()
                    TurnOnMove.ENTER_KEY -> navigator.toEnterRecoveryKey()
                }
            }
        }
    }
    val context = LocalContext.current
    BackupDisclosureScreen(
        state = state,
        onTurnOn = viewModel::turnOn,
        onNotNow = navigator::back,
        onDevices = navigator::toDevices,
        onPrivacyPolicy = { openWebPage(context, SiteLinks.PRIVACY_POLICY) },
    )
}

@Composable
internal fun BackupDisclosureScreen(
    state: DisclosureUiState,
    onTurnOn: () -> Unit,
    onNotNow: () -> Unit,
    onDevices: () -> Unit,
    onPrivacyPolicy: () -> Unit,
) {
    AccountPage(title = stringResource(R.string.account_backup_disclosure_title), onBack = onNotNow) {
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.backup_disclosure_line), style = Heycam.type.lede, color = Heycam.colors.ink)
        Spacer(Modifier.height(8.dp))
        Note(stringResource(R.string.backup_privacy_policy), icon = HeycamIcons.OpenExternal, onClick = onPrivacyPolicy)
        state.error?.let { error ->
            backupErrorText(error)?.let { text ->
                val tooMany = error is BackupError.TooManyPhones
                StatusBanner(
                    text = text,
                    modifier = Modifier.padding(top = 12.dp),
                    isError = true,
                    actionLabel = if (tooMany) stringResource(R.string.account_devices_title) else null,
                    onAction = if (tooMany) onDevices else null,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        PrimaryButton(
            stringResource(R.string.backup_turn_on),
            onClick = onTurnOn,
            modifier = Modifier.fillMaxWidth(),
            large = true,
            enabled = !state.busy,
        )
        if (state.busy) LoadBar(Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(8.dp))
        TextButton(stringResource(R.string.backup_not_now), onClick = onNotNow, enabled = !state.busy, color = Heycam.colors.ink)
    }
}
