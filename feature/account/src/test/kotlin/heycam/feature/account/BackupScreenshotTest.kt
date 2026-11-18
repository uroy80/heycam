package heycam.feature.account

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.UnavailableReason
import heycam.core.sync.BackupDevice
import heycam.core.sync.BackupError
import heycam.core.sync.BackupQuestion
import heycam.core.sync.TypedRecoveryKey
import heycam.core.testing.sync.FakeBackupController
import java.time.Duration
import java.time.Instant
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/*
 * Roborazzi goldens of the backup screens (account-sync design §11.6), in Day Paper, Night Ink and at 200 % text.
 * Record: :feature:account:recordRoborazziDebug   Verify (CI): :feature:account:verifyRoborazziDebug
 * Times are UTC, so the goldens do not depend on the machine's time zone.
 */

private const val GOLDENS = "src/test/screenshots"
private val now = Instant.parse("2026-10-29T09:00:00Z")
private val on = BackupUiState(visible = true, backup = BackupState.UpToDate(now.minus(Duration.ofMinutes(5))), now = now)
private val thisPhone = BackupDevice("a".repeat(32), "Pixel 8", isThisPhone = true, lastSeen = now)
private val diagnostics = """
    heycam backup diagnostics
    app 7 (0.2.0) · Android 37 · Pixel 8
    uid 3fK9aQ… · backup 9c1e4b…
    server epoch 1 · key epoch 1
    cursor 1204 · acked 1204 · seq 1210
    rows: document 42 (1 dirty), page 318 (3 dirty)
    blobs: ok 315, up 3
    today: reads 812, writes 64
    app check: OK
""".trimIndent()

@Composable
private fun Section(state: BackupUiState) = AccountPage(title = "Account", onBack = {}) { BackupContent(state, BackupActions()) }

private val screens: Map<String, @Composable () -> Unit> = mapOf(
    "account_signed_in_backup_on" to { Section(on) },
    "account_backup_off" to { Section(on.copy(backup = BackupState.Off)) },
    "account_backup_full" to { Section(on.copy(backup = BackupState.Full(usedBytes = 1L shl 30, quotaBytes = 1L shl 30))) },
    "account_waiting_wifi" to { Section(on.copy(backup = BackupState.WaitingForWifi(pagesLeft = 40))) },
    "account_device_removed" to { Section(on.copy(backup = BackupState.Removed)) },
    "account_backup_reset" to { Section(on.copy(backup = BackupState.ResetElsewhere)) },
    "account_deleting" to { Section(on.copy(backup = BackupState.Deleting(since = now.minus(Duration.ofHours(1))))) },
    "account_unavailable" to { Section(on.copy(backup = BackupState.Unavailable(UnavailableReason.NO_PLAY_SERVICES))) },
    "key_changed_note" to { Section(on.copy(keyChangedNote = true)) },
    "key_changed_unverified" to { Section(on.copy(backup = BackupState.NeedsKey(changedElsewhere = true))) },
    "offline_error" to { Section(on.copy(error = BackupError.Offline)) },
    "backup_disclosure" to { BackupDisclosureScreen(DisclosureUiState(), {}, {}, {}, {}) },
    "recovery_key" to { RecoveryKeyScreen(RecoveryKeyUiState(groups = FakeBackupController.KEY.groups), {}, {}, {}, {}, {}, {}) },
    "enter_recovery_key" to {
        EnterRecoveryKeyScreen(EnterKeyUiState(typed = "0W4F BAV7 8M6F", read = TypedRecoveryKey.Partial(12)), {}, {}, {}, {})
    },
    "enter_recovery_key_typo" to {
        val typed = "0W4F BAV7 8M6F MFC7 CZKS 1V34 FMX6 9DKG"
        EnterRecoveryKeyScreen(EnterKeyUiState(typed = typed, read = TypedRecoveryKey.Typo, problem = EnterKeyProblem.Typo), {}, {}, {}, {})
    },
    "devices" to {
        val others = listOf(
            BackupDevice("b".repeat(32), "Pixel 7a", isThisPhone = false, lastSeen = now.minus(Duration.ofDays(1))),
            BackupDevice("c".repeat(32), "Galaxy Tab S9", isThisPhone = false, lastSeen = now.minus(Duration.ofDays(12))),
        )
        DevicesScreen(DevicesUiState(devices = listOf(thisPhone) + others, max = 10, busy = false, now = now), {}, {}, {})
    },
    "devices_cap_reached" to {
        val ten = (1..10).map { BackupDevice("$it".padStart(32, '0'), "Pixel ${it % 4 + 6}", isThisPhone = false, lastSeen = now.minus(Duration.ofDays(it - 1L))) }
        DevicesScreen(DevicesUiState(devices = ten, max = 10, busy = false, now = now), {}, {}, {})
    },
    "backup_diagnostics" to { BackupDiagnosticsScreen(DiagnosticsUiState(text = diagnostics, busy = false), {}, {}) },
)

private val questions: Map<String, BackupQuestion> = mapOf(
    "reattach_question" to BackupQuestion.DeleteFromBackup(documents = 3),
    "add_scans_question" to BackupQuestion.AddScans(scans = 42, email = "ada.lovelace@example.com"),
)

private val modes = listOf(ThemeMode.DayPaper, ThemeMode.NightInk)

/** Every screen at the 390 x 844 dp phone size, in both editions. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class BackupScreenshotTest(private val screen: String, private val mode: ThemeMode) {
    @get:Rule val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    @Test
    fun screen() {
        compose.setContent { HeycamTheme(mode) { Box(Modifier.testTag("screen")) { screens.getValue(screen)() } } }
        compose.onNodeWithTag("screen").captureRoboImage("$GOLDENS/${screen}_${mode.name.lowercase()}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases() = screens.keys.flatMap { s -> modes.map { arrayOf<Any>(s, it) } }
    }
}

/**
 * Every screen at 200 % text: nothing clipped, the key's groups wrap, buttons keep their words. The phone is tall
 * enough to show each screen whole, so what a real phone scrolls to is checked too.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
class BackupLargeTextScreenshotTest(private val screen: String) {
    @get:Rule val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    @Test
    fun screen() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent { HeycamTheme(ThemeMode.DayPaper) { Box(Modifier.testTag("screen")) { screens.getValue(screen)() } } }
        compose.onNodeWithTag("screen").captureRoboImage("$GOLDENS/${screen}_font200.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = screens.keys.map { arrayOf<Any>(it) }
    }
}

/** The screens with the most on them, on a phone turned sideways (844 x 390 dp). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w844dp-h390dp-land-xhdpi")
class BackupLandscapeScreenshotTest(private val screen: String) {
    @get:Rule val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    @Test
    fun screen() {
        compose.setContent { HeycamTheme(ThemeMode.DayPaper) { Box(Modifier.testTag("screen")) { screens.getValue(screen)() } } }
        compose.onNodeWithTag("screen").captureRoboImage("$GOLDENS/${screen}_landscape.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = listOf("recovery_key", "enter_recovery_key", "devices", "backup_diagnostics", "account_signed_in_backup_on").map { arrayOf<Any>(it) }
    }
}

/** The controller's questions are dialogs, so these capture the whole screen with the dialog window on top. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class BackupQuestionScreenshotTest(private val question: String, private val edition: String) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun question() {
        if (edition == "font200") RuntimeEnvironment.setFontScale(2f)
        val mode = if (edition == "nightink") ThemeMode.NightInk else ThemeMode.DayPaper
        compose.setContent { HeycamTheme(mode) { Section(on.copy(question = questions.getValue(question))) } }
        compose.waitForIdle()
        captureScreenRoboImage("$GOLDENS/${question}_$edition.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases() = questions.keys.flatMap { q -> listOf("daypaper", "nightink", "font200").map { arrayOf<Any>(q, it) } }
    }
}
