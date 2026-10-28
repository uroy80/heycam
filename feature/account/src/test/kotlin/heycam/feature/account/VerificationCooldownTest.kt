package heycam.feature.account

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.common.Clock
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** "Send again" waits 60 s after a link went out (design §4.2), counted in whole seconds. */
class VerificationCooldownTest {
    private fun TestScope.cooldown() = VerificationCooldown(Clock { Instant.ofEpochMilli(testScheduler.currentTime) })

    @Test
    fun nothingSentMeansNoWait() = runTest {
        assertThat(cooldown().secondsLeft("uid-a").first()).isEqualTo(0)
    }

    @Test
    fun countsDownOnceASecondToZero() = runTest {
        val cooldown = cooldown()
        cooldown.sent("uid-a")
        cooldown.secondsLeft("uid-a").test {
            assertThat((0..60).map { awaitItem() }).isEqualTo((60 downTo 0).toList())
            assertThat(testScheduler.currentTime).isEqualTo(60_000)
            expectNoEvents() // stays at 0 until the next email
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun theWaitBelongsToTheAccountThatAsked() = runTest {
        val cooldown = cooldown()
        cooldown.sent("uid-a")
        assertThat(cooldown.secondsLeft("uid-b").first()).isEqualTo(0)
        assertThat(cooldown.secondsLeft("uid-a").first()).isEqualTo(60)
    }

    @Test
    fun theButtonPrintsMinutesAndSeconds() {
        assertThat(cooldownText(60)).isEqualTo("1:00")
        assertThat(cooldownText(42)).isEqualTo("0:42")
        assertThat(cooldownText(5)).isEqualTo("0:05")
    }
}
