package heycam.feature.account

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import heycam.core.account.AuthError
import heycam.core.sync.BackupError

/**
 * The one line a screen shows for [error] (design §4.1, §4.2, §4.6), or null when it shows nothing: the user
 * cancelled, or re-authentication comes next. Re-authentication says "Password is wrong. Try again." itself.
 * Anything else says what failed where the screen knows it ([failed]: "Couldn't sign in. Try again." and the like).
 */
@Composable
internal fun authErrorText(error: AuthError, @StringRes failed: Int = R.string.account_error_failed): String? = when (error) {
    AuthError.Cancelled, AuthError.RecentLoginRequired -> null
    AuthError.Offline -> stringResource(R.string.account_error_offline)
    AuthError.WrongCredentials -> stringResource(R.string.account_error_wrong_credentials)
    AuthError.EmailInUse -> stringResource(R.string.account_error_email_in_use)
    AuthError.WeakPassword -> stringResource(R.string.account_error_weak_password)
    AuthError.InvalidEmail -> stringResource(R.string.account_error_invalid_email)
    AuthError.TooManyRequests -> stringResource(R.string.account_error_too_many)
    AuthError.AccountDisabled -> stringResource(R.string.account_error_disabled)
    AuthError.AccountGone, AuthError.SignInAgain -> stringResource(R.string.account_error_signed_out)
    is AuthError.WrongAccount -> stringResource(R.string.account_error_wrong_account, error.email)
    is AuthError.LinkWithPassword -> stringResource(R.string.account_error_link_google)
    AuthError.NoGoogleAccount -> stringResource(R.string.account_error_no_google_account)
    AuthError.GoogleUnavailable -> stringResource(R.string.account_error_google_unavailable)
    AuthError.Unavailable, AuthError.Failed -> stringResource(failed)
}

/** The one line a screen shows for a backup [error], or null when re-authentication comes next. */
@Composable
internal fun backupErrorText(error: BackupError): String? = when (error) {
    BackupError.Offline -> stringResource(R.string.account_error_offline)
    BackupError.EmailNotVerified -> stringResource(R.string.account_error_verify_email)
    BackupError.NeedsPlayServices -> stringResource(R.string.account_error_play_services)
    BackupError.NotAllowed -> stringResource(R.string.account_error_not_allowed)
    is BackupError.TooManyPhones -> pluralStringResource(R.plurals.account_error_too_many_phones, error.max, error.max)
    is BackupError.Auth -> authErrorText(error.error)
    BackupError.Unavailable, BackupError.Failed -> stringResource(R.string.account_error_backup_failed)
}
