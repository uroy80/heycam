package heycam.core.testing.sync

import heycam.core.account.AccountRepository
import heycam.core.account.AuthResult
import heycam.core.common.Clock
import heycam.core.crypto.ParsedRecoveryKey
import heycam.core.crypto.RecoveryKey
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.BackupStatus
import heycam.core.model.DocumentId
import heycam.core.sync.BackupController
import heycam.core.sync.BackupDevice
import heycam.core.sync.BackupError
import heycam.core.sync.BackupOptions
import heycam.core.sync.BackupQuestion
import heycam.core.sync.BackupResult
import heycam.core.sync.DevicesResult
import heycam.core.sync.KeyConfirmResult
import heycam.core.sync.KeyEntryResult
import heycam.core.sync.ShownRecoveryKey
import heycam.core.sync.SyncScheduler
import heycam.core.sync.TurnOnResult
import java.time.Instant
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * [BackupController] for the account screens' tests (design §3.6): the flows the screens read are plain
 * MutableStateFlows a test can set, and the calls follow the happy path unless told otherwise. [turnOnResult] picks
 * the turn-on path; [failNext] fails the next call; [online] false fails every call with [BackupError.Offline].
 * Sign-out and account deletion also call [account] when there is one, as the real controller does.
 */
class FakeBackupController(
    override val isAvailable: Boolean = true,
    private val account: AccountRepository? = null,
    private val clock: Clock = Clock { Instant.parse("2026-10-29T09:00:00Z") },
) : BackupController {
    override val state = MutableStateFlow<BackupState>(BackupState.Off)
    override val options = MutableStateFlow(BackupOptions())
    override val question = MutableStateFlow<BackupQuestion?>(null)
    override val keyToShow = MutableStateFlow<ShownRecoveryKey?>(null)
    override val keyChangedNote = MutableStateFlow(false)
    override val notBackedUp = MutableStateFlow<Set<DocumentId>>(emptySet())

    /** What [turnOn] answers; [TurnOnResult.ShowRecoveryKey] also puts [KEY] in [keyToShow]. */
    @Volatile var turnOnResult: TurnOnResult = TurnOnResult.ShowRecoveryKey

    /** The key [enterRecoveryKey] accepts, as shown (groups joined by spaces). */
    @Volatile var acceptedKey: String = KEY.groups.joinToString(" ")

    @Volatile var online: Boolean = true
    @Volatile var failNext: BackupError? = null
    @Volatile var unsynced: Int = 0
    @Volatile var diagnosticsText: String = "heycam backup diagnostics\n"

    val devices = MutableStateFlow(listOf(BackupDevice("a".repeat(32), "Pixel 8", isThisPhone = true, lastSeen = clock.now())))

    private val _calls = Collections.synchronizedList(mutableListOf<String>())

    /** The calls made, in order, with their arguments where they matter: "turnOn", "signOut(removeKey=true, …)", … */
    val calls: List<String> get() = synchronized(_calls) { _calls.toList() }

    override fun dismissKeyChangedNote() {
        _calls += "dismissKeyChangedNote"
        keyChangedNote.value = false
    }

    override fun onAppStart() {
        _calls += "onAppStart"
    }

    override suspend fun turnOn(): TurnOnResult {
        failure("turnOn")?.let { return TurnOnResult.Failed(it) }
        when (turnOnResult) {
            TurnOnResult.ShowRecoveryKey -> keyToShow.value = KEY
            TurnOnResult.On -> state.value = BackupState.UpToDate(clock.now())
            else -> Unit
        }
        return turnOnResult
    }

    override suspend fun confirmRecoveryKey(lastGroup: String): KeyConfirmResult {
        failure("confirmRecoveryKey")?.let { return KeyConfirmResult.Failed(it) }
        val key = keyToShow.value ?: return KeyConfirmResult.Failed(BackupError.Failed)
        if (normalize(lastGroup) != key.groups.last()) return KeyConfirmResult.Mismatch
        keyToShow.value = null
        state.value = BackupState.UpToDate(clock.now())
        return KeyConfirmResult.Saved
    }

    override suspend fun enterRecoveryKey(typed: String): KeyEntryResult {
        failure("enterRecoveryKey")?.let { return KeyEntryResult.Failed(it) }
        // The real parser, so a typo is caught by its checksum as on a phone.
        val entered = (RecoveryKey.parse(typed) as? ParsedRecoveryKey.Valid)?.key ?: return KeyEntryResult.Typo
        return if (entered == (RecoveryKey.parse(acceptedKey) as? ParsedRecoveryKey.Valid)?.key) {
            state.value = BackupState.UpToDate(clock.now())
            KeyEntryResult.Unlocked
        } else {
            KeyEntryResult.WrongKey
        }
    }

    override suspend fun answer(question: BackupQuestion, yes: Boolean): BackupResult = done("answer($question, yes=$yes)") {
        this.question.value = null
    }

    override suspend fun turnOff(): BackupResult = done("turnOff") { state.value = BackupState.Off }

    override suspend fun unsyncedChanges(): Int {
        _calls += "unsyncedChanges"
        return unsynced
    }

    override suspend fun signOut(removeKey: Boolean, removeRestoredScans: Boolean) {
        _calls += "signOut(removeKey=$removeKey, removeRestoredScans=$removeRestoredScans)"
        state.value = BackupState.Off
        account?.signOut()
    }

    override suspend fun deleteAccount(): BackupResult {
        // Account deletion works in a build without backup too (BackupController.isAvailable).
        failure("deleteAccount", backupCall = false)?.let { return BackupResult.Failed(it) }
        val result = account?.deleteAccount() ?: AuthResult.Done(Unit)
        if (result is AuthResult.Failed) return BackupResult.Failed(BackupError.Auth(result.error))
        state.value = BackupState.Off
        return BackupResult.Done
    }

    override suspend fun deleteBackup(): BackupResult = done("deleteBackup") { state.value = BackupState.Deleting(clock.now()) }

    override suspend fun startOver(): BackupResult = done("startOver") {
        state.value = BackupState.Off
        keyToShow.value = KEY
    }

    override suspend fun newRecoveryKey(): BackupResult = done("newRecoveryKey") { keyToShow.value = KEY }

    override suspend fun checkBackup(): BackupResult = done("checkBackup") {}

    override suspend fun devices(): DevicesResult {
        failure("devices")?.let { return DevicesResult.Failed(it) }
        return DevicesResult.Loaded(devices.value, max = MAX_DEVICES)
    }

    override suspend fun removeDevice(deviceId: String): BackupResult = done("removeDevice($deviceId)") {
        devices.value = devices.value.filterNot { it.id == deviceId }
    }

    override suspend fun setUseMobileData(on: Boolean) {
        _calls += "setUseMobileData($on)"
        options.value = options.value.copy(useMobileData = on)
    }

    override suspend fun setOnlyWhileCharging(on: Boolean) {
        _calls += "setOnlyWhileCharging($on)"
        options.value = options.value.copy(onlyWhileCharging = on)
    }

    override suspend fun diagnostics(): String {
        _calls += "diagnostics"
        return diagnosticsText
    }

    /**
     * Records [name] and returns the error the call must fail with, if any. Only a [backupCall] fails with
     * [BackupError.Unavailable] in a build without backup.
     */
    private fun failure(name: String, backupCall: Boolean = true): BackupError? {
        _calls += name
        if (backupCall && !isAvailable) return BackupError.Unavailable
        failNext?.let {
            failNext = null
            return it
        }
        return if (online) null else BackupError.Offline
    }

    private inline fun done(name: String, block: () -> Unit): BackupResult {
        failure(name)?.let { return BackupResult.Failed(it) }
        block()
        return BackupResult.Done
    }

    companion object {
        /** The key the fake shows: a valid recovery key (its checksum matches), 8 groups of 4 Crockford Base32 characters. */
        val KEY = ShownRecoveryKey(listOf("0W4F", "BAV7", "8M6F", "MFC7", "CZKS", "1V34", "FMX6", "9DKF"))

        /** A valid key of another backup: [enterRecoveryKey] answers [KeyEntryResult.WrongKey]. */
        const val OTHER_KEY = "3KMW R1YW 1S4C JR63 H308 NKJF B434 8TVY"
        const val KEY_LENGTH = 32
        const val MAX_DEVICES = 10

        /** The typing rules of design §4.6: any case, spaces and hyphens, I and L for 1, O for 0. */
        fun normalize(typed: String): String = typed.uppercase().filterNot { it == ' ' || it == '-' }
            .replace('I', '1').replace('L', '1').replace('O', '0')
    }
}

/** [BackupStatus] for Settings and Library tests, which see only the status. */
class FakeBackupStatus(override val isAvailable: Boolean = true, initial: BackupState = BackupState.Off) : BackupStatus {
    override val state = MutableStateFlow(initial)
    override val notBackedUp = MutableStateFlow<Set<DocumentId>>(emptySet())
}

/** [SyncScheduler] that counts what it was asked. */
class RecordingSyncScheduler : SyncScheduler {
    @Volatile var cancels = 0
        private set

    override fun cancelAll() {
        cancels++
    }
}
