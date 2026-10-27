package heycam.core.data

import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteException
import com.google.common.truth.Truth.assertThat
import heycam.core.data.db.SyncRowEntity
import heycam.core.model.BoxPx
import heycam.core.model.DocumentId
import heycam.core.model.ImageInfo
import heycam.core.model.OcrScript
import heycam.core.model.Page
import heycam.core.model.PageFilter
import heycam.core.model.PageText
import heycam.core.model.Rotation
import heycam.core.model.TextLine
import heycam.core.model.TextStatus
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The capture triggers (account-sync design §5.3), driven through the real repository paths: what each local write
 * stamps and dirties, what deletes leave behind, and the SQLite details the trigger bodies rely on.
 */
@RunWith(RobolectricTestRunner::class)
class SyncTriggersTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var rig: DataTestRig
    private val repo get() = rig.documents
    private val feed = TestFeed()

    @Before fun setUp() { rig = DataTestRig(temp.root) }
    @After fun tearDown() = rig.close()

    private suspend fun create(pages: Int = 2): DocumentId = repo.createDocument("Scan", null, List(pages) { rig.staged() })

    private suspend fun pages(id: DocumentId): List<Page> = requireNotNull(repo.observeDocument(id).first()).pages

    private suspend fun ocr(page: Page, text: String = "Invoice 42") = repo.saveText(
        PageText(page.id, OcrScript.LATIN, text, listOf(TextLine(text, BoxPx(0f, 0f, 1f, 1f))), 100, 150, page.editsVersion, "mlkit", Instant.now()),
    )

    private suspend fun render(page: Page) {
        val dir = rig.files.pageDir(page.fileKey)
        val out = File(dir, "render-${page.editsVersion}.jpg").apply { writeBytes(ByteArray(10)) }
        val thumb = File(dir, "thumb-${page.editsVersion}.jpg").apply { writeBytes(ByteArray(5)) }
        assertThat(repo.saveRender(page.id, page.editsVersion, ImageInfo(out.path, 90, 140, 10, "image/jpeg"), thumb.path)).isTrue()
    }

    private suspend fun doc(id: DocumentId) = rig.syncIdOfDocument(id.value)
    private suspend fun page(p: Page) = rig.syncIdOfPage(p.id.value)

    @Test
    fun newRowsGetASyncRowWithTheirCreationClock() = runTest {
        val folder = rig.folders.create("Bills", null)
        val id = repo.createDocument("Scan", folder, List(2) { rig.staged() })
        val rows = rig.rows("SELECT entity, localId, createdDev, localVer > pushedVer FROM sync_row ORDER BY entity, localId")
        assertThat(rows.map { it[0] }).containsExactly("d", "f", "p", "p").inOrder()
        assertThat(rows.all { it[2] == "" && it[3] == 1L }).isTrue()       // no device id yet; everything to push
        // A new page changes its document's order; pages and folders have no stamped fields yet.
        assertThat(rig.fieldNames("d", doc(id))).containsExactly("pageOrder")
        pages(id).forEach { assertThat(rig.fieldNames("p", page(it))).isEmpty() }
        assertThat(SyncIds.isSyncId(doc(id))).isTrue()
    }

    @Test
    fun rendersOcrAndTextStatusDirtyNothingButTheTextRecord() = runTest {
        rig.backupOn("aaaa")
        val id = create()
        val first = pages(id).first()
        feed.push(rig)
        val before = rig.syncRows()
        render(first)
        repo.setTextStatus(first.id, first.editsVersion, TextStatus.FAILED)
        repo.markTextPending(id)
        assertThat(rig.syncRows()).isEqualTo(before)

        // The first OCR result is a new text record; nothing on the page or document changes.
        assertThat(ocr(pages(id).first())).isTrue()
        assertThat(rig.syncRows().filter { it[0] != "t" }).isEqualTo(before)
        val text = rig.field("t", page(first), "text")
        assertThat(text).isNotNull()
        val ver = rig.localVer("t", page(first))

        // An identical re-run (only recognizedAt differs) dirties nothing.
        rig.clock.advance(Duration.ofMinutes(5))
        assertThat(ocr(pages(id).first())).isTrue()
        assertThat(rig.localVer("t", page(first))).isEqualTo(ver)
        assertThat(rig.field("t", page(first), "text")).isEqualTo(text)
        assertThat(rig.fieldNames("p", page(first))).isEmpty()
    }

    /** OCR saved for newer edits (a turn) is text for the page's new basis, even when it reads the same. */
    @Test
    fun aReReadForNewerEditsStampsTheTextEvenWhenItReadsTheSame() = runTest {
        rig.backupOn("aaaa")
        val id = create(pages = 1)
        ocr(pages(id).single())
        feed.push(rig)
        val syncId = page(pages(id).single())
        val ver = rig.localVer("t", syncId)!!
        repo.updateEdits(listOf(pages(id).single().id)) { it.copy(rotation = Rotation.R90) }
        assertThat(rig.localVer("t", syncId)).isEqualTo(ver)          // the turn itself leaves the text alone
        assertThat(ocr(pages(id).single())).isTrue()                   // the same text, for the new editsVersion
        assertThat(rig.localVer("t", syncId)).isEqualTo(ver + 1)
        assertThat(rig.field("t", syncId, "text")!!).isGreaterThan(rig.field("p", syncId, "geometry")!!)
    }

    @Test
    fun aLookEditStampsOnlyLookAndAGeometryEditOnlyGeometry() = runTest {
        rig.backupOn("aaaa")
        val id = create()
        val first = pages(id).first()
        feed.push(rig)
        val ver = rig.localVer("p", page(first))!!
        rig.clock.advance(Duration.ofMinutes(1))
        repo.updateEdits(listOf(first.id)) { it.copy(filter = PageFilter.GRAYSCALE) }
        assertThat(rig.fieldNames("p", page(first))).containsExactly("look")
        assertThat(rig.localVer("p", page(first))).isEqualTo(ver + 1)
        repo.updateEdits(listOf(first.id)) { it.copy(rotation = Rotation.R90) }
        assertThat(rig.fieldNames("p", page(first))).containsExactly("look", "geometry")
        assertThat(rig.field("p", page(first), "geometry")!!).isGreaterThan(rig.field("p", page(first), "look")!!)
        // The other page and the page order are untouched; the document only records its new updatedAt.
        assertThat(rig.fieldNames("p", page(pages(id)[1]))).isEmpty()
        assertThat(rig.fieldNames("d", doc(id))).containsExactly("pageOrder", "updatedAt")
    }

    @Test
    fun aReorderStampsThePageOrderOnceAndNoPage() = runTest {
        rig.backupOn("aaaa")
        val id = create(pages = 3)
        feed.push(rig)
        val pageVers = pages(id).map { rig.localVer("p", page(it)) }
        val orderBefore = rig.field("d", doc(id), "pageOrder")!!
        repo.movePage(id, 0, 2)                        // parkIndices + three setIndex calls
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_field WHERE entity = 'd' AND field = 'pageOrder'").single()[0]).isEqualTo(1L)
        assertThat(rig.field("d", doc(id), "pageOrder")!!).isGreaterThan(orderBefore)
        assertThat(pages(id).map { rig.localVer("p", page(it)) }.toSet()).isEqualTo(pageVers.toSet())
        pages(id).forEach { assertThat(rig.fieldNames("p", page(it))).isEmpty() }
    }

    /** A signed-out user who never synced accumulates nothing for what they delete. */
    @Test
    fun deletesOfRowsNeverSyncedLeaveNoBookkeeping() = runTest {
        val folder = rig.folders.create("Old", null)
        val a = repo.createDocument("A", folder, List(3) { rig.staged() })
        val b = create()
        val c = create()
        ocr(pages(a).first())
        val ids = buildList {
            add(rig.rows("SELECT syncId FROM folders").single()[0] as String)
            listOf(a, b, c).forEach { d -> add(doc(d)); pages(d).forEach { add(page(it)) } }
        }
        repo.replacePage(pages(a).first().id, rig.staged())
        repo.deletePages(listOf(pages(a)[1].id))
        repo.deleteForever(listOf(a))
        repo.trash(listOf(b))
        rig.clock.advance(Duration.ofDays(40))
        assertThat(repo.purgeTrash(rig.clock.now.minus(Duration.ofDays(30)))).isEqualTo(1)
        rig.folders.delete(folder, null)
        val kept = (listOf(doc(c)) + pages(c).map { page(it) }).toSet()
        assertThat(rig.bookkeeping(ids.filter { it !in kept })).isEmpty()
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_tombstone").single()[0]).isEqualTo(0L)
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_field WHERE entity <> 'd'").single()[0]).isEqualTo(0L)
    }

    @Test
    fun deletesOfSyncedRowsLeaveTombstonesAndNothingElse() = runTest {
        rig.backupOn("aaaa")
        val id = create(pages = 3)
        val all = pages(id)
        ocr(all[0])
        feed.push(rig)
        val docId = doc(id)
        val (p0, p1, p2) = all.map { page(it) }
        val orderBefore = rig.field("d", docId, "pageOrder")!!
        val docVer = rig.localVer("d", docId)!!

        repo.deletePages(listOf(all[2].id))
        assertThat(rig.tombstoneKeys()).containsExactly("p:$p2:0")
        assertThat(rig.bookkeeping(listOf(p2))).containsExactly("$p2 tombstone p")
        assertThat(rig.field("d", docId, "pageOrder")!!).isGreaterThan(orderBefore)
        assertThat(rig.localVer("d", docId)).isGreaterThan(docVer)

        repo.deleteForever(listOf(id))
        assertThat(rig.tombstoneKeys()).containsExactly("d:$docId:0", "p:$p0:0", "p:$p1:0", "p:$p2:0", "t:$p0:0")
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_row").single()[0]).isEqualTo(0L)
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_field").single()[0]).isEqualTo(0L)
    }

    @Test
    fun deletesMadeWhileBackupIsOffAreHeld() = runTest {
        rig.backupOn("aaaa")
        val id = create(pages = 1)
        feed.push(rig)
        val docId = doc(id)
        val pageId = page(pages(id).single())
        rig.sync.detach(DetachReason.BACKUP_OFF, rig.sync.tick())
        repo.deleteForever(listOf(id))
        assertThat(rig.tombstoneKeys()).containsExactly("d:$docId:1", "p:$pageId:1")
        assertThat(rig.sync.unpushedTombstones(10)).isEmpty()
        assertThat(rig.sync.heldTombstones().map { it.key }).containsExactly(
            RecordKey(RecordKind.DOCUMENT, docId), RecordKey(RecordKind.PAGE, pageId),
        )
    }

    @Test
    fun foreignKeyCascadeLeavesPageAndTextTombstones() = runTest {
        rig.backupOn("aaaa")
        val id = create()
        val all = pages(id)
        ocr(all[1])
        feed.push(rig)
        val docId = doc(id)
        val (p0, p1) = all.map { page(it) }
        rig.exec("DELETE FROM documents WHERE id = ?", id.value)      // no explicit page or text delete first
        assertThat(rig.rows("SELECT COUNT(*) FROM pages").single()[0]).isEqualTo(0L)
        assertThat(rig.rows("SELECT COUNT(*) FROM page_text").single()[0]).isEqualTo(0L)
        assertThat(rig.tombstoneKeys()).containsExactly("d:$docId:0", "p:$p0:0", "p:$p1:0", "t:$p1:0")
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_row").single()[0]).isEqualTo(0L)
        assertThat(rig.rows("SELECT COUNT(*) FROM sync_field").single()[0]).isEqualTo(0L)
    }

    /** Settles a design question (§5.3): foreign-key cascades do fire the child tables' delete triggers. */
    @Test
    fun foreignKeyCascadesFireChildTriggers() = runTest {
        val id = create(pages = 2)
        ocr(pages(id).first())
        rig.exec(
            "CREATE TEMP TRIGGER probe_pages AFTER DELETE ON pages BEGIN " +
                "INSERT INTO sync_event(at, kind, code) VALUES (0, 'probe', 'page'); END",
        )
        rig.exec(
            "CREATE TEMP TRIGGER probe_text AFTER DELETE ON page_text BEGIN " +
                "INSERT INTO sync_event(at, kind, code) VALUES (0, 'probe', 'text'); END",
        )
        rig.exec("DELETE FROM documents WHERE id = ?", id.value)
        assertThat(rig.rows("SELECT code FROM sync_event WHERE kind = 'probe' ORDER BY code").map { it[0] })
            .containsExactly("page", "page", "text").inOrder()
    }

    @Test
    fun aRetakeKeepsTheRecordAndPushesTheTextAsCleared() = runTest {
        rig.backupOn("aaaa")
        val id = create(pages = 1)
        val old = pages(id).single()
        ocr(old)
        feed.push(rig)
        val syncId = page(old)
        repo.replacePage(old.id, rig.staged())
        val retaken = pages(id).single()
        assertThat(page(retaken)).isEqualTo(syncId)
        assertThat(retaken.fileKey).isNotEqualTo(old.fileKey)
        assertThat(rig.fieldNames("p", syncId)).containsExactly("source")
        val dirty = rig.sync.dirtyRecords(10).associateBy { it.key }
        assertThat((dirty.getValue(RecordKey(RecordKind.PAGE, syncId)).body as PageBody).source.value.bid).isEqualTo(retaken.fileKey)
        val text = dirty.getValue(RecordKey(RecordKind.TEXT, syncId)).body as TextBody
        assertThat(text.content).isNull()
        assertThat(text.basis).isEqualTo(rig.field("p", syncId, "source"))
    }

    @Test
    fun aRetakeOfAPageNeverSyncedForgetsItsText() = runTest {
        val id = create(pages = 1)
        ocr(pages(id).single())
        assertThat(rig.localVer("t", page(pages(id).single()))).isNotNull()
        repo.replacePage(pages(id).single().id, rig.staged())
        assertThat(rig.bookkeeping(listOf(page(pages(id).single()))).filter { " t" in it || "field t" in it }).isEmpty()
    }

    @Test
    fun applyingSuppressesAllCapture() = runTest {
        rig.db.syncDao().setApplying(true)
        val folder = rig.folders.create("F", null)
        val id = repo.createDocument("Scan", folder, List(2) { rig.staged() })
        ocr(pages(id).first())
        repo.rename(id, "Renamed")
        repo.updateEdits(pages(id).map { it.id }) { it.copy(rotation = Rotation.R180) }
        repo.movePage(id, 0, 1)
        repo.deletePages(listOf(pages(id).first().id))
        repo.deleteForever(listOf(id))
        rig.folders.delete(folder, null)
        for (table in listOf("sync_row", "sync_field", "sync_tombstone")) {
            assertThat(rig.rows("SELECT COUNT(*) FROM $table").single()[0]).isEqualTo(0L)
        }
    }

    @Test
    fun theClockIsMonotonicWithinATransactionAndHonoursTheWallOffset() = runTest {
        val day = Duration.ofDays(1).toMillis()
        rig.sync.setWallOffset(-day)
        val start = System.currentTimeMillis()
        val id = create(pages = 1)
        val cr = rig.rows("SELECT createdWall FROM sync_row WHERE entity = 'd'").single()[0] as Long
        assertThat(cr).isAtLeast(start - day - 1000)
        assertThat(cr).isAtMost(System.currentTimeMillis() - day)

        val syncId = doc(id)
        val dao = rig.db.documentDao()
        val syncDao = rig.db.syncDao()
        val clocks = rig.db.withWriteTransaction {
            List(20) { i ->
                dao.rename(id.value, "Title $i", start)
                syncDao.fields("d", syncId).single { it.field == "title" }.let { Hlc(it.wall, it.counter, it.dev) }
            }
        }
        assertThat(clocks).isInStrictOrder()
        assertThat(clocks.last().wall).isAtMost(System.currentTimeMillis() - day)
        rig.sync.setWallOffset(day)                    // a positive offset is never stored
        assertThat(rig.rows("SELECT wallOffset FROM sync_ctx").single()[0]).isEqualTo(0L)
    }

    @Test
    fun changingASyncIdAborts() = runTest {
        val id = create(pages = 1)
        val p = pages(id).single()
        for (table in listOf("folders" to rig.folders.create("F", null).value, "documents" to id.value, "pages" to p.id.value)) {
            val error = assertThrows(SQLiteException::class.java) {
                kotlinx.coroutines.runBlocking { rig.exec("UPDATE ${table.first} SET syncId = 'x' WHERE id = ?", table.second) }
            }
            assertThat(error).hasMessageThat().contains("syncId is immutable")
        }
        rig.exec("UPDATE pages SET syncId = syncId WHERE id = ?", p.id.value)    // writing the same value is fine
    }

    /**
     * Room's @Insert is INSERT OR ABORT, and an `OR` clause inside a trigger would take that policy. The trigger
     * bodies use upsert clauses instead, and their DO NOTHING path must survive a real @Insert and @Upsert.
     */
    @Test
    fun upsertClausesInTriggersSurviveRoomsInsertAndUpsert() = runTest {
        rig.backupOn("aaaa")
        val id = create(pages = 1)
        ocr(pages(id).single())
        feed.push(rig)
        val syncId = page(pages(id).single())
        val textRow = rig.rows("SELECT createdWall, createdCounter, baseSeq FROM sync_row WHERE entity = 't'").single()
        repo.replacePage(pages(id).single().id, rig.staged())
        // @Upsert inserts a fresh page_text row; sync_page_text_ai meets the existing 't' row (DO NOTHING).
        assertThat(ocr(pages(id).single(), "Receipt")).isTrue()
        assertThat(rig.rows("SELECT createdWall, createdCounter, baseSeq FROM sync_row WHERE entity = 't'").single()).isEqualTo(textRow)
        assertThat(rig.sync.dirtyRecords(10).map { it.key }).contains(RecordKey(RecordKind.TEXT, syncId))

        // @Insert of a page whose sync_row is already there (sync_pages_ai meets it: DO NOTHING).
        val taken = SyncIds.new()
        rig.db.syncDao().insertRow(SyncRowEntity("p", taken, 9999, 1, 2, "x"))
        val existing = rig.db.pageDao().get(pages(id).single().id.value)!!
        val newId = rig.db.pageDao().insert(existing.copy(id = 0, pageIndex = 1, fileKey = java.util.UUID.randomUUID().toString(), syncId = taken))
        assertThat(rig.db.pageDao().get(newId)).isNotNull()
        assertThat(rig.rows("SELECT localId, createdWall, createdCounter, createdDev FROM sync_row WHERE syncId = ?", taken).single())
            .containsExactly(9999L, 1L, 2L, "x").inOrder()
    }

    @Test
    fun aCorrectionIsMarkedAsTheUsersAndANewOcrRunClearsTheMark() = runTest {
        val id = create(pages = 1)
        ocr(pages(id).single())
        repo.updateText(pages(id).single().id, "Corrected")
        val row = rig.rows("SELECT engine, textEditedAt FROM page_text").single()
        assertThat(row[0]).isEqualTo("edited")
        assertThat(row[1]).isEqualTo(rig.clock.now.toEpochMilli())
        rig.clock.advance(Duration.ofMinutes(1))
        repo.updateEdits(listOf(pages(id).single().id)) { it.copy(rotation = Rotation.R90) }
        ocr(pages(id).single())
        assertThat(rig.rows("SELECT engine, textEditedAt FROM page_text").single()).containsExactly("mlkit", null).inOrder()
    }
}
