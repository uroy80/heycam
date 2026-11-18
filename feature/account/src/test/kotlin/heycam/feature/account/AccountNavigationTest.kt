package heycam.feature.account

import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import heycam.core.account.AuthError
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.sync.BackupError
import heycam.core.testing.sync.FakeBackupController
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The account graph's contract (design §3.6): every route has its screen, and the navigator moves as documented. The
 * screens get their view models from Hilt, with :core:testing's account and backup fakes in place of the real ones.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
@Config(application = HiltTestApplication::class)
class AccountNavigationTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val host = RegisterActivity(HiltTestActivity::class.java)
    @get:Rule(order = 2) val rule = createAndroidComposeRule<HiltTestActivity>()

    @Inject lateinit var backup: FakeBackupController

    /** RecoveryKeyRoute shows a key only while the controller holds one; without it the screen goes back. */
    @Before
    fun aKeyToShow() {
        hilt.inject()
        backup.keyToShow.value = FakeBackupController.KEY
    }

    private lateinit var nav: NavHostController

    private fun showGraph() = rule.setContent {
        nav = rememberNavController()
        HeycamTheme(ThemeMode.DayPaper) { NavHost(nav, startDestination = AccountRoute) { accountGraph(nav) } }
    }

    /** The navigator of the screen on top, as the graph hands it to that screen. */
    private fun top() = AccountNavigator(nav, nav.currentBackStackEntry!!)

    private fun stack() = nav.currentBackStack.value.mapNotNull { entry ->
        listOf(
            AccountRoute::class, SignInRoute::class, CreateAccountRoute::class, VerifyEmailRoute::class,
            ResetPasswordRoute::class, ReauthRoute::class, BackupDisclosureRoute::class, RecoveryKeyRoute::class,
            EnterRecoveryKeyRoute::class, DevicesRoute::class, DeleteAccountRoute::class, BackupDiagnosticsRoute::class,
        ).firstOrNull { entry.destination.hasRoute(it) }?.simpleName
    }

    @Test
    fun everyRouteHasItsScreen() {
        showGraph()
        val screens = listOf(
            SignInRoute to "Sign in", CreateAccountRoute to "Create account", VerifyEmailRoute to "Check your inbox",
            ResetPasswordRoute to "Reset password", BackupDisclosureRoute to "Turn on backup?",
            RecoveryKeyRoute to "Your recovery key", EnterRecoveryKeyRoute to "Enter recovery key",
            DevicesRoute to "Devices", DeleteAccountRoute to "Delete account", BackupDiagnosticsRoute to "Backup diagnostics",
            ReauthRoute(ReauthReason.START_OVER) to "Confirm it's you",
        )
        rule.onNode(hasText("Account") and isHeading()).assertExists()
        screens.forEach { (route, title) ->
            rule.runOnIdle { nav.navigate(route) }
            rule.onNode(hasText(title) and isHeading()).assertExists()
            rule.runOnIdle { nav.popBackStack() }
        }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute") }
    }

    @Test
    fun verifyingReplacesTheSignInScreensAndTheAccountEndsTheFlow() {
        showGraph()
        rule.runOnIdle { top().toSignIn() }
        rule.runOnIdle { top().toCreateAccount() }
        rule.runOnIdle { top().toVerifyEmail() }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute", "VerifyEmailRoute").inOrder() }
        rule.runOnIdle { top().toAccount() }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute") }
    }

    @Test
    fun theRecoveryKeyReplacesTheDisclosure() {
        showGraph()
        rule.runOnIdle { top().toBackupDisclosure() }
        rule.runOnIdle { top().toRecoveryKey() }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute", "RecoveryKeyRoute").inOrder() }
    }

    @Test
    fun aStaleSignInOnTheKeyAsksOverItThenSavesTheKey() {
        showGraph()
        rule.runOnIdle { top().toRecoveryKey() }
        backup.failNext = BackupError.Auth(AuthError.RecentLoginRequired)
        rule.onNode(hasSetTextAction()).performTextInput("9DKF")
        rule.onNode(hasText("Done") and hasClickAction()).performScrollTo().performClick()
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute", "RecoveryKeyRoute", "ReauthRoute").inOrder() }
        rule.runOnIdle { top().reauthenticated(ReauthReason.NEW_KEY) } // "Confirm it's you" succeeded
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute") }
        assertThat(backup.calls.filter { it == "confirmRecoveryKey" }).hasSize(2)
        assertThat(backup.keyToShow.value).isNull()
    }

    @Test
    fun theTypedKeyIsKeptOutOfScreenshots() {
        showGraph()
        val secure = { rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
        rule.runOnIdle { assertThat(secure()).isFalse() }
        rule.runOnIdle { top().toEnterRecoveryKey() }
        rule.runOnIdle { assertThat(secure()).isTrue() }
        rule.runOnIdle { top().back() }
        rule.runOnIdle { assertThat(secure()).isFalse() }
    }

    @Test
    fun onlyTheScreenOnTopMoves() {
        showGraph()
        lateinit var account: AccountNavigator
        rule.runOnIdle { account = top() }
        rule.runOnIdle { account.toDevices() }
        rule.runOnIdle { account.toDeleteAccount() } // a second tap after the first one opened Devices
        rule.runOnIdle { account.back() }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute", "DevicesRoute").inOrder() }
    }

    @Test
    fun aLateMoveToTheAccountFromAClosedScreenDoesNothing() {
        backup.keyToShow.value = null // no key to show: the key screen goes back to the account by itself
        showGraph()
        lateinit var key: AccountNavigator
        rule.runOnIdle {
            top().toRecoveryKey()
            key = top() // the key screen's navigator, before its own effect moves it
        }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute") }
        rule.runOnIdle { top().toDevices() } // the user goes on
        rule.runOnIdle { key.toAccount() } // the key screen's second call (its "Done"), late
        rule.runOnIdle { key.toAccount(AccountNotice.ACCOUNT_DELETED) }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute", "DevicesRoute").inOrder() }
        rule.runOnIdle { top().back() }
        rule.onNode(hasText("Account") and isHeading()).assertExists()
        rule.onNodeWithText("Account deleted.").assertDoesNotExist() // and it left no notice behind
    }

    @Test
    fun aScreenUnderTheSheetStillEndsTheFlow() {
        showGraph()
        lateinit var key: AccountNavigator
        rule.runOnIdle {
            top().toRecoveryKey()
            key = top()
        }
        rule.runOnIdle { key.toReauth(ReauthReason.NEW_KEY) }
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute", "RecoveryKeyRoute", "ReauthRoute").inOrder() }
        rule.runOnIdle { key.toAccount() } // the key went (say the process died): back to the account, sheet and all
        rule.runOnIdle { assertThat(stack()).containsExactly("AccountRoute") }
    }

    @Test
    fun aReauthenticationReachesTheScreenThatAskedOnce() {
        rule.setContent {
            nav = rememberNavController()
            HeycamTheme(ThemeMode.DayPaper) {
                NavHost(nav, startDestination = AccountRoute) {
                    composable<AccountRoute> { entry ->
                        val navigator = AccountNavigator(nav, entry)
                        val done = navigator.reauthenticated()
                        Column {
                            Text("confirmed: $done")
                            Text("ask", Modifier.clickable { navigator.toReauth(ReauthReason.DELETE_BACKUP) })
                            Text("consume", Modifier.clickable { navigator.consumeReauth() })
                        }
                    }
                    dialog<ReauthRoute> { entry ->
                        val navigator = AccountNavigator(nav, entry)
                        val reason = entry.toRoute<ReauthRoute>().reason
                        Text("continue", Modifier.clickable { navigator.reauthenticated(reason) })
                    }
                }
            }
        }
        rule.onNodeWithText("confirmed: null").assertExists()
        rule.onNodeWithText("ask").performClick()
        rule.onNodeWithText("continue").performClick()
        rule.onNodeWithText("confirmed: DELETE_BACKUP").assertExists()
        rule.onNodeWithText("consume").performClick()
        rule.onNodeWithText("confirmed: null").assertExists()
    }
}
