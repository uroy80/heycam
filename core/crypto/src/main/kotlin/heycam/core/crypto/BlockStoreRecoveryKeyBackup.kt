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
    private val calls: Calls,
    private val log: HeycamLog,
    /** Device tests store without end-to-end encryption (an emulator without a screen lock); the app never does. */
    private val requireEndToEnd: Boolean,
) : RecoveryKeyBackup {
    @Inject constructor(@ApplicationContext context: Context, log: HeycamLog) : this(context, log, requireEndToEnd = true)

    internal constructor(context: Context, log: HeycamLog, requireEndToEnd: Boolean) :
        this(ClientCalls(context), log, requireEndToEnd)

    override suspend fun isAvailable(): Boolean = blockStore("availability", false) { calls.isEndToEndEncryptionAvailable() }

    override suspend fun save(uid: String, entry: SavedRecoveryKey): Boolean {
        val key = keyOf(uid)
        if (requireEndToEnd && !isAvailable()) return false
        return blockStore("store", false) {
            calls.store(key, entry.encode())
            true
        }
    }

    override suspend fun load(uid: String): SavedRecoveryKey? {
        val key = keyOf(uid)
        return blockStore("retrieve", null) { calls.retrieve(key)?.let(SavedRecoveryKey::decode) }
    }

    override suspend fun delete(uid: String, onlyFor: String?): Boolean {
        val key = keyOf(uid)
        return blockStore("delete", false) {
            // A read that fails is a delete that failed, not "nothing there": the caller tries again later.
            val notThatBackup = onlyFor != null && calls.retrieve(key)?.let(SavedRecoveryKey::decode)?.backupId != onlyFor
            if (!notThatBackup) calls.delete(key)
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

    /** The Block Store calls made here, each throwing when it fails. JVM tests script them. */
    internal interface Calls {
        suspend fun isEndToEndEncryptionAvailable(): Boolean

        /** The entry's bytes, or null when there is no entry [key]. */
        suspend fun retrieve(key: String): ByteArray?

        suspend fun store(key: String, bytes: ByteArray)

        suspend fun delete(key: String)
    }

    /** [Calls] on Play services. The client is made on first use, so building the object graph never touches it. */
    private class ClientCalls(context: Context) : Calls {
        private val client: BlockstoreClient by lazy { Blockstore.getClient(context.applicationContext) }

        override suspend fun isEndToEndEncryptionAvailable(): Boolean = client.isEndToEndEncryptionAvailable().await()

        override suspend fun retrieve(key: String): ByteArray? {
            val request = RetrieveBytesRequest.Builder().setKeys(listOf(key)).build()
            return client.retrieveBytes(request).await().blockstoreDataMap[key]?.bytes
        }

        override suspend fun store(key: String, bytes: ByteArray) {
            val data = StoreBytesData.Builder()
                .setKey(key)
                .setBytes(bytes)
                .setShouldBackupToCloud(true)
                .build()
            client.storeBytes(data).await()
        }

        override suspend fun delete(key: String) {
            client.deleteBytes(DeleteBytesRequest.Builder().setKeys(listOf(key)).build()).await()
        }
    }

    companion object {
        private const val TAG = "BlockStore"

        /** The entry name of design §6.1 and §8.1. */
        fun keyOf(uid: String) = "heycam_rk_${Ids.requireUid(uid)}"
    }
}
