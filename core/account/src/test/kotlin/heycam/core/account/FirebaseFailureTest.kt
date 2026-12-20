package heycam.core.account

import com.google.common.truth.Truth.assertThat
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Firebase's exceptions as [AuthFailure]: a subclass is not mistaken for its parent. */
@RunWith(RobolectricTestRunner::class)
class FirebaseFailureTest {
    @Test
    fun everyExceptionHasItsKind() {
        mapOf(
            FirebaseAuthWeakPasswordException("W", "m", "r") to AuthFailure.Kind.WEAK_PASSWORD,
            FirebaseAuthInvalidCredentialsException("C", "m") to AuthFailure.Kind.INVALID_CREDENTIALS,
            FirebaseAuthInvalidUserException("U", "m") to AuthFailure.Kind.INVALID_USER,
            FirebaseAuthUserCollisionException("X", "m") to AuthFailure.Kind.USER_COLLISION,
            FirebaseAuthRecentLoginRequiredException("R", "m") to AuthFailure.Kind.RECENT_LOGIN_REQUIRED,
            FirebaseAuthException("A", "m") to AuthFailure.Kind.AUTH,
        ).forEach { (exception, kind) ->
            assertThat(exception.toAuthFailure()).isEqualTo(AuthFailure(kind, exception.errorCode))
        }
        assertThat(FirebaseTooManyRequestsException("m").toAuthFailure().kind).isEqualTo(AuthFailure.Kind.TOO_MANY_REQUESTS)
        assertThat(FirebaseNetworkException("m").toAuthFailure().kind).isEqualTo(AuthFailure.Kind.NETWORK)
        assertThat(IllegalStateException().toAuthFailure()).isEqualTo(AuthFailure(AuthFailure.Kind.OTHER))
    }
}
