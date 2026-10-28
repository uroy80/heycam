package heycam.feature.account

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.account.GoogleIdToken
import heycam.core.common.Clock
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.account.FakePhoneCredentials
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Sign in, create account and reset password (design §4.2, §4.6 offline table) against the account fake. */
@RunWith(RobolectricTestRunner::class)
class EmailFormViewModelsTest {
    private val account = FakeAccountRepository()
    private val credentials = FakePhoneCredentials()
    private val saved = SavedStateHandle()
    private val googleLink = GoogleLink()
    private val activity: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.cooldown() = VerificationCooldown(Clock { Instant.ofEpochMilli(testScheduler.currentTime) })

    @Test
    fun aVerifiedAccountSignsInAndAnUnverifiedOneGoesOnToVerify() = runTest {
        account.addPasswordAccount("ada@example.com", "correct horse battery")
        account.addPasswordAccount("bob@example.com", "correct horse battery", verified = false)
        val vm = SignInViewModel(saved, account, googleLink)
        vm.signedIn.test {
            vm.setEmail(" ada@example.com ")
            vm.setPassword("correct horse battery")
            vm.signIn()
            assertThat(awaitItem()).isTrue()

            vm.setEmail("bob@example.com")
            vm.signIn()
            assertThat(awaitItem()).isFalse()
        }
        assertThat(vm.state.value.busy).isFalse()
    }

    @Test
    fun aWrongPasswordSaysSoAndSignsNothingIn() = runTest {
        account.addPasswordAccount("ada@example.com", "correct horse battery")
        val vm = SignInViewModel(saved, account, googleLink)
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse")
        vm.signIn()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.WrongCredentials)
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)

        vm.setPassword("correct horse battery")
        assertThat(vm.state.value.error).isNull() // typing clears the line
    }

    @Test
    fun offlineSignInStoresNothing() = runTest {
        account.addPasswordAccount("ada@example.com", "correct horse battery")
        account.online = false
        val vm = SignInViewModel(saved, account, googleLink)
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse battery")
        vm.signIn()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.Offline)
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun anEmptyFormSendsNothing() = runTest {
        val vm = SignInViewModel(saved, account, googleLink)
        vm.setEmail("ada@example.com")
        vm.signIn()
        runCurrent()
        assertThat(account.calls).isEmpty()
    }

    @Test
    fun theEmailSurvivesInSavedStateAndThePasswordNever() = runTest {
        val vm = SignInViewModel(saved, account, googleLink)
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse battery")
        assertThat(saved.keys()).containsExactly("email")
        assertThat(SignInViewModel(saved, account, googleLink).state.value.email).isEqualTo("ada@example.com")
        assertThat(SignInViewModel(saved, account, googleLink).state.value.password).isEmpty()
    }

    @Test
    fun googleWaitingForThisAddressIsConnectedAfterThePassword() = runTest {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        googleLink.hold("ada@work.example", GoogleIdToken("google-token", "ada@work.example"))
        val vm = SignInViewModel(saved, account, googleLink)
        assertThat(vm.state.value.email).isEqualTo("ada@work.example") // filled in for the user
        assertThat(vm.connecting.value).isEqualTo("ada@work.example")
        vm.signedIn.test {
            vm.setPassword("correct horse battery")
            vm.signIn()
            assertThat(awaitItem()).isTrue()
        }
        val signedIn = (account.state.value as AccountState.SignedIn).account
        assertThat(signedIn.methods).containsExactly(SignInMethod.PASSWORD, SignInMethod.GOOGLE)
        assertThat(account.calls).containsExactly("signIn", "linkGoogle").inOrder()
        assertThat(googleLink.pending.value).isNull()
    }

    @Test
    fun anotherAddressSignsInWithoutConnectingGoogle() = runTest {
        account.addPasswordAccount("bob@example.com", "correct horse battery")
        googleLink.hold("ada@work.example", GoogleIdToken("google-token", "ada@work.example"))
        val vm = SignInViewModel(saved, account, googleLink)
        vm.signedIn.test {
            vm.setEmail("bob@example.com")
            vm.setPassword("correct horse battery")
            vm.signIn()
            awaitItem()
        }
        assertThat(account.calls).containsExactly("signIn")
    }

    @Test
    fun leavingTheSignInScreenDropsTheGoogleToken() = runTest {
        googleLink.hold("ada@work.example", GoogleIdToken("google-token", "ada@work.example"))
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { SignInViewModel(saved, account, googleLink) } }
        ViewModelProvider.create(store, factory)[SignInViewModel::class]
        store.clear()
        assertThat(googleLink.pending.value).isNull()
    }

    @Test
    fun createAccountSendsTheLinkStartsTheCooldownAndOffersToSaveThePassword() = runTest {
        val cooldown = cooldown()
        val vm = CreateAccountViewModel(saved, account, credentials, cooldown)
        vm.created.test {
            vm.setEmail("ada@example.com")
            vm.setPassword("correct horse battery")
            vm.create(activity)
            awaitItem()
        }
        val created = (account.state.value as AccountState.SignedIn).account
        assertThat(created.emailVerified).isFalse()
        assertThat(account.verificationEmails).containsExactly("ada@example.com")
        assertThat(credentials.passwordsSaved).isEqualTo(1)
        assertThat(cooldown.secondsLeft(created.uid).first()).isEqualTo(60)
    }

    @Test
    fun createAccountWaitsForTenCharacters() = runTest {
        val vm = CreateAccountViewModel(saved, account, credentials, cooldown())
        vm.setEmail("ada@example.com")
        vm.setPassword("123456789")
        assertThat(CreateAccountViewModel.canCreate(vm.state.value)).isFalse()
        vm.create(activity)
        runCurrent()
        assertThat(account.calls).isEmpty()

        vm.setPassword("1234567890")
        assertThat(CreateAccountViewModel.canCreate(vm.state.value)).isTrue()
    }

    @Test
    fun createAccountReportsTheServersAnswers() = runTest {
        account.addGoogleAccount("ada@gmail.com")
        val vm = CreateAccountViewModel(saved, account, credentials, cooldown())
        vm.setEmail("ada@gmail.com")
        vm.setPassword("correct horse battery")
        vm.create(activity)
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.EmailInUse)

        vm.setEmail("not an address")
        vm.create(activity)
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.InvalidEmail)

        account.online = false
        vm.setEmail("bob@example.com")
        vm.create(activity)
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.Offline)
        assertThat(account.verificationEmails).isEmpty()
        assertThat(credentials.passwordsSaved).isEqualTo(0)
    }

    @Test
    fun resetLooksTheSameForAnyAddress() = runTest {
        val vm = ResetPasswordViewModel(saved, account)
        vm.setEmail("nobody@example.com")
        vm.send()
        runCurrent()
        assertThat(vm.sent.value).isTrue()
        assertThat(vm.state.value.error).isNull()
        assertThat(account.resetEmails).containsExactly("nobody@example.com")
    }

    @Test
    fun anOfflineResetIsNotSent() = runTest {
        account.online = false
        val vm = ResetPasswordViewModel(saved, account)
        vm.setEmail("ada@example.com")
        vm.send()
        runCurrent()
        assertThat(vm.sent.value).isFalse()
        assertThat(vm.state.value.error).isEqualTo(AuthError.Offline)
    }
}
