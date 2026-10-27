package heycam.core.crypto

import com.google.crypto.tink.Aead
import com.google.crypto.tink.Configuration
import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.Mac
import com.google.crypto.tink.Parameters
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AesGcmKey
import com.google.crypto.tink.aead.AesGcmParameters
import com.google.crypto.tink.aead.PredefinedAeadParameters
import com.google.crypto.tink.mac.MacConfig
import com.google.crypto.tink.mac.PredefinedMacParameters
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import com.google.crypto.tink.subtle.AesGcmJce
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.util.SecretBytes
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The key hierarchy of account-sync design §6.1:
 *
 *   recovery key RK (16 random bytes)
 *     └─ KEK = HKDF-SHA256(ikm = RK, salt = uid, info = "edgr/heycam/kek/v1", 32 bytes), AES-256-GCM without prefix
 *          └─ data key bundle, made once per backup:
 *               records  AES256_GCM                 records, tombstones, device labels
 *               blobs    AES256_GCM_HKDF_1MB        page images (streaming)
 *               commits  HMAC_SHA256_256BITTAG      K_c, the rotation commitment
 *
 * The server holds the bundle wrapped by the KEK; this phone holds it wrapped by the Keystore (TinkKeyVault).
 */

/** Tink with AEAD, streaming AEAD and MAC registered, once per process, before any keyset is made or read. */
internal object TinkSetup {
    private val registered: Configuration by lazy {
        AeadConfig.register()
        StreamingAeadConfig.register()
        MacConfig.register()
        RegistryConfiguration.get()
    }

    fun configuration(): Configuration = registered
}

/** The key-encryption key derived from a recovery key; bound to the account by the HKDF salt. */
internal object Kek {
    private val INFO = "edgr/heycam/kek/v1".toByteArray(Charsets.UTF_8)
    private const val KEY_BYTES = 32

    private val parameters: AesGcmParameters by lazy {
        AesGcmParameters.builder()
            .setKeySizeBytes(KEY_BYTES)
            .setIvSizeBytes(12)
            .setTagSizeBytes(16)
            .setVariant(AesGcmParameters.Variant.NO_PREFIX)
            .build()
    }

    fun derive(recoveryKey: RecoveryKey, uid: String): ByteArray =
        Hkdf.computeHkdf("HMACSHA256", recoveryKey.secretBytes(), Ids.requireUid(uid).toByteArray(Charsets.UTF_8), INFO, KEY_BYTES)

    fun aead(recoveryKey: RecoveryKey, uid: String): Aead {
        val key = AesGcmKey.builder()
            .setParameters(parameters)
            .setKeyBytes(SecretBytes.copyFrom(derive(recoveryKey, uid), InsecureSecretKeyAccess.get()))
            .build()
        return AesGcmJce.create(key)
    }
}

/** One backup's data keys. Generated with the backup and never changed: rotation re-wraps, Start over replaces. */
internal class DataKeyBundle private constructor(
    private val records: KeysetHandle,
    private val blobs: KeysetHandle,
    private val commits: KeysetHandle,
) {
    val recordAead: Aead by lazy { records.getPrimitive(TinkSetup.configuration(), Aead::class.java) }
    val blobAead: StreamingAead by lazy { blobs.getPrimitive(TinkSetup.configuration(), StreamingAead::class.java) }
    val mac: Mac by lazy { commits.getPrimitive(TinkSetup.configuration(), Mac::class.java) }

    fun sameKeysAs(other: DataKeyBundle): Boolean =
        records.equalsKeyset(other.records) && blobs.equalsKeyset(other.blobs) && commits.equalsKeyset(other.commits)

    /** Each keyset encrypted by [aead] with [associatedData]. */
    fun wrap(aead: Aead, associatedData: ByteArray): WrappedBundle {
        val configuration = TinkSetup.configuration()
        fun seal(keyset: KeysetHandle) =
            base64.encodeToString(TinkProtoKeysetFormat.serializeEncryptedKeyset(keyset, aead, associatedData, configuration))
        return WrappedBundle(a = seal(records), s = seal(blobs), m = seal(commits))
    }

    companion object {
        private val RECORDS: Parameters = PredefinedAeadParameters.AES256_GCM
        private val BLOBS: Parameters = PredefinedStreamingAeadParameters.AES256_GCM_HKDF_1MB
        private val COMMITS: Parameters = PredefinedMacParameters.HMAC_SHA256_256BITTAG
        private val base64 = Base64.getEncoder()

        fun generate(): DataKeyBundle {
            TinkSetup.configuration()
            return DataKeyBundle(KeysetHandle.generateNew(RECORDS), KeysetHandle.generateNew(BLOBS), KeysetHandle.generateNew(COMMITS))
        }

        /** @throws GeneralSecurityException when a keyset does not decrypt, or is not exactly the expected kind of key. */
        fun unwrap(wrapped: WrappedBundle, aead: Aead, associatedData: ByteArray): DataKeyBundle {
            val configuration = TinkSetup.configuration()
            fun open(text: String, expected: Parameters): KeysetHandle {
                val bytes = try {
                    Base64.getDecoder().decode(text)
                } catch (e: IllegalArgumentException) {
                    throw GeneralSecurityException("keyset is not base64", e)
                }
                val keyset = TinkProtoKeysetFormat.parseEncryptedKeyset(bytes, aead, associatedData, configuration)
                if (keyset.size() != 1 || keyset.primary.key.parameters != expected) throw GeneralSecurityException("unexpected keyset")
                return keyset
            }
            return DataKeyBundle(open(wrapped.a, RECORDS), open(wrapped.s, BLOBS), open(wrapped.m, COMMITS))
        }
    }
}

/** The wrapped bundle: `keys/recovery.wrapped` as UTF-8 JSON, and the "keys" object of the local key file. */
@Serializable
internal class WrappedBundle(val a: String, val s: String, val m: String) {
    fun toBytes(): ByteArray = json.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** @throws GeneralSecurityException for anything that is not a wrapped bundle. */
        fun fromBytes(bytes: ByteArray): WrappedBundle = try {
            json.decodeFromString(serializer(), bytes.toString(Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("not a wrapped bundle", e)
        }
    }
}

/**
 * The rotation commitment (design §6.1): MAC(K_c, "edgr/heycam/rk/v1|uid|backupId|epoch|" ‖ SHA-256(wrapped)). Only
 * holders of the bundle have K_c, so a phone can tell an honest "New recovery key" from a forged `keys/recovery`.
 */
internal object Commitment {
    fun compute(bundle: DataKeyBundle, uid: String, backupId: String, epoch: Int, wrapped: ByteArray): ByteArray =
        bundle.mac.computeMac(input(uid, backupId, epoch, wrapped))

    fun verifies(bundle: DataKeyBundle, uid: String, backupId: String, epoch: Int, wrapped: ByteArray, commit: ByteArray): Boolean =
        try {
            bundle.mac.verifyMac(commit, input(uid, backupId, epoch, wrapped))
            true
        } catch (e: GeneralSecurityException) {
            false
        }

    private fun input(uid: String, backupId: String, epoch: Int, wrapped: ByteArray): ByteArray =
        Ad.commitment(uid, backupId, epoch) + MessageDigest.getInstance("SHA-256").digest(wrapped)
}
