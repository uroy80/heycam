package heycam.feature.library.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import heycam.core.designsystem.Flag
import heycam.core.designsystem.Heycam
import heycam.core.designsystem.HeycamShapes
import heycam.core.designsystem.Kicker
import heycam.core.designsystem.SectionHeader
import heycam.core.designsystem.drawSky
import heycam.core.model.DocumentId
import heycam.core.model.DocumentSummary
import heycam.core.model.Folder
import heycam.core.model.FolderId
import heycam.core.model.SortOrder
import heycam.core.model.TextState
import heycam.feature.library.R
import heycam.feature.library.contents.ContentsDialogState
import heycam.feature.library.contents.ContentsDialogs
import heycam.feature.library.contents.DocumentRow
import heycam.feature.library.contents.FolderNode
import heycam.feature.library.contents.LibraryMessagesEffect
import heycam.feature.library.contents.LibrarySnackbarHost
import heycam.feature.library.contents.RowActions
import heycam.feature.library.contents.SelectionBar
import heycam.feature.library.contents.rememberContentsDialogs
import heycam.feature.library.contents.rowDescription
import heycam.feature.library.ui.BottomBarInsets
import heycam.feature.library.ui.InkTextButton
import heycam.feature.library.ui.LibraryFormat
import heycam.feature.library.ui.Paper
import heycam.feature.library.ui.ScreenInsets
import heycam.feature.library.ui.Thumb
import heycam.feature.library.ui.TopBarInsets
import heycam.feature.library.ui.Type
import java.time.LocalDate

/** Everything Home can ask for. Defaults are no-ops so previews and tests pass only what they need. */
internal data class HomeCallbacks(
    val onSearch: () -> Unit = {},
    val onSettings: () -> Unit = {},
    val onScan: () -> Unit = {},
    val onImport: () -> Unit = {},
    val onOpenDocument: (DocumentId) -> Unit = {},
    val onExport: (List<DocumentId>) -> Unit = {},
    val onOpenFolder: (FolderId) -> Unit = {},
    val onOpenTrash: () -> Unit = {},
    val onSort: (SortOrder) -> Unit = {},
    val onToggleSelect: (DocumentId) -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onTogglePinned: (List<DocumentSummary>) -> Unit = {},
    val onTrash: (List<DocumentId>) -> Unit = {},
    val onRename: (DocumentId, String) -> Unit = { _, _ -> },
    val onMove: (List<DocumentId>, Folder?) -> Unit = { _, _ -> },
    val onCreateFolder: (String) -> Unit = {},
    val loadFolderTree: suspend () -> List<FolderNode> = { emptyList() },
    /** Names already used by top-level folders, for the "New folder" dialog. */
    val loadFolderNames: suspend () -> Set<String> = { emptySet() },
)

@Composable
internal fun HomeDestination(
    toolWheel: @Composable (hub: @Composable BoxScope.() -> Unit) -> Unit,
    scanStatus: @Composable () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onScan: () -> Unit,
    onImport: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    onExport: (List<DocumentId>) -> Unit,
    onOpenFolder: (FolderId) -> Unit,
    onOpenTrash: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LibraryMessagesEffect(viewModel.messages, snackbar, viewModel::undoTrash)
    HomeScreen(
        state = state,
        today = LocalDate.now(),
        toolWheel = toolWheel,
        scanStatus = scanStatus,
        snackbar = snackbar,
        callbacks = HomeCallbacks(
            onSearch = onSearch,
            onSettings = onSettings,
            onScan = onScan,
            onImport = onImport,
            onOpenDocument = onOpenDocument,
            onExport = { ids -> viewModel.clearSelection(); onExport(ids) },
            onOpenFolder = onOpenFolder,
            onOpenTrash = onOpenTrash,
            onSort = viewModel::setSort,
            onToggleSelect = viewModel::toggleSelection,
            onClearSelection = viewModel::clearSelection,
            onTogglePinned = viewModel::togglePinned,
            onTrash = viewModel::trash,
            onRename = viewModel::rename,
            onMove = viewModel::moveTo,
            onCreateFolder = { viewModel.createFolder(it, parent = null, parentDepth = 0) },
            loadFolderTree = viewModel::folderTree,
            loadFolderNames = { viewModel.folderNames(parent = null) },
        ),
    )
}

/** Below this window height (a phone on its side) the greeting and the wheel stand side by side. */
internal val CompactHeight = 480.dp

/** With documents, the sky takes this share of the window and the sheet shows under it; without, all of it. */
private const val SKY_SHARE = 0.66f

/**
 * Home: a greeting and the tool wheel on a pastel sky (S1), and the documents on a sheet that scrolls up over it.
 * Without documents the sky fills the window (S2). [toolWheel] is drawn by :feature:tools around our search hub.
 */
@Composable
internal fun HomeScreen(
    state: HomeUiState,
    today: LocalDate,
    toolWheel: @Composable (hub: @Composable BoxScope.() -> Unit) -> Unit,
    scanStatus: @Composable () -> Unit,
    snackbar: SnackbarHostState,
    callbacks: HomeCallbacks,
    dialogs: ContentsDialogState = rememberContentsDialogs(),
) {
    val context = LocalContext.current
    val format = remember(context) { LibraryFormat(context) }
    val selecting = state.selection.isNotEmpty()
    BackHandler(enabled = selecting) { callbacks.onClearSelection() }

    val rowActions = RowActions(
        onOpen = { callbacks.onOpenDocument(it.id) },
        onToggleSelect = { callbacks.onToggleSelect(it.id) },
        onShare = { callbacks.onExport(listOf(it.id)) },
        onMove = { dialogs.move(listOf(it.id)) },
        onRename = { dialogs.rename(it) },
        onDelete = { callbacks.onTrash(listOf(it.id)) },
    )
    val list = rememberLazyListState()
    val colors = Heycam.colors
    val corner = with(LocalDensity.current) { 28.dp.toPx() }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.paper)) {
        val compact = maxHeight < CompactHeight
        val skyHeight = if (state.isEmpty || !state.loaded || compact) maxHeight else maxHeight * SKY_SHARE
        val scrolledPastSky by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
        LazyColumn(
            state = list,
            contentPadding = PaddingValues(bottom = if (state.isEmpty) 0.dp else 100.dp),
            modifier = Modifier
                .fillMaxSize()
                // The sky stays put; the sheet is drawn under the rows, from wherever the sky's item ends.
                .drawBehind {
                    val sky = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }
                    val edge = sky?.let { (it.offset + it.size).toFloat() } ?: 0f
                    if (sky == null) return@drawBehind
                    drawSky(colors, sky.size.toFloat())
                    if (!state.isEmpty && state.loaded) {
                        drawRoundRect(colors.paper, Offset(0f, edge), Size(size.width, size.height + corner), CornerRadius(corner))
                    }
                },
        ) {
            item(key = "sky") {
                Sky(
                    firstName = state.firstName,
                    compact = compact,
                    toolWheel = toolWheel,
                    scanStatus = scanStatus,
                    callbacks = callbacks,
                    padForNavigation = state.isEmpty || !state.loaded,
                    modifier = Modifier.heightIn(min = skyHeight),
                )
            }
            if (state.loaded && !state.isEmpty) {
                item(key = "header") {
                    Column(Column640) {
                        LibraryHeader(
                            stats = state.stats,
                            backup = state.backup,
                            sort = state.sort,
                            onSort = callbacks.onSort,
                            onNewFolder = { dialogs.newFolder = true },
                            onTrash = callbacks.onOpenTrash,
                        )
                    }
                }
                contents(state, format, today, rowActions, callbacks.onOpenFolder)
            }
        }
        if (scrolledPastSky) {
            // Rows scroll under the status bar without running into its clock.
            Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(ScreenInsets).background(colors.paper))
        }
        if (selecting) {
            SelectionBar(
                selected = state.selected,
                onClose = callbacks.onClearSelection,
                onPin = { callbacks.onTogglePinned(state.selected) },
                onMove = { dialogs.move(state.selection) },
                onShare = { callbacks.onExport(state.selection.toList()) },
                onDelete = { callbacks.onTrash(state.selection.toList()) },
            )
        }
        Column(
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(BottomBarInsets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LibrarySnackbarHost(snackbar)
            if (scrolledPastSky && !selecting && !state.isEmpty) ScanButton(callbacks.onScan)
        }
    }
    ContentsDialogs(
        state = dialogs,
        loadTree = callbacks.loadFolderTree,
        loadFolderNames = callbacks.loadFolderNames,
        onRename = callbacks.onRename,
        onMove = callbacks.onMove,
        onCreateFolder = callbacks.onCreateFolder,
    )
}

/** The content column: the whole width on phones, 640 dp in the middle of wide screens. */
private val Column640 = Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 640.dp)

@Composable
private fun Sky(
    firstName: String?,
    compact: Boolean,
    toolWheel: @Composable (hub: @Composable BoxScope.() -> Unit) -> Unit,
    scanStatus: @Composable () -> Unit,
    callbacks: HomeCallbacks,
    padForNavigation: Boolean,
    modifier: Modifier = Modifier,
) {
    val hub: @Composable BoxScope.() -> Unit = { SearchHub(callbacks.onSearch) }
    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(if (padForNavigation) ScreenInsets else TopBarInsets),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            HomeHeader(callbacks.onSettings)
            Box(Column640.padding(horizontal = 16.dp)) { scanStatus() }
        }
        if (compact) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Greeting(firstName, Modifier.weight(1f).padding(horizontal = 16.dp))
                Box(Modifier.weight(1.2f)) { toolWheel(hub) }
            }
        } else {
            Greeting(firstName, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp))
            toolWheel(hub)
        }
    }
}

/** The latest scan as a lead, then pinned documents, folders as sections, and loose documents. */
private fun LazyListScope.contents(
    state: HomeUiState,
    format: LibraryFormat,
    today: LocalDate,
    actions: RowActions,
    onOpenFolder: (FolderId) -> Unit,
) {
    val selecting = state.selection.isNotEmpty()
    val sectionPadding = Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp)
    fun rows(documents: List<DocumentSummary>) = items(documents, key = { "d${it.id.value}" }) {
        Column(Column640) {
            DocumentRow(it, format, today, it.id in state.selection, selecting, actions, notBackedUp = it.id in state.notBackedUp)
        }
    }
    state.latest?.let { latest ->
        item(key = "lead") {
            Column(Column640) {
                LeadStory(latest, state.latestFolder, format, today, latest.id in state.selection, selecting, actions, latest.id in state.notBackedUp)
            }
        }
    }
    if (state.pinned.isNotEmpty()) {
        item(key = "pinned") {
            Column(Column640) { SectionHeader(stringResource(R.string.library_pinned), sectionPadding, count = state.pinned.size) }
        }
        rows(state.pinned)
    }
    state.sections.forEach { section ->
        item(key = "f${section.folder.id.value}") {
            Column(Column640) {
                SectionHeader(
                    text = section.folder.name,
                    modifier = sectionPadding,
                    count = section.folder.documentCount,
                    // TalkBack says what the tap does: "double-tap to open folder".
                    onClickLabel = stringResource(R.string.library_open_folder),
                    onClick = { onOpenFolder(section.folder.id) },
                )
            }
        }
        rows(section.preview)
    }
    if (state.documents.isNotEmpty()) {
        if (state.pinned.isNotEmpty() || state.sections.isNotEmpty()) {
            item(key = "loose") {
                Column(Column640) { SectionHeader(stringResource(R.string.library_other_documents), sectionPadding, count = state.documents.size) }
            }
        }
        rows(state.documents)
    }
}

/**
 * The newest document on a card of its own: label, big picture, title, Open · Share. TalkBack hears the
 * story once, as one node with the row actions; Open and Share stay their own buttons.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LeadStory(
    doc: DocumentSummary,
    folderName: String?,
    format: LibraryFormat,
    today: LocalDate,
    selected: Boolean,
    selecting: Boolean,
    actions: RowActions,
    notBackedUp: Boolean,
) {
    val latest = stringResource(R.string.library_latest)
    val notBackedUpLabel = stringResource(R.string.library_flag_not_backed_up)
    val selectLabel = stringResource(if (selected) R.string.library_deselect else R.string.library_select)
    val renameLabel = stringResource(R.string.library_rename)
    val moveLabel = stringResource(R.string.library_move)
    val deleteLabel = stringResource(R.string.library_delete)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(HeycamShapes.card)
            .background(if (selected) Paper.accentWash else Heycam.colors.sheet)
            .combinedClickable(
                onClickLabel = stringResource(R.string.library_open),
                onLongClickLabel = selectLabel,
                onClick = { if (selecting) actions.onToggleSelect(doc) else actions.onOpen(doc) },
                onLongClick = { actions.onToggleSelect(doc) },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = "$latest: " + format.rowDescription(doc, today) + if (notBackedUp) ", $notBackedUpLabel" else ""
                this.selected = selected
                customActions = listOf(
                    CustomAccessibilityAction(selectLabel) { actions.onToggleSelect(doc); true },
                    CustomAccessibilityAction(moveLabel) { actions.onMove(doc); true },
                    CustomAccessibilityAction(renameLabel) { actions.onRename(doc); true },
                    CustomAccessibilityAction(deleteLabel) { actions.onDelete(doc); true },
                )
            }
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        // The story is spoken once, by the node above; these only draw it.
        Box(Modifier.clearAndSetSemantics {}) { Kicker(latest) }
        Spacer(Modifier.height(10.dp))
        Row {
            Box(Modifier.clearAndSetSemantics {}) { Thumb(doc.coverThumbPath, doc.updatedAt, 104.dp, 140.dp) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Column(Modifier.clearAndSetSemantics {}) {
                    Text(doc.title, style = Type.title, color = Paper.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        listOf(
                            format.pages(doc.pageCount),
                            format.stamp(doc.updatedAt, today),
                            format.size(doc.storedBytes),
                        ).joinToString(" · "),
                        style = Type.figure,
                        color = Paper.ink,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (doc.textState == TextState.DONE) Flag(stringResource(R.string.library_flag_text))
                        if (folderName != null) Flag(folderName, outlined = true)
                        if (notBackedUp) Flag(notBackedUpLabel, outlined = true)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    InkTextButton(stringResource(R.string.library_open), { actions.onOpen(doc) })
                    InkTextButton(stringResource(R.string.library_share), { actions.onShare(doc) })
                }
            }
        }
    }
}
