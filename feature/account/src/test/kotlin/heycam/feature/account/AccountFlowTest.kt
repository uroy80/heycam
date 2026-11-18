package heycam.feature.account

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import heycam.core.account.AuthError
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.sync.BackupError
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.account.FakePhoneCredentials
import heycam.core.testing.sync.FakeBackupController
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The account flows end to end through the real graph (routes, navigator, Hilt view models) over the fakes of
 * :core:testing: create and verify, sign in, Google for a password account, sign-out, and deletion behind
 * "Confirm it's you" (design §4.2–§4.6, §8.1).
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h891dp")
class AccountFlowTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val host = RegisterActivity(HiltTestActivity::class.java)
    @get:Rule(order = 2) val rule = createAndroidComposeRule<HiltTestActivity>()

    @Inject lateinit var account: FakeAccountRepository
    @Inject lateinit var credentials: FakePhoneCredentials
    @Inject lateinit var backup: FakeBackupController

    @Before
    fun inject() = hilt.inject()

    private fun show() = rule.setContent {
        val nav = rememberNavController()
        HeycamTheme(ThemeMode.DayPaper) { NavHost(nav, startDestination = AccountRoute) { accountGraph(nav) } }
    }

    private fun heading(text: String) = rule.onNode(isHeading() and hasText(text))
    private fun button(label: String) = rule.onNode(hasText(label) and hasClickAction() and !hasAnyAncestor(isDialog()))
    private fun inDialog(label: String) = rule.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog()))
    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasText(label))

    @Test
    fun createVerifyAndSignOut() {
        show()
        button("Create account").performClick()
        heading("Create account").assertExists()
        field("Email").performTextInput("ada@example.com")
        field("Password").performTextInput("correct horse battery")
        button("Create account").performClick()

        heading("Check your inbox").assertExists()
        rule.onNodeWithText("We sent a link to ada@example.com.").assertExists()
        rule.onNode(hasText("Send again in", substring = true)).assertExists() // the link just went out
        assertThat(account.verificationEmails).containsExactly("ada@example.com")
        assertThat(credentials.passwordsSaved).isEqualTo(1)

        button("I've verified").performClick()
        rule.onNodeWithText("Not verified yet. Open the link, then try again.").assertExists()
        account.openVerificationLink("ada@example.com")
        button("I've verified").performClick()

        heading("Account").assertExists()
        rule.onNodeWithText("Signed in as").assertExists()
        rule.onNodeWithText("ada@example.com").assertExists()
        rule.onNodeWithText("Email not verified.").assertDoesNotExist()

        button("Sign out").performClick()
        heading("Sign out?").assertExists()
        inDialog("Sign out").performClick()
        heading("Back up your scans.").assertExists()
        assertThat(backup.calls).contains("signOut(removeKey=false, removeRestoredScans=false)")
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun anUnverifiedSignInGoesOnToVerify() {
        account.addPasswordAccount("ada@example.com", "correct horse battery", verified = false)
        show()
        button("Sign in with email").performClick()
        field("Email").performTextInput("ada@example.com")
        field("Password").performTextInput("correct horse battery")
        button("Sign in").performClick()
        heading("Check your inbox").assertExists()

        button("Use a different email").performClick()
        heading("Back up your scans.").assertExists()
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun forgotPasswordAlwaysSaysTheSame() {
        show()
        button("Sign in with email").performClick()
        button("Forgot password?").performClick()
        heading("Reset password").assertExists()
        field("Email").performTextInput("nobody@example.com")
        button("Send link").performClick()
        rule.onNodeWithText("If there's an account, a link is on its way.").assertExists()
        assertThat(account.resetEmails).containsExactly("nobody@example.com")
        button("Back to sign in").performClick()
        heading("Sign in").assertExists()
    }

    @Test
    fun googleForAPasswordAccountConnectsAfterThePassword() {
        account.addPasswordAccount("ada@work.example", "correct horse battery")
        credentials.googleEmail = "ada@work.example"
        show()
        button("Continue with Google").performClick()
        heading("Sign in").assertExists()
        rule.onNodeWithText("Sign in with your password to connect Google.").assertExists()
        rule.onNode(hasSetTextAction() and hasText("ada@work.example")).assertExists() // the address is filled in
        field("Password").performTextInput("correct horse battery")
        button("Sign in").performClick()

        rule.onNodeWithText("Signed in as").assertExists()
        val signedIn = (account.state.value as AccountState.SignedIn).account
        assertThat(signedIn.methods).containsExactly(SignInMethod.PASSWORD, SignInMethod.GOOGLE)
    }

    @Test
    fun anAddressThatSignedUpWithGoogleGetsGoogleOnCreate() {
        account.addGoogleAccount("ada@gmail.com")
        credentials.googleEmail = "ada@gmail.com"
        show()
        button("Create account").performClick()
        field("Email").performTextInput("ada@gmail.com")
        field("Password").performTextInput("correct horse battery")
        button("Create account").performClick()
        rule.onNodeWithText("This email has an account. Sign in instead.").assertExists()
        button("Continue with Google").performClick()

        heading("Account").assertExists()
        rule.onNodeWithText("Signed in as").assertExists()
        rule.onNodeWithText("ada@gmail.com").assertExists()
        assertThat(credentials.passwordsSaved).isEqualTo(0)
    }

    @Test
    fun aWrongPasswordForAGoogleAccountOffersGoogle() {
        account.addGoogleAccount("ada@gmail.com")
        credentials.googleEmail = "ada@gmail.com"
        show()
        button("Sign in with email").performClick()
        field("Email").performTextInput("ada@gmail.com")
        field("Password").performTextInput("correct horse battery")
        button("Sign in").performClick()
        button("Continue with Google").performScrollTo().performClick()

        rule.onNodeWithText("Signed in as").assertExists()
        assertThat((account.state.value as AccountState.SignedIn).account.methods).containsExactly(SignInMethod.GOOGLE)
    }

    @Test
    fun deletionWaitsForConfirmItsYou() {
        account.signInAs("ada@example.com") // password "correct horse"
        show()
        button("Delete account").performScrollTo().performClick()
        heading("Delete account").assertExists()
        rule.onNodeWithText("Deletes your account and its backup.").assertExists()
        button("Delete account").performClick()

        heading("Confirm it's you").assertExists()
        field("Password").performTextInput("not it")
        inDialog("Continue").performClick()
        rule.onNodeWithText("Password is wrong. Try again.").assertExists()
        assertThat(backup.calls).doesNotContain("deleteAccount")

        field("Password").performTextReplacement("correct horse")
        rule.mainClock.autoAdvance = false
        inDialog("Continue").performClick()
        // The notice shows on the account page once the deletion is done; it then goes after a few seconds.
        rule.mainClock.advanceTimeUntil(timeoutMillis = 3_000) {
            rule.onAllNodesWithText("Account deleted.").fetchSemanticsNodes().isNotEmpty()
        }
        rule.mainClock.autoAdvance = true
        heading("Back up your scans.").assertExists()
        assertThat(backup.calls).contains("deleteAccount")
        assertThat(account.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun cancellingConfirmItsYouDeletesNothing() {
        account.signInAs("ada@example.com")
        show()
        button("Delete account").performScrollTo().performClick()
        button("Delete account").performClick()
        heading("Confirm it's you").assertExists()
        inDialog("Cancel").performClick()

        heading("Delete account").assertExists()
        rule.onNode(isHeading() and hasText("Confirm it's you")).assertDoesNotExist()
        assertThat(backup.calls).doesNotContain("deleteAccount")
        assertThat(account.state.value).isInstanceOf(AccountState.SignedIn::class.java)
    }

    @Test
    fun aStaleSignInIsConfirmedAgainBeforeDeleting() {
        account.signInAs("ada@example.com")
        show()
        button("Delete account").performScrollTo().performClick()
        button("Delete account").performClick()
        field("Password").performTextInput("correct horse")
        backup.failNext = BackupError.Auth(AuthError.RecentLoginRequired) // the deletion's answer, not the sign-in's
        inDialog("Continue").performClick()

        // The server wanted a fresher sign-in: the sheet comes back instead of an error.
        heading("Confirm it's you").assertExists()
        field("Password").performTextInput("correct horse")
        inDialog("Continue").performClick()
        heading("Back up your scans.").assertExists()
        assertThat(backup.calls.count { it == "deleteAccount" }).isEqualTo(2)
    }
}
