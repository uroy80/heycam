package heycam.feature.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.navigation.NavGraphBuilder
import heycam.core.designsystem.HeycamDialog
import heycam.core.designsystem.HeycamIcons
import heycam.core.designsystem.ToolWheel
import heycam.core.designsystem.WheelTool

/** Working tools on the home wheel (ID_CARD is the hands-free 2-sided ID card mode). */
enum class Tool { SCAN_TO_PDF, ID_CARD, IMPORT_PHOTOS, COMPRESS, EXTRACT_TEXT, PRINT, HEYPDF_LINK }

internal const val HEYPDF_URL = "https://heypdf.edgr.in"

/** Round the wheel from the top: Scan in the middle, Text to its right, Import (the last) to its left. */
internal val WheelOrder = listOf(
    Tool.SCAN_TO_PDF,
    Tool.EXTRACT_TEXT,
    Tool.ID_CARD,
    Tool.COMPRESS,
    Tool.HEYPDF_LINK,
    Tool.PRINT,
    Tool.IMPORT_PHOTOS,
)

/**
 * Home's tool wheel with [hub] at its centre. Every tool goes to [onTool] but [Tool.HEYPDF_LINK]: that one shows the
 * P9 disclosure and opens the browser itself, so heycam never sends anything there (PLAN P1, P9).
 */
@Composable
fun ToolsWheel(onTool: (Tool) -> Unit, modifier: Modifier = Modifier, hub: @Composable BoxScope.() -> Unit = {}) {
    val context = LocalContext.current
    var confirmHeypdf by rememberSaveable { mutableStateOf(false) }
    ToolWheel(
        tools = WheelOrder.map { tool ->
            WheelTool(stringResource(tool.labelRes), tool.icon) { if (tool == Tool.HEYPDF_LINK) confirmHeypdf = true else onTool(tool) }
        },
        modifier = modifier,
        hub = hub,
    )
    if (confirmHeypdf) {
        HeycamDialog(
            title = stringResource(R.string.tools_heypdf_title),
            text = stringResource(R.string.tools_heypdf_disclosure),
            confirmLabel = stringResource(R.string.tools_open),
            onConfirm = {
                confirmHeypdf = false
                openHeypdf(context)
            },
            onDismissRequest = { confirmHeypdf = false },
            dismissLabel = stringResource(R.string.tools_cancel),
        )
    }
}

/** Only the browser talks to heypdf; heycam hands it the address and nothing else. */
private fun openHeypdf(context: Context) {
    val intent = Intent(Intent.ACTION_VIEW, HEYPDF_URL.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.tools_no_browser, Toast.LENGTH_SHORT).show()
    }
}

private val Tool.labelRes: Int
    get() = when (this) {
        Tool.SCAN_TO_PDF -> R.string.tools_scan_to_pdf
        Tool.ID_CARD -> R.string.tools_id_card
        Tool.IMPORT_PHOTOS -> R.string.tools_import_photos
        Tool.COMPRESS -> R.string.tools_compress
        Tool.EXTRACT_TEXT -> R.string.tools_extract_text
        Tool.PRINT -> R.string.tools_print
        Tool.HEYPDF_LINK -> R.string.tools_heypdf
    }

private val Tool.icon: ImageVector
    @Composable get() = when (this) {
        Tool.SCAN_TO_PDF -> HeycamIcons.Scanner
        Tool.ID_CARD -> HeycamIcons.Document
        Tool.IMPORT_PHOTOS -> HeycamIcons.Gallery
        Tool.COMPRESS -> HeycamIcons.Pdf
        Tool.EXTRACT_TEXT -> HeycamIcons.TextFile
        Tool.PRINT -> HeycamIcons.Print
        Tool.HEYPDF_LINK -> HeycamIcons.OpenExternal
    }

/**
 * No MVP tool needs a screen of its own: every row hands off to Scan, Import, the document picker in :app, the export
 * sheet or the text view. v1.1 tool flows (merge picker, split ranges, ...) register their destinations here.
 */
fun NavGraphBuilder.toolsGraph() = Unit
