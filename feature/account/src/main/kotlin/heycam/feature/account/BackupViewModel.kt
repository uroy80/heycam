package heycam.feature.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.account.AuthError
import heycam.core.common.Clock
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.AccountSummary
import heycam.core.domain.backup.BackupState
import heycam.core.sync.BackupController
import heycam.core.sync.BackupError
import heycam.core.sync.BackupOptions
import heycam.core.sync.BackupQuestion
import heycam.core.sync.BackupResult
import heycam.core.sync.TurnOnResult
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Backup part of the Account screen (account-sync design §4.6, §5.11). */
internal data class BackupUiState(
    /** False hides the whole part: no backup in this build, signed out, or the email is not verified yet (§4.3). */
    val visible: Boolean = false,
    val backup: BackupState = BackupState.Off,
    val options: BackupOptions = BackupOptions(),
    val question: BackupQuestion? = null,
    /** A new recovery key waits to be confirmed: the "Save your new recovery key." banner. */
    val keyWaiting: Boolean = false,
    /** "Your recovery key was changed on another phone.", shown once (design §5.12). */
    val keyChangedNote: Boolean = false,
    /** An action runs: the switch and the actions wait for it. */
    val busy: Boolean = false,
    val error: BackupError? = null,
    /** For "Backed up · 5 min ago"; read again whenever the state changes and when the screen comes back. */
    val now: Instant = Instant.EPOCH,
) {
    /** "Deleting backup…" for a day already: "Still deleting. Email support@edgr.in." (design §4.6, PURGING wait). */
    val stillDeleting: Boolean
        get() = backup is BackupState.Deleting && Duration.between(backup.since, now) >= STILL_DELETING

    /** Backup can be switched on or off now. */
    val canSwitch: Boolean
        get() = !busy && backup !is BackupState.Deleting && backup !is BackupState.Unavailable

    /**
     * "Make new key" and "Check backup" can work: they need this phone's keys (not NeedsKey) and a backup that takes
     * writes (not Frozen).
     */
    val canUseKeys: Boolean
        get() = !busy && backup !is BackupState.NeedsKey && backup != BackupState.Frozen

    /**
     * The one banner above the switch (design §4.6), the most pressing first: the last action's error, the backup's
     * state, a new key to save, then the one-time key-changed note. While a question is open its error shows in it.
     */
    val banner: BackupBanner?
        get() = when {
            !visible -> null
            error != null && error.hasLine && question == null -> BackupBanner.Error(error)
            backup.hasBanner -> BackupBanner.State
            keyWaiting -> BackupBanner.KeyWaiting
            keyChangedNote -> BackupBanner.KeyChangedNote
            else -> null
        }

    companion object {
        val STILL_DELETING: Duration = Duration.ofHours(24)
    }
}

/** States the switch's line cannot say alone: they get a banner, and the line under the switch is empty. */
private val BackupState.hasBanner: Boolean
    get() = this is BackupState.Deleting || this == BackupState.Frozen || this is BackupState.Unavailable ||
        this == BackupState.Removed || this == BackupState.ResetElsewhere || this is BackupState.NeedsKey

internal sealed interface BackupBanner {
    data class Error(val error: BackupError) : BackupBanner

    /** Removed, reset elsewhere, deleting, frozen, unavailable or needs the key. */
    data object State : BackupBanner

    /** "Save your new recovery key." [Show key] */
    data object KeyWaiting : BackupBanner

    /** "Your recovery key was changed on another phone." */
    data object KeyChangedNote : BackupBanner
}

/** What the screen does for the view model: open a key screen, or ask for a fresh sign-in first. */
internal sealed interface BackupEvent {
    data object OpenRecoveryKey : BackupEvent

    data object OpenEnterKey : BackupEvent

    data class Reauthenticate(val reason: ReauthReason) : BackupEvent
}

@HiltViewModel
internal class BackupViewModel @Inject constructor(
    private val backup: BackupController,
    account: AccountSummary,
    private val clock: Clock,
) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val error = MutableStateFlow<BackupError?>(null)
    private val tick = MutableStateFlow(0)
    private val events = Channel<BackupEvent>(Channel.BUFFERED)

    /** One-shot moves for the screen; collect while started. */
    val moves: Flow<BackupEvent> = events.receiveAsFlow()

    private val shown = combine(account.state, backup.state, backup.options, backup.question, backup.keyToShow) { a, state, options, question, key ->
        val verified = a is AccountState.SignedIn && a.account.emailVerified
        BackupUiState(
            visible = backup.isAvailable && verified,
            backup = state,
            options = options,
            question = question,
            keyWaiting = key != null,
        )
    }

    val state: StateFlow<BackupUiState> = combine(shown, backup.keyChangedNote, busy, error, tick) { s, note, running, failure, _ ->
        s.copy(keyChangedNote = note, busy = running, error = failure, now = clock.now())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupUiState())

    private var noteShown = false

    /** The screen drew the key-changed note: it is one-time, so leaving the screen clears it. */
    fun keyChangedNoteShown() {
        noteShown = true
    }

    /** The screen came back to the front: "5 min ago" moves on. */
    fun refreshClock() {
        tick.value++
    }

    /** "Turn off", after the question. */
    fun turnOff() = act { backup.turnOff() }

    /** [yes] is "Delete from backup" or "Add scans". "Add scans" answered the turn-on's question: it goes on. */
    fun answer(question: BackupQuestion, yes: Boolean) = act {
        val answered = backup.answer(question, yes)
        if (answered == BackupResult.Done && yes && question is BackupQuestion.AddScans) turnOnAgain() else answered
    }

    /** The rest of the turn-on (design §5.10), routed as from the disclosure, whose consent still holds. */
    private suspend fun turnOnAgain(): BackupResult = when (val result = backup.turnOn()) {
        TurnOnResult.On, TurnOnResult.Ask -> BackupResult.Done
        TurnOnResult.ShowRecoveryKey -> BackupResult.Done.also { events.send(BackupEvent.OpenRecoveryKey) }
        TurnOnResult.EnterRecoveryKey -> BackupResult.Done.also { events.send(BackupEvent.OpenEnterKey) }
        is TurnOnResult.Failed -> BackupResult.Failed(result.error)
    }

    fun checkBackup() = act { backup.checkBackup() }

    fun setUseMobileData(on: Boolean) {
        viewModelScope.launch { finishing { backup.setUseMobileData(on) } }
    }

    fun setOnlyWhileCharging(on: Boolean) {
        viewModelScope.launch { finishing { backup.setOnlyWhileCharging(on) } }
    }

    /** After re-authentication for [ReauthReason.DELETE_BACKUP]: the state reads Deleting until the server is done. */
    fun deleteBackup() = act(ReauthReason.DELETE_BACKUP) { backup.deleteBackup() }

    /** After re-authentication for [ReauthReason.NEW_KEY]: the new key opens. */
    fun newRecoveryKey() = act(ReauthReason.NEW_KEY, then = ::openKeyWhenReady) { backup.newRecoveryKey() }

    /** After re-authentication for [ReauthReason.START_OVER]: the old backup goes, then the new key opens. */
    fun startOver() = act(ReauthReason.START_OVER, then = ::openKeyWhenReady) { backup.startOver() }

    /** The key arrives once the controller has it: at once for a new key, after the old backup is gone for Start over. */
    private suspend fun openKeyWhenReady() {
        backup.keyToShow.first { it != null }
        events.send(BackupEvent.OpenRecoveryKey)
    }

    /**
     * Runs one action at a time, to its end even if the screen goes away (the backup's state then tells the rest). A
     * [reason]'d action that needs a fresher sign-in asks for it again; any other failure shows its line until the
     * next action.
     */
    private fun act(reason: ReauthReason? = null, then: suspend () -> Unit = {}, block: suspend () -> BackupResult) {
        if (busy.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            val result = try {
                finishing { block() }
            } finally {
                busy.value = false
            }
            when {
                result is BackupResult.Done -> then()
                result is BackupResult.Failed && reason != null && result.error.needsSignIn ->
                    events.send(BackupEvent.Reauthenticate(reason))
                result is BackupResult.Failed -> error.value = result.error
            }
        }
    }

    override fun onCleared() {
        if (noteShown) backup.dismissKeyChangedNote()
    }
}

/** The server wants a sign-in within the last 5 minutes (design §4.5, §7.1). */
internal val BackupError.needsSignIn: Boolean
    get() = this is BackupError.Auth && error == AuthError.RecentLoginRequired

/** The screens show a line for it ([backupErrorText]); a cancel or a sign-in to ask for again has none. */
internal val BackupError.hasLine: Boolean
    get() = !(this is BackupError.Auth && (error == AuthError.Cancelled || error == AuthError.RecentLoginRequired))

/**
 * Runs a call the user asked for to its end, even when its screen goes away meanwhile: Back must not stop a
 * confirmed delete half way. The screen then never sees the result; the backup's state shows what happened.
 */
internal suspend fun <T> finishing(call: suspend () -> T): T = withContext(NonCancellable) { call() }
