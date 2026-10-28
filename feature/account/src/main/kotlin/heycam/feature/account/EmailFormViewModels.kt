package heycam.feature.account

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
    /**
     * "Continue with Google" is offered beside the form: the address turned out to have an account the password does
     * not open, which may be a Google account (design §4.4). Stays once shown.
     */
    val offerGoogle: Boolean = false,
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

    /** Shows "Continue with Google" beside the form from now on. */
    protected fun offerGoogle() = _state.update { it.copy(offerGoogle = true) }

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
 * A finished sign-in. [verified] goes on to the account page, otherwise to the verify screen. [withPassword]: the
 * phone's password manager may offer to save what was typed. [googleNotConnected]: Google waited to be connected to
 * this account and could not be (design §4.4); the account page says so once.
 */
data class SignInDone(val verified: Boolean, val withPassword: Boolean = true, val googleNotConnected: Boolean = false)

/**
 * SignInRoute (design §4.2). An unverified account signs in too, and goes on to the verify screen. Opened by Google
 * for an address with a password account ([GoogleLink], design §4.4), it signs in with that address's password and
 * then connects Google; a failed connect leaves the user signed in with the password, and [SignInDone] says so. A
 * wrong password offers "Continue with Google" too, for an address that signed up with Google (design §4.4).
 */
@HiltViewModel
class SignInViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val account: AccountRepository,
    private val googleLink: GoogleLink,
    private val google: GoogleSignIn,
) : EmailFormViewModel(saved) {
    private val _signedIn = Channel<SignInDone>(Channel.BUFFERED)

    /** Each finished sign-in. */
    val signedIn: Flow<SignInDone> = _signedIn.receiveAsFlow()

    /** The screen's Activity, for Google's account picker. */
    val host = PromptHost()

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
                    var googleNotConnected = false
                    val link = googleLink.pending.value
                    if (link != null && link.email.equals(email, ignoreCase = true)) {
                        googleLink.clear()
                        when (val linked = account.linkGoogle(link.token)) {
                            is AuthResult.Done -> signedIn = linked.value
                            is AuthResult.Failed -> googleNotConnected = true
                        }
                    }
                    _signedIn.send(SignInDone(verified = signedIn.emailVerified, googleNotConnected = googleNotConnected))
                    null
                }
                is AuthResult.Failed -> result.error.also { if (it == AuthError.WrongCredentials && google.isAvailable) offerGoogle() }
            }
        }
    }

    /** "Continue with Google" beside a wrong password. A password account for Google's address fills it in here. */
    fun continueWithGoogle() = submit {
        when (val outcome = google.signIn(host)) {
            GoogleSignIn.Outcome.SignedIn -> {
                _signedIn.send(SignInDone(verified = true, withPassword = false))
                null
            }
            is GoogleSignIn.Outcome.NeedsPassword -> {
                setEmail(outcome.email)
                null
            }
            is GoogleSignIn.Outcome.Failed -> outcome.error
        }
    }

    /** Leaving the sign-in screen gives up connecting Google. */
    override fun onCleared() {
        googleLink.clear()
    }
}

/** What the create screen does next. */
enum class CreateAccountEvent {
    /** The account exists, unverified, and its link is out: the verify screen. */
    CREATED,

    /** "Continue with Google" signed in instead: the account page. */
    SIGNED_IN_WITH_GOOGLE,

    /** Google's address has a password account: the sign-in screen connects Google after the password. */
    CONNECT_WITH_PASSWORD,
}

/**
 * CreateAccountRoute (design §4.2): 10 or more characters, mirrored from the server's rule. A new account is signed
 * in and unverified, and its verification email is out, so "Send again" waits. The phone's password manager is then
 * offered the new password on the Activity showing the screen at that moment; whether it is saved does not matter.
 * An address that already has an account offers "Continue with Google" too, for one that signed up with Google.
 */
@HiltViewModel
class CreateAccountViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val account: AccountRepository,
    private val credentials: PhoneCredentials,
    private val cooldown: VerificationCooldown,
    private val google: GoogleSignIn,
) : EmailFormViewModel(saved) {
    private val _events = Channel<CreateAccountEvent>(Channel.BUFFERED)
    val events: Flow<CreateAccountEvent> = _events.receiveAsFlow()

    /** The screen's Activity, for the password manager's save prompt and Google's account picker. */
    val host = PromptHost()

    fun create() {
        if (!canCreate(state.value)) return
        val email = email
        val password = password
        submit {
            when (val result = account.createAccount(email, password)) {
                is AuthResult.Done -> {
                    cooldown.sent(result.value.uid)
                    // Read now, after the network call: the Activity on screen, never one kept across it.
                    host.current?.let { activity -> credentials.savePassword(activity, email, password) }
                    _events.send(CreateAccountEvent.CREATED)
                    null
                }
                is AuthResult.Failed -> result.error.also { if (it == AuthError.EmailInUse && google.isAvailable) offerGoogle() }
            }
        }
    }

    fun continueWithGoogle() = submit {
        when (val outcome = google.signIn(host)) {
            GoogleSignIn.Outcome.SignedIn -> {
                _events.send(CreateAccountEvent.SIGNED_IN_WITH_GOOGLE)
                null
            }
            is GoogleSignIn.Outcome.NeedsPassword -> {
                _events.send(CreateAccountEvent.CONNECT_WITH_PASSWORD)
                null
            }
            is GoogleSignIn.Outcome.Failed -> outcome.error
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
