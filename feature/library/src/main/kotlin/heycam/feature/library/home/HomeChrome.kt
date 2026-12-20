package heycam.feature.library.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamMenu
import heycam.core.designsystem.HeycamShapes
import heycam.core.designsystem.ReportBottomBar
import heycam.core.domain.backup.BackupState
import heycam.core.model.LibraryStats
import heycam.core.model.SortOrder
import heycam.feature.library.R
import heycam.feature.library.ui.InkIconButton
import heycam.feature.library.ui.Paper
import heycam.feature.library.ui.Type

/** Above this font scale the chrome drops what is decorative (the sort label), and logos and the greeting stop growing. */
internal const val LARGE_FONT_SCALE = 1.3f

/** Below this window width the sort control is its icon alone. */
private val SORT_LABEL_MIN_WIDTH = 360.dp

/** "heycam :)" and Settings, on the sky. */
@Composable
internal fun HomeHeader(onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        CappedFontScale {
            Text(
                stringResource(R.string.library_nameplate),
                style = Type.nameplate,
                color = Paper.ink,
                maxLines = 1,
                modifier = Modifier.semantics { contentDescription = "heycam"; heading() },
            )
        }
        IconButton(onClick = onSettings, modifier = Modifier.size(48.dp).clip(CircleShape).background(Heycam.colors.glass)) {
            Icon(painterResource(R.drawable.library_ic_settings), stringResource(R.string.library_settings), tint = Paper.ink, modifier = Modifier.size(24.dp))
        }
    }
}

/** A longer first name would break in the middle of the word: the greeting leaves it out. */
private const val GREETED_NAME_MAX = 12

/** The big line over the wheel, to [firstName] when someone with a name is signed in. */
@Composable
internal fun Greeting(firstName: String?, modifier: Modifier = Modifier) {
    CappedFontScale {
        Text(
            if (firstName != null && firstName.length <= GREETED_NAME_MAX) {
                stringResource(R.string.library_greeting_name, firstName)
            } else {
                stringResource(R.string.library_greeting)
            },
            // Even lines: "Hi there, / what are we / scanning today?"
            style = Heycam.type.display.copy(lineBreak = LineBreak.Heading),
            color = Paper.ink,
            textAlign = TextAlign.Center,
            modifier = modifier
                .wrapContentWidth()
                // Narrow enough for three lines at any font size.
                .widthIn(max = with(LocalDensity.current) { GREETING_WIDTH.toDp() })
                .semantics { heading() },
        )
    }
}

private val GREETING_WIDTH = 300.sp

/** The wheel's hub: Search, a black button in a black ring. */
@Composable
internal fun BoxScope.SearchHub(onSearch: () -> Unit) {
    val ink = Paper.ink
    val face = if (Heycam.colors.isDark) Paper.ink else Heycam.colors.ink2
    IconButton(
        onClick = onSearch,
        modifier = Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(face).border(9.dp, ink, CircleShape),
    ) {
        Icon(painterResource(R.drawable.library_ic_search), stringResource(R.string.library_search), tint = Paper.onInk, modifier = Modifier.size(26.dp))
    }
}

/** For text that is already large, or stands in a picture: it grows with the font size only up to 1.3x. */
@Composable
private fun CappedFontScale(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(LARGE_FONT_SCALE)),
        content = content,
    )
}

/**
 * The head of the document sheet: "Documents", under it what there is ("5 docs · 12 pages") with the backup's state
 * first when backup is on (account-sync design §5.11), and the sort and overflow controls. TalkBack hears whole words.
 */
@Composable
internal fun LibraryHeader(
    stats: LibraryStats,
    backup: BackupState?,
    sort: SortOrder,
    onSort: (SortOrder) -> Unit,
    onNewFolder: () -> Unit,
    onTrash: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = backup?.let { backupPlace(it) }
    val shown = listOfNotNull(
        state,
        pluralStringResource(R.plurals.library_docs, stats.documents, stats.documents),
        pluralStringResource(R.plurals.library_pages, stats.pages, stats.pages).takeIf { stats.pages > 0 },
    ).joinToString(" · ")
    val spoken = listOfNotNull(
        state,
        pluralStringResource(R.plurals.library_documents_spoken, stats.documents, stats.documents),
        pluralStringResource(R.plurals.library_pages, stats.pages, stats.pages).takeIf { stats.pages > 0 },
    ).joinToString(", ")
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.library_documents), style = Type.title, color = Paper.ink, modifier = Modifier.semantics { heading() })
            Text(shown, style = Type.figure, color = Paper.muted, modifier = Modifier.semantics { contentDescription = spoken })
        }
        SortControl(sort, onSort)
        ContentsMenu(onNewFolder, onTrash)
    }
}

/**
 * What the backup is doing, for the line under "Documents" (design §5.11, the Home column), or null when the scans are only here:
 * backup off, this phone removed or reset elsewhere, unavailable, or signed out by the server.
 */
@Composable
private fun backupPlace(backup: BackupState): String? = when (backup) {
    BackupState.Off, BackupState.Removed, BackupState.ResetElsewhere, is BackupState.Unavailable, BackupState.SignInAgain -> null
    is BackupState.UpToDate -> stringResource(R.string.library_backed_up)
    is BackupState.Working -> pluralStringResource(R.plurals.library_backing_up, backup.left, backup.left)
    is BackupState.Restoring -> pluralStringResource(R.plurals.library_restoring, backup.pagesTotal, backup.pagesDone, backup.pagesTotal)
    is BackupState.WaitingForWifi -> stringResource(R.string.library_waiting_wifi)
    is BackupState.Paused, BackupState.UpdateRequired, BackupState.Frozen -> stringResource(R.string.library_backup_paused)
    is BackupState.NeedsKey -> stringResource(R.string.library_backup_needs_you)
    is BackupState.Full -> stringResource(R.string.library_backup_full)
    is BackupState.Checking -> stringResource(R.string.library_checking_backup)
    is BackupState.Deleting -> stringResource(R.string.library_deleting_backup)
}

internal val SortOrder.label: Int
    get() = when (this) {
        SortOrder.UPDATED_DESC -> R.string.library_sort_recent
        SortOrder.CREATED_DESC -> R.string.library_sort_newest
        SortOrder.TITLE_ASC -> R.string.library_sort_name
        SortOrder.SIZE_DESC -> R.string.library_sort_size
    }

/**
 * "Sort: Recent" opens the four orders; the current one carries a check. Only the icon shows at large font sizes and
 * on narrow windows (the largest display size), so the heading keeps its room.
 */
@Composable
internal fun SortControl(sort: SortOrder, onSort: (SortOrder) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val sortBy = stringResource(R.string.library_sort_by, stringResource(sort.label))
    val density = LocalDensity.current
    val windowWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    val showLabel = density.fontScale <= LARGE_FONT_SCALE && windowWidth >= SORT_LABEL_MIN_WIDTH
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = sortBy },
        ) {
            Icon(painterResource(R.drawable.library_ic_sort), null, tint = Paper.ink, modifier = Modifier.size(18.dp))
            if (showLabel) {
                Spacer(Modifier.width(6.dp))
                Text(stringResource(sort.label), style = Type.label, color = Paper.ink, maxLines = 1)
            }
        }
        HeycamMenu(expanded = open, onDismissRequest = { open = false }) {
            SortOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = { Text(stringResource(order.label)) },
                    onClick = { open = false; onSort(order) },
                    trailingIcon = if (order == sort) {
                        { Icon(painterResource(R.drawable.library_ic_check), null, tint = Paper.accent) }
                    } else null,
                    modifier = Modifier.semantics { selected = order == sort },
                )
            }
        }
    }
}

/** Overflow: New folder, Trash. */
@Composable
internal fun ContentsMenu(onNewFolder: () -> Unit, onTrash: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        InkIconButton(R.drawable.library_ic_more_vert, stringResource(R.string.library_more), { open = true })
        HeycamMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_new_folder)) },
                leadingIcon = { Icon(painterResource(R.drawable.library_ic_folder), null, tint = Paper.ink) },
                onClick = { open = false; onNewFolder() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_trash)) },
                leadingIcon = { Icon(painterResource(R.drawable.library_ic_delete), null, tint = Paper.ink) },
                onClick = { open = false; onTrash() },
            )
        }
    }
}

/** Scan, always at hand: it floats over the documents once the wheel has scrolled away. */
@Composable
internal fun ScanButton(onScan: () -> Unit, modifier: Modifier = Modifier) {
    // Its height reaches the app shell, whose scan messages then print above it.
    ReportBottomBar(modifier) {
        Button(
            onClick = onScan,
            shape = HeycamShapes.button,
            colors = ButtonDefaults.buttonColors(containerColor = Paper.ink, contentColor = Paper.onInk),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
            modifier = Modifier.padding(16.dp).heightIn(min = 60.dp).widthIn(min = 160.dp),
        ) {
            Icon(painterResource(R.drawable.library_ic_camera), null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.library_scan), style = Type.button.copy(fontSize = 16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
