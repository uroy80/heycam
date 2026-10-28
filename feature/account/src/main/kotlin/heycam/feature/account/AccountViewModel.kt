package heycam.feature.account

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GooglePurpose
import heycam.core.account.PhoneCredentials
import heycam.core.domain.account.AccountState
import heycam.core.sync.BackupController
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AccountUiState(
    val account: AccountState = AccountState.Loading,
    /** "Continue with Google" is offered: this build has a Google client and the phone can ask for a token. */
    val googleAvailable: Boolean = false,
    /** This build has backup: the signed-out page talks about it and sign-out offers its two choices. */
    val backupAvailable: Boolean = false,
    /** A call is running; the buttons wait for it. */
    val busy: Boolean = false,
    val error: AuthError? = null,
    /** "I've verified" found the link not opened yet. */
    val notVerifiedYet: Boolean = false,
    /** Seconds until "Send again" works for an unverified account; 0 when it works now. */
    val resendIn: Int = 0,
    /** The sign-out dialog is open. */
    val signOut: SignOutPrompt? = null,
)

/** [unsyncedChanges] is warned about first (design §4.5). */
data class SignOutPrompt(val unsyncedChanges: Int)

/**
 * AccountRoute (design §4.1, §4.4–§4.6): signed out, "Continue with Google"; signed in but unverified, "Send again"
 * and "I've verified"; signed in, sign-out. Google for an address that has a password account hands its token to
 * [GoogleLink] and opens the sign-in screen ([connectWithPassword]), which connects Google after the password.
 * Sign-out goes through [BackupController], which stops backup first and then signs out of the account.
 */
@HiltViewModel
class AccountViewModel @Inject constructor(
    private val account: AccountRepository,
    private val backup: BackupController,
    private val credentials: PhoneCredentials,
    private val googleLink: GoogleLink,
    cooldown: VerificationCooldown,
) : ViewModel() {
    private val verification = EmailVerification(account, cooldown)
    private val local = MutableStateFlow(AccountUiState())
    private val _connectWithPassword = Channel<Unit>(Channel.BUFFERED)

    /** Google found a password account for its address: the sign-in screen takes over (design §4.4). */
    val connectWithPassword: Flow<Unit> = _connectWithPassword.receiveAsFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val resendIn = account.state.flatMapLatest { verification.resendIn(it) }

    val uiState: StateFlow<AccountUiState> = combine(account.state, local, resendIn) { state, ui, seconds ->
        ui.copy(
            account = state,
            googleAvailable = credentials.isGoogleAvailable(),
            backupAvailable = backup.isAvailable,
            resendIn = seconds,
            // A dialog or line from before a sign-out or sign-in is stale.
            signOut = ui.signOut.takeIf { state is AccountState.SignedIn },
            notVerifiedYet = ui.notVerifiedYet && state is AccountState.SignedIn,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AccountUiState(account = account.state.value))

    /** "Continue with Google" (design §4.1). [activity] hosts Google's account picker. */
    fun continueWithGoogle(activity: Context) = work {
        when (val token = credentials.googleIdToken(activity, GooglePurpose.SIGN_IN)) {
            is AuthResult.Failed -> fail(token.error)
            is AuthResult.Done -> when (val result = account.signInWithGoogle(token.value)) {
                is AuthResult.Done -> Unit
                is AuthResult.Failed -> {
                    val error = result.error
                    if (error is AuthError.LinkWithPassword) {
                        googleLink.hold(error.email ?: token.value.email, token.value)
                        _connectWithPassword.send(Unit)
                    } else {
                        fail(error)
                    }
                }
            }
        }
    }

    /** "I've verified" on the unverified account (design §4.6). */
    fun checkVerified() = work {
        when (val outcome = verification.check()) {
            EmailVerification.Outcome.Verified -> Unit
            EmailVerification.Outcome.NotYet -> local.update { it.copy(notVerifiedYet = true) }
            is EmailVerification.Outcome.Failed -> fail(outcome.error)
        }
    }

    /** "Send again", which waits out the cooldown. */
    fun sendAgain() {
        if (uiState.value.resendIn > 0) return
        work { verification.sendAgain()?.let { fail(it) } }
    }

    /** "Sign out": counts what is not backed up yet, then opens the dialog. */
    fun askSignOut() = work {
        val unsynced = backup.unsyncedChanges()
        local.update { it.copy(signOut = SignOutPrompt(unsynced)) }
    }

    fun dismissSignOut() = local.update { it.copy(signOut = null) }

    /** The dialog's "Sign out" with its two choices (design §4.5); both are ignored in a build without backup. */
    fun signOut(removeKey: Boolean, removeRestoredScans: Boolean) {
        local.update { it.copy(signOut = null) }
        work {
            val available = backup.isAvailable
            backup.signOut(removeKey = removeKey && available, removeRestoredScans = removeRestoredScans && available)
        }
    }

    fun dismissError() = local.update { it.copy(error = null, notVerifiedYet = false) }

    private fun fail(error: AuthError) = local.update { it.copy(error = error) }

    /** Runs [block] unless a call is already running; a new call clears the last line. */
    private fun work(block: suspend () -> Unit) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, error = null, notVerifiedYet = false) }
        viewModelScope.launch {
            try {
                block()
            } finally {
                local.update { it.copy(busy = false) }
            }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
