package heycam.core.data

import com.google.common.truth.Truth.assertThat
import heycam.core.model.BoxPx
import heycam.core.model.Document
import heycam.core.model.DocumentId
import heycam.core.model.FolderId
import heycam.core.model.OcrScript
import heycam.core.model.Page
import heycam.core.model.PageFilter
import heycam.core.model.PageText
import heycam.core.model.Rotation
import heycam.core.model.SortOrder
import heycam.core.model.TextLine
import heycam.core.model.TextStatus
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [RoomSyncStore] between two simulated phones, A and B, each with its own database and files, joined by [TestFeed]:
 * what a push carries, how apply() lands it, and the local bookkeeping operations of the design (§5.3, §5.4, §5.10).
 */
@RunWith(RobolectricTestRunner::class)
class RoomSyncStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var a: DataTestRig
    private lateinit var b: DataTestRig
    private val feed = TestFeed()

    @Before fun setUp() = runTest {
        a = DataTestRig(temp.newFolder("a"))
        b = DataTestRig(temp.newFolder("b"))
        a.backupOn("a".repeat(32))
        b.backupOn("b".repeat(32))
    }

    @After fun tearDown() {
        a.close()
        b.close()
    }

    private suspend fun DataTestRig.create(title: String = "Scan", pages: Int = 2, folder: FolderId? = null): DocumentId =
        documents.createDocument(title, folder, List(pages) { staged() })

    private suspend fun DataTestRig.doc(id: DocumentId): Document = requireNotNull(documents.observeDocument(id).first())

    private suspend fun DataTestRig.docBySyncId(syncId: String): Document? =
        rows("SELECT id FROM documents WHERE syncId = ?", syncId).singleOrNull()?.let { doc(DocumentId(it[0] as Long)) }

    private suspend fun DataTestRig.ocr(page: Page, text: String = "Invoice 42") = documents.saveText(
        PageText(page.id, OcrScript.LATIN, text, listOf(TextLine(text, BoxPx(0f, 0f, 1f, 1f))), 100, 150, page.editsVersion, "mlkit", Instant.now()),
    )

    private suspend fun DataTestRig.textOf(page: Page): String? =
        rows("SELECT text FROM page_text WHERE pageId = ?", page.id.value).singleOrNull()?.get(0) as String?

    private suspend fun DataTestRig.pageSyncIds(doc: Document) = doc.pages.map { syncIdOfPage(it.id.value) }

    // ---- apply ---------------------------------------------------------------------------------------------------

    @Test
    fun applyPutsParentsFirstWhateverOrderRecordsArriveIn() = runTest {
        val parent = a.folders.create("Bills", null)
        val child = a.folders.create("2026", parent)
        val id = a.create("Power bill", pages = 2, folder = child)
        a.ocr(a.doc(id).pages[0])
        feed.push(a)

        val staged = a.doc(id).pages.associate { p -> p.fileKey to b.files.newStagedFile("jpg").apply { writeBytes(File(p.source.path).readBytes()) } }
        val result = b.sync.apply(IncomingBatch(feed.records.reversed()), FileMoves(staged))
        assertThat(result.applied).isEqualTo(feed.records.size)
        assertThat(result.pending).isEqualTo(0)

        val docSyncId = a.syncIdOfDocument(id.value)
        val got = requireNotNull(b.docBySyncId(docSyncId))
        assertThat(got.title).isEqualTo("Power bill")
        val folders = b.rows("SELECT f.name, p.name FROM folders f LEFT JOIN folders p ON p.id = f.parentId ORDER BY f.name")
        assertThat(folders).containsExactly(listOf("2026", "Bills"), listOf("Bills", null)).inOrder()
        assertThat(b.rows("SELECT name FROM folders WHERE id = ?", got.folderId!!.value).single()[0]).isEqualTo("2026")
        assertThat(b.pageSyncIds(got)).isEqualTo(a.pageSyncIds(a.doc(id)))
        got.pages.forEach { assertThat(File(it.source.path).readBytes()).isEqualTo(File(a.doc(id).pages[it.index].source.path).readBytes()) }
        assertThat(b.textOf(got.pages[0])).isEqualTo("Invoice 42")
        assertThat(got.pages.map { b.rows("SELECT textStatus FROM pages WHERE id = ?", it.id.value).single()[0] })
            .containsExactly("DONE", "PENDING").inOrder()
        // What arrived is the server's state: nothing to push back, and every source is known to be on the server.
        assertThat(b.sync.dirtyRecords(50)).isEmpty()
        assertThat(b.sync.blobsToUpload(10)).isEmpty()
        assertThat(b.sync.blobsToDownload(10)).isEmpty()                  // and here: nothing to fetch again
        assertThat(b.rows("SELECT COUNT(*) FROM sync_row WHERE baseSeq = 0").single()[0]).isEqualTo(0L)
    }

    @Test
    fun recordsWaitForTheirParentsAndSources() = runTest {
        val id = a.create(pages = 2)
        feed.push(a)
        val docSyncId = a.syncIdOfDocument(id.value)
        val pagesOnly = feed.records.filter { it.key.kind == RecordKind.PAGE }

        // Pages without their document or sources: both are asked for, nothing is inserted.
        val first = b.sync.apply(IncomingBatch(pagesOnly))
        assertThat(first.pending).isEqualTo(2)
        assertThat(first.needBlobs).containsExactlyElementsIn(a.doc(id).pages.map { it.fileKey })
        assertThat(b.sync.blobsToDownload(10)).containsExactlyElementsIn(first.needBlobs)
        assertThat(b.rows("SELECT waitsFor FROM sync_pending ORDER BY waitsFor").map { it[0] as String }.all { it.startsWith("blob:") }).isTrue()

        // The document arrives, still without sources: it waits for its first page.
        val second = b.sync.apply(IncomingBatch(feed.records.filter { it.key.kind == RecordKind.DOCUMENT }))
        assertThat(second.pending).isEqualTo(3)
        assertThat(b.docBySyncId(docSyncId)).isNull()

        // One source arrives: the document and that page go in; the other page keeps waiting.
        val one = a.doc(id).pages[0]
        val third = b.sync.apply(IncomingBatch(), FileMoves(mapOf(one.fileKey to b.files.newStagedFile("jpg").apply { writeBytes(File(one.source.path).readBytes()) })))
        assertThat(third.pending).isEqualTo(1)
        assertThat(b.docBySyncId(docSyncId)!!.pages.map { it.fileKey }).containsExactly(one.fileKey)
        assertThat(b.sync.counts().pending).isEqualTo(2)     // the waiting page, and the document's order list
        assertThat(b.rows("SELECT state FROM sync_blob WHERE fileKey = ?", one.fileKey).single()[0]).isEqualTo("REMOTE")
        val two = a.doc(id).pages[1]
        assertThat(b.sync.blobsToDownload(10)).containsExactly(two.fileKey)

        b.sync.apply(IncomingBatch(), FileMoves(mapOf(two.fileKey to b.files.newStagedFile("jpg").apply { writeBytes(File(two.source.path).readBytes()) })))
        assertThat(b.docBySyncId(docSyncId)!!.pages.map { it.fileKey }).containsExactly(one.fileKey, two.fileKey).inOrder()
        assertThat(b.sync.counts().pending).isEqualTo(0)
        assertThat(b.sync.blobsToDownload(10)).isEmpty()
        assertThat(b.rows("SELECT DISTINCT state FROM sync_blob").map { it[0] }).containsExactly("REMOTE")
    }

    @Test
    fun theRemoteUpdatedAtAndCreatedAtAreKept() = runTest {
        val id = a.create()
        val sent = a.doc(id)
        feed.push(a)
        b.clock.advance(Duration.ofDays(3))
        feed.pull(b)
        val got = b.docBySyncId(a.syncIdOfDocument(id.value))!!
        assertThat(got.updatedAt).isEqualTo(sent.updatedAt)
        assertThat(got.createdAt).isEqualTo(sent.createdAt)
        assertThat(b.documents.observeRecent().first().map { it.title }).containsExactly("Scan")
    }

    @Test
    fun remoteClocksAreStoredVerbatimAndFarFutureOnesDoNotMoveTheLocalClock() = runTest {
        val id = a.create(pages = 1)
        feed.push(a)
        feed.pull(b)
        val syncId = a.syncIdOfDocument(id.value)
        val ahead = Hlc(System.currentTimeMillis() + Duration.ofDays(365).toMillis(), 7, "c".repeat(32))
        val record = feed.records.first { it.key.kind == RecordKind.DOCUMENT }
        val body = record.body as DocumentBody
        b.sync.apply(IncomingBatch(listOf(record.copy(seq = 99, body = body.copy(title = Clocked("From the future", ahead))))))
        assertThat(b.field("d", syncId, "title")).isEqualTo(ahead)
        assertThat(b.docBySyncId(syncId)!!.title).isEqualTo("From the future")

        val before = b.sync.tick()
        b.sync.observeHlc(ahead)
        assertThat(b.sync.tick().wall).isLessThan(ahead.wall)
        assertThat(b.rows("SELECT kind FROM sync_event").map { it[0] }).containsExactly("clock_ahead")
        val near = Hlc(before.wall + 60_000, 3, "c".repeat(32))
        b.sync.observeHlc(near)
        assertThat(b.sync.tick()).isGreaterThan(near)
    }

    @Test
    fun editsBumpEditsVersionAndKeepOrDropTheTextByGroup() = runTest {
        val id = a.create(pages = 1)
        a.ocr(a.doc(id).pages.single())
        feed.push(a)
        feed.pull(b)
        val syncId = a.syncIdOfDocument(id.value)
        fun page() = kotlinx.coroutines.runBlocking { b.docBySyncId(syncId)!!.pages.single() }
        assertThat(b.textOf(page())).isEqualTo("Invoice 42")
        val v0 = page().editsVersion

        // look only: re-render, text kept and marked current for the new editsVersion
        a.documents.updateEdits(a.doc(id).pages.map { it.id }) { it.copy(filter = PageFilter.GRAYSCALE) }
        feed.push(a)
        feed.pull(b)
        assertThat(page().editsVersion).isEqualTo(v0 + 1)
        assertThat(page().edits.filter).isEqualTo(PageFilter.GRAYSCALE)
        assertThat(b.textOf(page())).isEqualTo("Invoice 42")
        assertThat(b.rows("SELECT editsVersion FROM page_text").single()[0]).isEqualTo((v0 + 1).toLong())
        assertThat(b.rows("SELECT textStatus FROM pages").single()[0]).isEqualTo("DONE")

        // geometry: the old text no longer fits; OCR runs again unless A's text for it arrives
        a.documents.updateEdits(a.doc(id).pages.map { it.id }) { it.copy(rotation = Rotation.R90) }
        feed.push(a)
        feed.pull(b)
        assertThat(page().editsVersion).isEqualTo(v0 + 2)
        assertThat(b.textOf(page())).isNull()
        assertThat(b.rows("SELECT textStatus FROM pages").single()[0]).isEqualTo("PENDING")

        a.ocr(a.doc(id).pages.single(), "Rotated text")
        feed.push(a)
        feed.pull(b)
        assertThat(b.textOf(page())).isEqualTo("Rotated text")
        assertThat(b.rows("SELECT textStatus, textScript FROM pages").single()).containsExactly("DONE", "LATIN").inOrder()
        assertThat(b.rows("SELECT editsVersion FROM page_text").single()[0]).isEqualTo(page().editsVersion.toLong())
    }

    @Test
    fun ocrOnAPhoneThatDoesNotOwnTheBasisStaysLocal() = runTest {
        val id = a.create(pages = 1)
        feed.push(a)
        feed.pull(b)
        val page = b.docBySyncId(a.syncIdOfDocument(id.value))!!.pages.single()
        b.ocr(page, "B read this")
        assertThat(b.sync.dirtyRecords(10)).isEmpty()
        assertThat(b.rows("SELECT localVer = pushedVer FROM sync_row WHERE entity = 't'").single()[0]).isEqualTo(1L)
        // A correction is the user's, whichever phone made the page.
        b.documents.updateText(page.id, "B corrected this")
        val text = b.sync.dirtyRecords(10).single { it.key.kind == RecordKind.TEXT }.body as TextBody
        assertThat(text.content!!.text).isEqualTo("B corrected this")
        assertThat(text.content!!.editedAt).isNotNull()
        // And the phone that owns the basis pushes its own OCR.
        a.ocr(a.doc(id).pages.single())
        assertThat(a.sync.dirtyRecords(10).map { it.key.kind }).containsExactly(RecordKind.TEXT)
    }

    /** A re-read after a turn is text for the new basis even when it reads the same, as a blank page does. */
    @Test
    fun aReReadAfterATurnPushesEvenWhenItReadsTheSame() = runTest {
        val id = a.create(pages = 1)
        suspend fun readBlank() = a.doc(id).pages.single().let { page ->
            assertThat(a.documents.saveText(PageText(page.id, OcrScript.LATIN, "", emptyList(), 100, 150, page.editsVersion, "mlkit", Instant.now()))).isTrue()
        }
        readBlank()
        a.documents.updateEdits(a.doc(id).pages.map { it.id }) { it.copy(rotation = Rotation.R180) }
        readBlank()
        val syncId = a.syncIdOfPage(a.doc(id).pages.single().id.value)
        assertThat(a.field("t", syncId, "text")!!).isGreaterThan(a.field("p", syncId, "geometry")!!)

        feed.push(a)
        assertThat(a.sync.counts().dirty).isEqualTo(0)
        val text = feed.records.last { it.key.kind == RecordKind.TEXT }.body as TextBody
        assertThat(text.basis).isEqualTo(a.field("p", syncId, "geometry"))
        feed.pull(b)
        val onB = b.docBySyncId(a.syncIdOfDocument(id.value))!!.pages.single()
        assertThat(b.textOf(onB)).isEqualTo("")
        assertThat(b.rows("SELECT textStatus FROM pages").single()[0]).isEqualTo("EMPTY")       // nothing to read again
    }

    /**
     * Text read or typed before a crop or turn belongs to the old basis, which every other phone drops (§5.4). With
     * auto-text off nothing reads the page again: the text stays on this phone, clean rather than dirty for good.
     */
    @Test
    fun textOlderThanThePageStaysHereUntilThePageIsReadAgain() = runTest {
        val id = a.create(pages = 1)
        val page = a.doc(id).pages.single()
        a.documents.updateText(page.id, "Typed by the user")
        a.documents.updateEdits(listOf(page.id)) { it.copy(rotation = Rotation.R90) }
        val turned = a.doc(id).pages.single()
        assertThat(a.documents.setTextStatus(turned.id, turned.editsVersion, TextStatus.SKIPPED)).isTrue()
        feed.push(a)
        assertThat(a.sync.counts().dirty).isEqualTo(0)
        assertThat(feed.records.map { it.key.kind }).doesNotContain(RecordKind.TEXT)
        assertThat(a.textOf(turned)).isEqualTo("Typed by the user")
        assertThat(a.documents.search(heycam.core.model.SearchQuery("Typed by"))).isNotEmpty()

        // Text saved for the turned page pushes as usual.
        a.ocr(turned, "Read after the turn")
        feed.push(a)
        assertThat((feed.records.last().body as TextBody).content!!.text).isEqualTo("Read after the turn")
        assertThat(a.sync.counts().dirty).isEqualTo(0)
    }

    /** §5.4, same basis: the user's text beats OCR whatever the clocks, then the later clock wins. */
    @Test
    fun theUsersTextBeatsOcrForTheSameBasis() = runTest {
        val id = a.create(pages = 1)
        feed.push(a)
        feed.pull(b)
        val pageOnB = b.docBySyncId(a.syncIdOfDocument(id.value))!!.pages.single()
        b.documents.updateText(pageOnB.id, "Corrected on B")
        feed.push(b)
        val corrected = feed.records.last()
        // A reads the page later, before it has seen B's correction.
        Thread.sleep(5)
        a.ocr(a.doc(id).pages.single(), "OCR on A, later")
        val ocrOnA = a.sync.dirtyRecords(10).single()
        assertThat((ocrOnA.body as TextBody).clock).isGreaterThan((corrected.body as TextBody).clock)

        a.sync.apply(IncomingBatch(listOf(corrected)))
        assertThat(a.textOf(a.doc(id).pages.single())).isEqualTo("Corrected on B")
        assertThat(a.sync.dirtyRecords(10)).isEmpty()

        b.sync.apply(IncomingBatch(listOf(IncomingRecord(ocrOnA.key, 1000, ocrOnA.cr, ocrOnA.body))))
        assertThat(b.textOf(pageOnB)).isEqualTo("Corrected on B")
        // B's correction is still what B has to say about this page.
        assertThat((b.sync.dirtyRecords(10).single().body as TextBody).content!!.text).isEqualTo("Corrected on B")
    }

    @Test
    fun pagesStillOnTheirWayKeepTheirPlace() = runTest {
        val id = a.create(pages = 3)
        feed.push(a)
        val (p0, p1, p2) = a.pageSyncIds(a.doc(id))
        val missing = a.doc(id).pages[1].fileKey
        feed.pull(b) { it != missing }
        val docSyncId = a.syncIdOfDocument(id.value)
        assertThat(b.pageSyncIds(b.docBySyncId(docSyncId)!!)).containsExactly(p0, p2).inOrder()
        assertThat(b.sync.blobsToDownload(10)).containsExactly(missing)

        // A local reorder while p1 is still downloading pushes p1 where the last received order had it.
        val local = b.docBySyncId(docSyncId)!!
        b.documents.movePage(local.id, 1, 0)
        val order = (b.sync.dirtyRecords(10).single { it.key.kind == RecordKind.DOCUMENT }.body as DocumentBody).pageOrder.value
        assertThat(order).containsExactly(p2, p1, p0).inOrder()

        feed.pull(b)
        assertThat(b.pageSyncIds(b.docBySyncId(docSyncId)!!)).containsExactly(p2, p1, p0).inOrder()
        assertThat(b.sync.counts().pending).isEqualTo(0)
        assertThat(b.sync.blobsToDownload(10)).isEmpty()
    }

    /**
     * §5.4: a delete is final. A deletes a page while B reorders the document; B's order is newer, still lists the
     * page, and reaches A a pull after the page's tombstone. A must neither wait for that page nor push it back.
     */
    @Test
    fun aPageDeletedWhileAnotherPhoneReordersStaysGone() = runTest {
        val id = a.create(pages = 3)
        feed.push(a)
        feed.pull(b)
        val (p0, _, p2) = a.pageSyncIds(a.doc(id))
        val docSyncId = a.syncIdOfDocument(id.value)
        a.documents.deletePages(listOf(a.doc(id).pages[1].id))
        Thread.sleep(5)                                    // B's order is the newer register
        b.documents.movePage(b.docBySyncId(docSyncId)!!.id, 0, 2)
        feed.push(a)
        feed.pull(a)                                       // a pass pulls its own push at once (§5.6 step 7)
        feed.push(b)
        feed.pull(a)                                       // B's order, a pull after the page's tombstone
        feed.pull(a)                                       // and any later call
        assertThat(a.sync.counts().pending).isEqualTo(0)
        assertThat(a.pageSyncIds(a.doc(id))).containsExactly(p2, p0).inOrder()

        // No order A pushes brings the page back, and B ends where A does.
        Thread.sleep(5)
        a.documents.movePage(id, 0, 1)
        val order = (a.sync.dirtyRecords(10).single { it.key.kind == RecordKind.DOCUMENT }.body as DocumentBody).pageOrder.value
        assertThat(order).containsExactly(p0, p2).inOrder()
        feed.push(a)
        feed.pull(b)
        assertThat(b.pageSyncIds(b.docBySyncId(docSyncId)!!)).containsExactly(p0, p2).inOrder()
        assertThat(b.sync.counts().pending).isEqualTo(0)
    }

    /** A folder's delete is final too: a document another phone moved into it goes to the root, a pull later. */
    @Test
    fun aDocumentMovedIntoAFolderDeletedEarlierGoesToTheRoot() = runTest {
        val folder = a.folders.create("Short-lived", null)
        val id = a.create("Filed later", pages = 1)
        feed.push(a)
        feed.pull(b)
        val docSyncId = a.syncIdOfDocument(id.value)
        a.folders.delete(folder, null)
        b.documents.moveToFolder(listOf(b.docBySyncId(docSyncId)!!.id), FolderId(b.rows("SELECT id FROM folders").single()[0] as Long))
        feed.push(a)
        feed.pull(a)
        feed.push(b)
        feed.pull(a)                                       // B's move, a pull after the folder's tombstone
        assertThat(a.sync.counts().pending).isEqualTo(0)
        assertThat(a.doc(id).folderId).isNull()
        // Sending it to the root is A's own repair, so it syncs.
        assertThat(a.field("d", docSyncId, "folder")!!.dev).isEqualTo("a".repeat(32))
        assertThat(a.sync.dirtyRecords(10).map { it.key }).containsExactly(RecordKey(RecordKind.DOCUMENT, docSyncId))
        feed.push(a)
        feed.pull(b)
        assertThat(b.docBySyncId(docSyncId)!!.folderId).isNull()
        assertThat(b.rows("SELECT COUNT(*) FROM folders").single()[0]).isEqualTo(0L)
        assertThat(b.sync.counts().pending).isEqualTo(0)
    }

    @Test
    fun aRetakeKeepsTheRecordAndReplacesTheSourceElsewhere() = runTest {
        val id = a.create(pages = 1)
        feed.push(a)
        feed.pull(b)
        val syncId = a.syncIdOfPage(a.doc(id).pages.single().id.value)
        val oldKey = a.doc(id).pages.single().fileKey
        val sourceClock = a.field("p", syncId, "source")
        a.documents.replacePage(a.doc(id).pages.single().id, a.staged(bytes = 2222))
        assertThat(a.field("p", syncId, "source")).isNotEqualTo(sourceClock)
        val dirty = a.sync.dirtyRecords(10).map { it.key }
        assertThat(dirty).contains(RecordKey(RecordKind.PAGE, syncId))
        feed.push(a)
        feed.pull(b)
        val page = b.docBySyncId(a.syncIdOfDocument(id.value))!!.pages.single()
        assertThat(b.syncIdOfPage(page.id.value)).isEqualTo(syncId)
        assertThat(page.fileKey).isEqualTo(a.doc(id).pages.single().fileKey)
        assertThat(File(page.source.path).length()).isEqualTo(2222)
        assertThat(b.files.pageDir(oldKey).exists()).isFalse()
        assertThat(b.field("p", syncId, "source")).isEqualTo(a.field("p", syncId, "source"))
    }

    @Test
    fun tombstonesDeleteRowsFilesAndBookkeeping() = runTest {
        val id = a.create(pages = 2)
        a.ocr(a.doc(id).pages[0])
        feed.push(a)
        feed.pull(b)
        val docSyncId = a.syncIdOfDocument(id.value)
        val ids = listOf(docSyncId) + a.pageSyncIds(a.doc(id))
        val dirs = b.docBySyncId(docSyncId)!!.pages.map { b.files.pageDir(it.fileKey) }
        a.documents.deleteForever(listOf(id))
        feed.push(a)
        val result = feed.pull(b)
        assertThat(result.deleted).isEqualTo(1)
        assertThat(b.docBySyncId(docSyncId)).isNull()
        assertThat(b.rows("SELECT COUNT(*) FROM page_text").single()[0]).isEqualTo(0L)
        dirs.forEach { assertThat(it.exists()).isFalse() }
        // Only the deletes stay, as pushed tombstones, so a record that arrives later never waits for what is gone.
        val (p0, p1) = ids.drop(1)
        assertThat(b.bookkeeping(ids)).containsExactly(
            "$docSyncId tombstone d", "$p0 tombstone p", "$p0 tombstone t", "$p1 tombstone p",
        )
        assertThat(b.rows("SELECT DISTINCT pushed, held FROM sync_tombstone")).containsExactly(listOf(1L, 0L))
        assertThat(b.sync.unpushedTombstones(10)).isEmpty()
        assertThat(b.documents.search(heycam.core.model.SearchQuery("Invoice"))).isEmpty()
    }

    @Test
    fun aLocalDeleteNotPushedYetWinsOverAReceivedEdit() = runTest {
        val id = a.create(pages = 1)
        feed.push(a)
        feed.pull(b)
        val docSyncId = a.syncIdOfDocument(id.value)
        b.documents.deleteForever(listOf(b.docBySyncId(docSyncId)!!.id))
        a.documents.rename(id, "Renamed on A")
        feed.push(a)
        val result = feed.pull(b)
        assertThat(result.dropped).isEqualTo(1)
        assertThat(b.docBySyncId(docSyncId)).isNull()
        assertThat(b.sync.unpushedTombstones(10).map { it.key }).contains(RecordKey(RecordKind.DOCUMENT, docSyncId))
    }

    @Test
    fun aDeletedFolderNeverTakesAnotherPhonesDocumentWithIt() = runTest {
        val folder = a.folders.create("Shared", null)
        a.create("A's", pages = 1, folder = folder)
        feed.push(a)
        feed.pull(b)
        val folderOnB = FolderId(b.rows("SELECT id FROM folders").single()[0] as Long)
        val mine = b.create("B's", pages = 1, folder = folderOnB)
        a.folders.delete(folder, null)
        feed.push(a)
        feed.pull(b)
        assertThat(b.rows("SELECT COUNT(*) FROM folders").single()[0]).isEqualTo(0L)
        assertThat(b.doc(mine).folderId).isNull()
        // Moving it to the root is B's own change, so it syncs.
        val syncId = b.syncIdOfDocument(mine.value)
        assertThat(b.field("d", syncId, "folder")!!.dev).isEqualTo("b".repeat(32))
        assertThat(b.sync.dirtyRecords(10).map { it.key }).contains(RecordKey(RecordKind.DOCUMENT, syncId))
    }

    @Test
    fun recordsWaitingForAFolderThatIsGoneGoToTheRoot() = runTest {
        val folder = a.folders.create("Short-lived", null)
        val sub = a.folders.create("Inside", folder)
        val doc = a.create("Filed", pages = 1, folder = sub)
        feed.push(a)
        val folderSyncId = a.rows("SELECT syncId FROM folders WHERE id = ?", folder.value).single()[0] as String
        val withoutParent = feed.records.filter { it.key.syncId != folderSyncId }
        // The sub-folder waits for its parent, the document for the sub-folder, the page for the document.
        val sources = FileMoves(stagedSources(a, doc))
        assertThat(b.sync.apply(IncomingBatch(withoutParent), sources).pending).isEqualTo(3)
        assertThat(b.rows("SELECT COUNT(*) FROM folders").single()[0]).isEqualTo(0L)

        // A full reconcile found the parent missing from the server.
        b.sync.apply(IncomingBatch(absent = setOf(folderSyncId)), sources)
        assertThat(b.rows("SELECT name, parentId FROM folders").single()).containsExactly("Inside", null).inOrder()
        assertThat(b.docBySyncId(a.syncIdOfDocument(doc.value))!!.folderId).isNotNull()
        val subSyncId = a.rows("SELECT syncId FROM folders WHERE id = ?", sub.value).single()[0] as String
        assertThat(b.field("f", subSyncId, "parent")!!.dev).isEqualTo("b".repeat(32))
        assertThat(b.sync.dirtyRecords(10).map { it.key }).containsExactly(RecordKey(RecordKind.FOLDER, subSyncId))
    }

    private suspend fun stagedSources(from: DataTestRig, id: DocumentId): Map<String, File> =
        from.doc(id).pages.associate { p -> p.fileKey to b.files.newStagedFile("jpg").apply { writeBytes(File(p.source.path).readBytes()) } }

    @Test
    fun foldersWithTheSameNameSideBySideAreRenamedTheSameWayEverywhere() = runTest {
        a.folders.create("Bills", null)
        b.folders.create("bills", null)
        feed.push(a)
        feed.push(b)
        feed.pull(a)
        feed.pull(b)
        val namesOnA = a.rows("SELECT syncId, name FROM folders ORDER BY syncId")
        val namesOnB = b.rows("SELECT syncId, name FROM folders ORDER BY syncId")
        assertThat(namesOnA).isEqualTo(namesOnB)
        assertThat(namesOnA.map { it[1] as String }[1]).endsWith(" (2)")
        assertThat(b.folders.observeFolders(null).first().map { folderNameKey(it.name) }.toSet()).hasSize(2)
    }

    @Test
    fun aFolderCycleFromTwoPhonesIsBrokenTheSameWayEverywhere() = runTest {
        val x = a.folders.create("X", null)
        val y = a.folders.create("Y", null)
        feed.push(a)
        feed.pull(b)
        val xOnB = FolderId(b.rows("SELECT id FROM folders WHERE name = 'X'").single()[0] as Long)
        // A moves Y into X while B moves X into Y (folder moves are parentId updates).
        a.exec("UPDATE folders SET parentId = ? WHERE id = ?", x.value, y.value)
        b.clock.advance(Duration.ofSeconds(1))
        b.exec("UPDATE folders SET parentId = (SELECT id FROM folders WHERE name = 'Y') WHERE id = ?", xOnB.value)
        feed.push(a)
        feed.push(b)
        feed.pull(a)
        feed.pull(b)
        feed.push(a)
        feed.push(b)
        feed.pull(a)
        feed.pull(b)
        val onA = a.rows("SELECT f.name, p.name FROM folders f LEFT JOIN folders p ON p.id = f.parentId ORDER BY f.name")
        assertThat(onA).isEqualTo(b.rows("SELECT f.name, p.name FROM folders f LEFT JOIN folders p ON p.id = f.parentId ORDER BY f.name"))
        assertThat(onA.count { it[1] == null }).isEqualTo(1)
    }

    // ---- local bookkeeping -----------------------------------------------------------------------------------------

    @Test
    fun bindDeviceClaimsRowsMadeBeforeThereWasADeviceId() = runTest {
        val c = DataTestRig(temp.newFolder("c"))
        try {
            val id = c.create(pages = 1)
            c.documents.rename(id, "Renamed")
            assertThat(c.rows("SELECT DISTINCT createdDev FROM sync_row").map { it[0] }).containsExactly("")
            c.sync.bindDevice("c".repeat(32))
            assertThat(c.rows("SELECT DISTINCT createdDev FROM sync_row").map { it[0] }).containsExactly("c".repeat(32))
            assertThat(c.rows("SELECT DISTINCT dev FROM sync_field").map { it[0] }).containsExactly("c".repeat(32))
            assertThat(c.sync.state().deviceId).isEqualTo("c".repeat(32))
            assertThat(c.rows("SELECT dev FROM sync_ctx").single()[0]).isEqualTo("c".repeat(32))
            // Only '' is rewritten: rows another device made keep their owner.
            c.sync.bindDevice("d".repeat(32))
            assertThat(c.rows("SELECT DISTINCT createdDev FROM sync_row").map { it[0] }).containsExactly("c".repeat(32))
        } finally {
            c.close()
        }
    }

    @Test
    fun resetForNewAccountForgetsEveryTieToTheServer() = runTest {
        val id = a.create(pages = 2)
        val other = a.create(pages = 1)
        feed.push(a)
        a.documents.deletePages(listOf(a.doc(id).pages[1].id))
        a.documents.trash(listOf(other))
        feed.push(a)
        a.clock.advance(Duration.ofDays(40))
        a.documents.purgeTrash(a.clock.now.minus(Duration.ofDays(30)))
        a.sync.setBlobState(a.doc(id).pages[0].fileKey, BlobState.UPLOADED)
        a.sync.updateState {
            it.copy(
                cursor = 9, maxAckedSeq = 9, keyEpoch = 2, boundBackupId = "f".repeat(32), compactedSeen = 4,
                restoredAt = 1000, restoreAllowance = 2000, blobOkSeen = true,
            )
        }
        assertThat(a.sync.counts().purgeMarks).isEqualTo(1)

        a.sync.resetForNewAccount()
        val counts = a.sync.counts()
        assertThat(counts.dirty).isEqualTo(counts.rows)
        assertThat(counts.tombstones).isEqualTo(0)
        assertThat(counts.purgeMarks).isEqualTo(0)
        assertThat(counts.pending).isEqualTo(0)
        assertThat(counts.blobs).isEmpty()
        assertThat(a.rows("SELECT COUNT(*) FROM sync_row WHERE baseSeq <> 0 OR sentAt IS NOT NULL").single()[0]).isEqualTo(0L)
        val state = a.sync.state()
        assertThat(listOf(state.cursor, state.maxAckedSeq, state.keyEpoch, state.compactedSeen)).containsExactly(0L, 0L, 0L, 0L)
        assertThat(state.boundBackupId).isNull()
        assertForgetsTheOldBackup(state)
        assertThat(a.sync.blobsToUpload(10)).hasSize(2)
    }

    /** The next backup's first restore gets its own allowance (§5.9); only its own blob proves the key (§5.8). */
    private fun assertForgetsTheOldBackup(state: SyncStateRow) {
        assertThat(state.restoredAt).isNull()
        assertThat(state.restoreAllowance).isNull()
        assertThat(state.blobOkSeen).isFalse()
    }

    @Test
    fun removeDownloadedDeletesWhatOtherPhonesMadeWithoutTombstones() = runTest {
        val shared = a.folders.create("From A", null)
        val empty = a.folders.create("Also from A", null)
        val fromA = a.create("A's", pages = 2)
        feed.push(a)
        feed.pull(b)
        val mine = b.create("B's", pages = 1)
        val sharedOnB = FolderId(b.rows("SELECT id FROM folders WHERE name = 'From A'").single()[0] as Long)
        b.documents.moveToFolder(listOf(mine), sharedOnB)
        val aDirs = b.docBySyncId(a.syncIdOfDocument(fromA.value))!!.pages.map { b.files.pageDir(it.fileKey) }
        b.sync.updateState { it.copy(cursor = 42) }

        assertThat(b.sync.removeDownloaded()).isEqualTo(4)       // A's document, its two pages, the empty folder
        assertThat(b.docBySyncId(a.syncIdOfDocument(fromA.value))).isNull()
        aDirs.forEach { assertThat(it.exists()).isFalse() }
        assertThat(b.doc(mine).pages).hasSize(1)
        assertThat(b.rows("SELECT name FROM folders").map { it[0] }).containsExactly("From A")   // still holds B's scan
        assertThat(b.sync.counts().tombstones).isEqualTo(0)
        assertThat(b.sync.state().cursor).isEqualTo(0)
        assertThat(empty.value).isGreaterThan(shared.value)

        // Signing in again restores them.
        feed.pull(b)
        assertThat(b.docBySyncId(a.syncIdOfDocument(fromA.value))!!.pages).hasSize(2)
        assertThat(b.rows("SELECT COUNT(*) FROM folders").single()[0]).isEqualTo(2L)
    }

    @Test
    fun heldDeletesWaitForTheQuestion() = runTest {
        val keep = a.create("Keep", pages = 1)
        val drop = a.create("Drop", pages = 1)
        feed.push(a)
        a.sync.detach(DetachReason.SIGN_OUT, a.sync.tick())
        assertThat(a.sync.state().detachReason).isEqualTo(DetachReason.SIGN_OUT)
        assertThat(a.sync.state().accountBound).isFalse()
        a.documents.deleteForever(listOf(keep, drop))
        assertThat(a.sync.heldTombstones().count { it.key.kind == RecordKind.DOCUMENT }).isEqualTo(2)
        assertThat(a.sync.unpushedTombstones(10)).isEmpty()

        // [Keep in backup]: the deletes are dropped and the documents come back from the server.
        a.sync.releaseHeld(deleteFromBackup = false)
        assertThat(a.sync.heldTombstones()).isEmpty()
        a.sync.updateState { it.copy(cursor = 0) }
        feed.pull(a)
        assertThat(a.documents.observeLibrary(null, SortOrder.TITLE_ASC).first().documents.map { it.title }).containsExactly("Drop", "Keep")

        // [Delete from backup]: they push.
        a.documents.deleteForever(a.documents.observeLibrary(null, SortOrder.TITLE_ASC).first().documents.map { it.id })
        a.sync.releaseHeld(deleteFromBackup = true)
        assertThat(a.sync.unpushedTombstones(10).count { it.key.kind == RecordKind.DOCUMENT }).isEqualTo(2)
    }

    @Test
    fun theStartupPurgeMarksWhatTheBackupHoldsOnABoundPhone() = runTest {
        val mineTrashed = a.create("A trashed it", pages = 1)
        val theirs = a.create("B trashed it", pages = 1)
        feed.push(a)
        feed.pull(b)
        a.documents.trash(listOf(mineTrashed))
        b.documents.trash(listOf(b.docBySyncId(a.syncIdOfDocument(theirs.value))!!.id))
        feed.push(a)
        feed.push(b)
        feed.pull(a)
        val local = a.create("Never synced", pages = 1)
        a.documents.trash(listOf(local))           // not pushed yet: baseSeq 0
        val localId = a.syncIdOfDocument(local.value)

        // Unsynced trash goes at once; this phone's own trash is marked; another phone's waits 30 more days.
        a.clock.advance(Duration.ofDays(40))
        assertThat(a.documents.purgeTrash(a.clock.now.minus(Duration.ofDays(30)))).isEqualTo(1)
        assertThat(a.docBySyncId(localId)).isNull()
        assertThat(a.bookkeeping(listOf(localId))).isEmpty()
        val mineId = a.syncIdOfDocument(mineTrashed.value)
        assertThat(a.sync.purgeCandidates(10).map { it.syncId to it.ownTrash }).containsExactly(mineId to true)

        a.clock.advance(Duration.ofDays(30))
        a.documents.purgeTrash(a.clock.now.minus(Duration.ofDays(30)))
        val theirsId = a.syncIdOfDocument(theirs.value)
        assertThat(a.sync.purgeCandidates(10).map { it.syncId to it.ownTrash }).containsExactly(mineId to true, theirsId to false)

        // The push transaction agreed for one: deleted here through the normal path, its own tombstone already pushed.
        val pageId = a.syncIdOfPage(a.doc(mineTrashed).pages.single().id.value)
        val dir = a.files.pageDir(a.doc(mineTrashed).pages.single().fileKey)
        a.sync.markPushed(listOf(PushAck.Purged(mineId, 77), PushAck.PurgeCancelled(theirsId)))
        assertThat(a.docBySyncId(mineId)).isNull()
        assertThat(dir.exists()).isFalse()
        assertThat(a.rows("SELECT entity, pushed, baseSeq FROM sync_tombstone WHERE syncId = ?", mineId).single()).containsExactly("d", 1L, 77L).inOrder()
        assertThat(a.sync.unpushedTombstones(10).map { it.key }).containsExactly(RecordKey(RecordKind.PAGE, pageId))
        assertThat(a.sync.purgeCandidates(10)).isEmpty()
        assertThat(a.docBySyncId(theirsId)).isNotNull()
    }

    @Test
    fun theStartupPurgeDeletesAtOnceOnAnUnboundPhone() = runTest {
        val id = a.create(pages = 1)
        a.documents.trash(listOf(id))
        feed.push(a)
        val syncId = a.syncIdOfDocument(id.value)
        a.sync.detach(DetachReason.SIGN_OUT, a.sync.tick())
        a.clock.advance(Duration.ofDays(40))
        assertThat(a.documents.purgeTrash(a.clock.now.minus(Duration.ofDays(30)))).isEqualTo(1)
        assertThat(a.docBySyncId(syncId)).isNull()
        assertThat(a.sync.purgeCandidates(10)).isEmpty()
        assertThat(a.sync.heldTombstones().map { it.key }).contains(RecordKey(RecordKind.DOCUMENT, syncId))
    }

    @Test
    fun pushBookkeepingFollowsTheAcks() = runTest {
        val id = a.create(pages = 1)
        val dirty = a.sync.dirtyRecords(10)
        assertThat(dirty.map { it.key.kind }).containsExactly(RecordKind.DOCUMENT, RecordKind.PAGE).inOrder()
        a.sync.markSent(dirty.map { it.key })
        assertThat(a.rows("SELECT COUNT(*) FROM sync_row WHERE sentAt IS NULL").single()[0]).isEqualTo(0L)
        // Changed after the read: still dirty after the ack.
        a.documents.rename(id, "Changed during the push")
        a.sync.markPushed(dirty.mapIndexed { i, r -> PushAck.Record(r.key, i + 1L, r.localVer) })
        assertThat(a.sync.dirtyRecords(10).map { it.key.kind }).containsExactly(RecordKind.DOCUMENT)
        assertThat(a.sync.localRecordIndex().values.map { it.baseSeq }).containsExactly(1L, 2L)
        // A tombstone of a row that was only sent: written nothing → dropped.
        a.documents.deleteForever(listOf(id))
        val dead = a.sync.unpushedTombstones(10)
        assertThat(dead).hasSize(2)
        a.sync.markPushed(dead.map { PushAck.Tombstone(it.key, null) })
        assertThat(a.sync.counts().tombstones).isEqualTo(0)
        assertThat(a.sync.localRecordIndex()).isEmpty()
    }

    @Test
    fun blobStateAndNotBackedUp() = runTest {
        val id = a.create(pages = 2)
        val keys = a.doc(id).pages.map { it.fileKey }
        assertThat(a.sync.observeNotBackedUp().first()).containsExactly(id)
        val work = a.sync.blobsToUpload(10)
        assertThat(work.map { it.fileKey }).containsExactlyElementsIn(keys)
        assertThat(work.first().source.isFile).isTrue()
        a.sync.setBlobState(keys[0], BlobState.UPLOADING, sessionUri = "session", encSize = 100, md5 = "md5")
        a.sync.setBlobState(keys[0], BlobState.LOCAL)      // re-encrypting: never resume the old session
        assertThat(a.rows("SELECT sessionUri, encSize, md5 FROM sync_blob WHERE fileKey = ?", keys[0]).single()).containsExactly(null, null, null)
        keys.forEach { a.sync.setBlobState(it, BlobState.UPLOADED) }
        assertThat(a.sync.blobsToUpload(10)).isEmpty()
        assertThat(a.sync.observeNotBackedUp().first()).isEmpty()
        a.sync.updateState { it.copy(backupOn = false) }
        a.documents.addPages(id, listOf(a.staged()))
        assertThat(a.sync.observeNotBackedUp().first()).isEmpty()     // only while backup is on
        a.sync.recordEvent("test", "x")
        assertThat(a.sync.counts().blobs).containsExactly(BlobState.UPLOADED, 2)
        assertThat(a.sync.counts().events).isEqualTo(1)
    }

    @Test
    fun aRetakeOfAReceivedPageUploadsOnlyTheNewSource() = runTest {
        val id = a.create(pages = 1)
        feed.push(a)
        feed.pull(b)
        val page = b.docBySyncId(a.syncIdOfDocument(id.value))!!.pages.single()
        assertThat(b.sync.blobsToUpload(10)).isEmpty()
        b.documents.replacePage(page.id, b.staged())
        val fresh = b.doc(page.documentId).pages.single().fileKey
        assertThat(b.sync.blobsToUpload(10).map { it.fileKey }).containsExactly(fresh)
        assertThat(b.sync.blobsToDownload(10)).isEmpty()
        assertThat(b.rows("SELECT fileKey FROM sync_blob").map { it[0] }).doesNotContain(page.fileKey)
    }

    @Test
    fun anUnreadableWaitingRecordNeverBlocksApply() = runTest {
        b.exec("INSERT INTO sync_pending(rid, kind, seq, waitsFor, payload, receivedAt) VALUES ('x', 'd', 1, 'page:y', X'00', 0)")
        a.create(pages = 1)
        feed.push(a)
        assertThat(feed.pull(b).applied).isEqualTo(2)
        assertThat(b.sync.counts().pending).isEqualTo(0)
        assertThat(b.rows("SELECT kind, code FROM sync_event").single()).containsExactly("pending_unreadable", "d").inOrder()
    }

    @Test
    fun detachStoresTheReasonAndResetsForABackupResetElsewhere() = runTest {
        a.create(pages = 1)
        feed.push(a)
        a.sync.updateState {
            it.copy(boundUid = "uid", boundBackupId = "1".repeat(32), cursor = 5, restoredAt = 1000, restoreAllowance = 2000, blobOkSeen = true)
        }
        val at = a.sync.tick()
        a.sync.detach(DetachReason.BACKUP_RESET, at)
        val state = a.sync.state()
        assertForgetsTheOldBackup(state)
        assertThat(state.backupOn).isFalse()
        assertThat(state.mode).isEqualTo(SyncMode.OFF)
        assertThat(state.detachReason).isEqualTo(DetachReason.BACKUP_RESET)
        assertThat(state.detachedAt).isEqualTo(at)
        assertThat(state.boundBackupId).isNull()
        assertThat(state.cursor).isEqualTo(0)
        assertThat(state.boundUid).isEqualTo("uid")
        assertThat(a.sync.counts().dirty).isEqualTo(a.sync.counts().rows)

        a.sync.detach(DetachReason.TRANSFER, a.sync.tick())
        assertThat(a.sync.state().deviceId).isNull()
        assertThat(a.rows("SELECT dev FROM sync_ctx").single()[0]).isEqualTo("")
    }
}
