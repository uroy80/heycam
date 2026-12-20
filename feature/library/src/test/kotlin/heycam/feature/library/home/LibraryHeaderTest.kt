package heycam.feature.library.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.PauseReason
import heycam.core.model.LibraryStats
import heycam.core.model.SortOrder
import heycam.feature.library.AtFontScale
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The line under "Documents": what there is, and first what the backup does. TalkBack hears whole words. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths; the legacy shadows measure a character as 1 px
class LibraryHeaderTest {
    @get:Rule val rule = createComposeRule()

    private fun show(stats: LibraryStats, fontScale: Float = 1f, backup: BackupState? = null) = rule.setContent {
        MaterialTheme {
            AtFontScale(fontScale) { LibraryHeader(stats, backup, SortOrder.UPDATED_DESC, onSort = {}, onNewFolder = {}, onTrash = {}) }
        }
    }

    private fun assertSays(shown: String, spoken: String) {
        rule.onNodeWithText(shown).assertIsDisplayed()
        rule.onNodeWithContentDescription(spoken).assertIsDisplayed()
    }

    @Test
    fun countsAloneWithoutBackup() {
        show(LibraryStats(42, 318, 1_000))
        assertSays("42 docs · 318 pages", "42 documents, 318 pages")
    }

    @Test
    fun backupLeads() {
        show(LibraryStats(1, 1, 1_000), backup = BackupState.UpToDate(Instant.EPOCH))
        assertSays("Backed up · 1 doc · 1 page", "Backed up, 1 document, 1 page")
    }

    @Test
    fun workingSaysWhatIsLeft() {
        show(LibraryStats(1, 1, 1_000), backup = BackupState.Working(left = 12))
        rule.onNodeWithContentDescription("Backing up · 12 left, 1 document, 1 page").assertIsDisplayed()
    }

    @Test
    fun aPausedBackupReadsPlainly() {
        show(LibraryStats(2, 5, 1_000), backup = BackupState.Paused(PauseReason.OFFLINE))
        rule.onNodeWithContentDescription("Backup paused, 2 documents, 5 pages").assertIsDisplayed()
    }

    @Test
    fun aRemovedPhoneReadsAsWithoutBackup() {
        show(LibraryStats(2, 5, 1_000), backup = BackupState.Removed)
        rule.onNodeWithContentDescription("2 documents, 5 pages").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w308dp-h640dp")
    fun theLongestStateAtDoubleSizeLeavesTheControlsWhole() {
        show(LibraryStats(42, 318, 1_000), fontScale = 2f, backup = BackupState.Restoring(pagesDone = 1_204, pagesTotal = 3_318))
        rule.onNodeWithContentDescription("Restoring · 1204 of 3318 pages, 42 documents, 318 pages").assertIsDisplayed()
        rule.onNodeWithContentDescription("Sort: Recent").assertIsDisplayed().assertWidthIsAtLeast(48.dp)
        rule.onNodeWithContentDescription("More options").assertIsDisplayed().assertWidthIsAtLeast(48.dp)
    }
}
