package heycam.core.domain.account

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The account as Settings and Library show it (account-sync design §4.6), read-only. :core:account's
 * AccountRepository is the same object, so modules without a :core:account edge read the account through this.
 */
interface AccountSummary {
    /** False when this build has no sign-in (`heycam.accountsEnabled` off): no Account section, no sign-in anywhere. */
    val isAvailable: Boolean

    val state: StateFlow<AccountState>

    /** The picture on the signed-in Google account; null without one, or until it is on the phone. */
    val photo: StateFlow<Bitmap?> get() = NO_PHOTO
}

private val NO_PHOTO: StateFlow<Bitmap?> = MutableStateFlow(null)

sealed interface AccountState {
    /** Only at process start on a phone that was signed in, until the account is read back: show nothing yet. */
    data object Loading : AccountState

    data object SignedOut : AccountState

    data class SignedIn(val account: Account) : AccountState
}

/**
 * A signed-in account. [uid] is the only id heycam stores or shares across products (design §9.1); [email] is for
 * display and re-authentication only. Google accounts arrive verified; email accounts after the link (design §4.3).
 * [name] is the one on the Google account, for display only; email accounts have none.
 */
data class Account(
    val uid: String,
    val email: String?,
    val emailVerified: Boolean,
    val methods: Set<SignInMethod>,
    val name: String? = null,
) {
    /** "Ada" of "Ada Lovelace", for the greeting. */
    val firstName: String? get() = name?.trim()?.substringBefore(' ')?.ifEmpty { null }

    /** Never the email or the name (PLAN P3): ids in logs are cut short. */
    override fun toString() = "Account(uid=${uid.take(6)}…, emailVerified=$emailVerified, methods=$methods)"
}

enum class SignInMethod { GOOGLE, PASSWORD }
