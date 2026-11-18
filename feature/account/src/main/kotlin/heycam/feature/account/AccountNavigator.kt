package heycam.feature.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder

/**
 * Every move between the account screens (design §4.6). A screen gets one for its own destination ([entry]) from
 * [accountGraph]; it never calls the NavController itself, so the graph stays the one place routes meet.
 */
class AccountNavigator internal constructor(private val nav: NavController, private val entry: NavBackStackEntry) {
    /** Back, or Cancel. Does nothing once this screen is no longer on top, so a double tap cannot pop twice. */
    fun back() {
        if (isOnTop()) nav.popBackStack()
    }

    fun toSignIn() = go(SignInRoute)

    fun toCreateAccount() = go(CreateAccountRoute)

    fun toResetPassword() = go(ResetPasswordRoute)

    /** After sign-in or create with an unverified email: the verify screen replaces the sign-in screens. */
    fun toVerifyEmail() = go(VerifyEmailRoute) { popUpTo<AccountRoute> { inclusive = false } }

    /**
     * Signed in and verified, signed out, or deleted: back to the account screen, dropping everything above it. Does
     * nothing once this screen has left the back stack, so a late second call cannot close a screen opened since
     * (Devices, say). A screen still on the stack moves even under a sheet: what it learned (signed in, the key gone)
     * ends the flow the sheet belongs to as well.
     */
    fun toAccount() {
        if (!isOnBackStack()) return
        if (!nav.popBackStack<AccountRoute>(inclusive = false)) go(AccountRoute)
    }

    /** [toAccount], and the account screen shows [notice] once ("Account deleted.", say). */
    fun toAccount(notice: AccountNotice) {
        if (!isOnBackStack()) return
        val account = try {
            nav.getBackStackEntry<AccountRoute>()
        } catch (_: IllegalArgumentException) { // not on the stack: toAccount opens a new one
            null
        }
        account?.savedStateHandle?.set(NOTICE, notice.name)
        toAccount()
    }

    /** The notice another screen left for this one (the account screen), until [consumeNotice]. */
    @Composable
    fun notice(): AccountNotice? {
        val flow = remember(entry) { entry.savedStateHandle.getStateFlow<String?>(NOTICE, null) }
        val name by flow.collectAsStateWithLifecycle()
        return AccountNotice.entries.firstOrNull { it.name == name }
    }

    fun consumeNotice() {
        entry.savedStateHandle[NOTICE] = null
    }

    fun toBackupDisclosure() = go(BackupDisclosureRoute)

    /** After the disclosure, or a re-authentication for a new key: the key replaces the screen that led here. */
    fun toRecoveryKey() = go(RecoveryKeyRoute) { popUpTo<AccountRoute> { inclusive = false } }

    fun toEnterRecoveryKey() = go(EnterRecoveryKeyRoute) { popUpTo<AccountRoute> { inclusive = false } }

    fun toDevices() = go(DevicesRoute)

    fun toDeleteAccount() = go(DeleteAccountRoute)

    fun toBackupDiagnostics() = go(BackupDiagnosticsRoute)

    /** Opens "Confirm it's you" over this screen; this screen sees the outcome in [reauthenticated]. */
    fun toReauth(reason: ReauthReason) = go(ReauthRoute(reason))

    /** From ReauthRoute: it succeeded. Closes the sheet and hands [reason] to the screen below. */
    fun reauthenticated(reason: ReauthReason) {
        if (!isOnTop()) return
        nav.previousBackStackEntry?.savedStateHandle?.set(REAUTH_RESULT, reason.name)
        nav.popBackStack()
    }

    /**
     * The reason this screen's last re-authentication succeeded for, until [consumeReauth]. It survives process death
     * with the back stack: start the action, then consume it.
     */
    @Composable
    fun reauthenticated(): ReauthReason? {
        val flow = remember(entry) { entry.savedStateHandle.getStateFlow<String?>(REAUTH_RESULT, null) }
        val name by flow.collectAsStateWithLifecycle()
        return ReauthReason.entries.firstOrNull { it.name == name }
    }

    fun consumeReauth() {
        // set, not remove: remove() would leave the collected flow on the old value.
        entry.savedStateHandle[REAUTH_RESULT] = null
    }

    private fun isOnTop() = nav.currentBackStackEntry?.id == entry.id

    /** This screen is still on the back stack (each account route is on it at most once). */
    private fun isOnBackStack() = try {
        nav.getBackStackEntry(entry.destination.id).id == entry.id
    } catch (_: IllegalArgumentException) { // its route is on the stack no more
        false
    }

    private fun go(route: Any, options: NavOptionsBuilder.() -> Unit = {}) {
        if (isOnTop()) nav.navigate(route) { launchSingleTop = true; options() }
    }

    private companion object {
        const val REAUTH_RESULT = "heycam.account.reauthenticated"
        const val NOTICE = "heycam.account.notice"
    }
}

/** A one-time line the account screen shows when another screen sends the user back to it. */
enum class AccountNotice {
    /** "Account deleted." */
    ACCOUNT_DELETED,

    /** "Couldn't connect Google. Try again next time.": signed in with the password, Google not connected (§4.4). */
    GOOGLE_NOT_CONNECTED,
}
