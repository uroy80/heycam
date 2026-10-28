package heycam.feature.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.common.Clock
import heycam.core.designsystem.Flag
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamDialog
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.StatusBanner
import heycam.core.designsystem.TextButton
import heycam.core.sync.BackupController
import heycam.core.sync.BackupDevice
import heycam.core.sync.BackupError
import heycam.core.sync.BackupResult
import heycam.core.sync.DevicesResult
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** DevicesRoute's state: [devices] is null until the first read from the server comes back. */
internal data class DevicesUiState(
    val devices: List<BackupDevice>? = null,
    val max: Int = 0,
    val busy: Boolean = true,
    val error: BackupError? = null,
    val now: Instant = Instant.EPOCH,
) {
    /** The account is at its limit and this phone is not on it (design §5.9): "10 phones are backing up…". */
    val capReached: Boolean
        get() = devices != null && max > 0 && devices.size >= max && devices.none { it.isThisPhone }
}

/** The account's phones (design §4.6, §5.10). "Remove" works on other phones only; this one turns backup off instead. */
@HiltViewModel
internal class DevicesViewModel @Inject constructor(private val backup: BackupController, private val clock: Clock) : ViewModel() {
    private val _state = MutableStateFlow(DevicesUiState())
    val state: StateFlow<DevicesUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val result = backup.devices()
            _state.update {
                when (result) {
                    is DevicesResult.Loaded -> it.copy(devices = result.devices, max = result.max, busy = false, now = clock.now())
                    is DevicesResult.Failed -> it.copy(busy = false, error = result.error)
                }
            }
        }
    }

    /** "Remove", confirmed: runs to the end even if the screen goes away meanwhile. */
    fun remove(device: BackupDevice) {
        if (device.isThisPhone || _state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            when (val result = finishing { backup.removeDevice(device.id) }) {
                BackupResult.Done -> load()
                is BackupResult.Failed -> _state.update { it.copy(busy = false, error = result.error) }
            }
        }
    }
}

@Composable
internal fun DevicesRouteScreen(navigator: AccountNavigator, viewModel: DevicesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DevicesScreen(state, onBack = navigator::back, onRemove = viewModel::remove, onRetry = viewModel::load)
}

@Composable
internal fun DevicesScreen(state: DevicesUiState, onBack: () -> Unit, onRemove: (BackupDevice) -> Unit, onRetry: () -> Unit) {
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    AccountPage(title = stringResource(R.string.account_devices_title), onBack = onBack) {
        if (state.busy) LoadBar(Modifier.padding(top = 4.dp))
        state.error?.let { error ->
            backupErrorText(error)?.let { text ->
                StatusBanner(
                    text = text,
                    modifier = Modifier.padding(top = 12.dp),
                    isError = true,
                    actionLabel = stringResource(R.string.backup_try_again),
                    onAction = onRetry,
                )
            }
        }
        if (state.capReached) {
            StatusBanner(
                pluralStringResource(R.plurals.account_error_too_many_phones, state.max, state.max),
                Modifier.padding(top = 12.dp),
                isError = true,
            )
        }
        Spacer(Modifier.height(8.dp))
        state.devices.orEmpty().forEach { device ->
            DeviceRow(device, state.now, enabled = !state.busy, onRemove = { removing = device.id })
            HorizontalDivider(thickness = HeycamSize.hair, color = Heycam.colors.rule)
        }
    }
    state.devices?.firstOrNull { it.id == removing }?.let { device ->
        HeycamDialog(
            title = stringResource(R.string.backup_remove_title, device.label),
            confirmLabel = stringResource(R.string.backup_remove),
            onConfirm = { removing = null; onRemove(device) },
            onDismissRequest = { removing = null },
        )
    }
}

/** "Pixel 8 · THIS PHONE · Today", with Remove on other phones. One TalkBack node for the phone, one for Remove. */
@Composable
private fun DeviceRow(device: BackupDevice, now: Instant, enabled: Boolean, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = HeycamSize.settingsRow).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(device.label, style = Heycam.type.rowTitle, color = Heycam.colors.ink)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (device.isThisPhone) Flag(stringResource(R.string.backup_this_phone), Modifier.align(Alignment.CenterVertically))
                Text(
                    lastSeen(device.lastSeen, now),
                    style = Heycam.type.figure,
                    color = Heycam.colors.muted,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
        if (!device.isThisPhone) {
            Spacer(Modifier.width(12.dp))
            val spoken = stringResource(R.string.backup_remove_spoken, device.label)
            TextButton(
                stringResource(R.string.backup_remove),
                onClick = onRemove,
                enabled = enabled,
                modifier = Modifier.semantics { contentDescription = spoken },
            )
        }
    }
}
