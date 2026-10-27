package heycam.core.data

import androidx.room3.Room
import androidx.room3.testing.MigrationTestHelper
import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import heycam.core.common.Clock
import heycam.core.common.DispatcherProvider
import heycam.core.common.HeycamLog
import heycam.core.data.db.HeycamDatabase
import heycam.core.data.db.MIGRATION_1_2
import heycam.core.data.db.SyncTriggers
import heycam.core.data.db.withSync
import heycam.core.model.SearchHit
import heycam.core.model.SearchQuery
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Account-sync design §5.3 / §11.3: schema v1 → v2 on the device's own bundled SQLite (the JVM tests use the host
 * build of the same library). Room validates the result; the triggers, syncIds, backfill and FTS index work there.
 */
@RunWith(AndroidJUnit4::class)
class MigrationDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dbFile: File = context.getDatabasePath("migration-device-test.db")
    private val root = File(context.cacheDir, "migration-device-test")

    @get:Rule val helper = MigrationTestHelper(instrumentation, dbFile, BundledSQLiteDriver(), HeycamDatabase::class)

    @Before fun clean() {
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        root.deleteRecursively()
    }

    @After fun tearDown() {
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        root.deleteRecursively()
    }

    @Test
    fun migratesV1OnTheDevicesSqlite() = runBlocking<Unit> {
        helper.createDatabase(1).use { v1 ->
            listOf(
                "INSERT INTO folders(id, name, parentId, createdAt) VALUES (1, 'बिल', NULL, 1000)",
                "INSERT INTO documents(id, title, folderId, createdAt, updatedAt, pinned, trashedAt, scriptOverride) " +
                    "VALUES (1, 'Lease', 1, 2000, 2500, 0, NULL, NULL)",
                "INSERT INTO pages(id, documentId, pageIndex, fileKey, sourceFile, sourceW, sourceH, sourceBytes, origin, rotation, " +
                    "filter, cropJson, brightness, contrast, editsVersion, renderVersion, renderFile, renderW, renderH, renderBytes, " +
                    "thumbFile, textStatus, textScript) VALUES (1, 1, 0, '00000000-1111-4222-8333-444455556666', 'source.jpg', " +
                    "10, 10, 16, 'SCANNER', 0, 'AUTO', NULL, 0, 0, 0, NULL, NULL, 0, 0, 0, NULL, 'DONE', 'DEVANAGARI')",
                "INSERT INTO page_text(pageId, documentId, script, text, linesJson, imageW, imageH, editsVersion, engine, recognizedAt) " +
                    "VALUES (1, 1, 'DEVANAGARI', 'नमस्ते, यह एक परीक्षण दस्तावेज़ है', '[]', 10, 10, 0, 'edited', 3000)",
            ).forEach(v1::execSQL)
        }
        helper.runMigrationsAndValidate(2, listOf(MIGRATION_1_2)).use { v2 ->
            assertThat(v2.texts("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_%'"))
                .containsExactlyElementsIn(SyncTriggers.names)
            assertThat(v2.texts("SELECT syncId FROM pages").single()).matches("[0-9a-f]{32}")
            assertThat(v2.texts("SELECT entity FROM sync_row ORDER BY entity")).containsExactly("d", "f", "p", "t").inOrder()
            assertThat(v2.texts("SELECT CAST(textEditedAt AS TEXT) FROM page_text")).containsExactly("3000")
        }

        // The app's builder opens the migrated file; the triggers capture a new edit and search still finds the text.
        val db = Room.databaseBuilder<HeycamDatabase>(context, dbFile.path)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .withSync()
            .build()
        try {
            val dirs = StorageDirs(File(root, "files"), File(root, "cache"))
            val lock = StorageLock()
            val clock = Clock { Instant.now() }
            val files = DiskFileStore(dirs, db, lock, clock, dispatchers, log)
            val repo = RoomDocumentRepository(db, files, lock, clock, dispatchers, log)
            repo.rename(heycam.core.model.DocumentId(1), "Lease 2026")
            val stamped = db.useReaderConnection { connection ->
                connection.usePrepared("SELECT field FROM sync_field WHERE entity = 'd'") { buildList { while (it.step()) add(it.getText(0)) } }
            }
            assertThat(stamped).containsExactly("title", "updatedAt")
            val hits = repo.search(SearchQuery("परीक्षण")).filterIsInstance<SearchHit.TextHit>()
            assertThat(hits.map { it.document.id.value }).containsExactly(1L)
        } finally {
            db.close()
        }
    }

    private fun SQLiteConnection.texts(sql: String): List<String> =
        prepare(sql).use { statement -> buildList { while (statement.step()) add(statement.getText(0)) } }

    private val dispatchers = object : DispatcherProvider {
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val main: CoroutineDispatcher = Dispatchers.Main
    }

    private val log = object : HeycamLog {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) = Unit
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }
}
