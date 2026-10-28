package heycam.feature.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GooglePurpose
import heycam.core.common.Clock
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.sync.BackupError
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.account.FakePhoneCredentials
import heycam.core.testing.sync.FakeBackupController
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Verify email, re-authentication and account deletion (design §4.2, §4.5, §4.6, §8.1) against the fakes. */
@RunWith(RobolectricTestRunner::class)
class AccountActionViewModelsTest {
    private val account = FakeAccountRepository()
    private val credentials = FakePhoneCredentials(googleEmail = "ada@gmail.com")
    private var backup = FakeBackupController(account = account)
    private val activity: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.keepAlive(vararg flows: kotlinx.coroutines.flow.Flow<*>) {
        flows.forEach { flow -> backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { flow.collect {} } }
        runCurrent()
    }

    private fun TestScope.verifyViewModel(): VerifyEmailViewModel {
        val cooldown = VerificationCooldown(Clock { Instant.ofEpochMilli(testScheduler.currentTime) })
        return VerifyEmailViewModel(account, backup, cooldown).also { keepAlive(it.uiState) }
    }

    @Test
    fun verifyShowsTheAddressAndGoesOnOnceTheLinkIsOpened() = runTest {
        account.signInAs("ada@example.com", verified = false)
        val vm = verifyViewModel()
        assertThat(vm.uiState.value.email).isEqualTo("ada@example.com")
        vm.events.test {
            vm.checkVerified()
            runCurrent()
            assertThat(vm.uiState.value.notVerifiedYet).isTrue()
            expectNoEvents()

            account.openVerificationLink("ada@example.com")
            vm.checkVerified()
            assertThat(awaitItem()).isEqualTo(VerifyEmailEvent.VERIFIED)
        }
        assertThat(vm.uiState.value.notVerifiedYet).isFalse()
    }

    @Test
    fun verifyCanSendAgainOncePerCooldown() = runTest {
        account.signInAs("ada@example.com", verified = false)
        val vm = verifyViewModel()
        vm.sendAgain()
        runCurrent()
        vm.sendAgain()
        runCurrent()
        assertThat(account.verificationEmails).hasSize(1)
        assertThat(vm.uiState.value.resendIn).isEqualTo(60)
    }

    @Test
    fun verifyOfflineSaysSo() = runTest {
        account.signInAs("ada@example.com", verified = false)
        account.online = false
        val vm = verifyViewModel()
        vm.checkVerified()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Offline)
        vm.sendAgain()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Offline)
        assertThat(vm.uiState.value.resendIn).isEqualTo(0) // nothing went out, so no wait
    }

    @Test
    fun aDifferentEmailSignsThisOneOut() = runTest {
        account.signInAs("ada@example.com", verified = false)
        val vm = verifyViewModel()
        vm.events.test {
            vm.useDifferentEmail()
            assertThat(awaitItem()).isEqualTo(VerifyEmailEvent.SIGNED_OUT)
        }
        assertThat(backup.calls).containsExactly("signOut(removeKey=false, removeRestoredScans=false)")
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun reauthAsksAPasswordAccountForItsPassword() = runTest {
        account.signInAs("ada@example.com")
        val vm = ReauthViewModel(account, credentials).also { keepAlive(it.uiState) }
        assertThat(vm.uiState.value.email).isEqualTo("ada@example.com")
        assertThat(vm.uiState.value.usesPassword).isTrue()
        assertThat(vm.uiState.value.usesGoogle).isFalse()
        vm.done.test {
            vm.setPassword("not it")
            vm.continueWithPassword()
            runCurrent()
            assertThat(vm.uiState.value.error).isEqualTo(AuthError.WrongCredentials)
            expectNoEvents()

            vm.setPassword("correct horse")
            vm.continueWithPassword()
            awaitItem()
        }
    }

    @Test
    fun reauthWithGoogleNeedsTheSameAccount() = runTest {
        account.signInAs("ada@gmail.com", method = SignInMethod.GOOGLE)
        val vm = ReauthViewModel(account, credentials).also { keepAlive(it.uiState) }
        assertThat(vm.uiState.value.usesGoogle).isTrue()
        assertThat(vm.uiState.value.usesPassword).isFalse()

        credentials.googleEmail = "someone.else@gmail.com"
        vm.continueWithGoogle(activity)
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.WrongAccount("ada@gmail.com"))

        credentials.googleEmail = "Ada@Gmail.com"
        vm.done.test {
            vm.continueWithGoogle(activity)
            awaitItem()
        }
        assertThat(credentials.requests).containsExactly(GooglePurpose.REAUTH, GooglePurpose.REAUTH)
    }

    @Test
    fun aClosedPickerStartsNothing() = runTest {
        account.signInAs("ada@gmail.com", method = SignInMethod.GOOGLE)
        val vm = ReauthViewModel(account, credentials).also { keepAlive(it.uiState) }
        credentials.nextGoogleResult = AuthResult.Failed(AuthError.Cancelled)
        vm.done.test {
            vm.continueWithGoogle(activity)
            runCurrent()
            expectNoEvents()
        }
        assertThat(account.calls).doesNotContain("reauthenticateWithGoogle")
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Cancelled)
    }

    @Test
    fun reauthOfflineAndThrottledSaySo() = runTest {
        account.signInAs("ada@example.com")
        val vm = ReauthViewModel(account, credentials).also { keepAlive(it.uiState) }
        account.online = false
        vm.setPassword("correct horse")
        vm.continueWithPassword()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Offline)

        account.online = true
        account.failNext = AuthError.TooManyRequests
        vm.continueWithPassword()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.TooManyRequests)
    }

    private fun TestScope.deleteViewModel() = DeleteAccountViewModel(account, backup).also { keepAlive(it.uiState) }

    @Test
    fun deleteAccountDeletesItThroughBackup() = runTest {
        account.signInAs("ada@example.com")
        val vm = deleteViewModel()
        assertThat(vm.uiState.value.email).isEqualTo("ada@example.com")
        vm.events.test {
            vm.delete()
            assertThat(awaitItem()).isEqualTo(DeleteAccountEvent.DELETED)
        }
        assertThat(backup.calls).containsExactly("deleteAccount")
        assertThat(account.calls).contains("deleteAccount")
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun deleteAccountWorksInABuildWithoutBackup() = runTest {
        backup = FakeBackupController(isAvailable = false, account = account)
        account.signInAs("ada@example.com")
        val vm = deleteViewModel()
        assertThat(vm.uiState.value.backupAvailable).isFalse()
        vm.events.test {
            vm.delete()
            assertThat(awaitItem()).isEqualTo(DeleteAccountEvent.DELETED)
        }
    }

    @Test
    fun aStaleSignInAsksToConfirmAgain() = runTest {
        account.signInAs("ada@example.com")
        account.failNext = AuthError.RecentLoginRequired
        val vm = deleteViewModel()
        vm.events.test {
            vm.delete()
            assertThat(awaitItem()).isEqualTo(DeleteAccountEvent.REAUTHENTICATE)
        }
        assertThat(vm.uiState.value.error).isNull()
        assertThat(account.state.value).isInstanceOf(AccountState.SignedIn::class.java)
    }

    @Test
    fun aFailedDeleteKeepsEverything() = runTest {
        account.signInAs("ada@example.com")
        val vm = deleteViewModel()

        account.online = false
        vm.delete()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(BackupError.Auth(AuthError.Offline))

        account.online = true
        backup.failNext = BackupError.Failed
        vm.delete()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(BackupError.Failed)
        assertThat(account.state.value).isInstanceOf(AccountState.SignedIn::class.java)
        assertThat(vm.uiState.value.busy).isFalse()
    }
}
