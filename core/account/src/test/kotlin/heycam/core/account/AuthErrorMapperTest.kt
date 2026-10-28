package heycam.core.account

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import heycam.core.account.AuthFailure.Kind
import org.junit.Test

/** Account-sync design §4.2's error table, §4.5's re-authentication rows and §4.6's offline rule. */
class AuthErrorMapperTest {
    private fun map(kind: Kind, code: String? = null, operation: AuthOperation = AuthOperation.SIGN_IN, online: Boolean = true, email: String? = null) =
        AuthErrorMapper.map(AuthFailure(kind, code, email), operation, online, accountEmail = "ada@example.com")

    @Test
    fun theDesignTable() {
        assertThat(map(Kind.INVALID_CREDENTIALS, "INVALID_LOGIN_CREDENTIALS")).isEqualTo(AuthError.WrongCredentials)
        assertThat(map(Kind.INVALID_CREDENTIALS, "ERROR_INVALID_CREDENTIAL")).isEqualTo(AuthError.WrongCredentials)
        assertThat(map(Kind.USER_COLLISION, "ERROR_EMAIL_ALREADY_IN_USE", AuthOperation.CREATE_ACCOUNT)).isEqualTo(AuthError.EmailInUse)
        assertThat(map(Kind.AUTH, "ERROR_PASSWORD_DOES_NOT_MEET_REQUIREMENTS", AuthOperation.CREATE_ACCOUNT)).isEqualTo(AuthError.WeakPassword)
        assertThat(map(Kind.WEAK_PASSWORD, "ERROR_WEAK_PASSWORD", AuthOperation.CREATE_ACCOUNT)).isEqualTo(AuthError.WeakPassword)
        assertThat(map(Kind.INVALID_CREDENTIALS, "ERROR_INVALID_EMAIL", AuthOperation.CREATE_ACCOUNT)).isEqualTo(AuthError.InvalidEmail)
        assertThat(map(Kind.TOO_MANY_REQUESTS)).isEqualTo(AuthError.TooManyRequests)
        assertThat(map(Kind.NETWORK)).isEqualTo(AuthError.Offline)
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_DISABLED")).isEqualTo(AuthError.AccountDisabled)
        assertThat(map(Kind.RECENT_LOGIN_REQUIRED, operation = AuthOperation.DELETE_ACCOUNT)).isEqualTo(AuthError.RecentLoginRequired)
        assertThat(map(Kind.AUTH, "ERROR_REQUIRES_RECENT_LOGIN", AuthOperation.DELETE_ACCOUNT)).isEqualTo(AuthError.RecentLoginRequired)
    }

    @Test
    fun reauthenticationWithAnotherAccountAsksForTheRightOne() {
        assertThat(map(Kind.INVALID_CREDENTIALS, "ERROR_INVALID_CREDENTIAL", AuthOperation.REAUTH_GOOGLE))
            .isEqualTo(AuthError.WrongAccount("ada@example.com"))
        assertThat(map(Kind.AUTH, "ERROR_USER_MISMATCH", AuthOperation.REAUTH_PASSWORD)).isEqualTo(AuthError.WrongAccount("ada@example.com"))
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_MISMATCH", AuthOperation.REAUTH_GOOGLE)).isEqualTo(AuthError.WrongAccount("ada@example.com"))
        // A wrong password on re-authentication is just that ("Password is wrong.").
        assertThat(map(Kind.INVALID_CREDENTIALS, "ERROR_WRONG_PASSWORD", AuthOperation.REAUTH_PASSWORD)).isEqualTo(AuthError.WrongCredentials)
    }

    @Test
    fun userNotFoundDependsOnTheCall() {
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_NOT_FOUND", AuthOperation.TOKEN_REFRESH)).isEqualTo(AuthError.AccountGone)
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_NOT_FOUND", AuthOperation.REAUTH_PASSWORD)).isEqualTo(AuthError.AccountGone)
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_NOT_FOUND", AuthOperation.SIGN_IN)).isEqualTo(AuthError.WrongCredentials)
        // Reset looks the same whether or not the address has an account (design §4.2).
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_NOT_FOUND", AuthOperation.RESET_PASSWORD)).isNull()
        assertThat(map(Kind.INVALID_USER, "ERROR_USER_TOKEN_EXPIRED", AuthOperation.TOKEN_REFRESH)).isEqualTo(AuthError.SignInAgain)
        assertThat(map(Kind.INVALID_USER, "ERROR_INVALID_USER_TOKEN", AuthOperation.RELOAD)).isEqualTo(AuthError.SignInAgain)
        assertThat(map(Kind.INVALID_USER, null, AuthOperation.RELOAD)).isEqualTo(AuthError.AccountGone)
    }

    @Test
    fun googleForAPasswordAccountAsksForThePasswordToLink() {
        assertThat(map(Kind.USER_COLLISION, "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL", AuthOperation.SIGN_IN_WITH_GOOGLE, email = "ada@work.example"))
            .isEqualTo(AuthError.LinkWithPassword("ada@work.example"))
        assertThat(map(Kind.USER_COLLISION, null, AuthOperation.SIGN_IN_WITH_GOOGLE)).isEqualTo(AuthError.LinkWithPassword(null))
        assertThat(map(Kind.USER_COLLISION, "ERROR_CREDENTIAL_ALREADY_IN_USE", AuthOperation.LINK_GOOGLE)).isEqualTo(AuthError.EmailInUse)
        // A Google token the server refuses is nobody's typo.
        assertThat(map(Kind.INVALID_CREDENTIALS, "ERROR_INVALID_CREDENTIAL", AuthOperation.SIGN_IN_WITH_GOOGLE)).isEqualTo(AuthError.Failed)
    }

    @Test
    fun offlineWinsOverEverything() {
        Kind.entries.forEach { kind ->
            assertWithMessage(kind.name).that(map(kind, "ERROR_USER_DISABLED", online = false)).isEqualTo(AuthError.Offline)
        }
        assertThat(map(Kind.TIMEOUT)).isEqualTo(AuthError.Offline)
        assertThat(map(Kind.AUTH, "ERROR_NETWORK_REQUEST_FAILED")).isEqualTo(AuthError.Offline)
    }

    @Test
    fun theRestIsAGenericFailure() {
        assertThat(map(Kind.AUTH, "ERROR_OPERATION_NOT_ALLOWED")).isEqualTo(AuthError.Unavailable)
        assertThat(map(Kind.AUTH, "ERROR_INTERNAL_ERROR")).isEqualTo(AuthError.Failed)
        assertThat(map(Kind.OTHER)).isEqualTo(AuthError.Failed)
    }
}
