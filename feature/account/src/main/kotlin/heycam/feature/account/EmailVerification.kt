package heycam.feature.account

import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.common.Clock
import heycam.core.domain.account.AccountState
import java.time.Duration
import java.time.Instant
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest

/**
 * When the last verification email went out, so "Send again" waits [COOLDOWN] (design §4.2) on whichever screen
 * offers it. Kept in memory: after a restart the button works at once, and the server's own limit still applies.
 */
@Singleton
class VerificationCooldown @Inject constructor(private val clock: Clock) {
    private val sent = MutableStateFlow<Pair<String, Instant>?>(null)

    /** A verification email to [uid]'s address just went out. */
    fun sent(uid: String) {
        sent.value = uid to clock.now()
    }

    /** Whole seconds until [uid] may ask again, ticking down once a second to 0. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun secondsLeft(uid: String): Flow<Int> = sent.transformLatest { last ->
        val at = last?.takeIf { it.first == uid }?.second
        while (true) {
            val millis = at?.let { Duration.between(clock.now(), it.plus(COOLDOWN)).toMillis() } ?: 0
            val seconds = if (millis <= 0) 0 else ((millis + 999) / 1000).toInt()
            emit(seconds)
            if (seconds == 0) break
            delay(millis - (seconds - 1) * 1000L) // to the next whole second
        }
    }

    companion object {
        val COOLDOWN: Duration = Duration.ofSeconds(60)
    }
}

/** "I've verified" and "Send again" (design §4.2), for the verify screen and the unverified account screen. */
internal class EmailVerification(private val account: AccountRepository, private val cooldown: VerificationCooldown) {
    /** The seconds "Send again" still waits for the signed-in, unverified account; 0 otherwise. */
    fun resendIn(state: AccountState): Flow<Int> {
        val signedIn = (state as? AccountState.SignedIn)?.account
        return if (signedIn == null || signedIn.emailVerified) flowOf(0) else cooldown.secondsLeft(signedIn.uid)
    }

    /** Reloads the account: true once the link was opened. */
    suspend fun check(): Outcome = when (val result = account.reload()) {
        is AuthResult.Done -> if (result.value.emailVerified) Outcome.Verified else Outcome.NotYet
        is AuthResult.Failed -> Outcome.Failed(result.error)
    }

    /** Sends the link again and starts the cooldown; the error when it was not sent. */
    suspend fun sendAgain(): AuthError? {
        val uid = (account.state.value as? AccountState.SignedIn)?.account?.uid ?: return AuthError.SignInAgain
        return when (val result = account.sendVerificationEmail()) {
            is AuthResult.Done -> {
                cooldown.sent(uid)
                null
            }
            is AuthResult.Failed -> result.error
        }
    }

    sealed interface Outcome {
        data object Verified : Outcome

        data object NotYet : Outcome

        data class Failed(val error: AuthError) : Outcome
    }
}

/** "0:42": the cooldown as the button prints it. */
internal fun cooldownText(seconds: Int): String = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
