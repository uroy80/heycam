package heycam.buildlogic

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class FirebaseEnvTest {
    @Test
    fun releaseUsesTheRealProjectUnlessAskedOtherwise() {
        assertThat(FirebaseEnv.of(null)).isEqualTo(FirebaseEnv.PROD)
        assertThat(FirebaseEnv.of("prod")).isEqualTo(FirebaseEnv.PROD)
        assertThat(FirebaseEnv.of(" Dev ")).isEqualTo(FirebaseEnv.DEV)
        assertThrows(IllegalArgumentException::class.java) { FirebaseEnv.of("staging") }
    }
}
