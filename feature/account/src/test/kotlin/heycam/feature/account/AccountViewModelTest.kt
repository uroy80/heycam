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
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.account.FakePhoneCredentials
import heycam.core.testing.sync.FakeBackupController
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** AccountRoute's logic (design §4.1, §4.4–§4.6) against the account and backup fakes. */
@RunWith(RobolectricTestRunner::class)
class AccountViewModelTest {
    private val account = FakeAccountRepository()
    private val credentials = FakePhoneCredentials(googleEmail = "ada@gmail.com")
    private var backup = FakeBackupController(account = account)
    private val googleLink = GoogleLink()
    private val activity: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** The view model, with a collector that keeps its WhileSubscribed state alive and a clock on virtual time. */
    private fun TestScope.viewModel(): AccountViewModel {
        val cooldown = VerificationCooldown(Clock { Instant.ofEpochMilli(testScheduler.currentTime) })
        val vm = AccountViewModel(account, backup, credentials, googleLink, cooldown)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.uiState.collect {} }
        runCurrent()
        return vm
    }

    @Test
    fun signedOutOffersGoogleOnlyWhereThePhoneCanAsk() = runTest {
        assertThat(viewModel().uiState.value.googleAvailable).isTrue()
        credentials.googleAvailable = false
        val vm = viewModel()
        assertThat(vm.uiState.value.account).isEqualTo(AccountState.SignedOut)
        assertThat(vm.uiState.value.googleAvailable).isFalse()
    }

    @Test
    fun theSignedOutPageTalksAboutBackupOnlyInABuildWithBackup() = runTest {
        assertThat(viewModel().uiState.value.backupAvailable).isTrue()
        backup = FakeBackupController(isAvailable = false, account = account)
        assertThat(viewModel().uiState.value.backupAvailable).isFalse()
    }

    @Test
    fun googleSignsInWithTheAccountPicked() = runTest {
        val vm = viewModel()
        vm.continueWithGoogle(activity)
        runCurrent()
        assertThat(credentials.requests).containsExactly(GooglePurpose.SIGN_IN)
        val signedIn = vm.uiState.value.account as AccountState.SignedIn
        assertThat(signedIn.account.email).isEqualTo("ada@gmail.com")
        assertThat(signedIn.account.emailVerified).isTrue()
        assertThat(vm.uiState.value.busy).isFalse()
    }

    @Test
    fun aClosedPickerShowsNothingAndNeverRetries() = runTest {
        val vm = viewModel()
        credentials.nextGoogleResult = AuthResult.Failed(AuthError.Cancelled)
        vm.continueWithGoogle(activity)
        runCurrent()
        assertThat(credentials.requests).hasSize(1)
        assertThat(account.calls).isEmpty()
        assertThat(vm.uiState.value.account).isEqualTo(AccountState.SignedOut)
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Cancelled) // authErrorText prints nothing for it
    }

    @Test
    fun offlineGoogleSignInStartsNothing() = runTest {
        val vm = viewModel()
        credentials.nextGoogleResult = AuthResult.Failed(AuthError.Offline)
        vm.continueWithGoogle(activity)
        runCurrent()
        assertThat(vm.uiState.value.error).isEqualTo(AuthError.Offline)
        assertThat(account.calls).isEmpty()
    }

    @Test
    fun googleForAPasswordAccountHandsItsTokenToTheSignInScreen() = runTest {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        credentials.googleEmail = "ada@work.example"
        val vm = viewModel()
        vm.connectWithPassword.test {
            vm.continueWithGoogle(activity)
            awaitItem()
        }
        assertThat(googleLink.pending.value?.email).isEqualTo("ada@work.example")
        assertThat(vm.uiState.value.account).isEqualTo(AccountState.SignedOut)
        assertThat(vm.uiState.value.error).isNull()
        assertThat(account.calls).containsExactly("signInWithGoogle")
    }

    @Test
    fun anUnverifiedAccountSendsAgainOnlyAfterTheCooldown() = runTest {
        account.signInAs("ada@example.com", verified = false)
        val vm = viewModel()
        assertThat(vm.uiState.value.resendIn).isEqualTo(0) // nothing sent from this process yet

        vm.sendAgain()
        runCurrent()
        assertThat(account.verificationEmails).containsExactly("ada@example.com")
        assertThat(vm.uiState.value.resendIn).isEqualTo(60)

        advanceTimeBy(18_000)
        runCurrent()
        assertThat(vm.uiState.value.resendIn).isEqualTo(42)
        vm.sendAgain()
        runCurrent()
        assertThat(account.verificationEmails).hasSize(1)

        advanceTimeBy(42_000)
        runCurrent()
        assertThat(vm.uiState.value.resendIn).isEqualTo(0)
        vm.sendAgain()
        runCurrent()
        assertThat(account.verificationEmails).hasSize(2)
    }

    @Test
    fun iveVerifiedSaysWhenTheLinkIsNotOpenedYet() = runTest {
        account.signInAs("ada@example.com", verified = false)
        val vm = viewModel()
        vm.checkVerified()
        runCurrent()
        assertThat(vm.uiState.value.notVerifiedYet).isTrue()

        account.openVerificationLink("ada@example.com")
        vm.checkVerified()
        runCurrent()
        assertThat(vm.uiState.value.notVerifiedYet).isFalse()
        assertThat((vm.uiState.value.account as AccountState.SignedIn).account.emailVerified).isTrue()
    }

    @Test
    fun signOutWarnsAboutChangesNotBackedUpAndPassesBothChoices() = runTest {
        account.signInAs("ada@example.com")
        backup.unsynced = 3
        val vm = viewModel()
        vm.askSignOut()
        runCurrent()
        assertThat(vm.uiState.value.signOut).isEqualTo(SignOutPrompt(unsyncedChanges = 3))

        vm.signOut(removeKey = true, removeRestoredScans = false)
        runCurrent()
        assertThat(backup.calls).contains("signOut(removeKey=true, removeRestoredScans=false)")
        assertThat(account.calls).contains("signOut")
        assertThat(vm.uiState.value.account).isEqualTo(AccountState.SignedOut)
        assertThat(vm.uiState.value.signOut).isNull()
    }

    @Test
    fun withoutBackupSignOutHasNoChoicesToPass() = runTest {
        backup = FakeBackupController(isAvailable = false, account = account)
        account.signInAs("ada@example.com")
        val vm = viewModel()
        vm.askSignOut()
        runCurrent()
        vm.signOut(removeKey = true, removeRestoredScans = true)
        runCurrent()
        assertThat(backup.calls).contains("signOut(removeKey=false, removeRestoredScans=false)")
        assertThat(vm.uiState.value.account).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun cancellingSignOutKeepsTheAccount() = runTest {
        account.signInAs("ada@example.com")
        val vm = viewModel()
        vm.askSignOut()
        runCurrent()
        vm.dismissSignOut()
        runCurrent()
        assertThat(vm.uiState.value.signOut).isNull()
        assertThat(backup.calls).containsExactly("unsyncedChanges")
        assertThat(vm.uiState.value.account).isInstanceOf(AccountState.SignedIn::class.java)
    }

    @Test
    fun oneCallAtATime() = runTest {
        val vm = viewModel()
        vm.continueWithGoogle(activity)
        vm.continueWithGoogle(activity) // a double tap before the first call ran
        runCurrent()
        assertThat(credentials.requests).hasSize(1)
    }
}
