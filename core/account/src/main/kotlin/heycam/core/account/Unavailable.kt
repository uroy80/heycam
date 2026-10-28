package heycam.core.account

import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The account binding until Firebase arrives (wave 3): always signed out, and nothing can sign in. [isAvailable]
 * follows the build flag, so debug builds show the account screens while release builds show none.
 */
class UnavailableAccountRepository(override val isAvailable: Boolean) : AccountRepository {
    override val state: StateFlow<AccountState> = MutableStateFlow(AccountState.SignedOut).asStateFlow()

    override suspend fun signInWithGoogle(token: GoogleIdToken): AuthResult<Account> = unavailable

    override suspend fun createAccount(email: String, password: String): AuthResult<Account> = unavailable

    override suspend fun signIn(email: String, password: String): AuthResult<Account> = unavailable

    override suspend fun sendVerificationEmail(): AuthResult<Unit> = unavailable

    override suspend fun reload(): AuthResult<Account> = unavailable

    override suspend fun sendPasswordReset(email: String): AuthResult<Unit> = unavailable

    override suspend fun linkGoogle(token: GoogleIdToken): AuthResult<Account> = unavailable

    override suspend fun reauthenticateWithPassword(password: String): AuthResult<Unit> = unavailable

    override suspend fun reauthenticateWithGoogle(token: GoogleIdToken): AuthResult<Unit> = unavailable

    override suspend fun signOut() = Unit

    override suspend fun deleteAccount(): AuthResult<Unit> = unavailable

    private val unavailable = AuthResult.Failed(AuthError.Unavailable)
}

/** The entitlement binding until Firebase arrives: nobody is signed in, so there is nothing to read. */
class UnavailableEntitlementRepository : EntitlementRepository {
    override suspend fun read(): Entitlement? = null
}
