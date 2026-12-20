package heycam.feature.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import heycam.core.designsystem.ArticleTopBar
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamSize
import heycam.core.designsystem.RowCard
import heycam.core.designsystem.skyWash

/*
 * The settings pages on :core:designsystem: its top bar, switch, segmented control, dialogs and rows (LinkRow,
 * StackedRow), plus the section head of the settings mockup (set-head), inside the page's 16 dp margins.
 */

/**
 * A screen of settings: the top bar, then a centred column (640 dp at most) that scrolls. The app draws
 * edge to edge, so the bar pads for the top of [windowInsets] and the column for its sides and bottom: the last row
 * scrolls clear of the gesture handle or the 3-button bar.
 */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxSize().skyWash(Heycam.colors)) {
        ArticleTopBar(
            title = title,
            onBack = onBack,
            windowInsets = windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        )
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = HeycamSize.maxContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(start = HeycamSize.gutter, end = HeycamSize.gutter, bottom = 24.dp),
                content = content,
            )
        }
    }
}

/** Rows that belong together, on a card; [title] is a heading above it. */
@Composable
internal fun SettingsGroup(title: String?, content: @Composable ColumnScope.() -> Unit) {
    if (title != null) {
        Text(
            text = title,
            style = Heycam.type.sectionHead,
            color = Heycam.colors.ink,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 22.dp, bottom = 10.dp).semantics { heading() },
        )
    }
    RowCard(content = content)
}

@Composable
internal fun RowDivider() = HorizontalDivider(thickness = HeycamSize.hair, color = Heycam.colors.rule)

/** Opens a web page in the browser. heycam itself never fetches anything (PLAN P1). */
internal fun openWebPage(context: Context, url: String) =
    launch(context, Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))

/** Starts a new email in the user's mail app; nothing is filled in but the address. */
internal fun writeEmail(context: Context, address: String) =
    launch(context, Intent(Intent.ACTION_SENDTO, "mailto:$address".toUri()))

private fun launch(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.settings_no_app, Toast.LENGTH_SHORT).show()
    }
}

internal const val SOURCE_URL = "https://github.com/uroy80/heycam"
internal const val SUPPORT_EMAIL = "support@edgr.in"
