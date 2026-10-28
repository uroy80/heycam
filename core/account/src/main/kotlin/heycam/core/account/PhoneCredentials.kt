package heycam.core.account

import android.content.Context

/** What a Google ID token is for (account-sync design §4.1, §4.5). */
enum class GooglePurpose {
    /** "Continue with Google": Google's full account picker. */
    SIGN_IN,

    /** "Confirm it's you": accounts that already signed in to heycam first, the full picker when there are none. */
    REAUTH,
}

/**
 * A Google ID token for [AccountRepository.signInWithGoogle], [AccountRepository.linkGoogle] or
 * [AccountRepository.reauthenticateWithGoogle]. [email] is the token's own email claim. Neither is ever logged.
 */
class GoogleIdToken(val idToken: String, val email: String) {
    override fun toString() = "GoogleIdToken(…)"
}

/**
 * The phone's Credential Manager (design §4.1, §4.2, §4.5): Google ID tokens, the optional password save after
 * "Create account", and sign-out's clear. Calls that show UI take the current Activity and never keep it. Talks
 * only to Google Play services on the phone; the token goes to the server through [AccountRepository].
 */
interface PhoneCredentials {
    /** Whether to show "Continue with Google": this build has a Google client ID. */
    fun isGoogleAvailable(): Boolean

    /**
     * Shows Google's account picker over [activity] (offline: [AuthError.Offline] without showing anything). Fails
     * with [AuthError.Cancelled], [AuthError.NoGoogleAccount] or [AuthError.GoogleUnavailable] (design §4.1).
     */
    suspend fun googleIdToken(activity: Context, purpose: GooglePurpose): AuthResult<GoogleIdToken>

    /** Offers to save a new account's password with the phone's password manager; false when not saved. */
    suspend fun savePassword(activity: Context, email: String, password: String): Boolean

    /** Sign-out's last step: forget the chosen Google account, so the picker asks again next time. */
    suspend fun clear()
}
