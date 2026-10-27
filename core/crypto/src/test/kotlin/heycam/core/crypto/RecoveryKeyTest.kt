package heycam.core.crypto

import com.google.common.truth.Truth.assertThat
import java.security.SecureRandom
import org.junit.Test

class RecoveryKeyTest {
    /** 00 01 … 0f; text and checksum computed independently (Python hashlib and a plain Crockford encoder). */
    private val known = RecoveryKey.fromSecret(ByteArray(16) { it.toByte() })
    private val knownText = "000G40R40M30E209185GR38E1YZ4BJS6"

    @Test
    fun formatIsThirtyTwoCrockfordCharactersInEightGroupsOfFour() {
        assertThat(known.text).isEqualTo(knownText)
        assertThat(known.groups).containsExactly("000G", "40R4", "0M30", "E209", "185G", "R38E", "1YZ4", "BJS6").inOrder()
        assertThat(known.formatted()).isEqualTo("000G 40R4 0M30 E209 185G R38E 1YZ4 BJS6")
        repeat(50) {
            val text = RecoveryKey.generate().text
            assertThat(text).hasLength(32)
            assertThat(text).matches("[0-9A-HJKMNP-TV-Z]{32}")
        }
    }

    @Test
    fun theLastFourBytesAreTheChecksum() {
        // SHA-256(00..0f) starts be 45 cb 26; the last 32 bits of the 160 are those bytes.
        val all = Crockford.decode(knownText)
        assertThat(all.copyOfRange(0, 16)).isEqualTo(ByteArray(16) { it.toByte() })
        assertThat(all.copyOfRange(16, 20)).isEqualTo(byteArrayOf(0xbe.toByte(), 0x45, 0xcb.toByte(), 0x26))
        val ones = RecoveryKey.fromSecret(ByteArray(16) { 0xff.toByte() })
        assertThat(ones.text).isEqualTo("ZZZZZZZZZZZZZZZZZZZZZZZZZXDCD9CM")
    }

    @Test
    fun parseRoundTrips() {
        repeat(200) {
            val key = RecoveryKey.generate()
            assertThat(RecoveryKey.parse(key.formatted())).isEqualTo(ParsedRecoveryKey.Valid(key))
            assertThat(RecoveryKey.parse(key.text)).isEqualTo(ParsedRecoveryKey.Valid(key))
        }
    }

    @Test
    fun typingIsForgiving() {
        val expected = ParsedRecoveryKey.Valid(known)
        assertThat(RecoveryKey.parse("000g 40r4 0m30 e209 185g r38e 1yz4 bjs6")).isEqualTo(expected)
        assertThat(RecoveryKey.parse("  000G40R4 0M30-E209\t185G R38E\n1YZ4 BJS6 ")).isEqualTo(expected)
        assertThat(RecoveryKey.parse("OOOG 4OR4 OM3O E2O9 i85G R38E LYZ4 BJS6")).isEqualTo(expected) // O→0, I/L→1
        assertThat(RecoveryKey.parse("ooog 4or4 om3o e2o9 l85g r38e iyz4 bjs6")).isEqualTo(expected)
    }

    @Test
    fun aWrongChecksumIsATypo() {
        // One character off, in the key and in the checksum part.
        assertThat(RecoveryKey.parse("000H 40R4 0M30 E209 185G R38E 1YZ4 BJS6")).isEqualTo(ParsedRecoveryKey.Typo)
        assertThat(RecoveryKey.parse("000G 40R4 0M30 E209 185G R38E 1YZ4 BJS7")).isEqualTo(ParsedRecoveryKey.Typo)
        // Two neighbouring characters swapped.
        assertThat(RecoveryKey.parse("000G 4R04 0M30 E209 185G R38E 1YZ4 BJS6")).isEqualTo(ParsedRecoveryKey.Typo)
        // Every single-character substitution anywhere is caught.
        val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        for (position in knownText.indices) {
            for (c in alphabet) {
                if (c == knownText[position]) continue
                val changed = knownText.substring(0, position) + c + knownText.substring(position + 1)
                assertThat(RecoveryKey.parse(changed)).isEqualTo(ParsedRecoveryKey.Typo)
            }
        }
    }

    @Test
    fun lengthAndAlphabetAreChecked() {
        assertThat(RecoveryKey.parse("")).isEqualTo(ParsedRecoveryKey.Incomplete(0))
        assertThat(RecoveryKey.parse("000G 40R4 0M30")).isEqualTo(ParsedRecoveryKey.Incomplete(12))
        assertThat(RecoveryKey.parse(knownText.dropLast(1))).isEqualTo(ParsedRecoveryKey.Incomplete(31))
        assertThat(RecoveryKey.parse(knownText + "0")).isEqualTo(ParsedRecoveryKey.Typo)
        assertThat(RecoveryKey.parse("000U")).isEqualTo(ParsedRecoveryKey.Typo) // Crockford has no U
        assertThat(RecoveryKey.parse("000G,40R4")).isEqualTo(ParsedRecoveryKey.Typo)
        assertThat(RecoveryKey.parse("000G 40R4 0M30 E209 185G R38E 1YZ4 BJS6 é")).isEqualTo(ParsedRecoveryKey.Typo)
    }

    @Test
    fun theConfirmStepChecksTheLastGroupWithTheSameRules() {
        assertThat(known.matchesLastGroup("BJS6")).isTrue()
        assertThat(known.matchesLastGroup(" bjs6 ")).isTrue()
        assertThat(known.matchesLastGroup("BJS")).isFalse()
        assertThat(known.matchesLastGroup("1YZ4")).isFalse()
        assertThat(known.matchesLastGroup("BJS6 BJS6")).isFalse()
        val key = RecoveryKey.fromSecret(ByteArray(16) { 7 })
        val last = key.groups.last()
        assertThat(key.matchesLastGroup(last.replace('1', 'l').replace('0', 'o').lowercase())).isTrue()
    }

    @Test
    fun keysAreRandomAndNeverPrinted() {
        val random = SecureRandom()
        val keys = List(1_000) { RecoveryKey.generate(random).text }
        assertThat(keys.toSet()).hasSize(1_000)
        assertThat(known.toString()).doesNotContain("000G")
        assertThat(known).isEqualTo(RecoveryKey.fromSecret(ByteArray(16) { it.toByte() }))
        assertThat(known).isNotEqualTo(RecoveryKey.fromSecret(ByteArray(16)))
    }

    @Test
    fun blockStoreEntryRoundTripsAndRejectsJunk() {
        val backupId = "0123456789abcdef0123456789abcdef"
        val entry = SavedRecoveryKey(backupId, 3, known)
        val bytes = entry.encode()
        assertThat(bytes.size).isLessThan(4096)
        assertThat(bytes.toString(Charsets.UTF_8))
            .isEqualTo("""{"backupId":"$backupId","epoch":3,"rk":"$knownText","v":1}""")
        val back = SavedRecoveryKey.decode(bytes)!!
        assertThat(back.backupId).isEqualTo(backupId)
        assertThat(back.epoch).isEqualTo(3)
        assertThat(back.recoveryKey).isEqualTo(known)

        assertThat(SavedRecoveryKey.decode("not json".toByteArray())).isNull()
        assertThat(SavedRecoveryKey.decode("""{"backupId":"$backupId","epoch":3,"rk":"${knownText.replace('G', 'H')}","v":1}""".toByteArray())).isNull()
        assertThat(SavedRecoveryKey.decode("""{"backupId":"$backupId","epoch":3,"rk":"$knownText","v":2}""".toByteArray())).isNull()
        assertThat(SavedRecoveryKey.decode("""{"backupId":"BAD","epoch":3,"rk":"$knownText","v":1}""".toByteArray())).isNull()
        assertThat(SavedRecoveryKey.decode("""{"backupId":"$backupId","epoch":0,"rk":"$knownText","v":1}""".toByteArray())).isNull()
    }

    @Test
    fun aBlockStoreEntryOpensOnlyItsBackupAndEpoch() {
        val backupId = "0123456789abcdef0123456789abcdef"
        val entry = SavedRecoveryKey(backupId, 2, known)
        fun server(id: String, epoch: Int) = ServerKeys(id, epoch, ByteArray(0), ByteArray(0))
        assertThat(entry.opens(server(backupId, 2))).isTrue()
        assertThat(entry.opens(server(backupId, 3))).isFalse()
        assertThat(entry.opens(server("fedcba9876543210fedcba9876543210", 2))).isFalse()
    }
}
