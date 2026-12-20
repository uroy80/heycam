package heycam.core.testing.account

import android.content.Context
import android.graphics.Bitmap
import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.Entitlement
import heycam.core.account.EntitlementRepository
import heycam.core.account.GoogleIdToken
import heycam.core.account.GooglePurpose
import heycam.core.account.PhoneCredentials
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * [AccountRepository] for tests (account-sync design §3.6): accounts in memory, with Firebase's rules where the screens
 * depend on them. Email accounts need 10 or more characters and start unverified until [openVerificationLink]; a
 * Google token signs in verified, or asks for the password when the address has a password account (design §4.4).
 * [online] false makes every call fail with [AuthError.Offline]; [failNext] fails the next call with any error.
 */
class FakeAccountRepository(override val isAvailable: Boolean = true) : AccountRepository {
    override val state = MutableStateFlow<AccountState>(AccountState.SignedOut)
    override val photo = MutableStateFlow<Bitmap?>(null)

    /** False: every call but [signOut] fails with [AuthError.Offline], and nothing changes (design §4.6). */
    @Volatile var online: Boolean = true

    /** Answered once by the next call instead of the fake's own rules. */
    @Volatile var failNext: AuthError? = null

    private val accounts = Collections.synchronizedMap(mutableMapOf<String, Stored>())
    private val _calls = Collections.synchronizedList(mutableListOf<String>())

    /** The calls made, in order: "signIn", "createAccount", "reload", … */
    val calls: List<String> get() = synchronized(_calls) { _calls.toList() }

    /** Verification emails sent, by address. */
    val verificationEmails: List<String> get() = synchronized(_verifications) { _verifications.toList() }
    private val _verifications = Collections.synchronizedList(mutableListOf<String>())

    /** Password-reset emails asked for, by address, whether or not the address has an account. */
    val resetEmails: List<String> get() = synchronized(_resets) { _resets.toList() }
    private val _resets = Collections.synchronizedList(mutableListOf<String>())

    /** An existing email account, as if created earlier. */
    fun addPasswordAccount(email: String, password: String, verified: Boolean = true) {
        accounts[key(email)] = Stored(email, password, verified, setOf(SignInMethod.PASSWORD))
    }

    /** An existing Google account, as if it signed in earlier. */
    fun addGoogleAccount(email: String) {
        accounts[key(email)] = Stored(email, password = null, verified = true, methods = setOf(SignInMethod.GOOGLE))
    }

    /** The user opened the link in [email]'s inbox; the next [reload] sees it. */
    fun openVerificationLink(email: String) {
        accounts.computeIfPresent(key(email)) { _, stored -> stored.copy(verified = true) }
    }

    /** The account is deleted elsewhere; the state stays until the app finds out. */
    fun deleteElsewhere(email: String) {
        accounts.remove(key(email))
    }

    /** Signs in directly, for tests that start signed in. */
    fun signInAs(email: String, verified: Boolean = true, method: SignInMethod = SignInMethod.PASSWORD) {
        val stored = accounts.getOrPut(key(email)) {
            Stored(email, password = if (method == SignInMethod.PASSWORD) "correct horse" else null, verified, setOf(method))
        }
        state.value = AccountState.SignedIn(stored.account())
    }

    override suspend fun signInWithGoogle(token: GoogleIdToken) = call("signInWithGoogle") {
        val stored = accounts[key(token.email)]
        when {
            stored == null -> done(Stored(token.email, null, verified = true, setOf(SignInMethod.GOOGLE)).also { accounts[key(token.email)] = it })
            SignInMethod.GOOGLE in stored.methods -> done(stored)
            else -> AuthResult.Failed(AuthError.LinkWithPassword(stored.email))
        }
    }

    override suspend fun createAccount(email: String, password: String) = call("createAccount") {
        when {
            !email.contains('@') -> AuthResult.Failed(AuthError.InvalidEmail)
            accounts.containsKey(key(email)) -> AuthResult.Failed(AuthError.EmailInUse)
            password.length < MIN_PASSWORD -> AuthResult.Failed(AuthError.WeakPassword)
            else -> {
                val stored = Stored(email, password, verified = false, setOf(SignInMethod.PASSWORD))
                accounts[key(email)] = stored
                _verifications += email
                done(stored)
            }
        }
    }

    override suspend fun signIn(email: String, password: String) = call("signIn") {
        val stored = accounts[key(email)]
        if (stored?.password != null && stored.password == password) done(stored) else AuthResult.Failed(AuthError.WrongCredentials)
    }

    override suspend fun sendVerificationEmail() = call("sendVerificationEmail") {
        val stored = current() ?: return@call AuthResult.Failed(AuthError.SignInAgain)
        _verifications += stored.email
        AuthResult.Done(Unit)
    }

    override suspend fun reload() = call("reload") {
        val stored = current() ?: return@call AuthResult.Failed(AuthError.AccountGone)
        done(stored)
    }

    override suspend fun sendPasswordReset(email: String) = call("sendPasswordReset") {
        _resets += email
        AuthResult.Done(Unit)
    }

    override suspend fun linkGoogle(token: GoogleIdToken) = call("linkGoogle") {
        val stored = current() ?: return@call AuthResult.Failed(AuthError.SignInAgain)
        if (!stored.email.equals(token.email, ignoreCase = true)) return@call AuthResult.Failed(AuthError.WrongAccount(stored.email))
        done(stored.copy(methods = stored.methods + SignInMethod.GOOGLE, verified = true).also { accounts[key(it.email)] = it })
    }

    override suspend fun reauthenticateWithPassword(password: String) = call("reauthenticateWithPassword") {
        val stored = current() ?: return@call AuthResult.Failed(AuthError.AccountGone)
        if (stored.password == password) AuthResult.Done(Unit) else AuthResult.Failed(AuthError.WrongCredentials)
    }

    override suspend fun reauthenticateWithGoogle(token: GoogleIdToken) = call("reauthenticateWithGoogle") {
        val stored = current() ?: return@call AuthResult.Failed(AuthError.AccountGone)
        if (stored.email.equals(token.email, ignoreCase = true)) AuthResult.Done(Unit) else AuthResult.Failed(AuthError.WrongAccount(stored.email))
    }

    override suspend fun signOut() {
        _calls += "signOut"
        state.value = AccountState.SignedOut
    }

    override suspend fun deleteAccount() = call("deleteAccount") {
        val stored = current() ?: return@call AuthResult.Failed(AuthError.AccountGone)
        accounts.remove(key(stored.email))
        state.value = AccountState.SignedOut
        AuthResult.Done(Unit)
    }

    private inline fun <T> call(name: String, block: () -> AuthResult<T>): AuthResult<T> {
        _calls += name
        failNext?.let { error ->
            failNext = null
            return AuthResult.Failed(error)
        }
        if (!online) return AuthResult.Failed(AuthError.Offline)
        return block()
    }

    /** The signed-in account as stored now, or null when signed out or deleted elsewhere. */
    private fun current(): Stored? = (state.value as? AccountState.SignedIn)?.account?.email?.let { accounts[key(it)] }

    private fun done(stored: Stored): AuthResult<Account> {
        val account = stored.account()
        state.value = AccountState.SignedIn(account)
        return AuthResult.Done(account)
    }

    private data class Stored(val email: String, val password: String?, val verified: Boolean, val methods: Set<SignInMethod>) {
        fun account() = Account(uidOf(email), email, verified, methods)
    }

    companion object {
        /** Firebase's password policy for heycam's project (design §4.2). */
        const val MIN_PASSWORD = 10

        /** A stable, valid uid per address, the same in every test run. */
        fun uidOf(email: String): String = "fakeuid" + email.lowercase().hashCode().toUInt().toString(16).padStart(8, '0')

        private fun key(email: String) = email.trim().lowercase()
    }
}

/**
 * [PhoneCredentials] for tests: Google's picker answers with [googleEmail]'s token, or with [nextGoogleResult] once
 * (say [AuthError.Cancelled] or [AuthError.NoGoogleAccount]). Saved passwords and clears are counted, never stored.
 */
class FakePhoneCredentials(var googleAvailable: Boolean = true, var googleEmail: String = "ada@gmail.com") : PhoneCredentials {
    @Volatile var nextGoogleResult: AuthResult<GoogleIdToken>? = null

    private val _requests = Collections.synchronizedList(mutableListOf<GooglePurpose>())
    val requests: List<GooglePurpose> get() = synchronized(_requests) { _requests.toList() }

    @Volatile var passwordsSaved = 0
        private set

    @Volatile var clears = 0
        private set

    override fun isGoogleAvailable(): Boolean = googleAvailable

    override suspend fun googleIdToken(activity: Context, purpose: GooglePurpose): AuthResult<GoogleIdToken> {
        _requests += purpose
        nextGoogleResult?.let {
            nextGoogleResult = null
            return it
        }
        if (!googleAvailable) return AuthResult.Failed(AuthError.GoogleUnavailable)
        return AuthResult.Done(GoogleIdToken(idToken = "fake-id-token", email = googleEmail))
    }

    override suspend fun savePassword(activity: Context, email: String, password: String): Boolean {
        passwordsSaved++
        return true
    }

    override suspend fun clear() {
        clears++
    }
}

/** [EntitlementRepository] for tests: [entitlement] is what the server holds; null is a failed read. */
class FakeEntitlementRepository(@Volatile var entitlement: Entitlement? = Entitlement.FREE) : EntitlementRepository {
    override suspend fun read(): Entitlement? = entitlement
}
