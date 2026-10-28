package heycam.feature.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GooglePurpose
import heycam.core.account.PhoneCredentials
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import heycam.core.sync.BackupController
import heycam.core.sync.BackupError
import heycam.core.sync.BackupResult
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

private const val STOP_TIMEOUT_MS = 5_000L

/** The signed-in account's email, or "" when there is none (yet). */
private val AccountState.email: String get() = (this as? AccountState.SignedIn)?.account?.email.orEmpty()

data class VerifyEmailUiState(
    val email: String = "",
    val busy: Boolean = false,
    val notVerifiedYet: Boolean = false,
    val error: AuthError? = null,
    val resendIn: Int = 0,
)

/** What the verify screen does next. */
enum class VerifyEmailEvent { VERIFIED, SIGNED_OUT }

/**
 * VerifyEmailRoute (design §4.2, §4.6): "I've verified", "Send again" after its cooldown, "Use a different email",
 * whose sign-out runs to its end even if the screen closes meanwhile ([LastingCalls]).
 */
@HiltViewModel
class VerifyEmailViewModel @Inject constructor(
    private val account: AccountRepository,
    private val backup: BackupController,
    private val lasting: LastingCalls,
    cooldown: VerificationCooldown,
) : ViewModel() {
    private val verification = EmailVerification(account, cooldown)
    private val local = MutableStateFlow(VerifyEmailUiState())
    private val _events = Channel<VerifyEmailEvent>(Channel.BUFFERED)
    val events: Flow<VerifyEmailEvent> = _events.receiveAsFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<VerifyEmailUiState> = combine(
        account.state,
        local,
        account.state.flatMapLatest { verification.resendIn(it) },
    ) { state, ui, seconds ->
        ui.copy(email = state.email, resendIn = seconds)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), VerifyEmailUiState(email = account.state.value.email))

    fun checkVerified() = work {
        when (val outcome = verification.check()) {
            EmailVerification.Outcome.Verified -> _events.send(VerifyEmailEvent.VERIFIED)
            EmailVerification.Outcome.NotYet -> local.update { it.copy(notVerifiedYet = true) }
            is EmailVerification.Outcome.Failed -> local.update { it.copy(error = outcome.error) }
        }
    }

    fun sendAgain() {
        if (uiState.value.resendIn > 0) return
        work { verification.sendAgain()?.let { error -> local.update { it.copy(error = error) } } }
    }

    /** "Use a different email": signs this one out (no backup can exist before verification, design §4.3). */
    fun useDifferentEmail() = work {
        lasting.run { backup.signOut(removeKey = false, removeRestoredScans = false) }
        _events.send(VerifyEmailEvent.SIGNED_OUT)
    }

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
}

data class ReauthUiState(
    val email: String = "",
    /** The account has a password: the sheet asks for it. */
    val usesPassword: Boolean = true,
    /** The account signs in with Google: "Continue with Google". */
    val usesGoogle: Boolean = false,
    val password: String = "",
    val busy: Boolean = false,
    val error: AuthError? = null,
)

/**
 * ReauthRoute (design §4.5): the password, or Google with the same account, before a destructive action. Another
 * Google account fails before anything reaches the server ([AuthError.WrongAccount]). Nothing is retried on its own.
 */
@HiltViewModel
class ReauthViewModel @Inject constructor(
    private val account: AccountRepository,
    private val credentials: PhoneCredentials,
) : ViewModel() {
    private val local = MutableStateFlow(ReauthUiState())
    private val _done = Channel<Unit>(Channel.BUFFERED)

    /** The sheet's Activity, for Google's account picker. */
    val host = PromptHost()

    /** Re-authentication succeeded. */
    val done: Flow<Unit> = _done.receiveAsFlow()

    val uiState: StateFlow<ReauthUiState> = combine(account.state, local) { state, ui ->
        val signedIn = (state as? AccountState.SignedIn)?.account
        val methods = signedIn?.methods.orEmpty()
        ui.copy(
            email = state.email,
            // An account with no method on record still gets the password route. A Google account always gets the
            // button: where this phone cannot ask Google, the button says so ("Couldn't sign in. Try again.").
            usesPassword = SignInMethod.PASSWORD in methods || methods.isEmpty(),
            usesGoogle = SignInMethod.GOOGLE in methods,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), ReauthUiState(email = account.state.value.email))

    fun setPassword(password: String) = local.update { it.copy(password = password, error = null) }

    fun continueWithPassword() {
        val password = local.value.password
        if (password.isEmpty()) return
        work { account.reauthenticateWithPassword(password) }
    }

    /** Google's account picker, which offers the accounts that already signed in to heycam first. */
    fun continueWithGoogle() = work {
        when (val token = credentials.googleIdToken(host, GooglePurpose.REAUTH)) {
            is AuthResult.Failed -> token
            is AuthResult.Done -> account.reauthenticateWithGoogle(token.value)
        }
    }

    private fun work(block: suspend () -> AuthResult<Unit>) {
        if (local.value.busy) return
        local.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            var error: AuthError? = null
            try {
                when (val result = block()) {
                    is AuthResult.Done -> _done.send(Unit)
                    is AuthResult.Failed -> error = result.error
                }
            } finally {
                local.update { it.copy(busy = false, error = error) }
            }
        }
    }
}

data class DeleteAccountUiState(
    val email: String = "",
    /** The account has a backup to lose too (this build has backup). */
    val backupAvailable: Boolean = false,
    val busy: Boolean = false,
    val error: BackupError? = null,
)

/** What the delete screen does next. */
enum class DeleteAccountEvent {
    /** The server wants a fresher sign-in: confirm again, then delete. */
    REAUTHENTICATE,
    DELETED,
}

/**
 * DeleteAccountRoute (design §8.1): after "Confirm it's you", [BackupController.deleteAccount] stops backup, deletes
 * the account and then this phone's keys, and runs to its end even if the screen closes meanwhile ([LastingCalls]).
 * On any failure nothing on the phone is deleted, and the screen says so.
 */
@HiltViewModel
class DeleteAccountViewModel @Inject constructor(
    account: AccountRepository,
    private val backup: BackupController,
    private val lasting: LastingCalls,
) : ViewModel() {
    private val local = MutableStateFlow(DeleteAccountUiState(backupAvailable = backup.isAvailable))
    private val _events = Channel<DeleteAccountEvent>(Channel.BUFFERED)
    val events: Flow<DeleteAccountEvent> = _events.receiveAsFlow()

    val uiState: StateFlow<DeleteAccountUiState> = combine(account.state, local) { state, ui ->
        // Once deleted the account is gone from the state; keep showing the address it had.
        if (state is AccountState.SignedIn) ui.copy(email = state.email) else ui
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), local.value.copy(email = account.state.value.email))

    init {
        local.update { it.copy(email = account.state.value.email) }
    }

    /** Runs after ReauthRoute succeeded for [ReauthReason.DELETE_ACCOUNT]. */
    fun delete() {
        if (local.value.busy) return
        local.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            var error: BackupError? = null
            try {
                when (val result = lasting.run { backup.deleteAccount() }) {
                    BackupResult.Done -> _events.send(DeleteAccountEvent.DELETED)
                    is BackupResult.Failed -> {
                        val auth = (result.error as? BackupError.Auth)?.error
                        if (auth == AuthError.RecentLoginRequired) _events.send(DeleteAccountEvent.REAUTHENTICATE) else error = result.error
                    }
                }
            } finally {
                local.update { it.copy(busy = false, error = error) }
            }
        }
    }
}
