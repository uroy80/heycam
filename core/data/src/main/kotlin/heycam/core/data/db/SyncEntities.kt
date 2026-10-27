package heycam.core.data.db

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey

// Sync bookkeeping, schema v2 (account-sync design §5.3). Local only: nothing here is uploaded as it is. Every table
// has database defaults, because the migration and the open callback insert the single sync_ctx and sync_state rows
// with plain SQL. Entity kinds are the record kinds: 'f' folder, 'd' document, 'p' page, 't' page text.

/** One row (id 1): the switch that silences the capture triggers, this phone's device id and its HLC. */
@Entity(tableName = "sync_ctx")
internal data class SyncCtxEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(defaultValue = "0") val applying: Boolean = false,
    @ColumnInfo(defaultValue = "''") val dev: String = "",
    @ColumnInfo(defaultValue = "0") val hlcWall: Long = 0,
    @ColumnInfo(defaultValue = "0") val hlcCounter: Int = 0,
    @ColumnInfo(defaultValue = "0") val wallOffset: Long = 0,     // <= 0; corrects a fast phone clock (§5.4)
)

/** One row (id 1): the account binding, the feed position and the daily budgets. */
@Entity(tableName = "sync_state")
internal data class SyncStateEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(defaultValue = "0") val accountBound: Boolean = false,
    val boundUid: String? = null,
    val deviceId: String? = null,
    val boundBackupId: String? = null,
    val pendingBackupId: String? = null,                          // generated, create not yet confirmed (§5.10)
    @ColumnInfo(defaultValue = "0") val backupOn: Boolean = false,
    @ColumnInfo(defaultValue = "0") val useMobileData: Boolean = false,
    @ColumnInfo(defaultValue = "0") val onlyWhileCharging: Boolean = false,
    @ColumnInfo(defaultValue = "'OFF'") val mode: String = "OFF",
    val detachReason: String? = null,
    val detachedWall: Long? = null,
    val detachedCounter: Int? = null,
    val detachedDev: String? = null,
    val purgeRequestedAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val cursor: Long = 0,
    @ColumnInfo(defaultValue = "0") val maxAckedSeq: Long = 0,
    @ColumnInfo(defaultValue = "0") val serverEpoch: Long = 0,
    @ColumnInfo(defaultValue = "0") val keyEpoch: Long = 0,
    @ColumnInfo(defaultValue = "0") val compactedSeen: Long = 0,
    val lastPassAt: Long? = null,
    val lastFullReconcileAt: Long? = null,
    val serverTimeAt: Long? = null,                               // last server time read back
    val serverTimeElapsed: Long? = null,                          // elapsedRealtime when it was read
    val restoredAt: Long? = null,
    val restoreAllowance: Long? = null,                           // first full restore (§5.9 download budget)
    @ColumnInfo(defaultValue = "0") val blobOkSeen: Boolean = false,
    val breakerDay: Long? = null,
    @ColumnInfo(defaultValue = "0") val breakerReads: Long = 0,
    @ColumnInfo(defaultValue = "0") val breakerWrites: Long = 0,
    @ColumnInfo(defaultValue = "0") val breakerUpBytes: Long = 0,
    @ColumnInfo(defaultValue = "0") val breakerDownBytes: Long = 0,
)

/**
 * One row per live synced entity: its creation clock (cr), the server seq it was last merged with, and its dirty
 * counters (dirty while localVer > pushedVer). sentAt is set just before the first push transaction that carries it.
 */
@Entity(
    tableName = "sync_row",
    primaryKeys = ["entity", "syncId"],
    indices = [Index(value = ["entity", "localId"], unique = true)],
)
internal data class SyncRowEntity(
    val entity: String,
    val syncId: String,
    val localId: Long,
    val createdWall: Long,
    val createdCounter: Int,
    val createdDev: String,
    @ColumnInfo(defaultValue = "0") val baseSeq: Long = 0,
    @ColumnInfo(defaultValue = "1") val localVer: Long = 1,
    @ColumnInfo(defaultValue = "0") val pushedVer: Long = 0,
    val sentAt: Long? = null,
)

/** The clock of one synced field (or field group); a field without a row has the record's creation clock. */
@Entity(tableName = "sync_field", primaryKeys = ["entity", "syncId", "field"])
internal data class SyncFieldEntity(
    val entity: String,
    val syncId: String,
    val field: String,
    val wall: Long,
    val counter: Int,
    val dev: String,
)

/**
 * A delete: one the server may need to hear about (pushed = 0), or one it has (pushed = 1, made here or received),
 * kept so that records arriving later never wait for what is gone. held = made while detached, waiting for the
 * re-attach question.
 */
@Entity(tableName = "sync_tombstone", primaryKeys = ["entity", "syncId"])
internal data class SyncTombstoneEntity(
    val entity: String,
    val syncId: String,
    val wall: Long,
    val counter: Int,
    val dev: String,
    @ColumnInfo(defaultValue = "0") val pushed: Boolean = false,
    @ColumnInfo(defaultValue = "0") val baseSeq: Long = 0,
    @ColumnInfo(defaultValue = "0") val held: Boolean = false,
)

/** Documents the startup trash purge wants gone; the push transaction checks the server's copy first (§5.4). */
@Entity(tableName = "sync_purge")
internal data class SyncPurgeEntity(
    @PrimaryKey val syncId: String,
    val markedAt: Long,
)

/** Upload and download state of one page source (bid = fileKey). */
@Entity(tableName = "sync_blob")
internal data class SyncBlobEntity(
    @PrimaryKey val fileKey: String,
    val state: String,
    val encSize: Long? = null,
    val md5: String? = null,
    val sessionUri: String? = null,
    @ColumnInfo(defaultValue = "0") val attempts: Int = 0,
    val lastError: String? = null,
    val updatedAt: Long,
)

/**
 * A received record that cannot be applied yet. waitsFor is 'parent:<syncId>', 'blob:<bid>' or 'page:<syncId>';
 * payload is the record as JSON (local only).
 */
@Entity(tableName = "sync_pending")
internal data class SyncPendingEntity(
    @PrimaryKey val rid: String,
    val kind: String,
    val seq: Long,
    val waitsFor: String,
    val payload: ByteArray,
    val receivedAt: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is SyncPendingEntity && rid == other.rid && kind == other.kind && seq == other.seq &&
            waitsFor == other.waitsFor && payload.contentEquals(other.payload) && receivedAt == other.receivedAt

    override fun hashCode(): Int = rid.hashCode()
}

/** Diagnostics: the last 200 sync events. */
@Entity(tableName = "sync_event")
internal data class SyncEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: String,
    val code: String?,
)
