package heycam.core.testing.crypto

import heycam.core.common.HeycamLog
import heycam.core.crypto.KeyCheck
import heycam.core.crypto.KeyRotation
import heycam.core.crypto.KeyVault
import heycam.core.crypto.NewBackup
import heycam.core.crypto.RecoveryKey
import heycam.core.crypto.Restore
import heycam.core.crypto.ServerKeys
import heycam.core.crypto.StoredKeys
import heycam.core.crypto.TinkKeyVault
import heycam.core.crypto.Unlock
import heycam.core.testing.common.RecordingLog
import java.io.File
import java.util.Collections
import kotlinx.coroutines.Dispatchers

/**
 * [KeyVault] for tests (account-sync design §3.6). Underneath is the real [TinkKeyVault] with real Tink keys, over
 * [FakeLocalKeyWrap] in [directory] instead of the Android Keystore, so whatever a test encrypts opens only with the
 * right backup's keys (the sync simulation checks exactly that). On top, a test can answer the next [unlock] or
 * [restore] itself (say [Unlock.KeystoreFailed] or [Restore.WrongKey]) and read [calls].
 */
class FakeKeyVault(
    directory: File,
    val wrap: FakeLocalKeyWrap = FakeLocalKeyWrap(),
    log: HeycamLog = RecordingLog(),
) : KeyVault {
    private val real = TinkKeyVault(directory, wrap, Dispatchers.Unconfined, log)

    /** Answered once by the next [unlock], instead of the real vault. */
    @Volatile var nextUnlock: Unlock? = null

    /** Answered once by the next [restore], instead of the real vault (which is then not changed). */
    @Volatile var nextRestore: Restore? = null

    private val _calls = Collections.synchronizedList(mutableListOf<String>())

    /** The names of the calls made, in order: "createBackup", "unlock", "restore", … */
    val calls: List<String> get() = synchronized(_calls) { _calls.toList() }

    override suspend fun createBackup(uid: String): NewBackup = call("createBackup") { real.createBackup(uid) }

    override suspend fun unlock(uid: String, backupId: String): Unlock =
        call("unlock") { nextUnlock?.also { nextUnlock = null } ?: real.unlock(uid, backupId) }

    override suspend fun stored(uid: String): StoredKeys? = call("stored") { real.stored(uid) }

    override suspend fun restore(uid: String, recoveryKey: RecoveryKey, server: ServerKeys): Restore =
        call("restore") { nextRestore?.also { nextRestore = null } ?: real.restore(uid, recoveryKey, server) }

    override suspend fun check(uid: String, server: ServerKeys): KeyCheck = call("check") { real.check(uid, server) }

    override suspend fun adoptEpoch(uid: String, backupId: String, epoch: Int): Boolean =
        call("adoptEpoch") { real.adoptEpoch(uid, backupId, epoch) }

    override suspend fun rotate(uid: String, current: ServerKeys): KeyRotation? = call("rotate") { real.rotate(uid, current) }

    override suspend fun forget(uid: String) = call("forget") { real.forget(uid) }

    private inline fun <T> call(name: String, block: () -> T): T {
        _calls += name
        return block()
    }
}
