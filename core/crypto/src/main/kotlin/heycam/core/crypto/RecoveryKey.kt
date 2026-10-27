package heycam.core.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The recovery key (account-sync design §6.1): 16 random bytes that open the backup on a new phone. It is shown with a
 * checksum, the first 4 bytes of their SHA-256, as 160 bits = 32 Crockford Base32 characters in 8 groups of 4.
 * heycam never stores it, except in Block Store where that is end-to-end encrypted ([SavedRecoveryKey]).
 *
 * Typing is forgiving ([parse]): any case, spaces and hyphens anywhere, and I or L for 1, O for 0 (Crockford's own
 * rules). The checksum catches the typos that remain before anything is decrypted.
 */
class RecoveryKey private constructor(private val secret: ByteArray) {
    /** The 32 characters without separators. */
    val text: String get() = Crockford.encode(secret + checksum(secret))

    /** 8 groups of 4, as shown on the recovery-key screen and in the copied or saved text. */
    val groups: List<String> get() = text.chunked(GROUP)

    /** "ABCD EFGH …", the groups joined by spaces. */
    fun formatted(): String = groups.joinToString(" ")

    /** The confirm step on the recovery-key screen: does [typed] match the last group (with the same typo rules)? */
    fun matchesLastGroup(typed: String): Boolean = Crockford.normalize(typed) == groups.last()

    /** The key material; HKDF input for the KEK. */
    internal fun secretBytes(): ByteArray = secret.copyOf()

    override fun equals(other: Any?): Boolean = other is RecoveryKey && MessageDigest.isEqual(secret, other.secret)

    override fun hashCode(): Int = secret.contentHashCode()

    /** Never the key itself: it must not reach a log (PLAN P3). */
    override fun toString(): String = "RecoveryKey(…)"

    companion object {
        const val SECRET_BYTES = 16
        const val CHECKSUM_BYTES = 4
        const val LENGTH = (SECRET_BYTES + CHECKSUM_BYTES) * 8 / 5
        const val GROUP = 4

        fun generate(random: SecureRandom = SecureRandom()): RecoveryKey =
            RecoveryKey(ByteArray(SECRET_BYTES).also(random::nextBytes))

        /** Reads what the user typed or pasted, or a saved key. */
        fun parse(input: String): ParsedRecoveryKey {
            val symbols = Crockford.normalize(input) ?: return ParsedRecoveryKey.Typo
            if (symbols.length < LENGTH) return ParsedRecoveryKey.Incomplete(symbols.length)
            if (symbols.length > LENGTH) return ParsedRecoveryKey.Typo
            val bytes = Crockford.decode(symbols)
            val secret = bytes.copyOfRange(0, SECRET_BYTES)
            val sum = bytes.copyOfRange(SECRET_BYTES, bytes.size)
            return if (sum.contentEquals(checksum(secret))) ParsedRecoveryKey.Valid(RecoveryKey(secret)) else ParsedRecoveryKey.Typo
        }

        internal fun fromSecret(secret: ByteArray): RecoveryKey {
            require(secret.size == SECRET_BYTES) { "a recovery key has $SECRET_BYTES bytes" }
            return RecoveryKey(secret.copyOf())
        }

        private fun checksum(secret: ByteArray): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(secret).copyOf(CHECKSUM_BYTES)
    }
}

sealed interface ParsedRecoveryKey {
    data class Valid(val key: RecoveryKey) : ParsedRecoveryKey

    /** Fewer than 32 characters so far, all of them valid: keep typing. */
    data class Incomplete(val characters: Int) : ParsedRecoveryKey

    /** A character that is not in the alphabet, too many characters, or a checksum that does not match. */
    data object Typo : ParsedRecoveryKey
}

/**
 * The Block Store entry (design §6.1): the recovery key with the backup and epoch it opens. A restored phone uses it
 * only when both still match `keys/recovery` ([opens]); a rotation elsewhere leaves it stale.
 */
class SavedRecoveryKey(val backupId: String, val epoch: Int, val recoveryKey: RecoveryKey) {
    init {
        Ids.requireBackupId(backupId)
        require(epoch >= 1) { "epochs start at 1" }
    }

    fun opens(server: ServerKeys): Boolean = backupId == server.backupId && epoch == server.epoch

    /** UTF-8 JSON, well under Block Store's 4 KB per entry. */
    fun encode(): ByteArray = json.encodeToString(Entry.serializer(), Entry(backupId, epoch, recoveryKey.text)).toByteArray(Charsets.UTF_8)

    companion object {
        /** Null for anything that is not an entry this version wrote, including a key whose checksum fails. */
        fun decode(bytes: ByteArray): SavedRecoveryKey? = runCatching {
            val entry = json.decodeFromString(Entry.serializer(), bytes.toString(Charsets.UTF_8))
            if (entry.version != 1) return null
            val key = (RecoveryKey.parse(entry.key) as? ParsedRecoveryKey.Valid)?.key ?: return null
            SavedRecoveryKey(entry.backupId, entry.epoch, key)
        }.getOrNull()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }

    @Serializable
    private class Entry(
        val backupId: String,
        val epoch: Int,
        @SerialName("rk") val key: String,
        @SerialName("v") val version: Int = 1,
    )
}

/** Crockford Base32 (https://www.crockford.com/base32.html), without its check symbol. */
internal object Crockford {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** Upper case, no spaces or hyphens, I and L read as 1 and O as 0; null when a character is not Base32. */
    fun normalize(input: String): String? {
        val out = StringBuilder(input.length)
        for (c in input) {
            when (val upper = c.uppercaseChar()) {
                ' ', '-', '\t', '\n', '\r', ' ' -> Unit
                'I', 'L' -> out.append('1')
                'O' -> out.append('0')
                else -> if (upper in ALPHABET) out.append(upper) else return null
            }
        }
        return out.toString()
    }

    fun encode(bytes: ByteArray): String {
        require(bytes.size % 5 == 0) { "whole 40-bit blocks only" }
        val out = StringBuilder(bytes.size * 8 / 5)
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                out.append(ALPHABET[(buffer shr bits) and 0x1f])
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        return out.toString()
    }

    /** [symbols] must be normalized, with a length that is a multiple of 8. */
    fun decode(symbols: String): ByteArray {
        require(symbols.length % 8 == 0) { "whole 40-bit blocks only" }
        val out = ByteArray(symbols.length * 5 / 8)
        var buffer = 0
        var bits = 0
        var index = 0
        for (symbol in symbols) {
            val value = ALPHABET.indexOf(symbol)
            require(value >= 0) { "not normalized" }
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out[index++] = (buffer shr bits).toByte()
                buffer = buffer and ((1 shl bits) - 1)
            }
        }
        return out
    }
}
