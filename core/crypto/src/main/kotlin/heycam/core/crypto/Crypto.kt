package heycam.core.crypto

import java.io.IOException
import java.security.GeneralSecurityException

/**
 * The keys of an account's backup on this phone (account-sync design §6). One backup per account: its data key bundle
 * (record, blob and commitment keysets) lives in noBackupFilesDir/sync/keys-<uid>.json, protected by the Android
 * Keystore through [LocalKeyWrap]. The server only ever holds the bundle wrapped by the recovery key ([ServerKeys]).
 *
 * Nothing here talks to the network: callers read and write `keys/recovery` and pass it in. Every call is main-safe.
 * Whatever the server sends, damaged or forged, comes back as a result, never as an exception; only [createBackup]
 * throws, when the Keystore or the disk fails. A malformed uid is a bug and throws IllegalArgumentException.
 * The situations of design §6.2 map onto it like this:
 * - turn on backup, create path: [createBackup], then show [NewBackup.recoveryKey]; a denied create transaction
 *   (another phone was first) or Start over: [forget];
 * - every sync pass, and the join path on a phone that kept its key: [unlock];
 * - a new phone (recovery key typed, or read from [RecoveryKeyBackup]): [restore];
 * - `keys/recovery` changed elsewhere: [check], then [adoptEpoch] or, unverified, [restore] with the key the user types;
 * - "New recovery key": [rotate], write it, then [adoptEpoch];
 * - sign-out with "remove key", backup reset or deleted, account deleted: [forget].
 */
interface KeyVault {
    /**
     * The create path (design §5.10 step 1): a new backupId, data key bundle and recovery key, at epoch 1. The bundle
     * is stored on this phone at once (still pending until the create transaction commits); the recovery key is not
     * stored anywhere.
     *
     * @throws GeneralSecurityException when the Keystore cannot wrap the bundle.
     * @throws IOException when the key file cannot be written. Either way the key file is unchanged and nothing is
     *   meant for the server yet.
     */
    suspend fun createBackup(uid: String): NewBackup

    /** The keys this phone holds for [backupId]. Never falls back to anything but the recovery key (design §6.1). */
    suspend fun unlock(uid: String, backupId: String): Unlock

    /** Which backup this phone holds keys for, read without the Keystore; null when it holds none. */
    suspend fun stored(uid: String): StoredKeys?

    /**
     * Opens `keys/recovery` with a recovery key (typed, or from Block Store) and keeps the bundle on this phone. When
     * this phone already holds keys for that backup, the wrapped bundle must be the same one (design §5.12: an
     * unverified key change is adopted only then).
     */
    suspend fun restore(uid: String, recoveryKey: RecoveryKey, server: ServerKeys): Restore

    /** Compares `keys/recovery` with this phone's keys (design §5.6 step 2, §5.12). Changes nothing. */
    suspend fun check(uid: String, server: ServerKeys): KeyCheck

    /**
     * Records that `keys/recovery` is now at [epoch]: after [KeyCheck.Rotated], or after this phone's own rotation.
     * False when this phone holds no keys for [backupId], or the key file could not be saved (try again later).
     */
    suspend fun adoptEpoch(uid: String, backupId: String, epoch: Int): Boolean

    /**
     * "New recovery key" (design §6.2): the same bundle under a new recovery key, one epoch above [current], with a
     * new commitment. Nothing changes on this phone until the caller has written it and calls [adoptEpoch]. Null when
     * this phone holds no keys for that backup, or [current] is malformed.
     */
    suspend fun rotate(uid: String, current: ServerKeys): KeyRotation?

    /** Deletes this phone's key file and its Keystore key. Block Store is separate: [RecoveryKeyBackup.delete]. */
    suspend fun forget(uid: String)
}

/**
 * `heycam_users/{uid}/keys/recovery` (design §5.2) as the vault reads and writes it: [wrapped] is the data key bundle
 * encrypted by the recovery key, [commit] the commitment that lets a phone holding the bundle verify a rotation.
 */
class ServerKeys(
    val backupId: String,
    val epoch: Int,
    val wrapped: ByteArray,
    val commit: ByteArray,
    val kdf: String = KDF,
) {
    companion object {
        /** The only key derivation this version reads and writes; anything else needs a newer app. */
        const val KDF = "hkdf-sha256-v1"
    }
}

/** The create path's local half: show [recoveryKey], then write [serverKeys] in the create transaction. */
class NewBackup(val backupId: String, val recoveryKey: RecoveryKey, val serverKeys: ServerKeys)

/** "New recovery key": show [recoveryKey], write [serverKeys] (epoch + 1), then adopt the new epoch. */
class KeyRotation(val recoveryKey: RecoveryKey, val serverKeys: ServerKeys)

/** What the key file says, without unlocking it. */
data class StoredKeys(val backupId: String, val epoch: Int)

sealed interface Unlock {
    data class Unlocked(val keys: BackupKeys) : Unlock

    /** No key file for this account (new phone, reinstall, or the key was removed): ask for the recovery key. */
    data object NoKeys : Unlock

    /** The key file belongs to another backup of this account (deleted or reset since). */
    data class OtherBackup(val backupId: String) : Unlock

    /** The file is there but the Keystore cannot open it (key lost or broken): ask for the recovery key. */
    data object KeystoreFailed : Unlock
}

sealed interface Restore {
    data class Opened(val keys: BackupKeys) : Restore

    /** The key does not open `keys/recovery`: "That key doesn't open this backup. Try your newest key." */
    data object WrongKey : Restore

    /** It opens, but holds other keys than this phone has for the same backup: stop (design §5.12). */
    data object DifferentKeys : Restore

    /** `keys/recovery` uses a key derivation this version does not know, or its backupId or epoch is malformed. */
    data object UnknownFormat : Restore

    /** It opens, but this phone could not keep the keys (the Keystore or the key file failed). Nothing changed. */
    data object NotStored : Restore
}

sealed interface KeyCheck {
    /** Same epoch, or the server is behind after a restore: the bundle is the same either way. */
    data object Current : KeyCheck

    /** A rotation on another phone whose commitment verifies: adopt [epoch] silently (design §5.12). */
    data class Rotated(val epoch: Int) : KeyCheck

    /**
     * A higher epoch whose commitment does not verify, or a malformed backupId or epoch: possibly forged, stop and
     * ask for the key.
     */
    data class Unverified(val epoch: Int) : KeyCheck

    /** This phone holds no usable keys for that backup. */
    data object NoKeys : KeyCheck
}

/**
 * The phone-only key that protects the local copy of the data keys: the Android Keystore in the app
 * ([KeystoreLocalKeyWrap]), an in-memory key in JVM tests. Calls block; the vault makes them on its IO dispatcher.
 */
interface LocalKeyWrap {
    /** Encrypts with the key [alias], creating that key first when it does not exist. */
    fun wrap(alias: String, plaintext: ByteArray, associatedData: ByteArray): ByteArray

    /** @throws GeneralSecurityException when the key is gone, or the bytes or the associated data do not match. */
    fun unwrap(alias: String, ciphertext: ByteArray, associatedData: ByteArray): ByteArray

    fun delete(alias: String)

    fun exists(alias: String): Boolean
}

/**
 * The optional Block Store copy of the recovery key (design §6.1): one entry per account, saved only where Block
 * Store encrypts it end to end, so a phone restored from the user's Google backup can unlock without typing the key.
 * Failures are reported as "not saved" / "nothing there", never thrown.
 */
interface RecoveryKeyBackup {
    /** Block Store is reachable and offers end-to-end encryption (Play services and a screen lock). */
    suspend fun isAvailable(): Boolean

    /** Saves [entry] for [uid], replacing an older one; false when it was not saved (not available, or it failed). */
    suspend fun save(uid: String, entry: SavedRecoveryKey): Boolean

    suspend fun load(uid: String): SavedRecoveryKey?

    /** Deletes the entry for [uid]; with [onlyFor], only when it names that backupId. False when deleting failed. */
    suspend fun delete(uid: String, onlyFor: String? = null): Boolean
}

/** Thrown when a blob's ciphertext does not decrypt: wrong key, wrong blob, truncated or altered (design §5.8). */
class BlobDecryptionException(cause: Throwable) : GeneralSecurityException("blob does not decrypt", cause)
