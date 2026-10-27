package heycam.core.crypto

import com.google.crypto.tink.integration.android.AndroidKeystore
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [LocalKeyWrap] on the Android Keystore through Tink's AndroidKeystore (design §6.1): AES-256-GCM keys made with
 * `generateNewAes256GcmKey`, which asks for neither user authentication nor an unlocked device, so background sync
 * works while the phone is locked. The key never leaves the Keystore. Whether it survives an uninstall and reinstall
 * is unverified (design §13.3); the vault assumes it does not and asks for the recovery key.
 */
@Singleton
class KeystoreLocalKeyWrap @Inject constructor() : LocalKeyWrap {
    private val lock = Any()

    override fun wrap(alias: String, plaintext: ByteArray, associatedData: ByteArray): ByteArray = keystore {
        synchronized(lock) {
            if (!AndroidKeystore.hasKey(alias)) AndroidKeystore.generateNewAes256GcmKey(alias)
        }
        AndroidKeystore.getAead(alias).encrypt(plaintext, associatedData)
    }

    override fun unwrap(alias: String, ciphertext: ByteArray, associatedData: ByteArray): ByteArray = keystore {
        AndroidKeystore.getAead(alias).decrypt(ciphertext, associatedData)
    }

    override fun delete(alias: String) = keystore {
        synchronized(lock) { if (AndroidKeystore.hasKey(alias)) AndroidKeystore.deleteKey(alias) }
    }

    override fun exists(alias: String): Boolean = keystore { AndroidKeystore.hasKey(alias) }

    /**
     * Keystore operations fail now and then for no lasting reason, so each gets a second try after a short pause
     * before the vault gives up and asks for the recovery key. Its ProviderException (a RuntimeException) is
     * reported as GeneralSecurityException, like every other failure.
     */
    private inline fun <T> keystore(block: () -> T): T {
        repeat(ATTEMPTS - 1) {
            try {
                return block()
            } catch (e: GeneralSecurityException) {
                Thread.sleep(RETRY_PAUSE_MS)
            } catch (e: ProviderException) {
                Thread.sleep(RETRY_PAUSE_MS)
            }
        }
        return try {
            block()
        } catch (e: ProviderException) {
            throw GeneralSecurityException("Keystore failed", e)
        }
    }

    private companion object {
        const val ATTEMPTS = 2
        const val RETRY_PAUSE_MS = 50L
    }
}
