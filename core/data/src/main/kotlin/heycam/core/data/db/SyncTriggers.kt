package heycam.core.data.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Change capture for sync (account-sync design §5.3): SQLite triggers stamp a hybrid logical clock on every synced
 * field a local write changes, keep one sync_row per live entity with its dirty counter, and turn deletes of rows the
 * server may know into tombstones.
 *
 * - Every capture trigger is gated on `sync_ctx.applying = 0`, so writes that apply remote records stamp nothing.
 * - Room writes pages and text with full-row UPDATEs that name every column, and SQLite fires `UPDATE OF col` for any
 *   column in the SET list whether or not its value changed. So each WHEN compares OLD and NEW per synced column and
 *   each field stamp is selected only when its own columns changed; renders, OCR saves and text-status changes dirty
 *   nothing.
 * - Trigger bodies use upsert clauses (`ON CONFLICT … DO`), never `INSERT OR …`: inside a trigger an `OR` clause is
 *   replaced by the outer statement's policy (Room's `INSERT OR ABORT`), while an upsert clause is kept.
 * - Room does not manage custom triggers, and a migration that rebuilds a table drops that table's triggers.
 *   [create] runs from the migration, from the create callback and on every open, and installs exactly the current
 *   set: it drops every sync trigger first, so a later build's change to a trigger body (or a trigger it no longer
 *   makes) also reaches a database that is already at v2, which `CREATE TRIGGER IF NOT EXISTS` alone would not do.
 */
internal object SyncTriggers {
    /** Every trigger [create] makes, for tests and diagnostics. */
    val names: List<String> = listOf(
        "sync_immutable_syncId_folders", "sync_immutable_syncId_documents", "sync_immutable_syncId_pages",
        "sync_folders_ai", "sync_folders_au", "sync_folders_ad",
        "sync_documents_ai", "sync_documents_au", "sync_documents_bd",
        "sync_pages_ai", "sync_pages_au", "sync_pages_ad",
        "sync_page_text_ai", "sync_page_text_au", "sync_page_text_ad",
    )

    /**
     * Drops and re-creates the triggers under one savepoint, so a failure never leaves capture half installed: it
     * nests inside the migration's transaction, and on open it is the transaction.
     */
    fun create(connection: SQLiteConnection) {
        connection.execSQL("SAVEPOINT sync_triggers")
        try {
            installed(connection).forEach { connection.execSQL("DROP TRIGGER IF EXISTS `$it`") }
            statements.forEach(connection::execSQL)
            connection.execSQL("RELEASE sync_triggers")
        } catch (t: Throwable) {
            runCatching {
                connection.execSQL("ROLLBACK TO sync_triggers")
                connection.execSQL("RELEASE sync_triggers")
            }.exceptionOrNull()?.let(t::addSuppressed)
            throw t
        }
    }

    /** Every sync trigger in the schema, including any an older build made that this one no longer does. */
    private fun installed(connection: SQLiteConnection): List<String> =
        connection.prepare("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name GLOB 'sync_*'").use { statement ->
            buildList { while (statement.step()) add(statement.getText(0)) }
        }

    /** Capture triggers run only while nothing is applying remote records. */
    private const val CAPTURING = "(SELECT applying FROM sync_ctx WHERE id = 1) = 0"

    /** Epoch milliseconds now, in SQL that does not depend on the bundled SQLite version (unixepoch('subsec') would). */
    private const val NOW_MS = "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"

    /**
     * Advances the HLC held in sync_ctx: wall = max(last wall, now + wallOffset), counter 0 when the wall moved,
     * else + 1. So clocks stamped by one phone are strictly increasing, even within one statement.
     */
    private const val HLC_BUMP = """
  UPDATE sync_ctx SET
    hlcCounter = CASE WHEN $NOW_MS + wallOffset > hlcWall THEN 0 ELSE hlcCounter + 1 END,
    hlcWall    = MAX(hlcWall, $NOW_MS + wallOffset)
  WHERE id = 1;"""

    private const val FIELD_UPSERT =
        "ON CONFLICT(entity, syncId, field) DO UPDATE SET wall = excluded.wall, counter = excluded.counter, dev = excluded.dev"

    /**
     * Tombstones entity [e] rows whose syncId matches [syncIds] (an SQL expression list: `= x` or `IN (…)`), then
     * drops their bookkeeping. Only rows the server may know get a tombstone: pushed (baseSeq > 0), or carried by a
     * push that may have committed (sentAt set). A delete made while backup is off is held for the re-attach question.
     */
    private fun tombstone(e: String, syncIds: String) = """
  INSERT INTO sync_tombstone(entity, syncId, wall, counter, dev, pushed, baseSeq, held)
    SELECT r.entity, r.syncId, c.hlcWall, c.hlcCounter, c.dev, 0, r.baseSeq,
           CASE WHEN (SELECT backupOn FROM sync_state WHERE id = 1) = 0 THEN 1 ELSE 0 END
    FROM sync_row r, sync_ctx c
    WHERE c.id = 1 AND r.entity $e AND r.syncId $syncIds AND (r.baseSeq > 0 OR r.sentAt IS NOT NULL)
  ON CONFLICT(entity, syncId) DO UPDATE SET wall = excluded.wall, counter = excluded.counter, dev = excluded.dev,
                                            pushed = 0, held = excluded.held;
  DELETE FROM sync_field WHERE entity $e AND syncId $syncIds;
  DELETE FROM sync_row   WHERE entity $e AND syncId $syncIds;"""

    private fun immutableSyncId(table: String) = """
CREATE TRIGGER IF NOT EXISTS sync_immutable_syncId_$table BEFORE UPDATE OF syncId ON $table
WHEN OLD.syncId <> NEW.syncId BEGIN SELECT RAISE(ABORT, 'syncId is immutable'); END"""

    private fun inserted(table: String, kind: String) = """
CREATE TRIGGER IF NOT EXISTS sync_${table}_ai
AFTER INSERT ON $table
WHEN $CAPTURING
BEGIN
$HLC_BUMP
  INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev)
    SELECT '$kind', NEW.syncId, NEW.id, c.hlcWall, c.hlcCounter, c.dev FROM sync_ctx c WHERE c.id = 1
  ON CONFLICT DO NOTHING;
END"""

    private val statements: List<String> = listOf(
        immutableSyncId("folders"),
        immutableSyncId("documents"),
        immutableSyncId("pages"),

        // ---- folders ---------------------------------------------------------------------------------------------
        inserted("folders", "f"),
        """
CREATE TRIGGER IF NOT EXISTS sync_folders_au
AFTER UPDATE OF name, parentId ON folders
WHEN $CAPTURING
 AND (OLD.name IS NOT NEW.name OR OLD.parentId IS NOT NEW.parentId)
BEGIN
$HLC_BUMP
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 'f', NEW.syncId, f.name, c.hlcWall, c.hlcCounter, c.dev
    FROM sync_ctx c,
         (SELECT 'name' AS name WHERE OLD.name IS NOT NEW.name
          UNION ALL SELECT 'parent' WHERE OLD.parentId IS NOT NEW.parentId) f
    WHERE c.id = 1
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1 WHERE entity = 'f' AND syncId = NEW.syncId;
END""",
        // Child documents and folders are moved by RoomFolderRepository as normal updates first.
        """
CREATE TRIGGER IF NOT EXISTS sync_folders_ad
AFTER DELETE ON folders
WHEN $CAPTURING
BEGIN
$HLC_BUMP
${tombstone("= 'f'", "= OLD.syncId")}
END""",

        // ---- documents -------------------------------------------------------------------------------------------
        inserted("documents", "d"),
        """
CREATE TRIGGER IF NOT EXISTS sync_documents_au
AFTER UPDATE OF title, folderId, pinned, trashedAt, scriptOverride, updatedAt ON documents
WHEN $CAPTURING
 AND (OLD.title IS NOT NEW.title OR OLD.folderId IS NOT NEW.folderId OR OLD.pinned IS NOT NEW.pinned
      OR OLD.trashedAt IS NOT NEW.trashedAt OR OLD.scriptOverride IS NOT NEW.scriptOverride OR OLD.updatedAt IS NOT NEW.updatedAt)
BEGIN
$HLC_BUMP
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 'd', NEW.syncId, f.name, c.hlcWall, c.hlcCounter, c.dev
    FROM sync_ctx c,
         (SELECT 'title' AS name WHERE OLD.title IS NOT NEW.title
          UNION ALL SELECT 'folder'         WHERE OLD.folderId IS NOT NEW.folderId
          UNION ALL SELECT 'pinned'         WHERE OLD.pinned IS NOT NEW.pinned
          UNION ALL SELECT 'trashedAt'      WHERE OLD.trashedAt IS NOT NEW.trashedAt
          UNION ALL SELECT 'scriptOverride' WHERE OLD.scriptOverride IS NOT NEW.scriptOverride
          UNION ALL SELECT 'updatedAt'      WHERE OLD.updatedAt IS NOT NEW.updatedAt) f
    WHERE c.id = 1
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1 WHERE entity = 'd' AND syncId = NEW.syncId;
END""",
        // BEFORE DELETE, so the pages are still there: they and their text records are tombstoned explicitly, which
        // does not depend on whether foreign-key cascades fire the page triggers.
        """
CREATE TRIGGER IF NOT EXISTS sync_documents_bd
BEFORE DELETE ON documents
WHEN $CAPTURING
BEGIN
$HLC_BUMP
${tombstone("= 'd'", "= OLD.syncId")}
${tombstone("IN ('p', 't')", "IN (SELECT syncId FROM pages WHERE documentId = OLD.id)")}
  DELETE FROM sync_purge WHERE syncId = OLD.syncId;
END""",

        // ---- pages -----------------------------------------------------------------------------------------------
        // A new page also changes its document's page order.
        """
CREATE TRIGGER IF NOT EXISTS sync_pages_ai
AFTER INSERT ON pages
WHEN $CAPTURING
BEGIN
$HLC_BUMP
  INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev)
    SELECT 'p', NEW.syncId, NEW.id, c.hlcWall, c.hlcCounter, c.dev FROM sync_ctx c WHERE c.id = 1
  ON CONFLICT DO NOTHING;
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 'd', d.syncId, 'pageOrder', c.hlcWall, c.hlcCounter, c.dev
    FROM sync_ctx c, documents d
    WHERE c.id = 1 AND d.id = NEW.documentId
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1
    WHERE entity = 'd' AND syncId = (SELECT syncId FROM documents WHERE id = NEW.documentId);
END""",
        // Derived columns (editsVersion, render, thumb, textStatus, textScript) are neither in the OF list nor in the
        // WHEN. A pageIndex-only change dirties the document's pageOrder, not the page.
        """
CREATE TRIGGER IF NOT EXISTS sync_pages_au
AFTER UPDATE OF fileKey, sourceFile, sourceW, sourceH, sourceBytes, origin, rotation, cropJson, filter, brightness,
                contrast, documentId, pageIndex ON pages
WHEN $CAPTURING
 AND (OLD.fileKey IS NOT NEW.fileKey OR OLD.sourceFile IS NOT NEW.sourceFile OR OLD.sourceW IS NOT NEW.sourceW
      OR OLD.sourceH IS NOT NEW.sourceH OR OLD.sourceBytes IS NOT NEW.sourceBytes OR OLD.origin IS NOT NEW.origin
      OR OLD.rotation IS NOT NEW.rotation OR OLD.cropJson IS NOT NEW.cropJson
      OR OLD.filter IS NOT NEW.filter OR OLD.brightness IS NOT NEW.brightness OR OLD.contrast IS NOT NEW.contrast
      OR OLD.documentId IS NOT NEW.documentId OR OLD.pageIndex IS NOT NEW.pageIndex)
BEGIN
$HLC_BUMP
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 'p', NEW.syncId, f.name, c.hlcWall, c.hlcCounter, c.dev
    FROM sync_ctx c,
         (SELECT 'source' AS name WHERE OLD.fileKey IS NOT NEW.fileKey OR OLD.sourceFile IS NOT NEW.sourceFile
                 OR OLD.sourceW IS NOT NEW.sourceW OR OLD.sourceH IS NOT NEW.sourceH
                 OR OLD.sourceBytes IS NOT NEW.sourceBytes OR OLD.origin IS NOT NEW.origin
          UNION ALL SELECT 'geometry' WHERE OLD.rotation IS NOT NEW.rotation OR OLD.cropJson IS NOT NEW.cropJson
          UNION ALL SELECT 'look'     WHERE OLD.filter IS NOT NEW.filter OR OLD.brightness IS NOT NEW.brightness
                                         OR OLD.contrast IS NOT NEW.contrast
          UNION ALL SELECT 'doc'      WHERE OLD.documentId IS NOT NEW.documentId) f
    WHERE c.id = 1
  $FIELD_UPSERT;
  -- a reorder, or a move between documents, changes the order list of the old and the new document
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 'd', d.syncId, 'pageOrder', c.hlcWall, c.hlcCounter, c.dev
    FROM sync_ctx c, documents d
    WHERE c.id = 1 AND d.id IN (OLD.documentId, NEW.documentId)
      AND (OLD.pageIndex IS NOT NEW.pageIndex OR OLD.documentId IS NOT NEW.documentId)
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1
    WHERE entity = 'p' AND syncId = NEW.syncId
      AND (OLD.fileKey IS NOT NEW.fileKey OR OLD.sourceFile IS NOT NEW.sourceFile OR OLD.sourceW IS NOT NEW.sourceW
           OR OLD.sourceH IS NOT NEW.sourceH OR OLD.sourceBytes IS NOT NEW.sourceBytes OR OLD.origin IS NOT NEW.origin
           OR OLD.rotation IS NOT NEW.rotation OR OLD.cropJson IS NOT NEW.cropJson
           OR OLD.filter IS NOT NEW.filter OR OLD.brightness IS NOT NEW.brightness OR OLD.contrast IS NOT NEW.contrast
           OR OLD.documentId IS NOT NEW.documentId);
  UPDATE sync_row SET localVer = localVer + 1
    WHERE entity = 'd' AND syncId IN (SELECT syncId FROM documents WHERE id IN (OLD.documentId, NEW.documentId))
      AND (OLD.pageIndex IS NOT NEW.pageIndex OR OLD.documentId IS NOT NEW.documentId);
END""",
        // The page and its text record go together; the document's order changes. When the whole document is being
        // deleted its sync_row is already gone (sync_documents_bd), so no order stamp is left behind for it.
        """
CREATE TRIGGER IF NOT EXISTS sync_pages_ad
AFTER DELETE ON pages
WHEN $CAPTURING
BEGIN
$HLC_BUMP
${tombstone("IN ('p', 't')", "= OLD.syncId")}
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 'd', r.syncId, 'pageOrder', c.hlcWall, c.hlcCounter, c.dev
    FROM sync_ctx c, sync_row r
    WHERE c.id = 1 AND r.entity = 'd' AND r.localId = OLD.documentId
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1 WHERE entity = 'd' AND localId = OLD.documentId;
END""",

        // ---- page text -------------------------------------------------------------------------------------------
        // recognizedAt is left out on purpose: an identical OCR re-run for the same edits dirties nothing. editsVersion
        // is in: OCR saved for newer edits (after a crop or turn) is text for the page's new basis even when it reads
        // the same, as a blank page does, so it gets a clock newer than that basis and pushes. Locally only OCR and the
        // user's edits write page_text; apply() aligns its editsVersion with capture off.
        """
CREATE TRIGGER IF NOT EXISTS sync_page_text_ai
AFTER INSERT ON page_text
WHEN $CAPTURING
BEGIN
$HLC_BUMP
  INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev)
    SELECT 't', p.syncId, NEW.pageId, c.hlcWall, c.hlcCounter, c.dev FROM pages p, sync_ctx c
    WHERE p.id = NEW.pageId AND c.id = 1
  ON CONFLICT DO NOTHING;
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 't', p.syncId, 'text', c.hlcWall, c.hlcCounter, c.dev FROM pages p, sync_ctx c
    WHERE p.id = NEW.pageId AND c.id = 1
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1
    WHERE entity = 't' AND syncId = (SELECT syncId FROM pages WHERE id = NEW.pageId);
END""",
        """
CREATE TRIGGER IF NOT EXISTS sync_page_text_au
AFTER UPDATE OF script, text, linesJson, imageW, imageH, engine, textEditedAt, editsVersion ON page_text
WHEN $CAPTURING
 AND (OLD.script IS NOT NEW.script OR OLD.text IS NOT NEW.text OR OLD.linesJson IS NOT NEW.linesJson
      OR OLD.imageW IS NOT NEW.imageW OR OLD.imageH IS NOT NEW.imageH OR OLD.engine IS NOT NEW.engine
      OR OLD.textEditedAt IS NOT NEW.textEditedAt OR OLD.editsVersion IS NOT NEW.editsVersion)
BEGIN
$HLC_BUMP
  INSERT INTO sync_row(entity, syncId, localId, createdWall, createdCounter, createdDev)
    SELECT 't', p.syncId, NEW.pageId, c.hlcWall, c.hlcCounter, c.dev FROM pages p, sync_ctx c
    WHERE p.id = NEW.pageId AND c.id = 1
  ON CONFLICT DO NOTHING;
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 't', p.syncId, 'text', c.hlcWall, c.hlcCounter, c.dev FROM pages p, sync_ctx c
    WHERE p.id = NEW.pageId AND c.id = 1
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1
    WHERE entity = 't' AND syncId = (SELECT syncId FROM pages WHERE id = NEW.pageId);
END""",
        // Text deleted while its page stays (replacePage; deletePages just before it deletes the page). A text record
        // the server never saw is forgotten; one it may know is pushed as a cleared text record. Text records are
        // tombstoned only with their page, because a tombstone is final.
        """
CREATE TRIGGER IF NOT EXISTS sync_page_text_ad
AFTER DELETE ON page_text
WHEN $CAPTURING
 AND EXISTS (SELECT 1 FROM pages WHERE id = OLD.pageId)
BEGIN
$HLC_BUMP
  INSERT INTO sync_field(entity, syncId, field, wall, counter, dev)
    SELECT 't', r.syncId, 'text', c.hlcWall, c.hlcCounter, c.dev FROM sync_row r, sync_ctx c
    WHERE c.id = 1 AND r.entity = 't' AND r.localId = OLD.pageId AND (r.baseSeq > 0 OR r.sentAt IS NOT NULL)
  $FIELD_UPSERT;
  UPDATE sync_row SET localVer = localVer + 1
    WHERE entity = 't' AND localId = OLD.pageId AND (baseSeq > 0 OR sentAt IS NOT NULL);
  DELETE FROM sync_field
    WHERE entity = 't' AND syncId = (SELECT syncId FROM pages WHERE id = OLD.pageId)
      AND NOT EXISTS (SELECT 1 FROM sync_row r
                      WHERE r.entity = 't' AND r.localId = OLD.pageId AND (r.baseSeq > 0 OR r.sentAt IS NOT NULL));
  DELETE FROM sync_row WHERE entity = 't' AND localId = OLD.pageId AND baseSeq = 0 AND sentAt IS NULL;
END""",
    )
}
