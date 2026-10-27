package heycam.core.data.db

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.coroutines.CoroutineContext

/**
 * heycam.db on the bundled SQLite (the platform SQLite has no FTS5). Schema JSON lives in core/data/schemas;
 * every version change needs a Migration and a migration test.
 */
@Database(
    entities = [
        FolderEntity::class, DocumentEntity::class, PageEntity::class, PageTextEntity::class, PageTextFts::class,
        SyncCtxEntity::class, SyncStateEntity::class, SyncRowEntity::class, SyncFieldEntity::class,
        SyncTombstoneEntity::class, SyncPurgeEntity::class, SyncBlobEntity::class, SyncPendingEntity::class,
        SyncEventEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
internal abstract class HeycamDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun documentDao(): DocumentDao
    abstract fun pageDao(): PageDao
    abstract fun pageTextDao(): PageTextDao
    abstract fun syncDao(): SyncDao

    companion object {
        const val NAME = "heycam.db"

        fun build(context: Context, queryContext: CoroutineContext): HeycamDatabase =
            Room.databaseBuilder<HeycamDatabase>(context, context.getDatabasePath(NAME).absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(queryContext)
                .withSync()
                .build()
    }
}

/**
 * Migrations plus the sync rows and triggers that Room does not manage. Every builder of [HeycamDatabase] (the app,
 * tests, device tests) goes through this, so change capture is in place whichever way the database was opened.
 */
internal fun RoomDatabase.Builder<HeycamDatabase>.withSync(): RoomDatabase.Builder<HeycamDatabase> =
    addMigrations(MIGRATION_1_2).addCallback(SyncCallback)

/**
 * A new database gets the single sync_ctx and sync_state rows. Every open installs the current triggers: a future
 * migration that rebuilds a synced table drops that table's triggers, a later build may change one, and change capture
 * must never stop or run an old body silently.
 */
internal object SyncCallback : RoomDatabase.Callback() {
    override suspend fun onCreate(connection: SQLiteConnection) {
        insertSingletons(connection)
        SyncTriggers.create(connection)
    }

    override suspend fun onOpen(connection: SQLiteConnection) {
        insertSingletons(connection)
        SyncTriggers.create(connection)
    }

    /** Outside any trigger, so a plain OR IGNORE is safe here. */
    fun insertSingletons(connection: SQLiteConnection) {
        connection.execSQL("INSERT OR IGNORE INTO sync_ctx(id) VALUES (1)")
        connection.execSQL("INSERT OR IGNORE INTO sync_state(id) VALUES (1)")
    }
}
