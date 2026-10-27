package heycam.core.data

import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.truth.Truth.assertThat
import heycam.core.data.db.HeycamDatabase
import heycam.core.data.db.withSync
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Schema v2 as committed in core/data/schemas matches the compiled database, and the bundled SQLite really provides
 * FTS5 with the trigram tokenizer, Room's FTS triggers and the sync capture triggers. A schema change without a new
 * exported version (and a Migration plus its test) fails here.
 */
@RunWith(RobolectricTestRunner::class)
class SchemaTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var rig: DataTestRig

    @Before fun setUp() { rig = DataTestRig(temp.root) }
    @After fun tearDown() = rig.close()

    @Test
    fun exportedSchemaMatchesTheCompiledDatabase() = runTest {
        val exported = File("schemas/heycam.core.data.db.HeycamDatabase/2.json")
        assertThat(exported.isFile).isTrue()
        val database = Json.parseToJsonElement(exported.readText()).jsonObject.getValue("database").jsonObject
        assertThat(database.getValue("version").jsonPrimitive.int).isEqualTo(2)
        val hash = database.getValue("identityHash").jsonPrimitive.content
        assertThat(rig.rows("SELECT identity_hash FROM room_master_table").map { it[0] }).containsExactly(hash)
    }

    @Test
    fun fullTextIndexUsesTrigrams() = runTest {
        val sql = rig.rows("SELECT sql FROM sqlite_master WHERE name = 'page_text_fts'").single()[0] as String
        assertThat(sql).contains("USING FTS5")
        assertThat(sql).contains("tokenize=`trigram`")
        assertThat(sql).contains("content=`page_text`")
        assertThat(rig.rows("PRAGMA foreign_keys").single()).containsExactly(1L)
    }

    @Test
    fun aNewDatabaseHasTheFullTriggerSetAndTheSyncRows() = runTest {
        assertThat(triggers(rig.db)).containsExactlyElementsIn(ALL_TRIGGERS)
        assertThat(rig.rows("SELECT id, applying, dev, wallOffset FROM sync_ctx")).containsExactly(listOf(1L, 0L, "", 0L))
        assertThat(rig.rows("SELECT id, backupOn, mode, cursor FROM sync_state")).containsExactly(listOf(1L, 0L, "OFF", 0L))
    }

    /**
     * A future migration that rebuilds a synced table drops its triggers, and a database already at v2 may hold a body
     * or a trigger an older build made. The next open installs exactly the current set.
     */
    @Test
    fun theNextOpenInstallsExactlyTheCurrentTriggers() = runTest {
        val path = File(temp.root, "reopen.db").path
        fun open() = Room.databaseBuilder<HeycamDatabase>(rig.context, path)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .withSync()
            .build()
        val first = open()
        assertThat(triggers(first)).containsExactlyElementsIn(ALL_TRIGGERS)
        val current = bodies(first)
        first.useWriterConnection { connection ->
            listOf(
                "DROP TRIGGER sync_pages_au",
                "DROP TRIGGER sync_documents_bd",
                "DROP TRIGGER sync_page_text_au",
                "CREATE TRIGGER sync_page_text_au AFTER UPDATE OF text ON page_text BEGIN SELECT 1; END",
                "CREATE TRIGGER sync_retired AFTER UPDATE ON folders BEGIN SELECT 1; END",
            ).forEach { sql -> connection.usePrepared(sql) { it.step() } }
        }
        assertThat(triggers(first)).containsNoneOf("sync_pages_au", "sync_documents_bd")
        assertThat(bodies(first)).isNotEqualTo(current)
        first.close()
        val second = open()
        assertThat(triggers(second)).containsExactlyElementsIn(ALL_TRIGGERS)
        assertThat(bodies(second)).isEqualTo(current)
        second.close()
    }

    private suspend fun triggers(db: HeycamDatabase): List<String> =
        db.rows("SELECT name FROM sqlite_master WHERE type = 'trigger'").map { it[0] as String }

    private suspend fun bodies(db: HeycamDatabase): Map<String, String> =
        db.rows("SELECT name, sql FROM sqlite_master WHERE type = 'trigger'").associate { it[0] as String to it[1] as String }
}
