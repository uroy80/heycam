package heycam.buildlogic

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class AccountFlagsTest {
    @Test
    fun unsetMeansOnInDebugAndOffInRelease() {
        assertThat(AccountFlags.of(null, null, "debug")).isEqualTo(AccountFlags(accounts = true, backup = true))
        assertThat(AccountFlags.of(null, null, "release")).isEqualTo(AccountFlags(accounts = false, backup = false))
    }

    @Test
    fun gateABuildSignsInWithoutBackup() {
        assertThat(AccountFlags.of("true", "false", "release")).isEqualTo(AccountFlags(accounts = true, backup = false))
        assertThat(AccountFlags.of("TRUE", " false ", "release")).isEqualTo(AccountFlags(accounts = true, backup = false))
        assertThat(AccountFlags.of("true", "true", "release")).isEqualTo(AccountFlags(accounts = true, backup = true))
    }

    @Test
    fun noSignInMeansNoBackup() {
        assertThat(AccountFlags.of("false", null, "debug")).isEqualTo(AccountFlags(accounts = false, backup = false))
        val error = assertThrows(IllegalArgumentException::class.java) { AccountFlags.of(null, "true", "release") }
        assertThat(error).hasMessageThat().contains("heycam.accountsEnabled=true")
    }

    @Test
    fun typosFailTheBuild() {
        val error = assertThrows(IllegalArgumentException::class.java) { AccountFlags.of("yes", null, "debug") }
        assertThat(error).hasMessageThat().isEqualTo("heycam.accountsEnabled must be true or false, got 'yes'")
        assertThrows(IllegalArgumentException::class.java) { AccountFlags.of(null, "", "release") }
    }
}
