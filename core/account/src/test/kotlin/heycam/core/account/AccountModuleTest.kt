package heycam.core.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.firebase.FirebaseApp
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
 * The production Hilt graph of :core:account (design §3.6): the account the build flag asks for, the same object behind
 * :core:domain's AccountSummary, and no Firebase until someone signs in.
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
    fun signedOutWithoutStartingFirebase() = runTest {
        val expected = if (BuildConfig.ACCOUNTS_ENABLED) FirebaseAccountRepository::class.java else UnavailableAccountRepository::class.java
        assertThat(repository).isInstanceOf(expected)
        assertThat(summary).isSameInstanceAs(repository)
        assertThat(repository.isAvailable).isEqualTo(BuildConfig.ACCOUNTS_ENABLED)
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        repository.signOut()
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(entitlements.read()).isNull()
        assertThat(FirebaseApp.getApps(ApplicationProvider.getApplicationContext())).isEmpty()
    }

    @Test
    fun aBuildWithoutSignInRefusesEveryCall() = runTest {
        val repository = UnavailableAccountRepository(isAvailable = false)
        val token = GoogleIdToken("token", "ada@gmail.com")
        listOf(
            repository.signInWithGoogle(token), repository.createAccount("ada@example.com", "correct horse"),
            repository.signIn("ada@example.com", "correct horse"), repository.sendVerificationEmail(), repository.reload(),
            repository.sendPasswordReset("ada@example.com"), repository.linkGoogle(token),
            repository.reauthenticateWithPassword("correct horse"), repository.reauthenticateWithGoogle(token),
            repository.deleteAccount(),
        ).forEach { assertThat(it).isEqualTo(AuthResult.Failed(AuthError.Unavailable)) }
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun googleNeedsAClientId() {
        assertThat(credentials).isInstanceOf(CredentialManagerPhoneCredentials::class.java)
        val clientId = ApplicationProvider.getApplicationContext<Context>().getString(R.string.default_web_client_id)
        assertThat(credentials.isGoogleAvailable()).isEqualTo(clientId.isNotBlank())
    }
}
