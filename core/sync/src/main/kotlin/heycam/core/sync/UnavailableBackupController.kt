package heycam.core.sync

import heycam.core.account.AccountRepository
import heycam.core.account.AuthResult
import heycam.core.common.HeycamLog
import heycam.core.domain.backup.BackupState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The backup binding until the sync engine arrives (wave 3), whatever heycam.backupEnabled says: backup is off and
 * cannot be turned on, any scheduled work is cancelled at start (design §3.4), and sign-out and account deletion do
 * only their account half.
 */
class UnavailableBackupController(
    private val account: AccountRepository,
    private val scheduler: SyncScheduler,
    private val log: HeycamLog,
) : BackupController {
    override val isAvailable: Boolean = false
    override val state: StateFlow<BackupState> = MutableStateFlow(BackupState.Off).asStateFlow()
    override val options: StateFlow<BackupOptions> = MutableStateFlow(BackupOptions()).asStateFlow()
    override val question: StateFlow<BackupQuestion?> = MutableStateFlow(null).asStateFlow()
    override val keyToShow: StateFlow<ShownRecoveryKey?> = MutableStateFlow(null).asStateFlow()
    override val keyChangedNote: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

    override fun dismissKeyChangedNote() = Unit

    override fun onAppStart() {
        try {
            scheduler.cancelAll()
        } catch (e: IllegalStateException) { // WorkManager not started: there is nothing to cancel
            log.w(TAG, "Backup work not cancelled: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun turnOn(): TurnOnResult = TurnOnResult.Failed(BackupError.Unavailable)

    override suspend fun confirmRecoveryKey(lastGroup: String): KeyConfirmResult = KeyConfirmResult.Failed(BackupError.Unavailable)

    override suspend fun enterRecoveryKey(typed: String): KeyEntryResult = KeyEntryResult.Failed(BackupError.Unavailable)

    override suspend fun answer(question: BackupQuestion, yes: Boolean): BackupResult = unavailable

    override suspend fun turnOff(): BackupResult = unavailable

    override suspend fun unsyncedChanges(): Int = 0

    override suspend fun signOut(removeKey: Boolean, removeRestoredScans: Boolean) = account.signOut()

    override suspend fun deleteAccount(): BackupResult = when (val result = account.deleteAccount()) {
        is AuthResult.Done -> BackupResult.Done
        is AuthResult.Failed -> BackupResult.Failed(BackupError.Auth(result.error))
    }

    override suspend fun deleteBackup(): BackupResult = unavailable

    override suspend fun startOver(): BackupResult = unavailable

    override suspend fun newRecoveryKey(): BackupResult = unavailable

    override suspend fun checkBackup(): BackupResult = unavailable

    override suspend fun devices(): DevicesResult = DevicesResult.Failed(BackupError.Unavailable)

    override suspend fun removeDevice(deviceId: String): BackupResult = unavailable

    override suspend fun setUseMobileData(on: Boolean) = Unit

    override suspend fun setOnlyWhileCharging(on: Boolean) = Unit

    override suspend fun diagnostics(): String = ""

    private val unavailable = BackupResult.Failed(BackupError.Unavailable)

    private companion object {
        const val TAG = "Backup"
    }
}
