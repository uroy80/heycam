package heycam.core.testing.crypto

import heycam.core.crypto.BlockStoreRecoveryKeyBackup
import heycam.core.crypto.RecoveryKeyBackup
import heycam.core.crypto.SavedRecoveryKey
import java.util.concurrent.ConcurrentHashMap

/**
 * Block Store in memory. Entries are kept encoded, under the real entry names, as Block Store keeps them.
 * [available] false is a phone without Play services or without end-to-end encryption: nothing is saved.
 * [failing] makes every call fail the way Block Store reports failures (not saved, nothing found).
 */
class FakeRecoveryKeyBackup(@Volatile var available: Boolean = true) : RecoveryKeyBackup {
    private val entries = ConcurrentHashMap<String, ByteArray>()

    @Volatile var failing: Boolean = false

    override suspend fun isAvailable(): Boolean = available && !failing

    override suspend fun save(uid: String, entry: SavedRecoveryKey): Boolean {
        if (!isAvailable()) return false
        entries[BlockStoreRecoveryKeyBackup.keyOf(uid)] = entry.encode()
        return true
    }

    override suspend fun load(uid: String): SavedRecoveryKey? =
        if (failing) null else entries[BlockStoreRecoveryKeyBackup.keyOf(uid)]?.let(SavedRecoveryKey::decode)

    override suspend fun delete(uid: String, onlyFor: String?): Boolean {
        if (failing) return false
        if (onlyFor != null && load(uid)?.backupId != onlyFor) return true
        entries.remove(BlockStoreRecoveryKeyBackup.keyOf(uid))
        return true
    }

    /** What a replacement phone restored from the user's Google backup finds: the same entries, independent after. */
    fun restoredCopy(): FakeRecoveryKeyBackup = FakeRecoveryKeyBackup(available).also { it.entries.putAll(entries) }
}
