package heycam.core.data

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import heycam.core.data.db.HeycamDatabase
import heycam.core.data.db.MIGRATION_1_2
import heycam.core.model.DocumentId
import heycam.core.model.PageFilter
import heycam.core.model.SearchHit
import heycam.core.model.SearchQuery
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v1 → v2 (account-sync design §5.3) on the bundled SQLite, from a populated v1 database: Room's own validation of
 * the result, the backfill, and what the migrated rows push.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val dbFile: File = instrumentation.targetContext.getDatabasePath("migration-test.db")

    @get:Rule val temp = TemporaryFolder()
    @get:Rule val helper = MigrationTestHelper(instrumentation, dbFile, BundledSQLiteDriver(), HeycamDatabase::class)

    @Before fun clean() {
        dbFile.parentFile?.mkdirs()
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
    }

    @Test
    fun migratesAPopulatedDatabaseAndPassesRoomsValidation() = runTest {
        helper.createDatabase(1).use(::populateV1)
        val v2 = helper.runMigrationsAndValidate(2, listOf(MIGRATION_1_2))
        v2.use { db ->
            // Unique 32-hex syncIds on every row.
            val ids = listOf("folders", "documents", "pages").flatMap { table -> db.rows("SELECT syncId FROM $table").map { it[0] as String } }
            assertThat(ids).hasSize(3 + 3 + 4)
            assertThat(ids.toSet()).hasSize(ids.size)
            assertThat(ids.all(SyncIds::isSyncId)).isTrue()

            // One sync_row per row, with the local clock: createdAt (pages: their document's + index), counter 0, dev ''.
            assertThat(db.rows("SELECT entity, COUNT(*) FROM sync_row GROUP BY entity ORDER BY entity"))
                .containsExactly(listOf("d", 3L), listOf("f", 3L), listOf("p", 4L), listOf("t", 3L)).inOrder()
            assertThat(db.rows("SELECT DISTINCT createdCounter, createdDev, baseSeq, localVer, pushedVer FROM sync_row"))
                .containsExactly(listOf(0L, "", 0L, 1L, 0L))
            assertThat(db.rows("SELECT r.createdWall FROM sync_row r JOIN pages p ON p.syncId = r.syncId WHERE r.entity = 'p' ORDER BY p.id").map { it[0] })
                .containsExactly(T0, T0 + 1, T0 + 100, T0 + 200).inOrder()
            assertThat(db.rows("SELECT r.createdWall FROM sync_row r JOIN folders f ON f.syncId = r.syncId ORDER BY f.id").map { it[0] })
                .containsExactly(T0 - 30, T0 - 20, T0 - 10).inOrder()
            assertThat(db.rows("SELECT localId, createdWall FROM sync_row WHERE entity = 't' ORDER BY localId"))
                .containsExactly(listOf(1L, T0 + 5), listOf(2L, T0 + 6), listOf(3L, T0 + 105)).inOrder()
            assertThat(db.rows("SELECT COUNT(*) FROM sync_field").single()[0]).isEqualTo(0L)

            // Only text the v1 schema knew as typed by the user is marked as theirs.
            assertThat(db.rows("SELECT pageId, textEditedAt FROM page_text ORDER BY pageId"))
                .containsExactly(listOf(1L, null), listOf(2L, null), listOf(3L, T0 + 105)).inOrder()

            assertThat(db.rows("SELECT name FROM sqlite_master WHERE type = 'trigger'").map { it[0] }).containsExactlyElementsIn(ALL_TRIGGERS)
            assertThat(db.rows("SELECT id, applying, dev FROM sync_ctx")).containsExactly(listOf(1L, 0L, ""))
            assertThat(db.rows("SELECT id, backupOn, mode FROM sync_state")).containsExactly(listOf(1L, 0L, "OFF"))
        }
    }

    /** The app's own builder (MIGRATION_1_2 plus the callbacks) opens a v1 file, and search still works. */
    @Test
    fun migratedRowsPushCompletePayloadsAndSearchStillWorks() = runTest {
        helper.createDatabase(1).use(::populateV1)
        val a = DataTestRig(temp.newFolder("a"), dbFile.path)
        try {
            writeSources(a)
            val hits = a.documents.search(SearchQuery("invoice total"))
            assertThat(hits.filterIsInstance<SearchHit.TextHit>().map { it.document.id }).containsExactly(DocumentId(1))
            assertThat(a.documents.search(SearchQuery("by hand")).filterIsInstance<SearchHit.TextHit>()).hasSize(1)

            val dev = "a".repeat(32)
            a.backupOn(dev)
            val records = a.sync.dirtyRecords(100)
            assertThat(records.groupingBy { it.key.kind }.eachCount())
                .containsExactly(RecordKind.FOLDER, 3, RecordKind.DOCUMENT, 3, RecordKind.PAGE, 4, RecordKind.TEXT, 3)
            assertThat(records.map { it.key.kind }).isInOrder(compareBy<RecordKind> { it.ordinal })
            val byId = records.associateBy { it.key }
            fun syncId(table: String, id: Long) = kotlinx.coroutines.runBlocking { a.rows("SELECT syncId FROM $table WHERE id = ?", id).single()[0] as String }

            val folder = byId.getValue(RecordKey(RecordKind.FOLDER, syncId("folders", 3)))
            val cr = Hlc(T0 - 10, 0, dev)
            assertThat(folder.cr).isEqualTo(cr)
            assertThat(folder.body).isEqualTo(FolderBody(Clocked("2026", cr), Clocked(syncId("folders", 2), cr)))

            val doc = byId.getValue(RecordKey(RecordKind.DOCUMENT, syncId("documents", 1)))
            val docCr = Hlc(T0, 0, dev)
            assertThat(doc.body).isEqualTo(
                DocumentBody(
                    title = Clocked("Power bill", docCr), folder = Clocked(syncId("folders", 3), docCr),
                    pinned = Clocked(true, docCr), trashedAt = Clocked(null, docCr), scriptOverride = Clocked(null, docCr),
                    updatedAt = Clocked(T0 + 50, docCr), pageOrder = Clocked(listOf(syncId("pages", 1), syncId("pages", 2)), docCr),
                    createdAt = T0,
                ),
            )
            val trashed = byId.getValue(RecordKey(RecordKind.DOCUMENT, syncId("documents", 3))).body as DocumentBody
            assertThat(trashed.trashedAt.value).isEqualTo(T0 + 300)

            val page = byId.getValue(RecordKey(RecordKind.PAGE, syncId("pages", 2)))
            val pageCr = Hlc(T0 + 1, 0, dev)
            assertThat(page.body).isEqualTo(
                PageBody(
                    doc = Clocked(syncId("documents", 1), pageCr),
                    source = Clocked(PageSource(KEYS[1], "source.jpg", 2480, 3508, 812_345, "SCANNER"), pageCr),
                    geometry = Clocked(PageGeometry(90, CROP), pageCr),
                    look = Clocked(PageLook("AUTO", 0.1f, 1.2f), pageCr),
                ),
            )

            val text = byId.getValue(RecordKey(RecordKind.TEXT, syncId("pages", 1))).body as TextBody
            assertThat(text.basis).isEqualTo(Hlc(T0, 0, dev))              // the page's creation clock
            assertThat(text.clock).isEqualTo(Hlc(T0 + 5, 0, dev))
            assertThat(text.content).isEqualTo(TextContent("LATIN", "Invoice total 42", LINES, 2480, 3508, "mlkit", T0 + 5, null))
            val typed = byId.getValue(RecordKey(RecordKind.TEXT, syncId("pages", 3))).body as TextBody
            assertThat(typed.content!!.editedAt).isEqualTo(T0 + 105)
        } finally {
            a.close()
        }
    }

    /**
     * v1 cannot tell a corrected OCR row from OCR output (setText kept the engine), so it migrates as OCR. Its phone
     * owns its basis, so it is the text every phone gets, and a look-only edit on either phone keeps it (§5.3).
     */
    @Test
    fun aCorrectionMadeInV1IsWhatASecondPhoneRestores() = runTest {
        helper.createDatabase(1).use(::populateV1)
        val a = DataTestRig(temp.newFolder("a"), dbFile.path)
        val b = DataTestRig(temp.newFolder("b"))
        val feed = TestFeed()
        try {
            writeSources(a)
            a.backupOn("a".repeat(32))
            b.backupOn("b".repeat(32))
            assertThat(feed.push(a)).isEqualTo(13)
            feed.pull(b)
            val corrected = a.rows("SELECT syncId FROM pages WHERE id = 2").single()[0] as String
            suspend fun textOn(rig: DataTestRig) =
                rig.rows("SELECT t.text FROM page_text t JOIN pages p ON p.id = t.pageId WHERE p.syncId = ?", corrected).singleOrNull()?.get(0)
            suspend fun pageOn(rig: DataTestRig) =
                rig.rows("SELECT id FROM pages WHERE syncId = ?", corrected).single()[0] as Long
            assertThat(textOn(b)).isEqualTo("Corrected by hand")
            assertThat(b.rows("SELECT COUNT(*) FROM documents").single()[0]).isEqualTo(3L)
            assertThat(b.rows("SELECT COUNT(*) FROM folders").single()[0]).isEqualTo(3L)
            assertThat(b.rows("SELECT trashedAt FROM documents WHERE title = 'Old receipt'").single()[0]).isEqualTo(T0 + 300)

            b.documents.updateEdits(listOf(heycam.core.model.PageId(pageOn(b)))) { it.copy(filter = PageFilter.GRAYSCALE) }
            assertThat(textOn(b)).isEqualTo("Corrected by hand")
            feed.push(b)
            feed.pull(a)
            assertThat(textOn(a)).isEqualTo("Corrected by hand")
            assertThat(a.documents.observeDocument(DocumentId(1)).first()!!.pages[1].edits.filter).isEqualTo(PageFilter.GRAYSCALE)

            a.documents.updateEdits(listOf(heycam.core.model.PageId(pageOn(a)))) { it.copy(filter = PageFilter.BLACK_WHITE) }
            feed.push(a)
            feed.pull(b)
            assertThat(textOn(b)).isEqualTo("Corrected by hand")
            assertThat(textOn(a)).isEqualTo("Corrected by hand")
        } finally {
            a.close()
            b.close()
        }
    }

    private fun writeSources(rig: DataTestRig) = KEYS.forEach { key ->
        File(rig.files.pageDir(key), "source.jpg").apply { parentFile!!.mkdirs(); writeBytes(key.toByteArray()) }
    }

    /**
     * A v1 library: a 3-deep folder tree; documents with pages; OCR text, OCR text corrected through setText (engine
     * unchanged) and typed text; a trashed document. Written with v1's SQL, as v1's Room left it (FTS triggers on).
     */
    private fun populateV1(db: SQLiteConnection) {
        listOf(
            "INSERT INTO folders(id, name, parentId, createdAt) VALUES (1, 'Home', NULL, ${T0 - 30}), " +
                "(2, 'Bills', 1, ${T0 - 20}), (3, '2026', 2, ${T0 - 10})",
            "INSERT INTO documents(id, title, folderId, createdAt, updatedAt, pinned, trashedAt, scriptOverride) VALUES " +
                "(1, 'Power bill', 3, $T0, ${T0 + 50}, 1, NULL, NULL), " +
                "(2, 'Lease', NULL, ${T0 + 100}, ${T0 + 150}, 0, NULL, 'DEVANAGARI'), " +
                "(3, 'Old receipt', 1, ${T0 + 200}, ${T0 + 250}, 0, ${T0 + 300}, NULL)",
            page(1, 1, 0, KEYS[0], rotation = 0, crop = null, "DONE"),
            page(2, 1, 1, KEYS[1], rotation = 90, crop = CROP, "DONE"),
            page(3, 2, 0, KEYS[2], rotation = 0, crop = null, "DONE"),
            page(4, 3, 0, KEYS[3], rotation = 0, crop = null, "PENDING"),
            "INSERT INTO page_text(pageId, documentId, script, text, linesJson, imageW, imageH, editsVersion, engine, recognizedAt) VALUES " +
                "(1, 1, 'LATIN', 'Invoice total 42', '$LINES', 2480, 3508, 0, 'mlkit', ${T0 + 5}), " +
                "(2, 1, 'LATIN', 'Read by OCR', '$LINES', 2480, 3508, 0, 'mlkit', ${T0 + 6}), " +
                "(3, 2, 'LATIN', 'Typed in', '[]', 2480, 3508, 0, 'edited', ${T0 + 105})",
            // v1's updateText on an existing row: text only, engine unchanged.
            "UPDATE page_text SET text = 'Corrected by hand' WHERE pageId = 2",
        ).forEach(db::execSQL)
    }

    private fun page(id: Int, doc: Int, index: Int, key: String, rotation: Int, crop: String?, status: String) =
        "INSERT INTO pages(id, documentId, pageIndex, fileKey, sourceFile, sourceW, sourceH, sourceBytes, origin, rotation, " +
            "filter, cropJson, brightness, contrast, editsVersion, renderVersion, renderFile, renderW, renderH, renderBytes, " +
            "thumbFile, textStatus, textScript) VALUES ($id, $doc, $index, '$key', 'source.jpg', 2480, 3508, 812345, 'SCANNER', " +
            "$rotation, 'AUTO', ${crop?.let { "'$it'" } ?: "NULL"}, 0.1, 1.2, 0, NULL, NULL, 0, 0, 0, NULL, '$status', " +
            "${if (status == "DONE") "'LATIN'" else "NULL"})"

    private companion object {
        const val T0 = 1_760_000_000_000L
        val KEYS = List(4) { "0000000$it-1111-4222-8333-44445555666$it" }
        const val CROP = """{"tlX":0.1,"tlY":0.1,"trX":0.9,"trY":0.1,"brX":0.9,"brY":0.9,"blX":0.1,"blY":0.9}"""
        const val LINES = """[{"t":"Invoice total 42","l":1.0,"tp":2.0,"r":3.0,"b":4.0}]"""
    }
}
