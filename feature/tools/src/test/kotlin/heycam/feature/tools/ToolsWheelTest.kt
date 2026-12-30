package heycam.feature.tools

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class ToolsWheelTest {
    @get:Rule val rule = createComposeRule()

    private val picked = mutableListOf<Tool>()

    private fun show() = rule.setContent { HeycamTheme(ThemeMode.DayPaper) { ToolsWheel(onTool = { picked += it }) } }

    @Test
    fun everyWorkingToolIsATarget() {
        show()
        listOf("Scan", "ID Card", "Import", "Compress", "Text", "Print").forEach { label ->
            rule.onNode(hasText(label) and hasClickAction()).assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick)
        }
        assertThat(picked).containsExactly(Tool.SCAN_TO_PDF, Tool.ID_CARD, Tool.IMPORT_PHOTOS, Tool.COMPRESS, Tool.EXTRACT_TEXT, Tool.PRINT).inOrder()
    }

    @Test
    fun scanIsOnTopAndATapRunsIt() {
        show()
        rule.onNodeWithText("Scan").assertIsDisplayed().performClick()
        assertThat(picked).containsExactly(Tool.SCAN_TO_PDF)
    }

    @Test
    fun turningTheWheelBringsTheNextToolOnTop() {
        show()
        rule.onNodeWithText("Scan").performTouchInput { down(center); repeat(8) { moveBy(Offset(-20.dp.toPx(), 0f)) }; advanceEventTime(400); up() }
        rule.waitForIdle()
        val middle = rule.onRoot().fetchSemanticsNode().boundsInRoot.center.x
        assertThat(rule.onNodeWithText("Text").fetchSemanticsNode().boundsInRoot.center.x).isWithin(2f).of(middle)
        assertThat(picked).isEmpty()
    }

    @Test
    fun everyCardOffersAllToolsToTalkBack() {
        show()
        val actions = rule.onNodeWithText("Scan").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertThat(actions.map { it.label }).containsExactly("Scan", "Text", "ID Card", "Compress", "More", "Print", "Import")
        rule.runOnIdle { actions.first { it.label == "Print" }.action() }
        assertThat(picked).containsExactly(Tool.PRINT)
    }

    @Test
    fun heypdfShowsTheDisclosureBeforeOpeningTheBrowser() {
        show()
        rule.onNodeWithText("More").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("heypdf.edgr.in").assertExists()
        rule.onNodeWithText("Opens in your browser. Uploads go to heypdf's server.").assertExists()
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertThat(shadowOf(app).nextStartedActivity).isNull()

        rule.onNodeWithText("Open").performClick()
        val intent = shadowOf(app).nextStartedActivity
        assertThat(intent.action).isEqualTo(Intent.ACTION_VIEW)
        assertThat(intent.data).isEqualTo(Uri.parse("https://heypdf.edgr.in"))
        assertThat(intent.categories).contains(Intent.CATEGORY_BROWSABLE)
        assertThat(intent.extras).isNull() // nothing of the user's travels with the link
        assertThat(picked).isEmpty()
        rule.onNodeWithText("Open").assertDoesNotExist()
    }

    @Test
    fun cancellingTheDisclosureOpensNothing() {
        show()
        rule.onNodeWithText("More").performSemanticsAction(SemanticsActions.OnClick)
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Open").assertDoesNotExist()
        assertThat(shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity).isNull()
    }
}
