package heycam.feature.account

import heycam.core.account.GoogleIdToken
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Google sign-in for an address that already has a password account (design §4.4): the Google token waits here
 * while the user signs in with the password on SignInRoute, which then connects Google. Memory only; leaving the
 * sign-in screen drops it.
 */
@Singleton
class GoogleLink @Inject constructor() {
    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    fun hold(email: String, token: GoogleIdToken) {
        _pending.value = Pending(email, token)
    }

    fun clear() {
        _pending.value = null
    }

    /** [email] is the address both sign-ins share. */
    class Pending(val email: String, val token: GoogleIdToken) {
        override fun toString() = "Pending(…)"
    }
}
