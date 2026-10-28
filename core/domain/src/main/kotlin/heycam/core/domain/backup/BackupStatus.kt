package heycam.core.domain.backup

import heycam.core.model.DocumentId
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The backup as Settings, Library and the Home dateline show it (account-sync design §5.11), read-only.
 * :core:sync's BackupController is the same object.
 */
interface BackupStatus {
    /** False when this build has no backup (`heycam.backupEnabled` off): no Backup row, no backup states anywhere. */
    val isAvailable: Boolean

    val state: StateFlow<BackupState>

    /**
     * Documents with pages the backup cannot take while it is full (design §5.9): the Library flags them "Not backed
     * up". Empty otherwise, also while pages are still on their way. None by default.
     */
    val notBackedUp: StateFlow<Set<DocumentId>> get() = NothingFlagged
}

private val NothingFlagged: StateFlow<Set<DocumentId>> = MutableStateFlow(emptySet<DocumentId>()).asStateFlow()

/** One row of the design §5.11 table each; the screens own the words. */
sealed interface BackupState {
    /** Backup is off, or nobody is signed in. */
    data object Off : BackupState

    data class UpToDate(val at: Instant) : BackupState

    /** Changes and pages still to push or pull. */
    data class Working(val left: Int) : BackupState

    data class Restoring(val pagesDone: Int, val pagesTotal: Int) : BackupState

    /** Pages wait for Wi-Fi because "Use mobile data" is off and the network is metered. */
    data class WaitingForWifi(val pagesLeft: Int) : BackupState

    data class Paused(val reason: PauseReason) : BackupState

    /** "Enter your recovery key"; [changedElsewhere]: the key changed on another phone and the change did not verify. */
    data class NeedsKey(val changedElsewhere: Boolean) : BackupState

    data class Full(val usedBytes: Long, val quotaBytes: Long) : BackupState

    /** "Check backup" is running, or [incomplete]: the server lost writes and the phone waits (design §5.8). */
    data class Checking(val incomplete: Boolean) : BackupState

    /** The server asks for a newer heycam (`minVersionCode`). */
    data object UpdateRequired : BackupState

    /** The owner froze this backup (design §7.3). */
    data object Frozen : BackupState

    /** "Delete backup" or "Start over" is under way since [since] (design §4.6, PURGING wait). */
    data class Deleting(val since: Instant) : BackupState

    /** Another phone removed this one (design §5.10, DEVICE_REMOVED). */
    data object Removed : BackupState

    /** The backup was deleted or started over on another phone (BACKUP_RESET). */
    data object ResetElsewhere : BackupState

    data class Unavailable(val reason: UnavailableReason) : BackupState

    /** The server signed this phone out: the account was disabled or deleted elsewhere. */
    data object SignInAgain : BackupState
}

enum class PauseReason {
    /** "Waiting for a connection". */
    OFFLINE,

    /** The daily budget is spent (design §5.9): "Paused for today". */
    DAILY_LIMIT,

    /** The server switch or rules stopped sync: "Paused". */
    SERVER,
}

enum class UnavailableReason {
    /** No Google Play services: backup cannot be turned on (design §4.5). */
    NO_PLAY_SERVICES,

    /** App Check rejects this install, for example a sideloaded build. */
    NOT_ALLOWED,
}

/** Whether Settings shows the Backup row as "On": backup runs, or waits, on this phone. */
val BackupState.isOn: Boolean
    get() = when (this) {
        BackupState.Off, BackupState.Removed, BackupState.ResetElsewhere, BackupState.SignInAgain,
        is BackupState.Unavailable, is BackupState.Deleting -> false
        else -> true
    }
