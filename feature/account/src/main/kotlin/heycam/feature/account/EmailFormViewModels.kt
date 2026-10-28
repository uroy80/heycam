package heycam.feature.account

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.PhoneCredentials
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * An email form as typed. The email survives process death (SavedStateHandle); the password lives only in memory,
 * so it never lands in saved state.
 */
data class EmailFormState(
    val email: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val error: AuthError? = null,
)

/** The shared half of the email forms: the fields, one call at a time, and the line for its failure. */
abstract class EmailFormViewModel(private val saved: SavedStateHandle) : ViewModel() {
    private val _state = MutableStateFlow(EmailFormState(email = saved[EMAIL] ?: ""))
    val state: StateFlow<EmailFormState> = _state.asStateFlow()

    fun setEmail(email: String) {
        saved[EMAIL] = email
        _state.update { it.copy(email = email, error = null) }
    }

    fun setPassword(password: String) = _state.update { it.copy(password = password, error = null) }

    /** The address as the server should see it. */
    protected val email: String get() = _state.value.email.trim()

    protected val password: String get() = _state.value.password

    /** Runs [block] unless a call is already running; its result is the error to show, or null. */
    protected fun submit(block: suspend () -> AuthError?) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            var error: AuthError? = null
            try {
                error = block()
            } finally {
                _state.update { it.copy(busy = false, error = error) }
            }
        }
    }

    private companion object {
        const val EMAIL = "email"
    }
}

/**
 * SignInRoute (design §4.2). An unverified account signs in too, and goes on to the verify screen. Opened by Google
 * for an address with a password account ([GoogleLink], design §4.4), it signs in with that address's password and
 * then connects Google; a failed connect leaves the user signed in with the password, as before.
 */
@HiltViewModel
class SignInViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val account: AccountRepository,
    private val googleLink: GoogleLink,
) : EmailFormViewModel(saved) {
    private val _signedIn = Channel<Boolean>(Channel.BUFFERED)

    /** Each sign-in, with whether the email is verified. */
    val signedIn: Flow<Boolean> = _signedIn.receiveAsFlow()

    /** The address Google waits to be connected to, or null for a plain sign-in. */
    val connecting: StateFlow<String?> = googleLink.pending
        .map { it?.email }
        .stateIn(viewModelScope, SharingStarted.Eagerly, googleLink.pending.value?.email)

    init {
        googleLink.pending.value?.let { if (state.value.email.isEmpty()) setEmail(it.email) }
    }

    fun signIn() {
        if (email.isEmpty() || password.isEmpty()) return
        submit {
            when (val result = account.signIn(email, password)) {
                is AuthResult.Done -> {
                    var signedIn = result.value
                    val link = googleLink.pending.value
                    if (link != null && link.email.equals(email, ignoreCase = true)) {
                        googleLink.clear()
                        val linked = account.linkGoogle(link.token)
                        if (linked is AuthResult.Done) signedIn = linked.value
                    }
                    _signedIn.send(signedIn.emailVerified)
                    null
                }
                is AuthResult.Failed -> result.error
            }
        }
    }

    /** Leaving the sign-in screen gives up connecting Google. */
    override fun onCleared() {
        googleLink.clear()
    }
}

/**
 * CreateAccountRoute (design §4.2): 10 or more characters, mirrored from the server's rule. A new account is signed
 * in and unverified, and its verification email is out, so "Send again" waits. The phone's password manager is then
 * offered the new password; whether it is saved does not matter.
 */
@HiltViewModel
class CreateAccountViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val account: AccountRepository,
    private val credentials: PhoneCredentials,
    private val cooldown: VerificationCooldown,
) : EmailFormViewModel(saved) {
    private val _created = Channel<Unit>(Channel.BUFFERED)
    val created: Flow<Unit> = _created.receiveAsFlow()

    /** [activity] hosts the password manager's save prompt; without one there is no prompt. */
    fun create(activity: Context?) {
        if (!canCreate(state.value)) return
        val email = email
        val password = password
        submit {
            when (val result = account.createAccount(email, password)) {
                is AuthResult.Done -> {
                    cooldown.sent(result.value.uid)
                    if (activity != null) credentials.savePassword(activity, email, password)
                    _created.send(Unit)
                    null
                }
                is AuthResult.Failed -> result.error
            }
        }
    }

    companion object {
        /** Firebase's password policy for heycam (design §4.2); the server checks it again. */
        const val MIN_PASSWORD = 10

        fun canCreate(form: EmailFormState) = form.email.isNotBlank() && form.password.length >= MIN_PASSWORD
    }
}

/**
 * ResetPasswordRoute (design §4.2). The screen says the same thing whether or not the address has an account; the
 * repository already turns "no such user" into success.
 */
@HiltViewModel
class ResetPasswordViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val account: AccountRepository,
) : EmailFormViewModel(saved) {
    private val _sent = MutableStateFlow(false)

    /** The link was asked for: the form gives way to the one line. */
    val sent: StateFlow<Boolean> = _sent.asStateFlow()

    fun send() {
        if (email.isEmpty()) return
        submit {
            when (val result = account.sendPasswordReset(email)) {
                is AuthResult.Done -> {
                    _sent.value = true
                    null
                }
                is AuthResult.Failed -> result.error
            }
        }
    }
}
