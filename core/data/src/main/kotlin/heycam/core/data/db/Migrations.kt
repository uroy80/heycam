package heycam.core.data.db

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * v1 → v2 (account-sync design §5.3): a syncId on every folder, document and page, textEditedAt on page text, the
 * sync_* tables, a sync_row for every existing row (so everything pushes once backup is turned on) and the capture
 * triggers. No field clocks are backfilled: a field without a sync_field row has its record's creation clock.
 */
internal val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        MIGRATION_1_2_SQL.forEach(connection::execSQL)
        SyncTriggers.create(connection)
    }
}

/** The tables exactly as schemas/…/2.json declares them (Room validates the result after the migration). */
private val SYNC_TABLES = listOf(
    "CREATE TABLE IF NOT EXISTS `sync_ctx` (`id` INTEGER NOT NULL, `applying` INTEGER NOT NULL DEFAULT 0, " +
        "`dev` TEXT NOT NULL DEFAULT '', `hlcWall` INTEGER NOT NULL DEFAULT 0, `hlcCounter` INTEGER NOT NULL DEFAULT 0, " +
        "`wallOffset` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `sync_state` (`id` INTEGER NOT NULL, `accountBound` INTEGER NOT NULL DEFAULT 0, " +
        "`boundUid` TEXT, `deviceId` TEXT, `boundBackupId` TEXT, `pendingBackupId` TEXT, " +
        "`backupOn` INTEGER NOT NULL DEFAULT 0, `useMobileData` INTEGER NOT NULL DEFAULT 0, " +
        "`onlyWhileCharging` INTEGER NOT NULL DEFAULT 0, `mode` TEXT NOT NULL DEFAULT 'OFF', `detachReason` TEXT, " +
        "`detachedWall` INTEGER, `detachedCounter` INTEGER, `detachedDev` TEXT, `purgeRequestedAt` INTEGER, " +
        "`cursor` INTEGER NOT NULL DEFAULT 0, `maxAckedSeq` INTEGER NOT NULL DEFAULT 0, " +
        "`serverEpoch` INTEGER NOT NULL DEFAULT 0, `keyEpoch` INTEGER NOT NULL DEFAULT 0, " +
        "`compactedSeen` INTEGER NOT NULL DEFAULT 0, `lastPassAt` INTEGER, `lastFullReconcileAt` INTEGER, " +
        "`serverTimeAt` INTEGER, `serverTimeElapsed` INTEGER, `restoredAt` INTEGER, `restoreAllowance` INTEGER, " +
        "`blobOkSeen` INTEGER NOT NULL DEFAULT 0, `breakerDay` INTEGER, `breakerReads` INTEGER NOT NULL DEFAULT 0, " +
        "`breakerWrites` INTEGER NOT NULL DEFAULT 0, `breakerUpBytes` INTEGER NOT NULL DEFAULT 0, " +
        "`breakerDownBytes` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `sync_row` (`entity` TEXT NOT NULL, `syncId` TEXT NOT NULL, `localId` INTEGER NOT NULL, " +
        "`createdWall` INTEGER NOT NULL, `createdCounter` INTEGER NOT NULL, `createdDev` TEXT NOT NULL, " +
        "`baseSeq` INTEGER NOT NULL DEFAULT 0, `localVer` INTEGER NOT NULL DEFAULT 1, " +
        "`pushedVer` INTEGER NOT NULL DEFAULT 0, `sentAt` INTEGER, PRIMARY KEY(`entity`, `syncId`))",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_sync_row_entity_localId` ON `sync_row` (`entity`, `localId`)",
    "CREATE TABLE IF NOT EXISTS `sync_field` (`entity` TEXT NOT NULL, `syncId` TEXT NOT NULL, `field` TEXT NOT NULL, " +
        "`wall` INTEGER NOT NULL, `counter` INTEGER NOT NULL, `dev` TEXT NOT NULL, PRIMARY KEY(`entity`, `syncId`, `field`))",
    "CREATE TABLE IF NOT EXISTS `sync_tombstone` (`entity` TEXT NOT NULL, `syncId` TEXT NOT NULL, `wall` INTEGER NOT NULL, " +
        "`counter` INTEGER NOT NULL, `dev` TEXT NOT NULL, `pushed` INTEGER NOT NULL DEFAULT 0, " +
        "`baseSeq` INTEGER NOT NULL DEFAULT 0, `held` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`entity`, `syncId`))",
    "CREATE TABLE IF NOT EXISTS `sync_purge` (`syncId` TEXT NOT NULL, `markedAt` INTEGER NOT NULL, PRIMARY KEY(`syncId`))",
    "CREATE TABLE IF NOT EXISTS `sync_blob` (`fileKey` TEXT NOT NULL, `state` TEXT NOT NULL, `encSize` INTEGER, " +
        "`md5` TEXT, `sessionUri` TEXT, `attempts` INTEGER NOT NULL DEFAULT 0, `lastError` TEXT, " +
        "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`fileKey`))",
    "CREATE TABLE IF NOT EXISTS `sync_pending` (`rid` TEXT NOT NULL, `kind` TEXT NOT NULL, `seq` INTEGER NOT NULL, " +
        "`waitsFor` TEXT NOT NULL, `payload` BLOB NOT NULL, `receivedAt` INTEGER NOT NULL, PRIMARY KEY(`rid`))",
    "CREATE TABLE IF NOT EXISTS `sync_event` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `at` INTEGER NOT NULL, " +
        "`kind` TEXT NOT NULL, `code` TEXT)",
)

private val MIGRATION_1_2_SQL: List<String> = listOf(
    "ALTER TABLE folders   ADD COLUMN syncId TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE documents ADD COLUMN syncId TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE pages     ADD COLUMN syncId TEXT NOT NULL DEFAULT ''",
    "UPDATE folders   SET syncId = lower(hex(randomblob(16)))",
    "UPDATE documents SET syncId = lower(hex(randomblob(16)))",
    "UPDATE pages     SET syncId = lower(hex(randomblob(16)))",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_folders_syncId` ON `folders` (`syncId`)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_documents_syncId` ON `documents` (`syncId`)",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_pages_syncId` ON `pages` (`syncId`)",
    "ALTER TABLE page_text ADD COLUMN textEditedAt INTEGER",
    // v1 corrections to an OCR row went through setText and kept the OCR engine, so only 'edited' rows are known.
    "UPDATE page_text SET textEditedAt = recognizedAt WHERE engine = 'edited'",
) + SYNC_TABLES + listOf(
    "INSERT INTO sync_ctx(id) VALUES (1)",
    "INSERT INTO sync_state(id) VALUES (1)",
    // Every existing row pushes once backup is turned on. Local clock = createdAt, counter 0, dev '' (no device id
    // yet; SyncStore.bindDevice gives these rows this phone's id, since they were made here).
    "INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev) " +
        "SELECT 'f', syncId, id, createdAt, 0, '' FROM folders",
    "INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev) " +
        "SELECT 'd', syncId, id, createdAt, 0, '' FROM documents",
    "INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev) " +
        "SELECT 'p', p.syncId, p.id, d.createdAt + p.pageIndex, 0, '' FROM pages p JOIN documents d ON d.id = p.documentId",
    "INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev) " +
        "SELECT 't', p.syncId, t.pageId, t.recognizedAt, 0, '' FROM page_text t JOIN pages p ON p.id = t.pageId",
)
