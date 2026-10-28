package heycam.feature.account

import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GooglePurpose
import heycam.core.account.PhoneCredentials
import javax.inject.Inject

/**
 * "Continue with Google" wherever it is offered: the account page, and beside the sign-in and create-account errors
 * a Google account explains (design §4.1, §4.4). Google's account picker, then the sign-in. An address that has a
 * password account leaves the token with [GoogleLink], and the sign-in screen connects Google after the password.
 */
class GoogleSignIn @Inject constructor(
    private val account: AccountRepository,
    private val credentials: PhoneCredentials,
    private val link: GoogleLink,
) {
    /** This build has a Google client: the button is shown. */
    val isAvailable: Boolean get() = credentials.isGoogleAvailable()

    /** The picker over [host]'s Activity, then the sign-in. Nothing starts when the screen has closed. */
    suspend fun signIn(host: PromptHost): Outcome {
        val token = when (val picked = credentials.googleIdToken(host, GooglePurpose.SIGN_IN)) {
            is AuthResult.Failed -> return Outcome.Failed(picked.error)
            is AuthResult.Done -> picked.value
        }
        return when (val result = account.signInWithGoogle(token)) {
            is AuthResult.Done -> Outcome.SignedIn
            is AuthResult.Failed -> when (val error = result.error) {
                is AuthError.LinkWithPassword -> {
                    val email = error.email ?: token.email
                    link.hold(email, token)
                    Outcome.NeedsPassword(email)
                }
                else -> Outcome.Failed(error)
            }
        }
    }

    sealed interface Outcome {
        /** Signed in; Google accounts arrive verified. */
        data object SignedIn : Outcome

        /** [email] has a password account: sign in with it, and Google is connected after (design §4.4). */
        data class NeedsPassword(val email: String) : Outcome

        data class Failed(val error: AuthError) : Outcome
    }
}
