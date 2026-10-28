package heycam.feature.account

import androidx.annotation.Keep
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable

/*
 * The account and backup screens (account-sync design §3.6, §4.6, §6). These routes and [accountGraph] are the
 * contract: each screen is a composable in its own file, and moves only through [AccountNavigator].
 */

/** Signed out: sign in or create an account. Signed in: the account, backup and their actions. */
@Serializable data object AccountRoute

@Serializable data object SignInRoute

@Serializable data object CreateAccountRoute

/** "Check your inbox": after creating an email account, or signing in before the link was opened. */
@Serializable data object VerifyEmailRoute

@Serializable data object ResetPasswordRoute

/** "Confirm it's you", a bottom sheet over the screen that asked (design §4.5). */
@Serializable data class ReauthRoute(val reason: ReauthReason)

/** Why re-authentication is needed; the action starts only after it succeeds. Kept whole for R8 (a nav argument). */
@Keep
@Serializable
enum class ReauthReason { DELETE_ACCOUNT, DELETE_BACKUP, NEW_KEY, START_OVER }

/** The prominent disclosure before backup goes on (design §4.6). */
@Serializable data object BackupDisclosureRoute

/** Shows BackupController.keyToShow and asks for its last group. */
@Serializable data object RecoveryKeyRoute

@Serializable data object EnterRecoveryKeyRoute

@Serializable data object DevicesRoute

@Serializable data object DeleteAccountRoute

@Serializable data object BackupDiagnosticsRoute

fun NavController.navigateToAccount() = navigate(AccountRoute) { launchSingleTop = true }

fun NavGraphBuilder.accountGraph(navController: NavController) {
    composable<AccountRoute> { AccountRouteScreen(AccountNavigator(navController, it)) }
    composable<SignInRoute> { SignInRouteScreen(AccountNavigator(navController, it)) }
    composable<CreateAccountRoute> { CreateAccountRouteScreen(AccountNavigator(navController, it)) }
    composable<VerifyEmailRoute> { VerifyEmailRouteScreen(AccountNavigator(navController, it)) }
    composable<ResetPasswordRoute> { ResetPasswordRouteScreen(AccountNavigator(navController, it)) }
    dialog<ReauthRoute>(dialogProperties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ReauthRouteSheet(it.toRoute<ReauthRoute>().reason, AccountNavigator(navController, it))
    }
    composable<BackupDisclosureRoute> { BackupDisclosureRouteScreen(AccountNavigator(navController, it)) }
    composable<RecoveryKeyRoute> { RecoveryKeyRouteScreen(AccountNavigator(navController, it)) }
    composable<EnterRecoveryKeyRoute> { EnterRecoveryKeyRouteScreen(AccountNavigator(navController, it)) }
    composable<DevicesRoute> { DevicesRouteScreen(AccountNavigator(navController, it)) }
    composable<DeleteAccountRoute> { DeleteAccountRouteScreen(AccountNavigator(navController, it)) }
    composable<BackupDiagnosticsRoute> { BackupDiagnosticsRouteScreen(AccountNavigator(navController, it)) }
}
