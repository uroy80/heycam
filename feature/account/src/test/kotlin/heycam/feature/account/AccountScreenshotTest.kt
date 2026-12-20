package heycam.feature.account

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureScreenRoboImage
import heycam.core.account.AuthError
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.domain.backup.BackupState
import heycam.core.sync.BackupError
import java.time.Duration
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/*
 * Roborazzi goldens of the account screens (design §11.6): Day paper, Night ink, and text at 200 % under a 24 dp
 * status bar and a 48 dp 3-button bar. Dialogs and the "Confirm it's you" sheet are captured over their screen; the
 * sheet also on a landscape phone with text at 200 %, where it scrolls.
 * Record: :feature:account:recordRoborazziDebug   Verify (CI): :feature:account:verifyRoborazziDebug
 */

private const val GOLDENS = "src/test/screenshots"

private val actions = AccountActions(
    onBack = {}, onGoogle = {}, onSignInWithEmail = {}, onCreateAccount = {}, onCheckVerified = {}, onSendAgain = {},
    onSignOut = {}, onConfirmSignOut = { _, _ -> }, onDismissSignOut = {}, onDeleteAccount = {},
)

private val ada = Account("uid-ada", "ada.lovelace@example.com", emailVerified = true, methods = setOf(SignInMethod.PASSWORD))
private val signedIn = AccountState.SignedIn(ada)
private val unverified = AccountState.SignedIn(ada.copy(emailVerified = false))

/** Backup on and backed up 5 minutes ago (no dates, so the goldens do not depend on the time zone). */
private val backupNow = Instant.parse("2026-10-29T09:00:00Z")
private val backupOn = BackupUiState(visible = true, backup = BackupState.UpToDate(backupNow.minus(Duration.ofMinutes(5))), now = backupNow)

/** The signed-in pages with backup: where the account's part and the backup's meet (design §4.6). */
private val withBackup = listOf("account_signed_in_backup", "account_signed_in_backup_key_changed")

@Composable
private fun AccountSample(state: AccountUiState, insets: WindowInsets, backup: BackupUiState = BackupUiState()) =
    AccountScreen(state, actions, SnackbarHostState(), insets, backup)

/** The sheet over the screen that asked for it, under the dialog's dim; the status bar stays dimmed above the sheet. */
@Composable
private fun ReauthOverDelete(state: ReauthUiState, insets: WindowInsets) = Box(Modifier.fillMaxSize()) {
    DeleteAccountScreen(DeleteAccountUiState(email = ada.email!!), onBack = {}, onDelete = {}, windowInsets = insets)
    Box(Modifier.fillMaxSize().background(Heycam.colors.scrim))
    ReauthSheet(state, onPassword = {}, onContinue = {}, onGoogle = {}, onCancel = {}, windowInsets = insets)
}

private val screens: Map<String, @Composable (WindowInsets) -> Unit> = mapOf(
    // Gate A: sign-in without backup.
    "account_signed_out" to { AccountSample(AccountUiState(account = AccountState.SignedOut, googleAvailable = true), it) },
    "account_signed_out_backup" to {
        AccountSample(AccountUiState(account = AccountState.SignedOut, googleAvailable = true, backupAvailable = true), it)
    },
    "account_offline_error" to {
        AccountSample(AccountUiState(account = AccountState.SignedOut, googleAvailable = true, error = AuthError.Offline), it)
    },
    "account_unverified" to { AccountSample(AccountUiState(account = unverified, resendIn = 42, notVerifiedYet = true), it) },
    "account_signed_in" to { AccountSample(AccountUiState(account = signedIn), it) },
    "account_signed_in_name" to {
        val google = ada.copy(email = "ada.lovelace@gmail.com", methods = setOf(SignInMethod.GOOGLE), name = "Ada Lovelace")
        AccountSample(AccountUiState(account = AccountState.SignedIn(google)), it)
    },
    "account_signed_in_photo" to {
        val google = ada.copy(email = "ada.lovelace@gmail.com", methods = setOf(SignInMethod.GOOGLE), name = "Ada Lovelace")
        val photo = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF7FB7BE.toInt()) }
        AccountSample(AccountUiState(account = AccountState.SignedIn(google), photo = photo), it)
    },
    // Gate B: the whole page with backup on, and with a banner and the rows that wait for the key.
    "account_signed_in_backup" to { AccountSample(AccountUiState(account = signedIn, backupAvailable = true), it, backupOn) },
    "account_signed_in_backup_key_changed" to {
        val needsKey = backupOn.copy(backup = BackupState.NeedsKey(changedElsewhere = true))
        AccountSample(AccountUiState(account = signedIn, backupAvailable = true), it, needsKey)
    },
    "account_sign_out" to {
        AccountSample(AccountUiState(account = signedIn, backupAvailable = true, signOut = SignOutPrompt(unsyncedChanges = 3)), it)
    },
    "sign_in" to {
        SignInScreen(EmailFormState("ada.lovelace@example.com", "correct horse"), connectingGoogle = false, {}, {}, {}, {}, {}, {}, {}, it)
    },
    "sign_in_connect_google" to {
        SignInScreen(EmailFormState("ada.lovelace@example.com"), connectingGoogle = true, {}, {}, {}, {}, {}, {}, {}, it)
    },
    // A wrong password: "Continue with Google" joins "Forgot password?" (design §4.4), with the Terms.
    "sign_in_error" to {
        SignInScreen(
            EmailFormState("ada.lovelace@example.com", "correct horse", error = AuthError.WrongCredentials, offerGoogle = true),
            connectingGoogle = false, {}, {}, {}, {}, {}, {}, {}, it,
        )
    },
    "create_account" to {
        CreateAccountScreen(EmailFormState("ada.lovelace@example.com", "correct horse"), {}, {}, {}, {}, {}, {}, it)
    },
    "create_account_email_in_use" to {
        CreateAccountScreen(
            EmailFormState("ada.lovelace@gmail.com", "correct horse battery", error = AuthError.EmailInUse, offerGoogle = true),
            {}, {}, {}, {}, {}, {}, it,
        )
    },
    "verify_email" to {
        VerifyEmailScreen(VerifyEmailUiState(email = "ada.lovelace@example.com", resendIn = 42), {}, {}, {}, {}, it)
    },
    "reset_password_sent" to {
        ResetPasswordScreen(EmailFormState("ada.lovelace@example.com"), sent = true, {}, {}, {}, it)
    },
    "reauth_password" to {
        ReauthOverDelete(ReauthUiState(email = "ada.lovelace@example.com", password = "lovelace", error = AuthError.WrongCredentials), it)
    },
    "reauth_google_mismatch" to {
        ReauthOverDelete(
            ReauthUiState(
                email = "ada.lovelace@gmail.com",
                usesPassword = false,
                usesGoogle = true,
                error = AuthError.WrongAccount("ada.lovelace@gmail.com"),
            ),
            it,
        )
    },
    "delete_account" to { DeleteAccountScreen(DeleteAccountUiState(email = "ada.lovelace@example.com"), {}, {}, it) },
    "delete_account_failed" to {
        DeleteAccountScreen(DeleteAccountUiState(email = "ada.lovelace@example.com", backupAvailable = true, error = BackupError.Failed), {}, {}, it)
    },
)

private val noInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp)

/** Every screen at the 390 x 844 dp phone size, in both editions. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class AccountScreenshotTest(private val screen: String, private val mode: ThemeMode) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun screen() {
        compose.setContent { HeycamTheme(mode) { screens.getValue(screen)(noInsets) } }
        compose.waitForIdle()
        captureScreenRoboImage("$GOLDENS/${screen}_${if (mode == ThemeMode.DayPaper) "day" else "night"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases() = screens.keys.flatMap { s -> listOf(ThemeMode.DayPaper, ThemeMode.NightInk).map { arrayOf<Any>(s, it) } }
    }
}

/** Every screen with text at 200 %, under a 24 dp status bar and above a 48 dp 3-button bar. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class AccountLargeTextScreenshotTest(private val screen: String) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun screenAtTwiceTheTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent { HeycamTheme(ThemeMode.DayPaper) { screens.getValue(screen)(WindowInsets(0.dp, 24.dp, 0.dp, 48.dp)) } }
        compose.waitForIdle()
        captureScreenRoboImage("$GOLDENS/${screen}_font200.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = screens.keys.map { arrayOf<Any>(it) }
    }
}

/** "Confirm it's you" on a 844 x 390 dp landscape phone with text at 200 % and a wrong password: top, and scrolled to Cancel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w844dp-h390dp-xhdpi")
class AccountLandscapeScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun sheet() {
        RuntimeEnvironment.setFontScale(2f)
        val state = ReauthUiState(email = "ada.lovelace@example.com", password = "lovelace", error = AuthError.WrongCredentials)
        compose.setContent { HeycamTheme(ThemeMode.DayPaper) { ReauthOverDelete(state, WindowInsets(0.dp, 24.dp, 0.dp, 48.dp)) } }
        compose.waitForIdle()
    }

    @Test
    fun reauthLandscape() {
        sheet()
        captureScreenRoboImage("$GOLDENS/reauth_password_landscape_font200.png")
    }

    @Test
    fun reauthLandscapeScrolledToCancel() {
        sheet()
        val inSheet = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Confirm it's you"))
        compose.onNode(hasText("Cancel") and hasClickAction() and inSheet).performScrollTo()
        compose.waitForIdle()
        captureScreenRoboImage("$GOLDENS/reauth_password_landscape_font200_end.png")
    }
}

/** The signed-in pages with backup, scrolled to [Sign out], "Delete backup" and "Delete account", with text at 200 %. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-xhdpi")
class AccountBackupLargeTextScreenshotTest(private val screen: String) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun endAtTwiceTheTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent { HeycamTheme(ThemeMode.DayPaper) { screens.getValue(screen)(WindowInsets(0.dp, 24.dp, 0.dp, 48.dp)) } }
        compose.onNode(hasText("Delete account") and hasClickAction()).performScrollTo()
        compose.waitForIdle()
        captureScreenRoboImage("$GOLDENS/${screen}_font200_end.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = withBackup.map { arrayOf<Any>(it) }
    }
}

/** The signed-in pages with backup on a phone turned sideways (844 x 390 dp): the top, and scrolled to the end. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w844dp-h390dp-land-xhdpi")
class AccountBackupLandscapeScreenshotTest(private val screen: String) {
    @get:Rule val compose = createComposeRule()

    private fun show() {
        compose.setContent { HeycamTheme(ThemeMode.DayPaper) { screens.getValue(screen)(noInsets) } }
        compose.waitForIdle()
    }

    @Test
    fun top() {
        show()
        captureScreenRoboImage("$GOLDENS/${screen}_landscape.png")
    }

    @Test
    fun end() {
        show()
        compose.onNode(hasText("Delete account") and hasClickAction()).performScrollTo()
        compose.waitForIdle()
        captureScreenRoboImage("$GOLDENS/${screen}_landscape_end.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = withBackup.map { arrayOf<Any>(it) }
    }
}
