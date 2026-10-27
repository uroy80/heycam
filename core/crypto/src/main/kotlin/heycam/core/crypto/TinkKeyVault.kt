package heycam.core.crypto

import com.google.crypto.tink.Aead
import heycam.core.common.HeycamLog
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * [KeyVault] on Tink (account-sync design §6.1). Each account's bundle is in [directory]/keys-<uid>.json:
 * `{"v":1, "backupId", "epoch", "keys": {"a","s","m"}}`, every keyset encrypted by the [wrap] key "heycam_dkb_<uid>"
 * with associated data naming the account and the backup. In the app [directory] is noBackupFilesDir/sync, which
 * neither Google backup nor device transfer copies, and [wrap] is the Android Keystore: a key made without user
 * authentication or an unlocked-device requirement, so background sync works while the phone is locked.
 */
class TinkKeyVault(
    private val directory: File,
    private val wrap: LocalKeyWrap,
    private val io: CoroutineDispatcher,
    private val log: HeycamLog,
    private val random: SecureRandom = SecureRandom(),
) : KeyVault {
    private val mutex = Mutex()

    /** The last unlocked bundle, so a sync pass does not go to the Keystore every time. */
    private var cached: BackupKeys? = null

    override suspend fun createBackup(uid: String): NewBackup = locked {
        Ids.requireUid(uid)
        val backupId = Ids.newBackupId(random)
        val bundle = DataKeyBundle.generate()
        val recoveryKey = RecoveryKey.generate(random)
        val server = wrapForServer(uid, backupId, EPOCH_ONE, bundle, recoveryKey)
        write(uid, backupId, EPOCH_ONE, bundle)
        NewBackup(backupId, recoveryKey, server)
    }

    override suspend fun unlock(uid: String, backupId: String): Unlock = locked { unlockLocked(uid, backupId) }

    override suspend fun stored(uid: String): StoredKeys? = locked { read(uid)?.let { StoredKeys(it.backupId, it.epoch) } }

    override suspend fun restore(uid: String, recoveryKey: RecoveryKey, server: ServerKeys): Restore = locked {
        if (server.kdf != ServerKeys.KDF || !server.wellFormed()) return@locked Restore.UnknownFormat
        val opened = try {
            DataKeyBundle.unwrap(WrappedBundle.fromBytes(server.wrapped), Kek.aead(recoveryKey, uid), Ad.bundle(uid, server.backupId, server.epoch))
        } catch (e: GeneralSecurityException) {
            return@locked Restore.WrongKey
        }
        val held = unlockLocked(uid, server.backupId)
        if (held is Unlock.Unlocked && !held.keys.bundle.sameKeysAs(opened)) {
            log.w(TAG, "keys/recovery holds other keys than this phone for the same backup")
            return@locked Restore.DifferentKeys
        }
        try {
            write(uid, server.backupId, server.epoch, opened)
        } catch (e: GeneralSecurityException) {
            log.w(TAG, "Keystore could not wrap the restored keys", e)
            return@locked Restore.NotStored
        } catch (e: IOException) {
            log.w(TAG, "Restored keys not saved", e)
            return@locked Restore.NotStored
        }
        Restore.Opened(checkNotNull(cached))
    }

    override suspend fun check(uid: String, server: ServerKeys): KeyCheck = locked {
        if (!server.wellFormed()) return@locked KeyCheck.Unverified(server.epoch)
        val keys = (unlockLocked(uid, server.backupId) as? Unlock.Unlocked)?.keys ?: return@locked KeyCheck.NoKeys
        val epoch = read(uid)?.epoch ?: return@locked KeyCheck.NoKeys
        when {
            server.epoch <= epoch -> KeyCheck.Current
            Commitment.verifies(keys.bundle, uid, server.backupId, server.epoch, server.wrapped, server.commit) -> KeyCheck.Rotated(server.epoch)
            else -> KeyCheck.Unverified(server.epoch)
        }
    }

    override suspend fun adoptEpoch(uid: String, backupId: String, epoch: Int): Boolean = locked {
        Ids.requireEpoch(epoch)
        val file = read(uid)?.takeIf { it.backupId == backupId } ?: return@locked false
        if (file.epoch == epoch) return@locked true
        try {
            save(uid, file.copy(epoch = epoch))
            true
        } catch (e: IOException) {
            log.w(TAG, "New epoch not saved", e)
            false
        }
    }

    override suspend fun rotate(uid: String, current: ServerKeys): KeyRotation? = locked {
        if (!current.wellFormed() || current.epoch == Int.MAX_VALUE) return@locked null
        val keys = (unlockLocked(uid, current.backupId) as? Unlock.Unlocked)?.keys ?: return@locked null
        val recoveryKey = RecoveryKey.generate(random)
        KeyRotation(recoveryKey, wrapForServer(uid, current.backupId, current.epoch + 1, keys.bundle, recoveryKey))
    }

    override suspend fun forget(uid: String) = locked {
        Ids.requireUid(uid)
        if (cached?.uid == uid) cached = null
        fileOf(uid).delete()
        try {
            wrap.delete(aliasOf(uid))
        } catch (e: GeneralSecurityException) {
            log.w(TAG, "Keystore key not deleted", e)
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(io) { mutex.withLock { block() } }

    /** The server's copy can be damaged or forged: its ids are checked here, never trusted into [Ad]. */
    private fun ServerKeys.wellFormed() = Ids.isBackupId(backupId) && epoch >= 1

    private fun wrapForServer(uid: String, backupId: String, epoch: Int, bundle: DataKeyBundle, recoveryKey: RecoveryKey): ServerKeys {
        val wrapped = bundle.wrap(Kek.aead(recoveryKey, uid), Ad.bundle(uid, backupId, epoch)).toBytes()
        return ServerKeys(backupId, epoch, wrapped, Commitment.compute(bundle, uid, backupId, epoch, wrapped))
    }

    private fun unlockLocked(uid: String, backupId: String): Unlock {
        Ids.requireUid(uid)
        Ids.requireBackupId(backupId)
        cached?.let { if (it.uid == uid && it.backupId == backupId) return Unlock.Unlocked(it) }
        val file = read(uid) ?: return Unlock.NoKeys
        if (file.backupId != backupId) return Unlock.OtherBackup(file.backupId)
        val bundle = try {
            DataKeyBundle.unwrap(file.keys, LocalAead(uid), Ad.local(uid, backupId))
        } catch (e: GeneralSecurityException) {
            log.w(TAG, "Keystore could not open the key file", e)
            return Unlock.KeystoreFailed
        }
        return Unlock.Unlocked(BackupKeys(uid, backupId, bundle).also { cached = it })
    }

    private fun write(uid: String, backupId: String, epoch: Int, bundle: DataKeyBundle) {
        val keys = bundle.wrap(LocalAead(uid), Ad.local(uid, backupId))
        save(uid, KeyFile(backupId = backupId, epoch = epoch, keys = keys))
        cached = BackupKeys(uid, backupId, bundle)
    }

    /** Null when there is no file, or it is not one this version wrote (then only the recovery key helps). */
    private fun read(uid: String): KeyFile? {
        val file = fileOf(uid)
        if (!file.isFile) return null
        return try {
            json.decodeFromString(KeyFile.serializer(), file.readText()).takeIf { it.v == 1 }
        } catch (e: IllegalArgumentException) {
            log.w(TAG, "Unreadable key file", e)
            null
        } catch (e: IOException) {
            log.w(TAG, "Unreadable key file", e)
            null
        }
    }

    /** Written beside the old file and renamed over it, so a crash never leaves half a key file. */
    private fun save(uid: String, content: KeyFile) {
        directory.mkdirs()
        val target = fileOf(uid)
        val partial = File(directory, target.name + ".part")
        try {
            partial.outputStream().use { out ->
                out.write(json.encodeToString(KeyFile.serializer(), content).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!partial.renameTo(target)) throw IOException("could not save the key file")
        } finally {
            partial.delete()
        }
    }

    private fun fileOf(uid: String) = File(directory, "keys-${Ids.requireUid(uid)}.json")

    /** The [LocalKeyWrap] key as a Tink [Aead], so the local file uses the same keyset encryption as the server copy. */
    private inner class LocalAead(uid: String) : Aead {
        private val alias = aliasOf(uid)

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray?): ByteArray =
            wrap.wrap(alias, plaintext, associatedData ?: ByteArray(0))

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray?): ByteArray =
            wrap.unwrap(alias, ciphertext, associatedData ?: ByteArray(0))
    }

    @Serializable
    private data class KeyFile(val v: Int = 1, val backupId: String, val epoch: Int, val keys: WrappedBundle)

    companion object {
        private const val TAG = "KeyVault"
        private const val EPOCH_ONE = 1
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** The Keystore alias of design §6.1 and §8.1. */
        fun aliasOf(uid: String) = "heycam_dkb_${Ids.requireUid(uid)}"
    }
}
