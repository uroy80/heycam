package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import heycam.core.account.AuthError
import heycam.core.sync.BackupError
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.w3c.dom.Element

/**
 * The account screens' words: one line per error, as in design §4.1, §4.2 and §4.6, and the owner's copy rule
 * (2026-10-29) over every string of the module: short, no reassurance filler, no retention periods.
 */
@RunWith(AndroidJUnit4::class)
class AccountCopyTest {
    @get:Rule val rule = createComposeRule()

    /** Renders every line in one composition and returns them in order. */
    private fun <E> lines(errors: List<E>, text: @Composable (E) -> String?): List<String?> {
        val out = mutableListOf<String?>()
        rule.setContent { errors.forEach { out += text(it) } }
        rule.waitForIdle()
        return out
    }

    @Test
    fun everyAuthErrorHasItsLine() {
        val lines = mapOf(
            AuthError.Offline to "No connection. Try again when you're online.",
            AuthError.WrongCredentials to "Email or password is wrong. Try again.",
            AuthError.EmailInUse to "This email has an account. Sign in instead.",
            AuthError.WeakPassword to "Use 10 or more characters.",
            AuthError.InvalidEmail to "Check the email address.",
            AuthError.TooManyRequests to "Too many tries. Try again later.",
            AuthError.AccountDisabled to "This account is turned off. Email support@edgr.in.",
            AuthError.AccountGone to "You're signed out. Sign in again.",
            AuthError.SignInAgain to "You're signed out. Sign in again.",
            AuthError.WrongAccount("ada@gmail.com") to "Choose ada@gmail.com to continue.",
            AuthError.LinkWithPassword("ada@work.example") to "Sign in with your password to connect Google.",
            AuthError.NoGoogleAccount to "No Google account on this phone. Use email.",
            AuthError.GoogleUnavailable to "Google sign-in isn't available. Use email.",
            AuthError.Unavailable to "Couldn't reach your account. Try again.",
            AuthError.Failed to "Couldn't reach your account. Try again.",
            AuthError.Cancelled to null,
            AuthError.RecentLoginRequired to null,
        )
        val rendered = lines(lines.keys.toList()) { authErrorText(it) }
        lines.values.zip(rendered).zip(lines.keys).forEach { (pair, error) ->
            assertWithMessage(error.toString()).that(pair.second).isEqualTo(pair.first)
        }
    }

    @Test
    fun anythingElseSaysWhatFailedWhereTheScreenKnows() {
        val cases = listOf(
            AuthError.Failed to R.string.account_error_sign_in_failed,
            AuthError.Failed to R.string.account_error_create_failed,
            AuthError.Unavailable to R.string.account_error_send_failed,
            // A known error keeps its own line whatever the screen.
            AuthError.Offline to R.string.account_error_create_failed,
        )
        val rendered = lines(cases) { (error, failed) -> authErrorText(error, failed) }
        assertThat(rendered).containsExactly(
            "Couldn't sign in. Try again.",
            "Couldn't create account. Try again.",
            "Couldn't send the link. Try again.",
            "No connection. Try again when you're online.",
        ).inOrder()
    }

    @Test
    fun everyBackupErrorHasItsLine() {
        val lines = mapOf(
            BackupError.Offline to "No connection. Try again when you're online.",
            BackupError.EmailNotVerified to "Verify your email to use backup.",
            BackupError.NeedsPlayServices to "Backup needs Google Play services. Install or update it.",
            BackupError.NotAllowed to "Backup isn't available on this phone. Email support@edgr.in.",
            BackupError.TooManyPhones(10) to "10 phones are backing up. Remove one to add this phone.",
            BackupError.Auth(AuthError.TooManyRequests) to "Too many tries. Try again later.",
            BackupError.Auth(AuthError.RecentLoginRequired) to null,
            BackupError.Unavailable to "That didn't work. Try again.",
            BackupError.Failed to "That didn't work. Try again.",
        )
        val rendered = lines(lines.keys.toList()) { backupErrorText(it) }
        lines.values.zip(rendered).zip(lines.keys).forEach { (pair, error) ->
            assertWithMessage(error.toString()).that(pair.second).isEqualTo(pair.first)
            assertWithMessage("$error hasLine").that(error.hasLine).isEqualTo(pair.first != null)
        }
    }

    @Test
    fun everyStringIsShortAndPlain() {
        // Unit tests run in the module directory. Every file of strings: the account and the backup screens.
        val files = File("src/main/res/values").listFiles { file -> file.name.startsWith("strings") }.orEmpty()
        assertThat(files.map { it.name }).containsAtLeast("strings.xml", "strings_backup.xml")
        val texts = files.flatMap { file ->
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            listOf("string", "item").flatMap { tag ->
                val nodes = xml.getElementsByTagName(tag)
                (0 until nodes.length).map { (nodes.item(it) as Element).textContent }
            }
        }
        assertThat(texts).isNotEmpty()
        val filler = Regex(
            """stays? (on|in) (your|this) (phone|device|account)|never leaves|we never see|private|nothing is uploaded|""" +
                """no tracking|deleted after|\b\d+ (days?|hours?|weeks?|months?)\b""",
            RegexOption.IGNORE_CASE,
        )
        texts.forEach { text ->
            assertWithMessage(text).that(filler.containsMatchIn(text)).isFalse()
            assertWithMessage(text).that(text).doesNotContain("\\n")
            assertWithMessage(text).that(text.length).isAtMost(MAX_LINE)
        }
    }

    private companion object {
        /** One line on a phone in the body style. */
        const val MAX_LINE = 70
    }
}
