package heycam.core.account

import android.os.Bundle
import android.util.Base64
import androidx.credentials.CustomCredential
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.test.core.app.ApplicationProvider
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.common.truth.Truth.assertThat
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Account-sync design §4.1: the Credential Manager half of Google sign-in, without Google's UI. */
@RunWith(RobolectricTestRunner::class)
class PhoneCredentialsTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val quietLog = object : HeycamLog {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) = Unit
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }

    private fun credentials(clientId: String, online: Boolean) = CredentialManagerPhoneCredentials(
        context = context,
        serverClientId = clientId,
        network = object : NetworkMonitor {
            override suspend fun awaitOnline() = Unit
            override fun isOnline() = online
        },
        log = quietLog,
        manager = { error("Credential Manager must not be reached") },
    )

    @Test
    fun cancellingIsSilentEvenOffline() {
        assertThat(credentialError(GetCredentialCancellationException(), online = false)).isEqualTo(AuthError.Cancelled)
        assertThat(credentialError(GetCredentialCancellationException(), online = true)).isEqualTo(AuthError.Cancelled)
    }

    @Test
    fun anyOtherFailureOfflineIsTheConnection() {
        assertThat(credentialError(NoCredentialException(), online = false)).isEqualTo(AuthError.Offline)
        assertThat(credentialError(GetCredentialInterruptedException(), online = false)).isEqualTo(AuthError.Offline)
    }

    @Test
    fun onlineFailuresOfferEmailInstead() {
        assertThat(credentialError(NoCredentialException(), online = true)).isEqualTo(AuthError.NoGoogleAccount)
        assertThat(credentialError(GetCredentialProviderConfigurationException(), online = true)).isEqualTo(AuthError.GoogleUnavailable)
        assertThat(credentialError(GetCredentialUnsupportedException(), online = true)).isEqualTo(AuthError.GoogleUnavailable)
        assertThat(credentialError(GetCredentialInterruptedException(), online = true)).isEqualTo(AuthError.GoogleUnavailable)
    }

    @Test
    fun theTokenAndItsOwnEmailClaimComeBack() {
        val idToken = jwt("""{"sub":"1234567890","email":"ada@gmail.com","email_verified":true}""")
        val token = checkNotNull(googleToken(googleCredential(id = "Ada@Gmail.com", idToken = idToken)))
        assertThat(token.idToken).isEqualTo(idToken)
        assertThat(token.email).isEqualTo("ada@gmail.com")
        assertThat(token.toString()).doesNotContain("ada") // never logged (PLAN P3)
    }

    @Test
    fun withoutAnEmailClaimTheAccountNameIsUsed() {
        val token = checkNotNull(googleToken(googleCredential(id = "ada@gmail.com", idToken = jwt("""{"sub":"1234567890"}"""))))
        assertThat(token.email).isEqualTo("ada@gmail.com")
    }

    @Test
    fun otherCredentialsAreNotGoogleTokens() {
        assertThat(googleToken(PasswordCredential("ada@example.com", "correct horse battery"))).isNull()
        assertThat(googleToken(CustomCredential("com.example.OTHER", Bundle()))).isNull()
    }

    @Test
    fun noClientIdMeansNoGoogleAndNoPicker() = runTest {
        val credentials = credentials(clientId = "", online = true)
        assertThat(credentials.isGoogleAvailable()).isFalse()
        assertThat(credentials.googleIdToken(context, GooglePurpose.SIGN_IN)).isEqualTo(AuthResult.Failed(AuthError.GoogleUnavailable))
    }

    @Test
    fun offlineThePickerNeverOpens() = runTest {
        val credentials = credentials(clientId = "1040066580543-web.apps.googleusercontent.com", online = false)
        assertThat(credentials.isGoogleAvailable()).isTrue()
        assertThat(credentials.googleIdToken(context, GooglePurpose.REAUTH)).isEqualTo(AuthResult.Failed(AuthError.Offline))
    }

    @Test
    fun debugBuildsAskGoogleForTheTestProject() {
        // A client ID starts with its project's number: edgr-dev here, never the real project.
        val project = context.getString(R.string.gcm_defaultSenderId)
        assertThat(project).isEqualTo("1061448094078")
        assertThat(context.getString(R.string.default_web_client_id)).startsWith("$project-")
    }

    private fun googleCredential(id: String, idToken: String) = CustomCredential(
        GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
        Bundle().apply {
            putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID", id)
            putString("com.google.android.libraries.identity.googleid.BUNDLE_KEY_ID_TOKEN", idToken)
        },
    )

    /** An unsigned JWT with [payload]; googleid reads its claims, the server checks the signature. */
    private fun jwt(payload: String): String {
        fun encode(json: String) = Base64.encodeToString(json.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return "${encode("""{"alg":"RS256"}""")}.${encode(payload)}.c2ln"
    }
}
