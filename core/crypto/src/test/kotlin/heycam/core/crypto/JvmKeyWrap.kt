package heycam.core.crypto

import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * [LocalKeyWrap] for JVM tests: AES-256-GCM keys held in memory in place of the Android Keystore. [loseKeys] is a
 * reinstall (the Keystore keys are gone, the file stays), [broken] a Keystore that fails every call.
 */
internal class JvmKeyWrap : LocalKeyWrap {
    private val keys = mutableMapOf<String, SecretKey>()
    private val random = SecureRandom()
    var broken = false
    var wraps = 0
        private set
    var unwraps = 0
        private set

    override fun wrap(alias: String, plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        check()
        wraps++
        val key = keys.getOrPut(alias) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(associatedData)
        return iv + cipher.doFinal(plaintext)
    }

    override fun unwrap(alias: String, ciphertext: ByteArray, associatedData: ByteArray): ByteArray {
        check()
        unwraps++
        val key = keys[alias] ?: throw GeneralSecurityException("no key $alias")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext, 0, 12))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(ciphertext, 12, ciphertext.size - 12)
    }

    override fun delete(alias: String) {
        check()
        keys.remove(alias)
    }

    override fun exists(alias: String): Boolean = alias in keys

    fun loseKeys() = keys.clear()

    private fun check() {
        if (broken) throw GeneralSecurityException("Keystore unavailable")
    }
}
