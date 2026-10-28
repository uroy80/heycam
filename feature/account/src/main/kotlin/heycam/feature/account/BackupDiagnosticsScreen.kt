package heycam.feature.account

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import heycam.core.common.DispatcherProvider
import heycam.core.data.FileStore
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.StatusBanner
import heycam.core.export.ExportFileProvider
import heycam.core.sync.BackupController
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [text] is null until the controller has built it. */
internal data class DiagnosticsUiState(val text: String? = null, val busy: Boolean = true, val shareFailed: Boolean = false)

/**
 * "Backup diagnostics" (design §4.9): versions, ids cut short, counts and error classes, never content. Share writes
 * it to cacheDir/exports/<uuid>/ and hands it to the share sheet through the exports FileProvider, so the user sends
 * it from their own mail app; heycam sends nothing itself.
 */
@HiltViewModel
internal class BackupDiagnosticsViewModel @Inject constructor(
    private val backup: BackupController,
    private val files: FileStore,
    private val dispatchers: DispatcherProvider,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {
    private val _state = MutableStateFlow(DiagnosticsUiState())
    val state: StateFlow<DiagnosticsUiState> = _state.asStateFlow()

    private val events = Channel<Intent>(Channel.BUFFERED)

    /** Share sheets to open. */
    val shares: Flow<Intent> = events.receiveAsFlow()

    init {
        viewModelScope.launch {
            val text = backup.diagnostics()
            _state.update { it.copy(text = text, busy = false) }
        }
    }

    fun share() {
        val text = _state.value.text ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, shareFailed = false) }
        viewModelScope.launch {
            val intent = try {
                withContext(dispatchers.io) { chooser(write(text)) }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) { // FileProvider: the file is outside its paths
                null
            }
            _state.update { it.copy(busy = false, shareFailed = intent == null) }
            if (intent != null) events.send(intent)
        }
    }

    /** Called when no app can take the share: the same line as a failed write. */
    fun shareFailed() = _state.update { it.copy(shareFailed = true) }

    private fun write(text: String): File {
        val dir = File(files.exportDir(), UUID.randomUUID().toString())
        if (!dir.mkdirs()) throw IOException("no export dir")
        return File(dir, FILE_NAME).apply { writeText(text) }
    }

    private fun chooser(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, ExportFileProvider.authority(context.packageName), file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The chooser hands the grant on to the chosen app only through ClipData.
        send.clipData = ClipData.newRawUri(null, uri)
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private companion object {
        const val FILE_NAME = "heycam-backup-diagnostics.txt"
    }
}

@Composable
internal fun BackupDiagnosticsRouteScreen(navigator: AccountNavigator, viewModel: BackupDiagnosticsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.shares.collect { intent ->
                try {
                    context.startActivity(intent)
                } catch (_: ActivityNotFoundException) {
                    viewModel.shareFailed()
                }
            }
        }
    }
    BackupDiagnosticsScreen(state, onBack = navigator::back, onShare = viewModel::share)
}

@Composable
internal fun BackupDiagnosticsScreen(state: DiagnosticsUiState, onBack: () -> Unit, onShare: () -> Unit) {
    AccountPage(title = stringResource(R.string.account_diagnostics_title), onBack = onBack) {
        if (state.busy) LoadBar(Modifier.padding(top = 4.dp))
        val text = state.text ?: return@AccountPage
        Spacer(Modifier.height(16.dp))
        PrimaryButton(
            stringResource(R.string.backup_share),
            onClick = onShare,
            modifier = Modifier.fillMaxWidth(),
            icon = HeycamIcons.Share,
            enabled = !state.busy,
        )
        if (state.shareFailed) {
            StatusBanner(stringResource(R.string.backup_share_failed), Modifier.padding(top = 12.dp), isError = true)
        }
        Spacer(Modifier.height(16.dp))
        // One fact a line; a fact too long for the width hangs under its start, so it still reads as one row.
        Text(
            text.trimEnd(),
            style = Heycam.type.figure.copy(textIndent = TextIndent(restLine = 16.sp)),
            color = Heycam.colors.ink,
            modifier = Modifier
                .fillMaxWidth()
                .background(Heycam.colors.sheet)
                .border(HeycamSize.hair, Heycam.colors.rule)
                .padding(12.dp),
        )
    }
}
