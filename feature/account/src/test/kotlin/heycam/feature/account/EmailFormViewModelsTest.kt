package heycam.feature.account

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GoogleIdToken
import heycam.core.account.PhoneCredentials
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

    private fun google(credentials: PhoneCredentials = this.credentials) = GoogleSignIn(account, credentials, googleLink)

    private fun signInViewModel() = SignInViewModel(saved, account, googleLink, google()).also { it.host.attach(activity) }

    private fun TestScope.createViewModel(
        cooldown: VerificationCooldown = cooldown(),
        credentials: PhoneCredentials = this@EmailFormViewModelsTest.credentials,
    ) = CreateAccountViewModel(saved, account, credentials, cooldown, google(credentials)).also { it.host.attach(activity) }

    @Test
    fun aVerifiedAccountSignsInAndAnUnverifiedOneGoesOnToVerify() = runTest {
        account.addPasswordAccount("ada@example.com", "correct horse battery")
        account.addPasswordAccount("bob@example.com", "correct horse battery", verified = false)
        val vm = signInViewModel()
        vm.signedIn.test {
            vm.setEmail(" ada@example.com ")
            vm.setPassword("correct horse battery")
            vm.signIn()
            assertThat(awaitItem()).isEqualTo(SignInDone(verified = true))

            vm.setEmail("bob@example.com")
            vm.signIn()
            assertThat(awaitItem()).isEqualTo(SignInDone(verified = false))
        }
        assertThat(vm.state.value.busy).isFalse()
    }

    @Test
    fun aWrongPasswordSaysSoAndSignsNothingIn() = runTest {
        account.addPasswordAccount("ada@example.com", "correct horse battery")
        val vm = signInViewModel()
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
        val vm = signInViewModel()
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse battery")
        vm.signIn()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.Offline)
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun anEmptyFormSendsNothing() = runTest {
        val vm = signInViewModel()
        vm.setEmail("ada@example.com")
        vm.signIn()
        runCurrent()
        assertThat(account.calls).isEmpty()
    }

    @Test
    fun theEmailSurvivesInSavedStateAndThePasswordNever() = runTest {
        val vm = signInViewModel()
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse battery")
        assertThat(saved.keys()).containsExactly("email")
        assertThat(signInViewModel().state.value.email).isEqualTo("ada@example.com")
        assertThat(signInViewModel().state.value.password).isEmpty()
    }

    @Test
    fun googleWaitingForThisAddressIsConnectedAfterThePassword() = runTest {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        googleLink.hold("ada@work.example", GoogleIdToken("google-token", "ada@work.example"))
        val vm = signInViewModel()
        assertThat(vm.state.value.email).isEqualTo("ada@work.example") // filled in for the user
        assertThat(vm.connecting.value).isEqualTo("ada@work.example")
        vm.signedIn.test {
            vm.setPassword("correct horse battery")
            vm.signIn()
            assertThat(awaitItem()).isEqualTo(SignInDone(verified = true))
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
        val vm = signInViewModel()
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
        val factory = viewModelFactory { initializer { signInViewModel() } }
        ViewModelProvider.create(store, factory)[SignInViewModel::class]
        store.clear()
        assertThat(googleLink.pending.value).isNull()
    }

    @Test
    fun createAccountSendsTheLinkStartsTheCooldownAndOffersToSaveThePassword() = runTest {
        val cooldown = cooldown()
        val vm = createViewModel(cooldown)
        vm.events.test {
            vm.setEmail("ada@example.com")
            vm.setPassword("correct horse battery")
            vm.create()
            assertThat(awaitItem()).isEqualTo(CreateAccountEvent.CREATED)
        }
        val created = (account.state.value as AccountState.SignedIn).account
        assertThat(created.emailVerified).isFalse()
        assertThat(account.verificationEmails).containsExactly("ada@example.com")
        assertThat(credentials.passwordsSaved).isEqualTo(1)
        assertThat(cooldown.secondsLeft(created.uid).first()).isEqualTo(60)
    }

    @Test
    fun createAccountWaitsForTenCharacters() = runTest {
        val vm = createViewModel()
        vm.setEmail("ada@example.com")
        vm.setPassword("123456789")
        assertThat(CreateAccountViewModel.canCreate(vm.state.value)).isFalse()
        vm.create()
        runCurrent()
        assertThat(account.calls).isEmpty()

        vm.setPassword("1234567890")
        assertThat(CreateAccountViewModel.canCreate(vm.state.value)).isTrue()
    }

    @Test
    fun createAccountReportsTheServersAnswers() = runTest {
        account.addGoogleAccount("ada@gmail.com")
        val vm = createViewModel()
        vm.setEmail("ada@gmail.com")
        vm.setPassword("correct horse battery")
        vm.create()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.EmailInUse)

        vm.setEmail("not an address")
        vm.create()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.InvalidEmail)

        account.online = false
        vm.setEmail("bob@example.com")
        vm.create()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.Offline)
        assertThat(account.verificationEmails).isEmpty()
        assertThat(credentials.passwordsSaved).isEqualTo(0)
    }

    @Test
    fun theSavePromptOpensOnTheActivityShowingTheScreenWhenTheAccountExists() = runTest {
        val prompted = mutableListOf<Context>()
        val recording = object : PhoneCredentials by credentials {
            override suspend fun savePassword(activity: Context, email: String, password: String): Boolean {
                prompted += activity
                return true
            }
        }
        val vm = createViewModel(credentials = recording)
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse battery")
        vm.create()
        // The phone turns while the account is being created: the old Activity goes, a new one comes.
        val turned = ContextWrapper(activity)
        vm.host.detach(activity)
        vm.host.attach(turned)
        runCurrent()
        assertThat(prompted).containsExactly(turned)
    }

    @Test
    fun withTheScreenClosedTheAccountIsCreatedWithoutAPrompt() = runTest {
        val vm = createViewModel()
        vm.setEmail("ada@example.com")
        vm.setPassword("correct horse battery")
        vm.create()
        vm.host.detach(activity)
        runCurrent()
        assertThat(account.state.value).isInstanceOf(AccountState.SignedIn::class.java)
        assertThat(credentials.passwordsSaved).isEqualTo(0)
    }

    @Test
    fun aWrongPasswordOffersGoogleForAnAddressThatSignedUpWithIt() = runTest {
        account.addGoogleAccount("ada@gmail.com")
        credentials.googleEmail = "ada@gmail.com"
        val vm = signInViewModel()
        assertThat(vm.state.value.offerGoogle).isFalse()
        vm.setEmail("ada@gmail.com")
        vm.setPassword("correct horse battery")
        vm.signIn()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.WrongCredentials)
        assertThat(vm.state.value.offerGoogle).isTrue()

        vm.signedIn.test {
            vm.continueWithGoogle()
            assertThat(awaitItem()).isEqualTo(SignInDone(verified = true, withPassword = false))
        }
        assertThat((account.state.value as AccountState.SignedIn).account.email).isEqualTo("ada@gmail.com")
    }

    @Test
    fun withoutGoogleInThisBuildAWrongPasswordOffersNothingMore() = runTest {
        credentials.googleAvailable = false
        account.addPasswordAccount("ada@example.com", "correct horse battery")
        val vm = signInViewModel()
        vm.setEmail("ada@example.com")
        vm.setPassword("wrong horse battery")
        vm.signIn()
        runCurrent()
        assertThat(vm.state.value.offerGoogle).isFalse()
    }

    @Test
    fun googleFromTheSignInScreenForAPasswordAccountFillsInItsAddress() = runTest {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        account.addPasswordAccount("bob@example.com", "correct horse battery")
        credentials.googleEmail = "ada@work.example"
        val vm = signInViewModel()
        vm.setEmail("bob@example.com")
        vm.setPassword("wrong horse battery")
        vm.signIn()
        runCurrent()
        vm.continueWithGoogle()
        runCurrent()
        assertThat(vm.state.value.email).isEqualTo("ada@work.example")
        assertThat(vm.connecting.value).isEqualTo("ada@work.example")
        assertThat(vm.state.value.error).isNull()
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun aGoogleConnectThatFailsAfterThePasswordIsReported() = runTest {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        googleLink.hold("ada@work.example", GoogleIdToken("google-token", "ada@work.example"))
        // The password works; the connect right after it does not (the connection dropped).
        val dropsTheLink = object : AccountRepository by account {
            override suspend fun linkGoogle(token: GoogleIdToken) = AuthResult.Failed(AuthError.Offline)
        }
        val vm = SignInViewModel(saved, dropsTheLink, googleLink, google())
        vm.signedIn.test {
            vm.setPassword("correct horse battery")
            vm.signIn()
            assertThat(awaitItem()).isEqualTo(SignInDone(verified = true, googleNotConnected = true))
        }
        assertThat((account.state.value as AccountState.SignedIn).account.methods).containsExactly(SignInMethod.PASSWORD)
        assertThat(googleLink.pending.value).isNull()
    }

    @Test
    fun anAddressWithAGoogleAccountOffersGoogleOnCreate() = runTest {
        account.addGoogleAccount("ada@gmail.com")
        credentials.googleEmail = "ada@gmail.com"
        val vm = createViewModel()
        vm.setEmail("ada@gmail.com")
        vm.setPassword("correct horse battery")
        vm.create()
        runCurrent()
        assertThat(vm.state.value.error).isEqualTo(AuthError.EmailInUse)
        assertThat(vm.state.value.offerGoogle).isTrue()
        vm.events.test {
            vm.continueWithGoogle()
            assertThat(awaitItem()).isEqualTo(CreateAccountEvent.SIGNED_IN_WITH_GOOGLE)
        }
        assertThat(account.calls).containsExactly("createAccount", "signInWithGoogle").inOrder()
    }

    @Test
    fun googleOnCreateForAPasswordAccountGoesOnToTheSignInScreen() = runTest {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        credentials.googleEmail = "ada@work.example"
        val vm = createViewModel()
        vm.events.test {
            vm.continueWithGoogle()
            assertThat(awaitItem()).isEqualTo(CreateAccountEvent.CONNECT_WITH_PASSWORD)
        }
        assertThat(googleLink.pending.value?.email).isEqualTo("ada@work.example")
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
