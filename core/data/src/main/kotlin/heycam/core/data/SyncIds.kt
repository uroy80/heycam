package heycam.core.data

import java.security.SecureRandom

/** Names a folder, document or page across phones (account-sync design §5.3): 32 lower-case hex, never reused. */
internal object SyncIds {
    private val random = SecureRandom()
    private val pattern = Regex("[0-9a-f]{32}")

    fun new(): String {
        val bytes = ByteArray(16).also(random::nextBytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun isSyncId(value: String): Boolean = pattern.matches(value)
}
