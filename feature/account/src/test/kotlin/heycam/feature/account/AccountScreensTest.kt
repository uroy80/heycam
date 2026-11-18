package heycam.feature.account

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.sync.BackupError
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What each account screen shows, says and does (design §4.6), with TalkBack's roles and states. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class AccountScreensTest {
    @get:Rule val rule = createComposeRule()

    private val calls = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val noInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp)

    private fun show(content: @Composable () -> Unit) = rule.setContent {
        val browser = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        CompositionLocalProvider(LocalUriHandler provides browser) { HeycamTheme(ThemeMode.DayPaper, content) }
    }

    private val actions = AccountActions(
        onBack = { calls += "back" },
        onGoogle = { calls += "google" },
        onSignInWithEmail = { calls += "signInWithEmail" },
        onCreateAccount = { calls += "create" },
        onCheckVerified = { calls += "checkVerified" },
        onSendAgain = { calls += "sendAgain" },
        onSignOut = { calls += "signOut" },
        onConfirmSignOut = { key, scans -> calls += "confirmSignOut(key=$key, scans=$scans)" },
        onDismissSignOut = { calls += "dismissSignOut" },
        onDeleteAccount = { calls += "delete" },
    )

    private fun account(state: AccountUiState) = show { AccountScreen(state, actions, SnackbarHostState(), noInsets) }

    private fun signedIn(email: String = "ada@example.com", verified: Boolean = true) =
        AccountState.SignedIn(Account("uid-ada", email, verified, setOf(SignInMethod.PASSWORD)))

    private fun button(label: String) = rule.onNode(hasText(label) and hasClickAction())
    private fun field(label: String) = rule.onNode(hasSetTextAction() and hasText(label))
    private fun inDialog(label: String) = rule.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog()))
    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)
    private fun hasError(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.Error, text)

    /**
     * Autofill types compare by their Android hints ("username", "emailAddress", …), not by identity; Compose keeps the
     * accessor internal, so the test reads it by name.
     */
    private fun hasAutofill(type: ContentType) = SemanticsMatcher("autofill ${type.hints()}") { node ->
        node.config.getOrNull(SemanticsProperties.ContentType)?.hints() == type.hints()
    }

    private fun ContentType.hints(): Set<*> =
        javaClass.getMethod("getAndroidAutofillHints").apply { isAccessible = true }.invoke(this) as Set<*>

    @Test
    fun signedOutIsAFrontPageWithGoogleEmailAndTheTermsFirst() {
        account(AccountUiState(account = AccountState.SignedOut, googleAvailable = true, backupAvailable = true))
        rule.onNode(isHeading() and hasText("Back up your scans.")).assertIsDisplayed()
        rule.onNodeWithText("Optional", ignoreCase = true).assertDoesNotExist() // no reassurance kicker
        rule.onNodeWithText("other phones", substring = true).assertDoesNotExist() // the headline is the one line
        button("Continue with Google").assert(hasRole(Role.Button)).performClick()
        button("Sign in with email").performClick()
        button("Create account").performClick()
        assertThat(calls).containsExactly("google", "signInWithEmail", "create").inOrder()

        val note = rule.onNodeWithText("By continuing, you agree to the Terms and Privacy policy.").performScrollTo()
        note.performFirstLinkClick { (it.item as? LinkAnnotation.Url)?.url == TERMS_URL }
        note.performFirstLinkClick { (it.item as? LinkAnnotation.Url)?.url == PRIVACY_URL }
        assertThat(opened).containsExactly("https://heycam.edgr.in/terms/", "https://heycam.edgr.in/privacy/").inOrder()
    }

    @Test
    fun withoutBackupTheFrontPageMakesNoBackupPromise() {
        account(AccountUiState(account = AccountState.SignedOut, googleAvailable = false, backupAvailable = false))
        rule.onNode(isHeading() and hasText("Sign in to heycam.")).assertIsDisplayed()
        rule.onNodeWithText("Back up your scans.").assertDoesNotExist()
        rule.onNodeWithText("Continue with Google").assertDoesNotExist()
        rule.onNodeWithText("By continuing, you agree to the Terms and Privacy policy.").assertExists()
    }

    @Test
    fun errorsAreOneLineAndACancelledPickerIsNone() {
        account(AccountUiState(account = AccountState.SignedOut, error = AuthError.Offline))
        rule.onNodeWithText("No connection. Try again when you're online.").assertIsDisplayed()
    }

    @Test
    fun aCancelledPickerPrintsNothing() {
        account(AccountUiState(account = AccountState.SignedOut, error = AuthError.Cancelled))
        rule.onNode(hasText("Try again", substring = true)).assertDoesNotExist()
    }

    @Test
    fun whileBusyNothingCanBeTappedTwice() {
        account(AccountUiState(account = AccountState.SignedOut, googleAvailable = true, busy = true))
        button("Continue with Google").assertIsNotEnabled()
        button("Sign in with email").assertIsNotEnabled()
        button("Create account").assertIsNotEnabled()
    }

    @Test
    fun anUnverifiedAddressComesWithItsTwoActions() {
        account(AccountUiState(account = signedIn(verified = false), resendIn = 42, notVerifiedYet = true))
        rule.onNodeWithText("Email not verified.").assertIsDisplayed()
        button("Send again in 0:42").assertIsNotEnabled()
        rule.onNodeWithText("Not verified yet. Open the link, then try again.").assertIsDisplayed()
        button("I've verified").performClick()
        rule.onNodeWithText("ada@example.com").assertIsDisplayed()
        assertThat(calls).containsExactly("checkVerified")
    }

    @Test
    fun backupWaitsForAVerifiedAddress() {
        var state by mutableStateOf(AccountUiState(account = signedIn(verified = false), backupAvailable = true))
        val backup = BackupUiState(visible = true)
        show { AccountScreen(state, actions, SnackbarHostState(), noInsets, backup = backup) }
        rule.onNodeWithText("Email not verified.").assertIsDisplayed()
        rule.onNodeWithText("Backup").assertDoesNotExist()
        rule.onNodeWithText("Delete backup").assertDoesNotExist()
        state = state.copy(account = signedIn(verified = true))
        rule.onNodeWithText("Backup").assertIsDisplayed()
        rule.onNodeWithText("Delete backup").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun signedOutFailuresSayTheSignInFailed() {
        var state by mutableStateOf(AccountUiState(account = AccountState.SignedOut, error = AuthError.Failed))
        account(state)
        rule.onNodeWithText("Couldn't sign in. Try again.").assertIsDisplayed()
    }

    @Test
    fun sendAgainWorksOnceTheWaitIsOver() {
        account(AccountUiState(account = signedIn(verified = false), resendIn = 0))
        button("Send again").assertIsEnabled().performClick()
        assertThat(calls).containsExactly("sendAgain")
    }

    @Test
    fun signedInShowsTheAddressSignOutAndDelete() {
        account(AccountUiState(account = signedIn()))
        rule.onNodeWithText("Signed in as").assertIsDisplayed()
        rule.onNodeWithText("ada@example.com").assertIsDisplayed()
        rule.onNodeWithText("Email not verified.").assertDoesNotExist()
        button("Sign out").performClick()
        button("Delete account").performScrollTo().performClick()
        assertThat(calls).containsExactly("signOut", "delete").inOrder()
    }

    @Test
    fun signOutWarnsAndOffersBothBackupChoicesOff() {
        account(AccountUiState(account = signedIn(), backupAvailable = true, signOut = SignOutPrompt(unsyncedChanges = 3)))
        rule.onNode(isHeading() and hasText("Sign out?")).assertIsDisplayed()
        rule.onNodeWithText("3 changes aren't backed up yet.").assertIsDisplayed()
        val key = rule.onNode(hasText("Remove the backup key from this phone") and hasRole(Role.Checkbox)).assertIsOff()
        rule.onNode(hasText("Remove scans restored from backup") and hasRole(Role.Checkbox)).assertIsOff()
        key.performClick()
        inDialog("Sign out").performClick()
        assertThat(calls).containsExactly("confirmSignOut(key=true, scans=false)")
    }

    @Test
    fun withoutBackupSignOutJustAsks() {
        account(AccountUiState(account = signedIn(), backupAvailable = false, signOut = SignOutPrompt(unsyncedChanges = 0)))
        rule.onNode(isHeading() and hasText("Sign out?")).assertIsDisplayed()
        rule.onNode(hasRole(Role.Checkbox)).assertDoesNotExist()
        rule.onNode(hasText("backed up", substring = true)).assertDoesNotExist()
        inDialog("Cancel").performClick()
        assertThat(calls).containsExactly("dismissSignOut")
    }

    @Test
    fun signInSaysWhenItWillConnectGoogle() {
        val state = EmailFormState(email = "ada@work.example", error = AuthError.WrongCredentials, offerGoogle = true)
        show { SignInScreen(state, connectingGoogle = true, {}, {}, {}, {}, {}, {}, {}, noInsets) }
        rule.onNodeWithText("Sign in with your password to connect Google.").assertIsDisplayed()
        field("Email").assertIsDisplayed()
        rule.onNodeWithText("Continue with Google").assertDoesNotExist() // Google is what waits for this password
    }

    @Test
    fun signInWaitsForBothFieldsAndPutsEachErrorWhereItBelongs() {
        var state by mutableStateOf(EmailFormState(email = "ada@example.com"))
        show {
            SignInScreen(
                state, connectingGoogle = false, {}, {}, {}, { calls += "signIn" }, { calls += "forgot" }, { calls += "create" },
                { calls += "google" }, noInsets,
            )
        }
        rule.onNode(isHeading() and hasText("Sign in")).assertIsDisplayed()
        rule.onNodeWithText("Sign in with your password to connect Google.").assertDoesNotExist()
        button("Sign in").assertIsNotEnabled()
        field("Email").assert(hasAutofill(ContentType.Username + ContentType.EmailAddress))
        field("Password").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))

        state = state.copy(password = "correct horse battery", error = AuthError.WrongCredentials)
        button("Sign in").assertIsEnabled().performClick()
        field("Password").assert(hasError("Email or password is wrong. Try again."))
        rule.onNodeWithText("Continue with Google").assertDoesNotExist() // only where this build has Google

        state = state.copy(error = AuthError.InvalidEmail)
        field("Email").assert(hasError("Check the email address."))

        state = state.copy(error = AuthError.Offline)
        rule.onNodeWithText("No connection. Try again when you're online.").assertIsDisplayed()
        state = state.copy(error = AuthError.Failed)
        rule.onNodeWithText("Couldn't sign in. Try again.").assertIsDisplayed()
        button("Forgot password?").performClick()
        button("Create account").performClick()
        assertThat(calls).containsExactly("signIn", "forgot", "create").inOrder()
    }

    @Test
    fun aWrongPasswordOffersGoogleWithItsTerms() {
        val state = EmailFormState("ada@gmail.com", "correct horse", error = AuthError.WrongCredentials, offerGoogle = true)
        show { SignInScreen(state, connectingGoogle = false, {}, {}, {}, {}, { calls += "forgot" }, {}, { calls += "google" }, noInsets) }
        field("Password").assert(hasError("Email or password is wrong. Try again."))
        button("Continue with Google").assert(hasRole(Role.Button)).performClick()
        button("Forgot password?").performClick()
        rule.onNodeWithText("By continuing, you agree to the Terms and Privacy policy.").performScrollTo().assertIsDisplayed()
        assertThat(calls).containsExactly("google", "forgot").inOrder()
    }

    @Test
    fun createAccountWaitsForTenCharactersAndShowsTheTerms() {
        var state by mutableStateOf(EmailFormState(email = "ada@example.com", password = "123456789"))
        show { CreateAccountScreen(state, {}, {}, {}, { calls += "create" }, { calls += "signIn" }, { calls += "google" }, noInsets) }
        rule.onNodeWithText("10 or more characters").assertIsDisplayed()
        field("Password").assert(hasAutofill(ContentType.NewPassword))
        button("Create account").assertIsNotEnabled()
        state = state.copy(password = "1234567890")
        button("Create account").assertIsEnabled().performClick()
        rule.onNodeWithText("By continuing, you agree to the Terms and Privacy policy.").assertExists()

        state = state.copy(error = AuthError.EmailInUse)
        rule.onNodeWithText("This email has an account. Sign in instead.").assertIsDisplayed()
        rule.onNodeWithText("Continue with Google").assertDoesNotExist()
        button("Sign in").performClick()

        // An address that signed up with Google: both ways in.
        state = state.copy(offerGoogle = true)
        button("Continue with Google").performClick()
        button("Sign in").assertIsDisplayed()

        state = state.copy(error = AuthError.Failed)
        rule.onNodeWithText("Couldn't create account. Try again.").assertIsDisplayed()
        assertThat(calls).containsExactly("create", "signIn", "google").inOrder()
    }

    @Test
    fun verifyNamesTheAddressAndWaitsBeforeSendingAgain() {
        show {
            VerifyEmailScreen(
                VerifyEmailUiState(email = "ada@example.com", resendIn = 42, notVerifiedYet = true),
                {}, { calls += "verified" }, { calls += "sendAgain" }, { calls += "different" }, noInsets,
            )
        }
        rule.onNode(isHeading() and hasText("Check your inbox")).assertIsDisplayed()
        rule.onNodeWithText("We sent a link to ada@example.com.").assertIsDisplayed()
        button("Send again in 0:42").assertIsNotEnabled()
        rule.onNodeWithText("Not verified yet. Open the link, then try again.").assertIsDisplayed()
        button("I've verified").performClick()
        button("Use a different email").performClick()
        assertThat(calls).containsExactly("verified", "different").inOrder()
    }

    @Test
    fun resetSaysTheSameLineForAnyAddress() {
        show { ResetPasswordScreen(EmailFormState(email = "ada@example.com"), sent = true, { calls += "back" }, {}, {}, noInsets) }
        rule.onNodeWithText("If there's an account, a link is on its way.").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        button("Back to sign in").performClick()
        assertThat(calls).containsExactly("back")
    }

    @Test
    fun resetAsksForTheAddressFirst() {
        show { ResetPasswordScreen(EmailFormState(), sent = false, {}, {}, { calls += "send" }, noInsets) }
        button("Send link").assertIsNotEnabled()
        field("Email").assertIsDisplayed()
    }

    @Test
    fun reauthAsksForThePasswordOfThisAccount() {
        show {
            ReauthSheet(
                ReauthUiState(email = "ada@example.com", usesPassword = true, password = "nope", error = AuthError.WrongCredentials),
                {}, { calls += "continue" }, { calls += "google" }, { calls += "cancel" },
            )
        }
        rule.onNode(isHeading() and hasText("Confirm it's you")).assertIsDisplayed()
        rule.onNodeWithText("ada@example.com").assertIsDisplayed()
        field("Password").assert(hasError("Password is wrong. Try again."))
        rule.onNodeWithText("Continue with Google").assertDoesNotExist()
        button("Continue").performClick()
        button("Cancel").performClick()
        assertThat(calls).containsExactly("continue", "cancel").inOrder()
    }

    @Test
    fun reauthWithGoogleNamesTheAccountToChoose() {
        show {
            ReauthSheet(
                ReauthUiState(
                    email = "ada@gmail.com",
                    usesPassword = false,
                    usesGoogle = true,
                    error = AuthError.WrongAccount("ada@gmail.com"),
                ),
                {}, {}, { calls += "google" }, {},
            )
        }
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.onNodeWithText("Choose ada@gmail.com to continue.").assertIsDisplayed()
        button("Continue with Google").performClick()
        assertThat(calls).containsExactly("google")
    }

    @Test
    fun deleteSaysWhatGoesAndKeepsItsErrorsShort() {
        var state by mutableStateOf(DeleteAccountUiState(email = "ada@example.com", backupAvailable = false))
        show { DeleteAccountScreen(state, { calls += "cancel" }, { calls += "delete" }, noInsets) }
        // Without backup the title and the button say it all.
        rule.onNode(hasText("Deletes your account", substring = true)).assertDoesNotExist()
        rule.onNodeWithText("ada@example.com").assertIsDisplayed()

        state = state.copy(backupAvailable = true)
        rule.onNodeWithText("Deletes your account and its backup.").assertIsDisplayed()

        state = state.copy(error = BackupError.Auth(AuthError.Offline))
        rule.onNodeWithText("No connection. Try again when you're online.").assertIsDisplayed()
        state = state.copy(error = BackupError.Failed)
        rule.onNodeWithText("Couldn't delete account. Try again.").assertIsDisplayed()

        button("Delete account").performClick()
        button("Cancel").performClick()
        assertThat(calls).containsExactly("delete", "cancel").inOrder()
    }

    @Test
    fun whileDeletingThereIsNoWayBack() {
        var state by mutableStateOf(DeleteAccountUiState(email = "ada@example.com", busy = true))
        lateinit var back: OnBackPressedDispatcher
        show {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            DeleteAccountScreen(state, { calls += "back" }, { calls += "delete" }, noInsets)
        }
        rule.onNode(hasContentDescription("Back")).assertDoesNotExist()
        button("Delete account").assertIsNotEnabled()
        button("Cancel").assertIsNotEnabled()
        rule.runOnUiThread { back.onBackPressed() } // the system Back waits too
        rule.waitForIdle()
        assertThat(calls).isEmpty()

        state = state.copy(busy = false)
        rule.onNode(hasContentDescription("Back") and hasClickAction()).performClick()
        assertThat(calls).containsExactly("back")
    }

    @Test
    @Config(qualifiers = "w844dp-h390dp")
    fun confirmItsYouScrollsToItsButtonsInLandscapeWithLargeText() {
        show {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                ReauthSheet(
                    ReauthUiState(
                        email = "ada.lovelace@example.com",
                        usesGoogle = true,
                        password = "lovelace",
                        error = AuthError.WrongCredentials,
                    ),
                    {}, { calls += "continue" }, { calls += "google" }, { calls += "cancel" },
                    windowInsets = WindowInsets(0.dp, 24.dp, 0.dp, 48.dp),
                )
            }
        }
        button("Continue").performScrollTo().assertIsDisplayed().performClick()
        button("Continue with Google").performScrollTo().assertIsDisplayed()
        button("Cancel").performScrollTo().assertIsDisplayed().performClick()
        rule.onNode(isHeading() and hasText("Confirm it's you")).performScrollTo().assertIsDisplayed()
        assertThat(calls).containsExactly("continue", "cancel").inOrder()
    }
}
