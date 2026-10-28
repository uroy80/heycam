package heycam.feature.account

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.PauseReason
import heycam.core.domain.backup.UnavailableReason
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * The backup's words for each state (account-sync design §5.11) and the small formats they need. The screens own the
 * words; :core:domain's BackupState carries only facts.
 */

/** The site page the backup screens link to instead of explaining what is sent where (owner's copy rule). */
internal const val PRIVACY_POLICY_URL = "https://heycam.edgr.in/privacy/"

/**
 * The line under the Backup switch, or null when a banner above it says it instead (design §4.6: removed, reset
 * elsewhere, deleting, unavailable, frozen, needs the key).
 */
@Composable
internal fun backupLine(state: BackupState, now: Instant): String? = when (state) {
    BackupState.Off -> stringResource(R.string.backup_line_off)
    is BackupState.UpToDate -> stringResource(R.string.backup_line_backed_up, since(state.at, now))
    is BackupState.Working -> pluralStringResource(R.plurals.backup_line_working, state.left, state.left)
    is BackupState.Restoring -> pluralStringResource(R.plurals.backup_line_restoring, state.pagesTotal, state.pagesDone, state.pagesTotal)
    is BackupState.WaitingForWifi -> pluralStringResource(R.plurals.backup_line_waiting_wifi, state.pagesLeft, state.pagesLeft)
    is BackupState.Paused -> when (state.reason) {
        PauseReason.OFFLINE -> stringResource(R.string.backup_line_offline)
        PauseReason.DAILY_LIMIT -> stringResource(R.string.backup_line_daily_limit)
        PauseReason.SERVER -> stringResource(R.string.backup_line_paused)
    }
    is BackupState.Full -> {
        val (used, quota) = fullSizes(state.usedBytes, state.quotaBytes, LocalConfiguration.current.locales[0])
        stringResource(R.string.backup_line_full, used, quota)
    }
    is BackupState.Checking ->
        stringResource(if (state.incomplete) R.string.backup_line_incomplete else R.string.backup_line_checking)
    BackupState.UpdateRequired -> stringResource(R.string.backup_line_update)
    BackupState.SignInAgain -> stringResource(R.string.backup_line_sign_in_again)
    is BackupState.NeedsKey, BackupState.Frozen, is BackupState.Deleting, BackupState.Removed, BackupState.ResetElsewhere,
    is BackupState.Unavailable -> null
}

@Composable
@ReadOnlyComposable
internal fun unavailableText(reason: UnavailableReason): String = when (reason) {
    UnavailableReason.NO_PLAY_SERVICES -> stringResource(R.string.account_error_play_services)
    UnavailableReason.NOT_ALLOWED -> stringResource(R.string.account_error_not_allowed)
}

/** "just now", "5 min ago", "3 h ago", "yesterday", then the date ("20 Oct"). A clock that runs behind reads "just now". */
@Composable
internal fun since(at: Instant, now: Instant): String {
    val ago = Duration.between(at, now)
    return when {
        ago < Duration.ofMinutes(1) -> stringResource(R.string.backup_just_now)
        ago < Duration.ofHours(1) -> ago.toMinutes().toInt().let { pluralStringResource(R.plurals.backup_minutes_ago, it, it) }
        ago < Duration.ofDays(1) -> ago.toHours().toInt().let { pluralStringResource(R.plurals.backup_hours_ago, it, it) }
        ago < Duration.ofDays(2) -> stringResource(R.string.backup_yesterday)
        else -> shortDate(at, LocalConfiguration.current.locales[0])
    }
}

/** "Today", "Yesterday", "3 days ago" for a device's last pass (design §4.6 DevicesRoute), by the phone's calendar. */
@Composable
internal fun lastSeen(at: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val days = ChronoUnit.DAYS.between(at.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate()).toInt()
    return when {
        days <= 0 -> stringResource(R.string.backup_seen_today)
        days == 1 -> stringResource(R.string.backup_seen_yesterday)
        else -> pluralStringResource(R.plurals.backup_seen_days_ago, days, days)
    }
}

private fun shortDate(at: Instant, locale: Locale): String =
    DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "dMMM"), locale).format(at.atZone(ZoneId.systemDefault()))

/**
 * Used and quota for "Full · 1.0 of 1.0 GB": one decimal in the quota's unit, which is printed once, after
 * the quota. Binary units, as the quota is set (1 GiB free, design §5.9).
 */
internal fun fullSizes(usedBytes: Long, quotaBytes: Long, locale: Locale): Pair<String, String> {
    val (unit, name) = if (quotaBytes >= GIB) GIB to "GB" else MIB to "MB"
    fun format(bytes: Long) = String.format(locale, "%.1f", bytes.coerceAtLeast(0).toDouble() / unit)
    return format(usedBytes) to "${format(quotaBytes)} $name"
}

private const val MIB = 1024L * 1024
private const val GIB = 1024L * MIB

/** Opens [url] in the browser, or says no app can (a phone without one). */
internal fun openWebPage(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.account_error_backup_failed, Toast.LENGTH_SHORT).show()
    }
}
