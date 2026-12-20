package heycam.core.account

import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.core.content.edit
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [AccountRepository] on Firebase Auth. [firebase] starts Firebase, so it is called only by a sign-in, a password
 * reset, or at process start when [marks] says this phone is signed in.
 */
class FirebaseAccountRepository(
    private val firebase: () -> FirebaseAuth,
    private val marks: SharedPreferences,
    private val network: NetworkMonitor,
    private val phone: PhoneCredentials,
    private val picture: ProfilePhoto,
    private val log: HeycamLog,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val timeout: Duration = 20.seconds,
) : AccountRepository {
    override val isAvailable: Boolean = true

    private val signedInBefore = marks.getBoolean(SIGNED_IN, false)
    private val mutableState = MutableStateFlow(if (signedInBefore) AccountState.Loading else AccountState.SignedOut)
    override val state: StateFlow<AccountState> = mutableState.asStateFlow()
    override val photo: StateFlow<Bitmap?> = picture.bitmap
    private val listening = AtomicBoolean(false)

    init {
        if (signedInBefore) {
            scope.launch(io) {
                try {
                    publish(auth().currentUser)
                } catch (e: IllegalStateException) { // Firebase did not start
                    log.w(TAG, "Account not read: ${e.javaClass.simpleName}")
                    mutableState.value = AccountState.SignedOut
                }
            }
        }
    }

    override suspend fun signInWithGoogle(token: GoogleIdToken): AuthResult<Account> = call(AuthOperation.SIGN_IN_WITH_GOOGLE) { auth ->
        auth.signInWithCredential(GoogleAuthProvider.getCredential(token.idToken, null)).await()
        current(auth)
    }

    override suspend fun createAccount(email: String, password: String): AuthResult<Account> {
        val created = call(AuthOperation.CREATE_ACCOUNT) { auth ->
            auth.createUserWithEmailAndPassword(email, password).await()
            current(auth)
        }
        // The account exists now, whatever happens to the email: the verify screen can send it again.
        if (created is AuthResult.Done) sendVerificationEmail()
        return created
    }

    override suspend fun signIn(email: String, password: String): AuthResult<Account> = call(AuthOperation.SIGN_IN) { auth ->
        auth.signInWithEmailAndPassword(email, password).await()
        current(auth)
    }

    override suspend fun sendVerificationEmail(): AuthResult<Unit> = call(AuthOperation.SEND_VERIFICATION) { auth ->
        user(auth).sendEmailVerification().await()
    }

    override suspend fun reload(): AuthResult<Account> = call(AuthOperation.RELOAD) { auth ->
        user(auth).reload().await()
        if (user(auth).isEmailVerified) user(auth).getIdToken(true).await()
        current(auth)
    }

    override suspend fun sendPasswordReset(email: String): AuthResult<Unit> = call(AuthOperation.RESET_PASSWORD, sameAsDone = Unit) { auth ->
        auth.sendPasswordResetEmail(email).await()
    }

    override suspend fun linkGoogle(token: GoogleIdToken): AuthResult<Account> = call(AuthOperation.LINK_GOOGLE) { auth ->
        user(auth).linkWithCredential(GoogleAuthProvider.getCredential(token.idToken, null)).await()
        current(auth)
    }

    override suspend fun reauthenticateWithPassword(password: String): AuthResult<Unit> = call(AuthOperation.REAUTH_PASSWORD) { auth ->
        val user = user(auth)
        user.reauthenticate(EmailAuthProvider.getCredential(user.email.orEmpty(), password)).await()
    }

    override suspend fun reauthenticateWithGoogle(token: GoogleIdToken): AuthResult<Unit> = call(AuthOperation.REAUTH_GOOGLE) { auth ->
        val user = user(auth)
        val expected = user.providerData.firstOrNull { it.providerId == GoogleAuthProvider.PROVIDER_ID }?.email ?: user.email
        if (expected != null && !expected.equals(token.email, ignoreCase = true)) throw Refused(AuthError.WrongAccount(expected))
        user.reauthenticate(GoogleAuthProvider.getCredential(token.idToken, null)).await()
    }

    override suspend fun signOut() {
        if (mutableState.value == AccountState.SignedOut) return
        withContext(io) { auth().signOut() }
        publish(null)
        forgetOnPhone()
    }

    override suspend fun deleteAccount(): AuthResult<Unit> {
        val deleted = call(AuthOperation.DELETE_ACCOUNT) { auth ->
            user(auth).delete().await()
            publish(null)
        }
        if (deleted is AuthResult.Done) forgetOnPhone()
        return deleted
    }

    /** Play services may never answer; the account is already signed out, so heycam does not wait for long. */
    private suspend fun forgetOnPhone() {
        withTimeoutOrNull(timeout) { phone.clear() }
    }

    private class Refused(val error: AuthError) : Exception()

    private fun user(auth: FirebaseAuth): FirebaseUser = auth.currentUser ?: throw Refused(AuthError.SignInAgain)

    private fun current(auth: FirebaseAuth): Account = user(auth).also(::publish).toAccount()

    private fun auth(): FirebaseAuth {
        val auth = firebase()
        // Sign-outs heycam did not ask for: the account was deleted or its session ended on the server. Firebase calls
        // the listener once when it is added, with the account it has.
        if (listening.compareAndSet(false, true)) auth.addAuthStateListener { publish(it.currentUser) }
        return auth
    }

    private fun publish(user: FirebaseUser?) {
        marks.edit { if (user != null) putBoolean(SIGNED_IN, true) else remove(SIGNED_IN) }
        mutableState.value = if (user != null) AccountState.SignedIn(user.toAccount()) else AccountState.SignedOut
        picture.show(user?.pictureLink())
    }

    /** @param sameAsDone what a failure that must look like success returns (see [AuthErrorMapper.map]). */
    private suspend fun <T> call(operation: AuthOperation, sameAsDone: T? = null, block: suspend (FirebaseAuth) -> T): AuthResult<T> {
        if (!network.isOnline()) return AuthResult.Failed(AuthError.Offline)
        val failure = try {
            return AuthResult.Done(withContext(io) { withTimeout(timeout) { block(auth()) } })
        } catch (e: Refused) {
            return AuthResult.Failed(e.error)
        } catch (_: TimeoutCancellationException) {
            AuthFailure(AuthFailure.Kind.TIMEOUT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // Firebase reports through many exception types; every one becomes an AuthError
            log.w(TAG, "$operation failed: ${e.javaClass.simpleName}") // class only: messages may hold the email (P3)
            e.toAuthFailure()
        }
        val email = (state.value as? AccountState.SignedIn)?.account?.email
        val error = AuthErrorMapper.map(failure, operation, network.isOnline(), email)
        return if (error == null && sameAsDone != null) AuthResult.Done(sameAsDone) else AuthResult.Failed(error ?: AuthError.Failed)
    }

    private companion object {
        const val TAG = "Account"
        const val SIGNED_IN = "signedIn"
    }
}

/** The name of [FirebaseAccountRepository]'s one preference: whether to start Firebase with the app. */
internal const val ACCOUNT_PREFERENCES = "account"

/** Like the name, an email account that connected Google later has it only under its Google entry. */
private fun FirebaseUser.pictureLink(): String? = (listOf(photoUrl) + providerData.map { it.photoUrl }).firstNotNullOfOrNull { it?.toString() }

private fun FirebaseUser.toAccount() = Account(
    uid = uid,
    email = email,
    emailVerified = isEmailVerified,
    methods = providerData.mapNotNullTo(mutableSetOf()) {
        when (it.providerId) {
            GoogleAuthProvider.PROVIDER_ID -> SignInMethod.GOOGLE
            EmailAuthProvider.PROVIDER_ID -> SignInMethod.PASSWORD
            else -> null
        }
    },
    // An email account that connected Google later has the name only under its Google entry.
    name = (listOf(displayName) + providerData.map { it.displayName }).firstOrNull { !it.isNullOrBlank() }?.trim(),
)

/** Subclasses first: a weak password is also an invalid credential. */
internal fun Exception.toAuthFailure(): AuthFailure {
    val kind = when (this) {
        is FirebaseAuthWeakPasswordException -> AuthFailure.Kind.WEAK_PASSWORD
        is FirebaseAuthInvalidCredentialsException -> AuthFailure.Kind.INVALID_CREDENTIALS
        is FirebaseAuthInvalidUserException -> AuthFailure.Kind.INVALID_USER
        is FirebaseAuthUserCollisionException -> AuthFailure.Kind.USER_COLLISION
        is FirebaseAuthRecentLoginRequiredException -> AuthFailure.Kind.RECENT_LOGIN_REQUIRED
        is FirebaseAuthException -> AuthFailure.Kind.AUTH
        is FirebaseTooManyRequestsException -> AuthFailure.Kind.TOO_MANY_REQUESTS
        is FirebaseNetworkException -> AuthFailure.Kind.NETWORK
        else -> AuthFailure.Kind.OTHER
    }
    return AuthFailure(kind, (this as? FirebaseAuthException)?.errorCode, (this as? FirebaseAuthUserCollisionException)?.email)
}
