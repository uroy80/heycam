package heycam.feature.account

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GooglePurpose
import heycam.core.common.Clock
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.sync.BackupController
import heycam.core.sync.BackupError
import heycam.core.sync.BackupResult
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.account.FakePhoneCredentials
import heycam.core.testing.sync.FakeBackupController
import java.time.Instant
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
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

    private fun TestScope.lasting() = LastingCalls(backgroundScope, EmptyCoroutineContext)

    private fun TestScope.verifyViewModel(): VerifyEmailViewModel {
        val cooldown = VerificationCooldown(Clock { Instant.ofEpochMilli(testScheduler.currentTime) })
        return VerifyEmailViewModel(account, backup, lasting(), cooldown).also { keepAlive(it.uiState) }
    }

    private fun TestScope.reauthViewModel() =
        ReauthViewModel(account, credentials).also { it.host.attach(activity) }.also { keepAlive(it.uiState) }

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
        val vm = reauthViewModel()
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
        val vm = reauthViewModel()
        assertThat(vm.uiState.value.usesGoogle).isTrue()
        assertThat(vm.uiState.value.usesPassword).isFalse()

        credentials.googleEmail = "someone.else@gmail.com"
        vm.continueWithGoogle()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.WrongAccount("ada@gmail.com"))

        credentials.googleEmail = "Ada@Gmail.com"
        vm.done.test {
            vm.continueWithGoogle()
            awaitItem()
        }
        assertThat(credentials.requests).containsExactly(GooglePurpose.REAUTH, GooglePurpose.REAUTH)
    }

    @Test
    fun aClosedPickerStartsNothing() = runTest {
        account.signInAs("ada@gmail.com", method = SignInMethod.GOOGLE)
        val vm = reauthViewModel()
        credentials.nextGoogleResult = AuthResult.Failed(AuthError.Cancelled)
        vm.done.test {
            vm.continueWithGoogle()
            runCurrent()
            expectNoEvents()
        }
        assertThat(account.calls).doesNotContain("reauthenticateWithGoogle")
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Cancelled)
    }

    @Test
    fun reauthOfflineAndThrottledSaySo() = runTest {
        account.signInAs("ada@example.com")
        val vm = reauthViewModel()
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

    private fun TestScope.deleteViewModel() = DeleteAccountViewModel(account, backup, lasting()).also { keepAlive(it.uiState) }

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
    fun deletionFinishesEvenIfTheScreenClosesMidway() = runTest {
        account.signInAs("ada@example.com")
        val gated = GatedDelete(backup)
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { DeleteAccountViewModel(account, gated, lasting()) } }
        val vm = ViewModelProvider.create(store, factory)[DeleteAccountViewModel::class]
        vm.delete()
        runCurrent()
        assertThat(backup.calls).isEmpty() // stopped between two steps
        store.clear() // Back: the screen and its view model are gone
        gated.gate.complete(Unit)
        runCurrent()
        // The account and then this phone's keys went, as if the screen had stayed.
        assertThat(backup.calls).containsExactly("deleteAccount")
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun aDifferentEmailSignsOutEvenIfTheScreenClosesMidway() = runTest {
        account.signInAs("ada@example.com", verified = false)
        val gated = GatedDelete(backup)
        val store = ViewModelStore()
        val cooldown = VerificationCooldown(Clock { Instant.ofEpochMilli(testScheduler.currentTime) })
        val factory = viewModelFactory { initializer { VerifyEmailViewModel(account, gated, lasting(), cooldown) } }
        val vm = ViewModelProvider.create(store, factory)[VerifyEmailViewModel::class]
        vm.useDifferentEmail()
        runCurrent()
        store.clear()
        gated.gate.complete(Unit)
        runCurrent()
        assertThat(backup.calls).containsExactly("signOut(removeKey=false, removeRestoredScans=false)")
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    /** Deletion and sign-out that wait at [gate] first, as the real ones wait on the network between their steps. */
    private class GatedDelete(private val fake: FakeBackupController) : BackupController by fake {
        val gate = CompletableDeferred<Unit>()

        override suspend fun deleteAccount(): BackupResult {
            gate.await()
            return fake.deleteAccount()
        }

        override suspend fun signOut(removeKey: Boolean, removeRestoredScans: Boolean) {
            gate.await()
            fake.signOut(removeKey, removeRestoredScans)
        }
    }

    @Test
    fun reauthWithoutGoogleOnThisPhoneStartsNothing() = runTest {
        account.signInAs("ada@gmail.com", method = SignInMethod.GOOGLE)
        credentials.googleAvailable = false
        val vm = reauthViewModel()
        assertThat(vm.uiState.value.usesGoogle).isTrue()
        vm.continueWithGoogle()
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.GoogleUnavailable) // the sheet: "Couldn't sign in. Try again."
        assertThat(account.calls).doesNotContain("reauthenticateWithGoogle")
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
