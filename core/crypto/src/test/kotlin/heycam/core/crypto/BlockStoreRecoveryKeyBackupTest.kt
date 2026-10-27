package heycam.core.crypto

import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The Block Store copy's own rules (design §6.1, §5.10 BACKUP_RESET) over scripted calls; BlockStoreTest runs the
 * same class against Play services on a device.
 */
class BlockStoreRecoveryKeyBackupTest {
    private val uid = "ExampleUid0000000000000000a1"
    private val backupId = "0123456789abcdef0123456789abcdef"
    private val otherBackupId = "fedcba9876543210fedcba9876543210"
    private val entry = SavedRecoveryKey(backupId, 1, RecoveryKey.generate())
    private val calls = ScriptedCalls()
    private val log = TestLog()
    private val backup = BlockStoreRecoveryKeyBackup(calls, log, requireEndToEnd = true)

    @Test
    fun savesOnlyWhereBlockStoreEncryptsEndToEnd() = runTest {
        calls.endToEnd = false
        assertThat(backup.isAvailable()).isFalse()
        assertThat(backup.save(uid, entry)).isFalse()
        assertThat(calls.entries).isEmpty()

        calls.endToEnd = true
        assertThat(backup.save(uid, entry)).isTrue()
        assertThat(calls.entries.keys).containsExactly("heycam_rk_$uid")
        assertThat(backup.load(uid)!!.recoveryKey).isEqualTo(entry.recoveryKey)
        assertThat(log.lines.joinToString()).doesNotContain(entry.recoveryKey.text)
    }

    @Test
    fun failuresAreReportedNotThrown() = runTest {
        backup.save(uid, entry)
        calls.failing = setOf("available", "retrieve", "store", "delete")
        assertThat(backup.isAvailable()).isFalse()
        assertThat(backup.save(uid, entry)).isFalse()
        assertThat(backup.load(uid)).isNull()
        assertThat(backup.delete(uid)).isFalse()
        assertThat(backup.delete(uid, onlyFor = backupId)).isFalse()
        calls.failing = emptySet()
        assertThat(backup.load(uid)).isNotNull()

        calls.cancelled = true
        assertThat(runCatching { backup.load(uid) }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun deletingForOneBackupTouchesOnlyThatBackupsEntry() = runTest {
        backup.save(uid, entry)
        // The entry cannot be read: that is not "nothing there", so the caller is told to try again.
        calls.failing = setOf("retrieve")
        assertThat(backup.delete(uid, onlyFor = backupId)).isFalse()
        calls.failing = emptySet()
        assertThat(backup.load(uid)).isNotNull()

        assertThat(backup.delete(uid, onlyFor = otherBackupId)).isTrue()
        assertThat(backup.load(uid)).isNotNull()
        assertThat(backup.delete(uid, onlyFor = backupId)).isTrue()
        assertThat(backup.load(uid)).isNull()
        assertThat(backup.delete(uid, onlyFor = backupId)).isTrue() // nothing there
        assertThat(calls.deletes).isEqualTo(1)

        // An entry this version cannot read names no backup it knows: only a plain delete removes it.
        calls.entries[BlockStoreRecoveryKeyBackup.keyOf(uid)] = "{\"v\":9}".toByteArray()
        assertThat(backup.load(uid)).isNull()
        assertThat(backup.delete(uid, onlyFor = backupId)).isTrue()
        assertThat(calls.entries).isNotEmpty()
        assertThat(backup.delete(uid)).isTrue()
        assertThat(calls.entries).isEmpty()
    }

    /** Block Store in memory; a call named in [failing] throws the way Play services report a failure. */
    private class ScriptedCalls : BlockStoreRecoveryKeyBackup.Calls {
        val entries = mutableMapOf<String, ByteArray>()
        var endToEnd = true
        var failing = emptySet<String>()
        var cancelled = false
        var deletes = 0
            private set

        override suspend fun isEndToEndEncryptionAvailable(): Boolean = call("available") { endToEnd }

        override suspend fun retrieve(key: String): ByteArray? = call("retrieve") { entries[key] }

        override suspend fun store(key: String, bytes: ByteArray) = call("store") { entries[key] = bytes }

        override suspend fun delete(key: String) = call("delete") {
            deletes++
            entries.remove(key)
            Unit
        }

        private inline fun <T> call(name: String, block: () -> T): T {
            if (cancelled) throw CancellationException("cancelled")
            if (name in failing) throw IOException("Block Store $name: 8: internal error")
            return block()
        }
    }
}
