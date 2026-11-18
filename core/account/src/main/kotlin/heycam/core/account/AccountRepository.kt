package heycam.core.account

import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.AccountSummary
import kotlinx.coroutines.flow.StateFlow

/**
 * Optional sign-in (account-sync design §4): Google through an ID token, or email and password. Signed out, nothing
 * here touches the network. Every call reports failure as [AuthResult.Failed] with a typed [AuthError], never by
 * throwing, and checks the connection first (offline: [AuthError.Offline], nothing started). Foreground calls time
 * out after 20 s (design §4.6).
 *
 * Every call that succeeds with an [Account] has already put that account in [state] when it returns, and so have
 * [signOut] and [deleteAccount] (signed out). The screens read [state] only. Firebase's AuthStateListener reports
 * sign-in and sign-out, not a reload or a new link, so an implementation sets [state] itself after those.
 *
 * Backup is not this interface's business: sign-out and account deletion go through BackupController
 * (:core:sync), which runs the backup half (design §4.5, §8.1) and then calls [signOut] or [deleteAccount] here.
 */
interface AccountRepository : AccountSummary {
    /** False when this build has no sign-in (`heycam.accountsEnabled`): every call then fails with [AuthError.Unavailable]. */
    override val isAvailable: Boolean

    override val state: StateFlow<AccountState>

    /** "Continue with Google" (design §4.1): signs in with a token from [PhoneCredentials.googleIdToken]. */
    suspend fun signInWithGoogle(token: GoogleIdToken): AuthResult<Account>

    /**
     * "Create account" (design §4.2): creates the account, which signs it in, then sends the verification email.
     * The account comes back unverified, and is in [state]; a failed email send is not a failure here (the verify
     * screen can resend).
     */
    suspend fun createAccount(email: String, password: String): AuthResult<Account>

    /** Email sign-in. An unverified account signs in too; the caller then shows the verify screen. */
    suspend fun signIn(email: String, password: String): AuthResult<Account>

    /** "Send again" on the verify screen. The 60 s cooldown is the screen's. */
    suspend fun sendVerificationEmail(): AuthResult<Unit>

    /**
     * "I've verified": reloads the account and, once verified, refreshes the ID token so the server sees it
     * (design §4.2). Returns the account either way, after putting it in [state]; the caller checks
     * [Account.emailVerified].
     */
    suspend fun reload(): AuthResult<Account>

    /** "Forgot password?": always looks the same to the user, whether or not the address has an account. */
    suspend fun sendPasswordReset(email: String): AuthResult<Unit>

    /**
     * Connects Google to the signed-in password account (design §4.4), after [signInWithGoogle] failed with
     * [AuthError.LinkWithPassword] and the user signed in with the password. The account in [state] then lists
     * Google among its methods.
     */
    suspend fun linkGoogle(token: GoogleIdToken): AuthResult<Account>

    /** "Confirm it's you" for email accounts (design §4.5). */
    suspend fun reauthenticateWithPassword(password: String): AuthResult<Unit>

    /**
     * "Confirm it's you" for Google accounts (design §4.5). A token for another account than the signed-in one fails
     * with [AuthError.WrongAccount] before anything reaches the server.
     */
    suspend fun reauthenticateWithGoogle(token: GoogleIdToken): AuthResult<Unit>

    /** Signs out of Firebase and clears Credential Manager's state (design §4.5 step 7). Never fails. */
    suspend fun signOut()

    /**
     * Deletes the account (design §8.1 step 4). Needs a recent sign-in: [AuthError.RecentLoginRequired] means
     * re-authenticate and call again. On success the state becomes signed out.
     */
    suspend fun deleteAccount(): AuthResult<Unit>
}

/** The outcome of an account call. */
sealed interface AuthResult<out T> {
    data class Done<out T>(val value: T) : AuthResult<T>

    data class Failed(val error: AuthError) : AuthResult<Nothing>
}

/**
 * Why an account call failed, one case per line of the design's error tables (§4.1, §4.2, §4.5, §4.6). The screens
 * own the words; several cases can share a line.
 */
sealed interface AuthError {
    /** No connection, or a 20 s timeout: "No connection. Try again when you're online." */
    data object Offline : AuthError

    /** The user closed Google's account picker: show nothing, never retry on its own. */
    data object Cancelled : AuthError

    /** Wrong email or password (also "Password is wrong. Try again." on re-authentication). */
    data object WrongCredentials : AuthError

    /** The email already has an account (create, or Google first then create). */
    data object EmailInUse : AuthError

    /** The password is too weak: "Use 10 or more characters." */
    data object WeakPassword : AuthError

    data object InvalidEmail : AuthError

    data object TooManyRequests : AuthError

    /** The account is disabled: "This account is turned off. Email support@edgr.in." */
    data object AccountDisabled : AuthError

    /** Deleted elsewhere (design §5.12): local clean-up, then "Sign in again to keep backing up". */
    data object AccountGone : AuthError

    /** The session ended on the server (password changed elsewhere, token revoked): sign in again. */
    data object SignInAgain : AuthError

    /** The call needs a recent sign-in: show re-authentication, then call again. */
    data object RecentLoginRequired : AuthError

    /** Re-authentication picked another account: "Choose {email} to continue." */
    data class WrongAccount(val email: String) : AuthError

    /**
     * Google sign-in for an address that already has a password account (design §4.4): "Sign in with your password
     * to connect Google.", then [AccountRepository.linkGoogle]. [email] is that address when Firebase gives it.
     */
    data class LinkWithPassword(val email: String?) : AuthError

    /** No Google account on this phone. */
    data object NoGoogleAccount : AuthError

    /** Credential Manager or Play services cannot do Google sign-in here: "Google sign-in isn't available. Use email." */
    data object GoogleUnavailable : AuthError

    /** This build has no sign-in, or sign-in is switched off on the server. */
    data object Unavailable : AuthError

    /** Anything else: "Sign-in isn't available. Try again." */
    data object Failed : AuthError
}
