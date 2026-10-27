package heycam.core.data.db

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/** Order of record kinds: parents before children. */
private const val KIND_ORDER = "CASE entity WHEN 'f' THEN 0 WHEN 'd' THEN 1 WHEN 'p' THEN 2 ELSE 3 END"

/** The sync_* tables (account-sync design §5.3). None of these tables has triggers, so these writes capture nothing. */
@Dao
internal interface SyncDao {
    // ---- sync_ctx ----------------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_ctx WHERE id = 1")
    suspend fun ctx(): SyncCtxEntity

    @Query("UPDATE sync_ctx SET applying = :applying WHERE id = 1")
    suspend fun setApplying(applying: Boolean)

    @Query("UPDATE sync_ctx SET dev = :dev WHERE id = 1")
    suspend fun setDev(dev: String)

    @Query("UPDATE sync_ctx SET wallOffset = :offset WHERE id = 1")
    suspend fun setWallOffset(offset: Long)

    /** The same HLC step as the capture triggers (SyncTriggers.HLC_BUMP), from the same clock. */
    @Query(
        "UPDATE sync_ctx SET " +
            "hlcCounter = CASE WHEN CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER) + wallOffset > hlcWall " +
            "THEN 0 ELSE hlcCounter + 1 END, " +
            "hlcWall = MAX(hlcWall, CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER) + wallOffset) WHERE id = 1",
    )
    suspend fun bumpHlc()

    @Query("UPDATE sync_ctx SET hlcWall = :wall, hlcCounter = :counter WHERE id = 1")
    suspend fun setHlc(wall: Long, counter: Int)

    // ---- sync_state --------------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun state(): SyncStateEntity

    @Upsert
    suspend fun saveState(state: SyncStateEntity)

    // ---- sync_row ----------------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_row WHERE entity = :entity AND syncId = :syncId")
    suspend fun row(entity: String, syncId: String): SyncRowEntity?

    @Query("SELECT * FROM sync_row WHERE entity = :entity AND localId = :localId")
    suspend fun rowByLocalId(entity: String, localId: Long): SyncRowEntity?

    @Query("SELECT * FROM sync_row")
    suspend fun rows(): List<SyncRowEntity>

    @Insert
    suspend fun insertRow(row: SyncRowEntity)

    @Query("UPDATE sync_row SET baseSeq = :baseSeq, localVer = :localVer, pushedVer = :pushedVer WHERE entity = :entity AND syncId = :syncId")
    suspend fun setRowVersions(entity: String, syncId: String, baseSeq: Long, localVer: Long, pushedVer: Long)

    /** Dirty rows without a tombstone, parents before children. */
    @Query(
        "SELECT * FROM sync_row r WHERE r.localVer > r.pushedVer " +
            "AND NOT EXISTS (SELECT 1 FROM sync_tombstone t WHERE t.entity = r.entity AND t.syncId = r.syncId) " +
            "ORDER BY $KIND_ORDER, r.localId LIMIT :limit OFFSET :offset",
    )
    suspend fun dirtyRows(limit: Int, offset: Int): List<SyncRowEntity>

    @Query("UPDATE sync_row SET pushedVer = localVer WHERE entity = :entity AND syncId = :syncId")
    suspend fun markClean(entity: String, syncId: String)

    @Query("UPDATE sync_row SET localVer = localVer + 1 WHERE entity = :entity AND syncId = :syncId")
    suspend fun bumpLocalVer(entity: String, syncId: String)

    @Query("UPDATE sync_row SET sentAt = COALESCE(sentAt, :at) WHERE entity = :entity AND syncId = :syncId")
    suspend fun markSent(entity: String, syncId: String, at: Long)

    @Query("UPDATE sync_row SET baseSeq = MAX(baseSeq, :seq), pushedVer = MAX(pushedVer, :localVer) WHERE entity = :entity AND syncId = :syncId")
    suspend fun markPushed(entity: String, syncId: String, seq: Long, localVer: Long)

    @Query("DELETE FROM sync_row WHERE entity = :entity AND syncId = :syncId")
    suspend fun deleteRow(entity: String, syncId: String)

    @Query("UPDATE sync_row SET createdDev = :dev WHERE createdDev = ''")
    suspend fun claimRows(dev: String)

    // ---- sync_field --------------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_field WHERE entity = :entity AND syncId = :syncId")
    suspend fun fields(entity: String, syncId: String): List<SyncFieldEntity>

    @Upsert
    suspend fun saveField(field: SyncFieldEntity)

    @Query("DELETE FROM sync_field WHERE entity = :entity AND syncId = :syncId")
    suspend fun deleteFields(entity: String, syncId: String)

    @Query("UPDATE sync_field SET dev = :dev WHERE dev = ''")
    suspend fun claimFields(dev: String)

    // ---- sync_tombstone ----------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_tombstone WHERE entity = :entity AND syncId = :syncId")
    suspend fun tombstone(entity: String, syncId: String): SyncTombstoneEntity?

    @Query("SELECT * FROM sync_tombstone")
    suspend fun tombstones(): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstone WHERE pushed = 0 AND held = 0 ORDER BY wall, counter LIMIT :limit")
    suspend fun unpushedTombstones(limit: Int): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstone WHERE held = 1 ORDER BY wall, counter")
    suspend fun heldTombstones(): List<SyncTombstoneEntity>

    @Query("UPDATE sync_tombstone SET held = 0 WHERE held = 1")
    suspend fun releaseHeld()

    @Query("DELETE FROM sync_tombstone WHERE held = 1")
    suspend fun dropHeld()

    /** Which of [syncIds] are deleted for good here: a tombstone not held for the re-attach question. */
    @Query("SELECT syncId FROM sync_tombstone WHERE entity = :entity AND held = 0 AND syncId IN (:syncIds)")
    suspend fun deleted(entity: String, syncIds: List<String>): List<String>

    @Upsert
    suspend fun saveTombstone(tombstone: SyncTombstoneEntity)

    @Query("UPDATE sync_tombstone SET pushed = 1, baseSeq = :seq WHERE entity = :entity AND syncId = :syncId")
    suspend fun markTombstonePushed(entity: String, syncId: String, seq: Long)

    @Query("DELETE FROM sync_tombstone WHERE entity = :entity AND syncId = :syncId")
    suspend fun deleteTombstone(entity: String, syncId: String)

    @Query("UPDATE sync_tombstone SET dev = :dev WHERE dev = ''")
    suspend fun claimTombstones(dev: String)

    // ---- sync_purge --------------------------------------------------------------------------------------------------

    /** Trashed documents due for the purge, with what decides whether this phone may only mark them (§5.3). */
    @Query(
        "SELECT d.id AS id, d.syncId AS syncId, d.trashedAt AS trashedAt, COALESCE(r.baseSeq, 0) AS baseSeq, " +
            "COALESCE(f.dev, r.createdDev, '') AS trashedBy " +
            "FROM documents d LEFT JOIN sync_row r ON r.entity = 'd' AND r.localId = d.id " +
            "LEFT JOIN sync_field f ON f.entity = 'd' AND f.syncId = d.syncId AND f.field = 'trashedAt' " +
            "WHERE d.trashedAt IS NOT NULL AND d.trashedAt < :before",
    )
    suspend fun trashedBefore(before: Long): List<TrashedRow>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPurge(mark: SyncPurgeEntity)

    @Query("SELECT * FROM sync_purge WHERE syncId IN (SELECT syncId FROM documents) ORDER BY markedAt LIMIT :limit")
    suspend fun purgeMarks(limit: Int): List<SyncPurgeEntity>

    @Query("DELETE FROM sync_purge WHERE syncId = :syncId")
    suspend fun deletePurge(syncId: String)

    // ---- sync_blob ---------------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_blob WHERE fileKey = :fileKey")
    suspend fun blob(fileKey: String): SyncBlobEntity?

    @Upsert
    suspend fun saveBlob(blob: SyncBlobEntity)

    @Query(
        "SELECT p.fileKey AS fileKey, p.sourceFile AS sourceFile, p.sourceBytes AS sourceBytes, b.state AS state, " +
            "b.sessionUri AS sessionUri, b.encSize AS encSize, b.md5 AS md5, COALESCE(b.attempts, 0) AS attempts " +
            "FROM pages p LEFT JOIN sync_blob b ON b.fileKey = p.fileKey " +
            "WHERE b.fileKey IS NULL OR b.state IN ('LOCAL', 'UPLOADING') ORDER BY p.id LIMIT :limit",
    )
    suspend fun blobsToUpload(limit: Int): List<BlobRow>

    /**
     * Sources a waiting record asks for. A source a pull already put in its page directory stays REMOTE (on the
     * server and here) and is not downloaded again.
     */
    @Query(
        "SELECT fileKey FROM sync_blob WHERE state IN ('REMOTE', 'DOWNLOADING') " +
            "AND 'blob:' || fileKey IN (SELECT waitsFor FROM sync_pending) ORDER BY updatedAt, fileKey LIMIT :limit",
    )
    suspend fun blobsToDownload(limit: Int): List<String>

    /** Bookkeeping of sources no page uses (deleted or retaken pages) and no waiting record asks for. */
    @Query(
        "DELETE FROM sync_blob WHERE fileKey NOT IN (SELECT fileKey FROM pages) " +
            "AND 'blob:' || fileKey NOT IN (SELECT waitsFor FROM sync_pending)",
    )
    suspend fun deleteOrphanBlobs()

    @Query(
        "SELECT DISTINCT p.documentId FROM pages p LEFT JOIN sync_blob b ON b.fileKey = p.fileKey " +
            "WHERE (SELECT backupOn FROM sync_state WHERE id = 1) = 1 " +
            "AND (b.state IS NULL OR b.state NOT IN ('UPLOADED', 'REMOTE'))",
    )
    fun observeNotBackedUp(): Flow<List<Long>>

    // ---- sync_pending ------------------------------------------------------------------------------------------------

    @Query("SELECT * FROM sync_pending ORDER BY seq")
    suspend fun pending(): List<SyncPendingEntity>

    @Query("SELECT * FROM sync_pending WHERE rid = :rid")
    suspend fun pendingByRid(rid: String): SyncPendingEntity?

    @Upsert
    suspend fun savePending(pending: SyncPendingEntity)

    @Query("DELETE FROM sync_pending WHERE rid = :rid")
    suspend fun deletePending(rid: String)

    // ---- sync_event --------------------------------------------------------------------------------------------------

    @Insert
    suspend fun insertEvent(event: SyncEventEntity)

    @Query("DELETE FROM sync_event WHERE id <= (SELECT MAX(id) FROM sync_event) - :keep")
    suspend fun trimEvents(keep: Int)

    // ---- reset and counts --------------------------------------------------------------------------------------------

    @Query("UPDATE sync_row SET baseSeq = 0, pushedVer = 0, localVer = 1, sentAt = NULL")
    suspend fun unpushAll()

    @Query("DELETE FROM sync_blob")
    suspend fun deleteBlobs()

    @Query("DELETE FROM sync_blob WHERE state IN ('REMOTE', 'DOWNLOADING', 'MISSING') AND fileKey NOT IN (SELECT fileKey FROM pages)")
    suspend fun deleteDownloadBlobs()

    @Query("DELETE FROM sync_tombstone")
    suspend fun deleteTombstones()

    @Query("DELETE FROM sync_purge")
    suspend fun deletePurges()

    @Query("DELETE FROM sync_pending")
    suspend fun deleteAllPending()

    @Query(
        "SELECT (SELECT COUNT(*) FROM sync_row) AS rowCount, " +
            "(SELECT COUNT(*) FROM sync_row WHERE localVer > pushedVer) AS dirty, " +
            "(SELECT COUNT(*) FROM sync_tombstone) AS tombstones, " +
            "(SELECT COUNT(*) FROM sync_tombstone WHERE held = 1) AS heldTombstones, " +
            "(SELECT COUNT(*) FROM sync_purge) AS purgeMarks, " +
            "(SELECT COUNT(*) FROM sync_pending) AS pending, " +
            "(SELECT COUNT(*) FROM sync_event) AS events",
    )
    suspend fun counts(): CountsRow

    @Query("SELECT state, COUNT(*) AS count FROM sync_blob GROUP BY state")
    suspend fun blobCounts(): List<BlobCountRow>
}

internal data class TrashedRow(val id: Long, val syncId: String, val trashedAt: Long, val baseSeq: Long, val trashedBy: String)

internal data class BlobRow(
    val fileKey: String,
    val sourceFile: String,
    val sourceBytes: Long,
    val state: String?,
    val sessionUri: String?,
    val encSize: Long?,
    val md5: String?,
    val attempts: Int,
)

internal data class CountsRow(
    val rowCount: Int,
    val dirty: Int,
    val tombstones: Int,
    val heldTombstones: Int,
    val purgeMarks: Int,
    val pending: Int,
    val events: Int,
)

internal data class BlobCountRow(val state: String, val count: Int)
