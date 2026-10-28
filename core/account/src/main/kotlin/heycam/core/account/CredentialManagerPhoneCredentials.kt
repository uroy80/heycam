package heycam.core.account

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialOption
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import dagger.hilt.android.qualifiers.ApplicationContext
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [PhoneCredentials] on Credential Manager and the googleid library (design §4.1). "Continue with Google" uses
 * `GetSignInWithGoogleOption`, which avoids the Android 14+ multi-account TransactionTooLargeException of
 * `GetGoogleIdOption`; re-authentication asks for already authorised accounts first.
 *
 * The client ID is the Firebase project's web client (`default_web_client_id`); blank, Google sign-in is off.
 */
@Singleton
class CredentialManagerPhoneCredentials internal constructor(
    private val context: Context,
    private val serverClientId: String,
    private val network: NetworkMonitor,
    private val log: HeycamLog,
    private val manager: () -> CredentialManager,
) : PhoneCredentials {
    @Inject constructor(@ApplicationContext context: Context, network: NetworkMonitor, log: HeycamLog) : this(
        context = context,
        serverClientId = context.getString(R.string.default_web_client_id),
        network = network,
        log = log,
        manager = { CredentialManager.create(context) },
    )

    override fun isGoogleAvailable(): Boolean = serverClientId.isNotBlank()

    override suspend fun googleIdToken(activity: Context, purpose: GooglePurpose): AuthResult<GoogleIdToken> {
        if (!isGoogleAvailable()) return AuthResult.Failed(AuthError.GoogleUnavailable)
        if (!network.isOnline()) return AuthResult.Failed(AuthError.Offline)
        return try {
            val credential = when (purpose) {
                GooglePurpose.SIGN_IN -> request(activity, signInWithGoogle())
                GooglePurpose.REAUTH -> try {
                    request(activity, authorisedAccounts())
                } catch (_: NoCredentialException) {
                    request(activity, signInWithGoogle())
                }
            }
            googleToken(credential)?.let { AuthResult.Done(it) } ?: AuthResult.Failed(AuthError.GoogleUnavailable)
        } catch (e: GetCredentialException) {
            AuthResult.Failed(credentialError(e, network.isOnline()))
        } catch (e: GoogleIdTokenParsingException) {
            log.w(TAG, "Google ID token did not parse", e)
            AuthResult.Failed(AuthError.GoogleUnavailable)
        }
    }

    override suspend fun savePassword(activity: Context, email: String, password: String): Boolean = try {
        manager().createCredential(activity, CreatePasswordRequest(email, password))
        true
    } catch (e: CreateCredentialException) {
        log.d(TAG, "Password not saved: ${e.javaClass.simpleName}")
        false
    }

    override suspend fun clear() {
        try {
            manager().clearCredentialState(ClearCredentialStateRequest())
        } catch (e: ClearCredentialException) {
            log.w(TAG, "Credential state not cleared", e)
        }
    }

    private suspend fun request(activity: Context, option: CredentialOption): Credential =
        manager().getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build()).credential

    private fun signInWithGoogle() = GetSignInWithGoogleOption.Builder(serverClientId).build()

    private fun authorisedAccounts() = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(serverClientId)
        .build()

    private companion object {
        const val TAG = "PhoneCredentials"
    }
}

/** The token in a Google credential, or null for any other credential. */
internal fun googleToken(credential: Credential): GoogleIdToken? {
    if (credential !is CustomCredential || credential.type !in GOOGLE_TYPES) return null
    val google = GoogleIdTokenCredential.createFrom(credential.data)
    // `email` is the token's own claim (googleid 1.2); `id` is the account name the picker showed.
    return GoogleIdToken(google.idToken, google.email?.takeIf { it.isNotEmpty() } ?: google.id)
}

private val GOOGLE_TYPES = setOf(
    GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
    GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL,
)

/** Credential Manager failures (design §4.1): the user's own cancel first, then the connection, then the rest. */
internal fun credentialError(error: GetCredentialException, online: Boolean): AuthError = when {
    error is GetCredentialCancellationException -> AuthError.Cancelled
    !online -> AuthError.Offline
    error is NoCredentialException -> AuthError.NoGoogleAccount
    else -> AuthError.GoogleUnavailable
}
