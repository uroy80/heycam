package heycam.core.domain.account

import kotlinx.coroutines.flow.StateFlow

/**
 * The account as Settings and Library show it (account-sync design §4.6), read-only. :core:account's
 * AccountRepository is the same object, so modules without a :core:account edge read the account through this.
 */
interface AccountSummary {
    /** False when this build has no sign-in (`heycam.accountsEnabled` off): no Account section, no sign-in anywhere. */
    val isAvailable: Boolean

    val state: StateFlow<AccountState>
}

sealed interface AccountState {
    /** Only at process start on a phone that was signed in, until the account is read back: show nothing yet. */
    data object Loading : AccountState

    data object SignedOut : AccountState

    data class SignedIn(val account: Account) : AccountState
}

/**
 * A signed-in account. [uid] is the only id heycam stores or shares across products (design §9.1); [email] is for
 * display and re-authentication only. Google accounts arrive verified; email accounts after the link (design §4.3).
 */
data class Account(val uid: String, val email: String?, val emailVerified: Boolean, val methods: Set<SignInMethod>) {
    /** Never the email (PLAN P3): ids in logs are cut short. */
    override fun toString() = "Account(uid=${uid.take(6)}…, emailVerified=$emailVerified, methods=$methods)"
}

enum class SignInMethod { GOOGLE, PASSWORD }
