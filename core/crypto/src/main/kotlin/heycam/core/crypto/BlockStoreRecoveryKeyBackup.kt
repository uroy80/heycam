package heycam.core.crypto

import android.content.Context
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.android.gms.auth.blockstore.BlockstoreClient
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import com.google.android.gms.auth.blockstore.RetrieveBytesRequest
import com.google.android.gms.auth.blockstore.StoreBytesData
import dagger.hilt.android.qualifiers.ApplicationContext
import heycam.core.common.HeycamLog
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.tasks.await

/**
 * [RecoveryKeyBackup] on Block Store (design §6.1): entry "heycam_rk_<uid>" = [SavedRecoveryKey], saved with
 * `setShouldBackupToCloud(true)` and only when `isEndToEndEncryptionAvailable()`. Block Store keeps it across an
 * uninstall when the user's Google backup is on, and restores it to a new phone (Pixel from Android 9, others from
 * Android 12). Block Store allows 16 entries of 4 KB each per app; one per account is used. Without Play services
 * every call reports "not available" (design §4.5).
 */
@Singleton
class BlockStoreRecoveryKeyBackup internal constructor(
    context: Context,
    private val log: HeycamLog,
    /** Device tests store without end-to-end encryption (an emulator without a screen lock); the app never does. */
    private val requireEndToEnd: Boolean,
) : RecoveryKeyBackup {
    @Inject constructor(@ApplicationContext context: Context, log: HeycamLog) : this(context, log, requireEndToEnd = true)

    private val client: BlockstoreClient by lazy { Blockstore.getClient(context.applicationContext) }

    override suspend fun isAvailable(): Boolean = blockStore("availability", false) { client.isEndToEndEncryptionAvailable().await() }

    override suspend fun save(uid: String, entry: SavedRecoveryKey): Boolean {
        val key = keyOf(uid)
        if (requireEndToEnd && !isAvailable()) return false
        val data = StoreBytesData.Builder()
            .setKey(key)
            .setBytes(entry.encode())
            .setShouldBackupToCloud(true)
            .build()
        return blockStore("store", false) {
            client.storeBytes(data).await()
            true
        }
    }

    override suspend fun load(uid: String): SavedRecoveryKey? {
        val key = keyOf(uid)
        val request = RetrieveBytesRequest.Builder().setKeys(listOf(key)).build()
        return blockStore("retrieve", null) {
            client.retrieveBytes(request).await().blockstoreDataMap[key]?.bytes?.let(SavedRecoveryKey::decode)
        }
    }

    override suspend fun delete(uid: String, onlyFor: String?): Boolean {
        val key = keyOf(uid)
        if (onlyFor != null) {
            val saved = load(uid) ?: return true
            if (saved.backupId != onlyFor) return true
        }
        val request = DeleteBytesRequest.Builder().setKeys(listOf(key)).build()
        return blockStore("delete", false) {
            client.deleteBytes(request).await()
            true
        }
    }

    /** Block Store fails with ApiException when Play services are missing or old; that is "not available", not a crash. */
    private suspend fun <T> blockStore(what: String, failed: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log.w(TAG, "Block Store $what failed", e)
        failed
    }

    companion object {
        private const val TAG = "BlockStore"

        /** The entry name of design §6.1 and §8.1. */
        fun keyOf(uid: String) = "heycam_rk_${Ids.requireUid(uid)}"
    }
}
