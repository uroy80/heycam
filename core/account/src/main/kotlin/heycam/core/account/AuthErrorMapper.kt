package heycam.core.account

/** Which account call failed: the same Firebase error means different things in different calls. */
enum class AuthOperation {
    SIGN_IN_WITH_GOOGLE, CREATE_ACCOUNT, SIGN_IN, SEND_VERIFICATION, RELOAD, RESET_PASSWORD, LINK_GOOGLE,
    REAUTH_PASSWORD, REAUTH_GOOGLE, DELETE_ACCOUNT,

    /** A background ID-token refresh (the sync engine's), where "user not found" means deleted elsewhere. */
    TOKEN_REFRESH,
}

/**
 * A failed Firebase call as plain values, so the mapping is tested without Firebase: the exception's [kind] and, for
 * a FirebaseAuthException, its `errorCode` ([code]). [email] is FirebaseAuthUserCollisionException's email. The
 * Firebase repository fills it in with `is` checks on the exception, which survive R8; never from class names.
 */
data class AuthFailure(val kind: Kind, val code: String? = null, val email: String? = null) {
    enum class Kind {
        /** FirebaseAuthInvalidCredentialsException. */
        INVALID_CREDENTIALS,

        /** FirebaseAuthInvalidUserException. */
        INVALID_USER,

        /** FirebaseAuthUserCollisionException. */
        USER_COLLISION,

        /** FirebaseAuthWeakPasswordException. */
        WEAK_PASSWORD,

        /** FirebaseAuthRecentLoginRequiredException. */
        RECENT_LOGIN_REQUIRED,

        /** Any other FirebaseAuthException. */
        AUTH,

        /** FirebaseTooManyRequestsException. */
        TOO_MANY_REQUESTS,

        /** FirebaseNetworkException. */
        NETWORK,

        /** heycam's own 20 s timeout around a foreground call (design §4.6). */
        TIMEOUT,

        OTHER,
    }
}

/**
 * Firebase Auth failures to [AuthError] (account-sync design §4.2 error table, §4.5, §4.6, §5.12). Error codes are
 * Firebase's `errorCode` strings, matched exactly.
 */
object AuthErrorMapper {
    /**
     * @param online what NetworkMonitor says now: offline, every failure reads as [AuthError.Offline].
     * @param accountEmail the signed-in account's email, for [AuthError.WrongAccount].
     * @return null when the failure must look like success: a reset for an address with no account (design §4.2:
     *   the screen says the same thing either way, so nobody can find out which addresses have accounts).
     */
    fun map(failure: AuthFailure, operation: AuthOperation, online: Boolean, accountEmail: String? = null): AuthError? {
        val code = failure.code
        val kind = failure.kind
        return when {
            !online || kind == AuthFailure.Kind.NETWORK || kind == AuthFailure.Kind.TIMEOUT || code == NETWORK_REQUEST_FAILED ->
                AuthError.Offline
            code == USER_MISMATCH -> AuthError.WrongAccount(accountEmail.orEmpty())
            kind == AuthFailure.Kind.TOO_MANY_REQUESTS || code == TOO_MANY_REQUESTS -> AuthError.TooManyRequests
            kind == AuthFailure.Kind.RECENT_LOGIN_REQUIRED || code == REQUIRES_RECENT_LOGIN -> AuthError.RecentLoginRequired
            code == USER_DISABLED -> AuthError.AccountDisabled
            code == USER_NOT_FOUND -> when (operation) {
                AuthOperation.RESET_PASSWORD -> null
                AuthOperation.SIGN_IN -> AuthError.WrongCredentials // without enumeration protection
                else -> AuthError.AccountGone
            }
            code == USER_TOKEN_EXPIRED || code == INVALID_USER_TOKEN -> AuthError.SignInAgain
            code == INVALID_EMAIL -> AuthError.InvalidEmail
            kind == AuthFailure.Kind.WEAK_PASSWORD || code == WEAK_PASSWORD || code == PASSWORD_REQUIREMENTS -> AuthError.WeakPassword
            kind == AuthFailure.Kind.USER_COLLISION || code in COLLISIONS -> collision(failure, operation)
            kind == AuthFailure.Kind.INVALID_CREDENTIALS || code in WRONG_CREDENTIALS -> when (operation) {
                // The reference says another account's credential fails with this exception (design §4.2).
                AuthOperation.REAUTH_GOOGLE -> AuthError.WrongAccount(accountEmail.orEmpty())
                // A Google token the server refused (expired, wrong audience) is no one's typo.
                AuthOperation.SIGN_IN_WITH_GOOGLE, AuthOperation.LINK_GOOGLE -> AuthError.Failed
                else -> AuthError.WrongCredentials
            }
            kind == AuthFailure.Kind.INVALID_USER -> AuthError.AccountGone
            code == OPERATION_NOT_ALLOWED -> AuthError.Unavailable
            else -> AuthError.Failed
        }
    }

    private fun collision(failure: AuthFailure, operation: AuthOperation): AuthError = when (failure.code) {
        EMAIL_ALREADY_IN_USE, CREDENTIAL_ALREADY_IN_USE -> AuthError.EmailInUse
        ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL -> AuthError.LinkWithPassword(failure.email)
        else -> if (operation == AuthOperation.SIGN_IN_WITH_GOOGLE) AuthError.LinkWithPassword(failure.email) else AuthError.EmailInUse
    }

    const val NETWORK_REQUEST_FAILED = "ERROR_NETWORK_REQUEST_FAILED"
    const val USER_MISMATCH = "ERROR_USER_MISMATCH"
    const val TOO_MANY_REQUESTS = "ERROR_TOO_MANY_REQUESTS"
    const val REQUIRES_RECENT_LOGIN = "ERROR_REQUIRES_RECENT_LOGIN"
    const val USER_DISABLED = "ERROR_USER_DISABLED"
    const val USER_NOT_FOUND = "ERROR_USER_NOT_FOUND"
    const val USER_TOKEN_EXPIRED = "ERROR_USER_TOKEN_EXPIRED"
    const val INVALID_USER_TOKEN = "ERROR_INVALID_USER_TOKEN"
    const val INVALID_EMAIL = "ERROR_INVALID_EMAIL"
    const val WEAK_PASSWORD = "ERROR_WEAK_PASSWORD"
    const val PASSWORD_REQUIREMENTS = "ERROR_PASSWORD_DOES_NOT_MEET_REQUIREMENTS"
    const val EMAIL_ALREADY_IN_USE = "ERROR_EMAIL_ALREADY_IN_USE"
    const val CREDENTIAL_ALREADY_IN_USE = "ERROR_CREDENTIAL_ALREADY_IN_USE"
    const val ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL = "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL"
    const val INVALID_LOGIN_CREDENTIALS = "INVALID_LOGIN_CREDENTIALS"
    const val INVALID_CREDENTIAL = "ERROR_INVALID_CREDENTIAL"
    const val WRONG_PASSWORD = "ERROR_WRONG_PASSWORD"
    const val OPERATION_NOT_ALLOWED = "ERROR_OPERATION_NOT_ALLOWED"

    private val COLLISIONS = setOf(EMAIL_ALREADY_IN_USE, CREDENTIAL_ALREADY_IN_USE, ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL)
    private val WRONG_CREDENTIALS = setOf(INVALID_LOGIN_CREDENTIALS, INVALID_CREDENTIAL, WRONG_PASSWORD)
}
