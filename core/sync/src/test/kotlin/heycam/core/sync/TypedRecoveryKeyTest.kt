package heycam.core.sync

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The screens read a typed key through :core:crypto's parser (design §4.6): forgiving typing, checksum typos. */
class TypedRecoveryKeyTest {
    private val key = "0W4F BAV7 8M6F MFC7 CZKS 1V34 FMX6 9DKF"

    @Test
    fun aWholeKeyComesBackInItsGroups() {
        assertThat(TypedRecoveryKey.read(key)).isEqualTo(TypedRecoveryKey.Complete(key.split(" ")))
    }

    @Test
    fun theUsualSlipsStillRead() {
        val sloppy = "ow4f-bav7 8m6f mfc7\tczks iv34 fmx6 9dkf"
        assertThat(TypedRecoveryKey.read(sloppy)).isEqualTo(TypedRecoveryKey.Complete(key.split(" ")))
    }

    @Test
    fun partKeyCountsItsCharacters() {
        assertThat(TypedRecoveryKey.read("")).isEqualTo(TypedRecoveryKey.Partial(0))
        assertThat(TypedRecoveryKey.read("0W4F BAV7 8")).isEqualTo(TypedRecoveryKey.Partial(9))
    }

    @Test
    fun typosAreTypos() {
        assertThat(TypedRecoveryKey.read("0W4F BAV7 8M6F MFC7 CZKS 1V34 FMX6 9DKG")).isEqualTo(TypedRecoveryKey.Typo) // checksum
        assertThat(TypedRecoveryKey.read("0W4F BAV7 8U")).isEqualTo(TypedRecoveryKey.Typo) // U is not in the alphabet
        assertThat(TypedRecoveryKey.read("$key 0")).isEqualTo(TypedRecoveryKey.Typo) // one too many
        assertThat(TypedRecoveryKey.LENGTH).isEqualTo(32)
    }
}
