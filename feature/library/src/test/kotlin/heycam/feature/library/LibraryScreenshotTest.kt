package heycam.feature.library

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import heycam.core.designsystem.ToolWheel
import heycam.core.designsystem.WheelTool
import heycam.core.domain.backup.BackupState
import heycam.core.model.DocumentId
import heycam.core.model.LibraryStats
import heycam.feature.library.home.FolderSection
import heycam.feature.library.home.HomeCallbacks
import heycam.feature.library.home.HomeScreen
import heycam.feature.library.home.HomeUiState
import java.time.Instant
import java.time.LocalDate
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/*
 * Roborazzi goldens for Home. Record: gw :feature:library:recordRoborazziDebug; CI verifies with verifyRoborazziDebug.
 * Times are formatted in UTC so the goldens do not depend on the machine's time zone.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class LibraryScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val zone = TimeZone.getDefault()
    private val today = LocalDate.of(2026, 10, 20)
    private val full = HomeUiState(
        loaded = true,
        stats = LibraryStats(5, 12, 900_000),
        latest = summary(4, "Lease agreement, flat 4B", updated = 1_792_000, pages = 8),
        latestFolder = "Home & lease",
        pinned = listOf(summary(2, "Passport copy", updated = 1_791_000, pinned = true)),
        sections = listOf(
            FolderSection(folder(10, "Receipts", count = 2), listOf(summary(3, "Hardware store, paint and brushes", folder = 10, updated = 1_790_000, pages = 1))),
        ),
        documents = listOf(summary(1, "Electricity bill, September", updated = 1_789_000, pages = 3)),
    )

    /** The cards :feature:tools puts on the wheel. */
    @Composable
    private fun Wheel(hub: @Composable BoxScope.() -> Unit) = ToolWheel(
        listOf(
            WheelTool("Scan", HeycamIcons.Scanner) {}, WheelTool("Text", HeycamIcons.TextFile) {},
            WheelTool("Compress", HeycamIcons.Pdf) {}, WheelTool("More", HeycamIcons.OpenExternal) {},
            WheelTool("Print", HeycamIcons.Print) {}, WheelTool("Import", HeycamIcons.Gallery) {},
        ),
        hub = hub,
    )

    @Before fun utc() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After fun restoreZone() = TimeZone.setDefault(zone)

    private fun capture(name: String, state: HomeUiState, fontScale: Float = 1f, mode: ThemeMode = ThemeMode.DayPaper, scrollTo: String? = null) {
        rule.setContent {
            HeycamTheme(mode) {
                AtFontScale(fontScale) {
                    HomeScreen(state, today, toolWheel = { hub -> Wheel(hub) }, scanStatus = {}, snackbar = SnackbarHostState(), callbacks = HomeCallbacks())
                }
            }
        }
        if (scrollTo != null) rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(scrollTo, substring = true))
        rule.onRoot().captureRoboImage("src/test/screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun home() = capture("home_day", full)

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun firstRun() = capture("home_empty_day", HomeUiState(loaded = true))

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun homeSignedIn() = capture("home_signed_in_day", full.copy(firstName = "Ada"))

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun homeAtNight() = capture("home_night", full, mode = ThemeMode.NightInk)

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun homeScrolled() = capture("home_scrolled", full, scrollTo = "Electricity")

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun homeAtDoubleFontSize() = capture("home_font200", full, fontScale = 2f)

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-xhdpi")
    fun homeInLandscape() = capture("home_landscape", full)

    // The dateline with backup on (account-sync design §5.11, §11.6) and the "Not backed up" flags of a full backup (§5.9).

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun datelineBackedUp() = capture("home_dateline_backed_up", full.copy(backup = BackupState.UpToDate(Instant.EPOCH)))

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun datelineRestoring() = capture("home_dateline_restoring", full.copy(backup = BackupState.Restoring(pagesDone = 120, pagesTotal = 318)))

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun datelineRestoringAtDoubleFontSize() =
        capture("home_dateline_restoring_font200", full.copy(backup = BackupState.Restoring(pagesDone = 120, pagesTotal = 318)), fontScale = 2f)

    @Test
    @Config(qualifiers = "w308dp-h640dp-xhdpi")
    fun datelineRestoringOnTheNarrowPhone() =
        capture("home_dateline_restoring_narrow", full.copy(backup = BackupState.Restoring(pagesDone = 1_204, pagesTotal = 3_318)))

    // At large text the date goes under the state: under its words past the check mark, at the start without one.
    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun datelineBackedUpAtDoubleFontSize() =
        capture("home_dateline_backed_up_font200", full.copy(backup = BackupState.UpToDate(Instant.EPOCH)), fontScale = 2f)

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun datelineWaitingForWifi() = capture("home_dateline_waiting_wifi", full.copy(backup = BackupState.WaitingForWifi(pagesLeft = 40)))

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backupFullFlagsDocuments() = capture("home_backup_full_day", backupFull)

    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun backupFullFlagsDocumentsAtNight() = capture("home_backup_full_night", backupFull, mode = ThemeMode.NightInk)

    private val backupFull
        get() = full.copy(backup = BackupState.Full(1L shl 30, 1L shl 30), notBackedUp = setOf(DocumentId(4), DocumentId(1)))
}
