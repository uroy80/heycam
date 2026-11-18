package heycam.feature.account

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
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
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.HeycamTextField
import heycam.core.designsystem.LoadBar
import heycam.core.designsystem.PrimaryButton
import heycam.core.designsystem.SecondaryButton
import heycam.core.designsystem.StatusBanner
import heycam.core.sync.BackupController
import heycam.core.sync.BackupError
import heycam.core.sync.KeyConfirmResult
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** RecoveryKeyRoute's state. [groups] is null when there is no key to show any more (confirmed, or the process died). */
internal data class RecoveryKeyUiState(
    val groups: List<String>? = null,
    val lastGroup: String = "",
    val busy: Boolean = false,
    val problem: KeyProblem? = null,
)

internal sealed interface KeyProblem {
    /** "That doesn't match the last group." */
    data object Mismatch : KeyProblem

    /** "Couldn't save the file. Try again." */
    data object NotSaved : KeyProblem

    data class Failed(val error: BackupError) : KeyProblem
}

internal enum class KeyMove {
    SAVED_TO_FILE,
    DONE,

    /** Saving the key needs a sign-in from the last 5 minutes (design §4.5): confirm it's you, then Done again. */
    REAUTHENTICATE,
}

/** The new recovery key (design §4.6, §6.2): shown, copied, saved or printed, then confirmed by its last group. */
@HiltViewModel
internal class RecoveryKeyViewModel @Inject constructor(
    private val backup: BackupController,
    @param:ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val form = MutableStateFlow(RecoveryKeyUiState())
    private val events = Channel<KeyMove>(Channel.BUFFERED)
    val moves: Flow<KeyMove> = events.receiveAsFlow()

    val state: StateFlow<RecoveryKeyUiState> = combine(backup.keyToShow, form) { key, f -> f.copy(groups = key?.groups) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RecoveryKeyUiState(groups = backup.keyToShow.value?.groups))

    fun setLastGroup(text: String) = form.update { it.copy(lastGroup = text, problem = null) }

    /** The key as text: what Copy puts on the clipboard and Save writes. */
    fun keyText(): String? = backup.keyToShow.value?.groups?.joinToString(" ")

    /**
     * "Save": the system picker gave [uri]. The file holds the key and nothing else, so pasting all of it on
     * EnterRecoveryKeyRoute reads as the key.
     */
    fun saveTo(uri: Uri) {
        val text = keyText() ?: return
        viewModelScope.launch {
            val saved = try {
                withContext(dispatchers.io) {
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
                    out.bufferedWriter().use { it.write("$text\n") }
                }
                true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (saved) events.send(KeyMove.SAVED_TO_FILE) else form.update { it.copy(problem = KeyProblem.NotSaved) }
        }
    }

    /**
     * "Done": checks the last group, then creates the backup or saves the new key, to the end even if the screen goes
     * away. A sign-in older than 5 minutes asks for a fresh one; the key and the typed group wait here meanwhile.
     */
    fun confirm() {
        val typed = form.value.lastGroup
        if (form.value.busy) return
        form.update { it.copy(busy = true, problem = null) }
        viewModelScope.launch {
            val result = try {
                finishing { backup.confirmRecoveryKey(typed) }
            } finally {
                form.update { it.copy(busy = false) }
            }
            when {
                result == KeyConfirmResult.Saved -> events.send(KeyMove.DONE)
                result == KeyConfirmResult.Mismatch -> form.update { it.copy(problem = KeyProblem.Mismatch) }
                result is KeyConfirmResult.Failed && result.error.needsSignIn -> events.send(KeyMove.REAUTHENTICATE)
                result is KeyConfirmResult.Failed -> form.update { it.copy(problem = KeyProblem.Failed(result.error)) }
            }
        }
    }
}

@Composable
internal fun RecoveryKeyRouteScreen(navigator: AccountNavigator, viewModel: RecoveryKeyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = LocalActivity.current
    SecureWindow()
    // "Confirm it's you" opened over this screen for Done: once it succeeds, Done goes again with the same group.
    val reauthenticated = navigator.reauthenticated()
    LaunchedEffect(reauthenticated) {
        if (reauthenticated == ReauthReason.NEW_KEY) {
            navigator.consumeReauth()
            viewModel.confirm()
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) viewModel.saveTo(uri)
    }
    // Confirmed, or nothing to show (the key lives in memory only): back to the account.
    LaunchedEffect(state.groups == null) { if (state.groups == null) navigator.toAccount() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.moves.collect { move ->
                when (move) {
                    KeyMove.SAVED_TO_FILE -> Toast.makeText(context, R.string.backup_key_saved, Toast.LENGTH_SHORT).show()
                    // Saved, the key is null: the effect above has usually gone back first, and this then does nothing.
                    KeyMove.DONE -> navigator.toAccount()
                    KeyMove.REAUTHENTICATE -> navigator.toReauth(ReauthReason.NEW_KEY)
                }
            }
        }
    }
    RecoveryKeyScreen(
        state = state,
        onBack = navigator::back,
        onCopy = { viewModel.keyText()?.let { copySensitive(context, it) } },
        onSave = { save.launch(KEY_FILE_NAME) },
        onPrint = {
            val groups = state.groups
            if (activity == null || groups == null || !printRecoveryKey(activity, groups)) {
                Toast.makeText(context, R.string.backup_print_failed, Toast.LENGTH_SHORT).show()
            }
        },
        onLastGroup = viewModel::setLastGroup,
        onDone = viewModel::confirm,
    )
}

@Composable
internal fun RecoveryKeyScreen(
    state: RecoveryKeyUiState,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onSave: () -> Unit,
    onPrint: () -> Unit,
    onLastGroup: (String) -> Unit,
    onDone: () -> Unit,
) {
    AccountPage(title = stringResource(R.string.account_recovery_key_title), onBack = onBack) {
        val groups = state.groups ?: return@AccountPage
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.backup_key_line), style = Heycam.type.lede, color = Heycam.colors.ink)
        Spacer(Modifier.height(16.dp))
        KeyGroups(groups)
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(HeycamSize.touchSpacing), verticalArrangement = Arrangement.spacedBy(HeycamSize.touchSpacing)) {
            SecondaryButton(stringResource(R.string.backup_copy), onClick = onCopy, icon = HeycamIcons.Copy)
            SecondaryButton(stringResource(R.string.backup_save_file), onClick = onSave, icon = HeycamIcons.Save)
            SecondaryButton(stringResource(R.string.backup_print), onClick = onPrint, icon = HeycamIcons.Print)
        }
        if (state.problem == KeyProblem.NotSaved) {
            StatusBanner(stringResource(R.string.backup_save_failed), Modifier.padding(top = 12.dp), isError = true)
        }
        Spacer(Modifier.height(24.dp))
        HeycamTextField(
            value = state.lastGroup,
            onValueChange = onLastGroup,
            label = stringResource(R.string.backup_last_group),
            mono = true,
            error = when (val problem = state.problem) {
                KeyProblem.Mismatch -> stringResource(R.string.backup_last_group_mismatch)
                is KeyProblem.Failed -> backupErrorText(problem.error)
                KeyProblem.NotSaved, null -> null
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        PrimaryButton(
            stringResource(R.string.backup_done),
            onClick = onDone,
            modifier = Modifier.fillMaxWidth(),
            large = true,
            enabled = !state.busy && state.lastGroup.isNotBlank(),
        )
        if (state.busy) LoadBar(Modifier.padding(top = 8.dp))
    }
}

/**
 * The key in IBM Plex Mono on sheet stock, 8 groups of 4 kept in pairs, so the rows stay even when the text grows:
 * 2 rows of 4 groups, or 4 rows of 2. TalkBack reads it group by group.
 */
@Composable
private fun KeyGroups(groups: List<String>) {
    val c = Heycam.colors
    val style = Heycam.type.folio.copy(fontSize = 22.sp, lineHeight = 30.sp, letterSpacing = 0.08.em)
    FlowRow(
        Modifier
            .fillMaxWidth()
            .background(c.sheet)
            .border(HeycamSize.hair, c.ink)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        groups.withIndex().chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                pair.forEach { (index, group) ->
                    val spoken = stringResource(R.string.backup_key_group_spoken, index + 1, groups.size, group.toCharArray().joinToString(" "))
                    Text(group, style = style, color = c.ink, modifier = Modifier.clearAndSetSemantics { contentDescription = spoken })
                }
            }
        }
    }
}

/** FLAG_SECURE while the key is on screen: no screenshots, a blank card in Recents (design §4.6). */
@Composable
internal fun SecureWindow() {
    val activity: Activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        val window = activity.window
        val wasSecure = window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!wasSecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** Copied text marked sensitive, so Android 13+ hides it in the clipboard preview; earlier releases get a toast. */
private fun copySensitive(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(
        ClipData.newPlainText(context.getString(R.string.account_recovery_key_title), text).apply {
            description.extras = PersistableBundle().apply { putBoolean(IS_SENSITIVE, true) }
        },
    )
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, R.string.backup_copied, Toast.LENGTH_SHORT).show()
}

private val IS_SENSITIVE =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE"

private const val KEY_FILE_NAME = "heycam-recovery-key.txt"
