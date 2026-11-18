package heycam.core.sync

import heycam.core.account.AuthError
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.BackupStatus
import java.time.Instant
import kotlinx.coroutines.flow.StateFlow

/**
 * Backup for the signed-in account (account-sync design §4.5–§4.9, §5.10, §6.2, §8.1): everything the Account
 * screens ask of backup, and the backup half of sign-out and account deletion, which then call AccountRepository.
 * Failures come back as results, never as exceptions. Calls marked "after re-authentication" expect ReauthRoute to
 * have succeeded within the last 5 minutes (the server checks it too).
 *
 * The screens run every call the user asked for to its end, even when the screen goes away meanwhile
 * (NonCancellable): a confirmed delete or a new key is never stopped half way by Back. So a call can outlive the
 * screen that held the others back, and an implementation runs the suspending calls that change the account or the
 * backup one at a time (signOut, deleteAccount, deleteBackup, startOver, turnOff, newRecoveryKey, checkBackup,
 * answer): a second one waits for the first.
 */
interface BackupController : BackupStatus {
    /**
     * False when this build has no backup (`BuildConfig.BACKUP_ENABLED`, heycam.backupEnabled): no Backup row, no
     * "Delete backup", and the backup calls fail with [BackupError.Unavailable]. Sign-out and account deletion work
     * either way.
     */
    override val isAvailable: Boolean

    override val state: StateFlow<BackupState>

    /** The switches under Backup: "Use mobile data" and "Only while charging" (design §4.6, §5.9). */
    val options: StateFlow<BackupOptions>

    /** A question the Account screen asks before backup goes on (design §4.5, §5.10); null when there is none. */
    val question: StateFlow<BackupQuestion?>

    /**
     * A new recovery key for RecoveryKeyRoute: after [turnOn] made a new backup, after [newRecoveryKey], or once
     * [startOver] has deleted the old backup. Held in memory only, until [confirmRecoveryKey] succeeds.
     */
    val keyToShow: StateFlow<ShownRecoveryKey?>

    /** "Your recovery key was changed on another phone.": a one-time note on the Account screen (design §5.12). */
    val keyChangedNote: StateFlow<Boolean>

    fun dismissKeyChangedNote()

    /**
     * Process start, from AppStartup, after SyncBootstrap: with backup off in this build it cancels any scheduled
     * work and leaves the sync state alone (design §3.4, §12.1); with backup on it schedules the next pass and
     * handles a phone-to-phone transfer (§4.8). Returns at once.
     */
    fun onAppStart()

    /**
     * "Turn on backup", after BackupDisclosureRoute (design §5.10). Checks the email is verified, the connection and
     * Google Play services first, and creates nothing when one fails.
     */
    suspend fun turnOn(): TurnOnResult

    /** RecoveryKeyRoute's "Done" with the last group as typed: creates the backup, or saves the new key. */
    suspend fun confirmRecoveryKey(lastGroup: String): KeyConfirmResult

    /** EnterRecoveryKeyRoute's "Unlock": lower case, spaces and the usual look-alikes are fine (design §4.6). */
    suspend fun enterRecoveryKey(typed: String): KeyEntryResult

    /**
     * Answers [question]; [yes] is "Delete from backup" or "Add scans". After "Add scans" the Account screen calls
     * [turnOn] again to go on with the turn-on (design §5.10), which must not ask the same question twice.
     */
    suspend fun answer(question: BackupQuestion, yes: Boolean): BackupResult

    /** "Turn off backup" (design §4.5): this phone stops; the backup stays in the account. */
    suspend fun turnOff(): BackupResult

    /** Changes not backed up yet, for the sign-out warning; 0 when backup is off. */
    suspend fun unsyncedChanges(): Int

    /**
     * Sign-out (design §4.5): stops backup on this phone, removes it from the account when online, applies the two
     * choices, then signs out of the account. Never fails: offline, the phone's entry is left for later clean-up.
     */
    suspend fun signOut(removeKey: Boolean, removeRestoredScans: Boolean)

    /**
     * "Delete account" after re-authentication (design §8.1): stops backup, deletes the account, then removes this
     * phone's keys and backup state. [BackupError.Auth] with [AuthError.RecentLoginRequired]: re-authenticate and
     * call again. On any failure nothing on the phone is deleted.
     */
    suspend fun deleteAccount(): BackupResult

    /** "Delete backup" after re-authentication (design §5.10): [state] reads Deleting until the server is done. */
    suspend fun deleteBackup(): BackupResult

    /** "Start over" after re-authentication (design §6.2): deletes the backup, then a new key comes in [keyToShow]. */
    suspend fun startOver(): BackupResult

    /** "Make new key" after re-authentication (design §6.2): the new key comes in [keyToShow]. */
    suspend fun newRecoveryKey(): BackupResult

    /** "Check backup" (design §5.7, CHECK): [state] reads Checking meanwhile. */
    suspend fun checkBackup(): BackupResult

    /** The account's phones for DevicesRoute, read from the server. */
    suspend fun devices(): DevicesResult

    /** "Remove" on another phone's row (design §5.10). */
    suspend fun removeDevice(deviceId: String): BackupResult

    suspend fun setUseMobileData(on: Boolean)

    suspend fun setOnlyWhileCharging(on: Boolean)

    /** Plain text for "Backup diagnostics" (design §4.9): versions, ids cut short, counts and error classes. No content. */
    suspend fun diagnostics(): String
}

sealed interface BackupResult {
    data object Done : BackupResult

    data class Failed(val error: BackupError) : BackupResult
}

/** Why a backup call failed. The screens own the words (design §4.6). */
sealed interface BackupError {
    /** This build has no backup. */
    data object Unavailable : BackupError

    /** No connection, or a 20 s timeout: "No connection. Try again when you're online." */
    data object Offline : BackupError

    /** Backup waits for the verification link (design §4.3). */
    data object EmailNotVerified : BackupError

    /** "Backup needs Google Play services. Install or update it." */
    data object NeedsPlayServices : BackupError

    /** App Check rejects this install: "Backup isn't available on this phone. Email support@edgr.in." */
    data object NotAllowed : BackupError

    /** "10 phones are backing up. Remove one to add this phone." */
    data class TooManyPhones(val max: Int) : BackupError

    /** The account call underneath failed, for example [AuthError.RecentLoginRequired]. */
    data class Auth(val error: AuthError) : BackupError

    data object Failed : BackupError
}

sealed interface TurnOnResult {
    /** Backup is on: this phone joined with keys it holds, or rejoined its own backup. */
    data object On : TurnOnResult

    /** A new backup: show RecoveryKeyRoute ([BackupController.keyToShow]); it is created when the key is confirmed. */
    data object ShowRecoveryKey : TurnOnResult

    /** The account has a backup this phone holds no key for: EnterRecoveryKeyRoute. */
    data object EnterRecoveryKey : TurnOnResult

    /** Answer [BackupController.question] first. */
    data object Ask : TurnOnResult

    data class Failed(val error: BackupError) : TurnOnResult
}

sealed interface KeyConfirmResult {
    /** The backup was created, or the new key saved: [BackupController.keyToShow] is null again. */
    data object Saved : KeyConfirmResult

    /** "That doesn't match the last group." */
    data object Mismatch : KeyConfirmResult

    data class Failed(val error: BackupError) : KeyConfirmResult
}

sealed interface KeyEntryResult {
    /** The key opened the backup; backup goes on. */
    data object Unlocked : KeyEntryResult

    /** The checksum does not match: "That key has a typo. Check each group." */
    data object Typo : KeyEntryResult

    /** A valid key for another backup: "That key doesn't open this backup. Try your newest key." */
    data object WrongKey : KeyEntryResult

    data class Failed(val error: BackupError) : KeyEntryResult
}

sealed interface BackupQuestion {
    /** "Also delete {n} documents from your backup?" after rejoining (design §4.5). */
    data class DeleteFromBackup(val documents: Int) : BackupQuestion

    /** "Add this phone's {n} scans to {email}?" when another account signs in (design §5.10). */
    data class AddScans(val scans: Int, val email: String) : BackupQuestion
}

data class BackupOptions(val useMobileData: Boolean = false, val onlyWhileCharging: Boolean = false)

/** A recovery key to show: 8 groups of 4 characters (design §6.1). Never logged. */
class ShownRecoveryKey(val groups: List<String>) {
    override fun toString() = "ShownRecoveryKey(…)"
}

/** One row of DevicesRoute. [label] is the phone's model, decrypted on this phone (design §6.3). */
data class BackupDevice(val id: String, val label: String, val isThisPhone: Boolean, val lastSeen: Instant)

sealed interface DevicesResult {
    /** [max] is the account's limit (the entitlement's maxDevices). */
    data class Loaded(val devices: List<BackupDevice>, val max: Int) : DevicesResult

    data class Failed(val error: BackupError) : DevicesResult
}
