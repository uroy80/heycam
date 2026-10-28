package heycam.core.testing.account

import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GoogleIdToken
import heycam.core.account.GooglePurpose
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The account fakes follow the rules the screens rely on (account-sync design §4.2, §4.4, §4.5, §4.6). */
class AccountFakesTest {
    private val accounts = FakeAccountRepository()
    private fun signedIn() = (accounts.state.value as AccountState.SignedIn).account

    @Test
    fun createVerifyAndReload() = runTest {
        assertThat(accounts.createAccount("ada@example.com", "short")).isEqualTo(AuthResult.Failed(AuthError.WeakPassword))
        val created = accounts.createAccount("ada@example.com", "correct horse") as AuthResult.Done
        assertThat(created.value.emailVerified).isFalse()
        assertThat(accounts.verificationEmails).containsExactly("ada@example.com")

        assertThat((accounts.reload() as AuthResult.Done).value.emailVerified).isFalse()
        accounts.openVerificationLink("ada@example.com")
        assertThat((accounts.reload() as AuthResult.Done).value.emailVerified).isTrue()
        assertThat(signedIn().emailVerified).isTrue()

        assertThat(accounts.createAccount("ADA@example.com", "correct horse")).isEqualTo(AuthResult.Failed(AuthError.EmailInUse))
    }

    @Test
    fun everyAccountItReturnsIsAlreadyTheState() = runTest {
        // AccountRepository's contract: the screens read only `state`, so it holds the account a call returns.
        val created = (accounts.createAccount("ada@work.example", "correct horse") as AuthResult.Done).value
        assertThat(signedIn()).isEqualTo(created)
        accounts.openVerificationLink("ada@work.example")
        val reloaded = (accounts.reload() as AuthResult.Done).value
        assertThat(signedIn()).isEqualTo(reloaded)
        val linked = (accounts.linkGoogle(GoogleIdToken("token", "ada@work.example")) as AuthResult.Done).value
        assertThat(signedIn()).isEqualTo(linked)
        accounts.signOut()
        val google = (accounts.signInWithGoogle(GoogleIdToken("token", "ada@work.example")) as AuthResult.Done).value
        assertThat(signedIn()).isEqualTo(google)
    }

    @Test
    fun passwordsAndOffline() = runTest {
        accounts.addPasswordAccount("ada@example.com", "correct horse")
        assertThat(accounts.signIn("ada@example.com", "wrong horse")).isEqualTo(AuthResult.Failed(AuthError.WrongCredentials))
        accounts.online = false
        assertThat(accounts.signIn("ada@example.com", "correct horse")).isEqualTo(AuthResult.Failed(AuthError.Offline))
        assertThat(accounts.state.value).isEqualTo(AccountState.SignedOut)
        accounts.online = true
        assertThat(accounts.signIn("ada@example.com", "correct horse")).isInstanceOf(AuthResult.Done::class.java)
        assertThat(signedIn().uid).isEqualTo(FakeAccountRepository.uidOf("ada@example.com"))

        accounts.failNext = AuthError.TooManyRequests
        assertThat(accounts.reauthenticateWithPassword("correct horse")).isEqualTo(AuthResult.Failed(AuthError.TooManyRequests))
        assertThat(accounts.reauthenticateWithPassword("correct horse")).isEqualTo(AuthResult.Done(Unit))
    }

    @Test
    fun googleForAPasswordAccountLinksAfterThePassword() = runTest {
        accounts.addPasswordAccount("ada@work.example", "correct horse")
        val token = GoogleIdToken("token", "ada@work.example")
        assertThat(accounts.signInWithGoogle(token)).isEqualTo(AuthResult.Failed(AuthError.LinkWithPassword("ada@work.example")))
        accounts.signIn("ada@work.example", "correct horse")
        accounts.linkGoogle(token)
        assertThat(signedIn().methods).containsExactly(SignInMethod.PASSWORD, SignInMethod.GOOGLE)
        accounts.signOut()
        assertThat(accounts.signInWithGoogle(token)).isInstanceOf(AuthResult.Done::class.java)
    }

    @Test
    fun reauthenticationWithAnotherGoogleAccountIsRefused() = runTest {
        accounts.signInAs("ada@gmail.com", method = SignInMethod.GOOGLE)
        assertThat(accounts.reauthenticateWithGoogle(GoogleIdToken("token", "bob@gmail.com")))
            .isEqualTo(AuthResult.Failed(AuthError.WrongAccount("ada@gmail.com")))
        assertThat(accounts.reauthenticateWithGoogle(GoogleIdToken("token", "Ada@Gmail.com"))).isEqualTo(AuthResult.Done(Unit))
    }

    @Test
    fun deletionHereAndElsewhere() = runTest {
        accounts.signInAs("ada@example.com")
        accounts.deleteElsewhere("ada@example.com")
        assertThat(accounts.reload()).isEqualTo(AuthResult.Failed(AuthError.AccountGone))

        accounts.signInAs("bob@example.com")
        assertThat(accounts.deleteAccount()).isEqualTo(AuthResult.Done(Unit))
        assertThat(accounts.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(accounts.signIn("bob@example.com", "correct horse")).isEqualTo(AuthResult.Failed(AuthError.WrongCredentials))
    }

    @Test
    fun thePickerAnswersOnceAsScripted() = runTest {
        val credentials = FakePhoneCredentials()
        credentials.nextGoogleResult = AuthResult.Failed(AuthError.Cancelled)
        val context = android.content.ContextWrapper(null)
        assertThat(credentials.googleIdToken(context, GooglePurpose.SIGN_IN)).isEqualTo(AuthResult.Failed(AuthError.Cancelled))
        val token = credentials.googleIdToken(context, GooglePurpose.REAUTH) as AuthResult.Done
        assertThat(token.value.email).isEqualTo("ada@gmail.com")
        assertThat(credentials.requests).containsExactly(GooglePurpose.SIGN_IN, GooglePurpose.REAUTH).inOrder()
    }
}
