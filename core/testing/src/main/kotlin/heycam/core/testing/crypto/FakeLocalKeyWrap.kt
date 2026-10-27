package heycam.core.testing.crypto

import heycam.core.crypto.LocalKeyWrap
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * [LocalKeyWrap] without the Android Keystore: AES-256-GCM keys in memory, made on first use like the real one.
 * [loseKeys] is an uninstall and reinstall (the key file may come back, the Keystore keys do not); [broken] makes
 * every call fail like a Keystore that is not working.
 */
class FakeLocalKeyWrap : LocalKeyWrap {
    private val keys = ConcurrentHashMap<String, SecretKey>()
    private val random = SecureRandom()

    @Volatile var broken: Boolean = false

    override fun wrap(alias: String, plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        failIfBroken()
        val key = keys.computeIfAbsent(alias) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(associatedData)
        return iv + cipher.doFinal(plaintext)
    }

    override fun unwrap(alias: String, ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        failIfBroken()
        val key = keys[alias] ?: throw GeneralSecurityException("no Keystore key")
        if (ciphertext.size < IV_BYTES) throw GeneralSecurityException("too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, ciphertext, 0, IV_BYTES))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(ciphertext, IV_BYTES, ciphertext.size - IV_BYTES)
    }

    override fun delete(alias: String) {
        failIfBroken()
        keys.remove(alias)
    }

    override fun exists(alias: String): Boolean = keys.containsKey(alias)

    fun loseKeys() = keys.clear()

    private fun failIfBroken() {
        if (broken) throw GeneralSecurityException("Keystore is not working")
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
