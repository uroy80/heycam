package heycam.feature.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.github.takahirom.roborazzi.captureRoboImage
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamTheme
import heycam.core.designsystem.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/*
 * Roborazzi goldens of the tool wheel on the sky, in both editions (PLAN 6.3).
 * Record: :feature:tools:recordRoborazziDebug   Verify (CI): :feature:tools:verifyRoborazziDebug
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h300dp-xhdpi")
class ToolsWheelScreenshotTest(private val mode: ThemeMode) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun toolsWheel() {
        compose.setContent {
            HeycamTheme(mode) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(Heycam.colors.sky)).testTag("screen")) { ToolsWheel(onTool = {}) }
            }
        }
        compose.onNodeWithTag("screen").captureRoboImage("src/test/screenshots/tools_${mode.name.lowercase()}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes() = listOf(arrayOf<Any>(ThemeMode.DayPaper), arrayOf<Any>(ThemeMode.NightInk))
    }
}
