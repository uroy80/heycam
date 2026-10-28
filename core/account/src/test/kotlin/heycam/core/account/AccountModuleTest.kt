package heycam.core.account

import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.AccountSummary
import javax.inject.Inject
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The production Hilt graph of :core:account (design §3.6) before Firebase: one signed-out account that cannot sign
 * in, shown only where the build flag says so, and the same object behind :core:domain's AccountSummary.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class AccountModuleTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var repository: AccountRepository
    @Inject lateinit var summary: AccountSummary
    @Inject lateinit var credentials: PhoneCredentials
    @Inject lateinit var entitlements: EntitlementRepository

    @Before fun inject() = hilt.inject()

    @Test
    fun signedOutAndUnableToSignIn() = runTest {
        assertThat(repository).isInstanceOf(UnavailableAccountRepository::class.java)
        assertThat(summary).isSameInstanceAs(repository)
        assertThat(repository.isAvailable).isEqualTo(BuildConfig.ACCOUNTS_ENABLED)
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        val token = GoogleIdToken("token", "ada@gmail.com")
        listOf(
            repository.signInWithGoogle(token), repository.createAccount("ada@example.com", "correct horse"),
            repository.signIn("ada@example.com", "correct horse"), repository.sendVerificationEmail(), repository.reload(),
            repository.sendPasswordReset("ada@example.com"), repository.linkGoogle(token),
            repository.reauthenticateWithPassword("correct horse"), repository.reauthenticateWithGoogle(token),
            repository.deleteAccount(),
        ).forEach { assertThat(it).isEqualTo(AuthResult.Failed(AuthError.Unavailable)) }
        repository.signOut()
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(entitlements.read()).isNull()
    }

    @Test
    fun googleIsOffWithoutAClientId() {
        assertThat(credentials).isInstanceOf(CredentialManagerPhoneCredentials::class.java)
        assertThat(credentials.isGoogleAvailable()).isFalse()
    }
}
