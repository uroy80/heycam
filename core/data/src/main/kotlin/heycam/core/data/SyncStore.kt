package heycam.core.data

import heycam.core.model.DocumentId
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The local side of backup and sync (account-sync design §5.3): what changed since the last push, applying what the
 * server sent, and the per-phone sync state. Implemented over Room by [RoomSyncStore]; :core:sync drives it.
 * Separate from [DocumentRepository], like [PageWorkStore], so existing repository fakes stay untouched.
 *
 * Records and fields are plaintext here; encryption and the wire format belong to :core:sync.
 */
interface SyncStore {
    suspend fun state(): SyncStateRow
    /** Reads and writes sync_state in one transaction. */
    suspend fun updateState(block: (SyncStateRow) -> SyncStateRow)
    /**
     * Writes this phone's device id into sync_ctx and sync_state, and gives rows made before there was one (dev '',
     * from the v1 migration) this id, once: they were made on this phone, so it owns their OCR text (§5.1).
     */
    suspend fun bindDevice(deviceId: String)

    /**
     * Records changed since their last push (localVer > pushedVer) with no tombstone, parents before children
     * (f → d → p → t). Values come from the rows, clocks from sync_field or else the creation clock. A text record
     * is returned only when the user edited it or this phone owns the page's basis; any other dirty text is local
     * OCR output and is marked clean here without being returned (§5.1). So is text older than the page's current
     * basis, which every other phone would drop (§5.4).
     */
    suspend fun dirtyRecords(limit: Int): List<OutgoingRecord>
    /** Unpushed tombstones that are not held for the re-attach question. */
    suspend fun unpushedTombstones(limit: Int): List<OutgoingTombstone>
    /** Documents the startup trash purge marked (§5.4); the push transaction decides. */
    suspend fun purgeCandidates(limit: Int): List<PurgeCandidate>
    /** sentAt = now on records and tombstones about to go into a push transaction. */
    suspend fun markSent(items: List<RecordKey>)
    /** After a committed push transaction. */
    suspend fun markPushed(acks: List<PushAck>)

    /**
     * Applies records from the server in one transaction with capture off (applying = 1): folders, then documents,
     * pages and text, each field only if its remote clock is newer than the local one, with remote clocks stored
     * verbatim. Records that cannot apply yet wait in sync_pending and are retried by every later call. A received
     * tombstone stays as a pushed one (unpushedTombstones() never returns it), so a record that arrives later never
     * waits for, or brings back, what it deleted. [files] are downloaded sources (by bid) moved into their page
     * directories in the same transaction. Merge repairs (folder cycles, depth and name clashes, children of a
     * deleted folder) are written as local changes, so they sync.
     */
    suspend fun apply(batch: IncomingBatch, files: FileMoves = FileMoves()): ApplyResult
    /** HLC receive rule (§5.4): moves the local HLC up to [remote], unless its wall is past the server estimate + 24 h. */
    suspend fun observeHlc(remote: Hlc)
    /** sync_ctx.wallOffset, clamped to <= 0 (§5.4). */
    suspend fun setWallOffset(offsetMs: Long)
    /** The current HLC, advanced as a local event would advance it. */
    suspend fun tick(): Hlc

    /** Live pages whose source still has to be uploaded (no sync_blob row, LOCAL or UPLOADING). */
    suspend fun blobsToUpload(limit: Int): List<BlobWork>
    /** Sources received records wait for (REMOTE or DOWNLOADING); never one a pull already put in place. */
    suspend fun blobsToDownload(limit: Int): List<String>
    suspend fun setBlobState(
        fileKey: String,
        state: BlobState,
        sessionUri: String? = null,
        encSize: Long? = null,
        md5: String? = null,
        error: String? = null,
    )

    /** Backup off on this phone (§5.10): backupOn = 0, mode OFF, the reason and [detachedAt]. */
    suspend fun detach(reason: DetachReason, detachedAt: Hlc)
    /** Deletes made while detached, waiting for the re-attach question (§4.5). */
    suspend fun heldTombstones(): List<HeldTombstone>
    /** true: the held deletes push; false: they are dropped, and a REATTACH reconcile restores the rows (§5.7). */
    suspend fun releaseHeld(deleteFromBackup: Boolean)
    /**
     * The sign-out option (§4.5): deletes every folder, document and page another phone made, with their files and
     * bookkeeping and without tombstones, then cursor = 0 so the next sign-in restores them. A document or folder
     * that still holds something this phone made stays. Returns the number of entities deleted.
     */
    suspend fun removeDownloaded(): Int
    /**
     * Forgets every tie to the server: all rows are unpushed again, blobs LOCAL, tombstones, purge marks and pending
     * records dropped, cursor, maxAckedSeq, keyEpoch and compactedSeen 0, boundBackupId, restoredAt and
     * restoreAllowance null, blobOkSeen false (all of them belong to one backup).
     */
    suspend fun resetForNewAccount()
    /** rid → what this phone knows of it, live rows and tombstones (full reconcile, §5.7). */
    suspend fun localRecordIndex(): Map<String, LocalRecordInfo>
    suspend fun counts(): SyncCounts
    /** Diagnostics: keeps the last 200. */
    suspend fun recordEvent(kind: String, code: String? = null)
    /** While backup is on: documents with a page whose source is not on the server yet. */
    fun observeNotBackedUp(): Flow<Set<DocumentId>>
}

// ---- clocks and keys -----------------------------------------------------------------------------------------------

/** Hybrid logical clock (§5.4): wall milliseconds, counter, device id; compared as a tuple. Stored verbatim. */
@Serializable
data class Hlc(val wall: Long, val counter: Int, val dev: String) : Comparable<Hlc> {
    override fun compareTo(other: Hlc): Int = compareValuesBy(this, other, Hlc::wall, Hlc::counter, Hlc::dev)
}

enum class RecordKind(val code: String) {
    FOLDER("f"), DOCUMENT("d"), PAGE("p"), TEXT("t");

    companion object {
        fun of(code: String): RecordKind = entries.first { it.code == code }
    }
}

/** One record; its rid on the server is the syncId, with a "t" suffix for a page's text record. */
data class RecordKey(val kind: RecordKind, val syncId: String) {
    val rid: String get() = if (kind == RecordKind.TEXT) syncId + "t" else syncId
}

/** A field value with the clock that wrote it. */
@Serializable
data class Clocked<T>(val value: T, val clock: Hlc)

// ---- record bodies (plaintext; §5.1) -------------------------------------------------------------------------------

@Serializable
sealed interface RecordBody

@Serializable
@SerialName("f")
data class FolderBody(
    val name: Clocked<String>,
    val parent: Clocked<String?>,             // parent folder syncId, null = root
) : RecordBody

@Serializable
@SerialName("d")
data class DocumentBody(
    val title: Clocked<String>,
    val folder: Clocked<String?>,             // folder syncId, null = root
    val pinned: Clocked<Boolean>,
    val trashedAt: Clocked<Long?>,
    val scriptOverride: Clocked<String?>,
    val updatedAt: Clocked<Long>,             // max-register
    val pageOrder: Clocked<List<String>>,     // page syncIds, one LWW register
    val createdAt: Long,                      // immutable
) : RecordBody

@Serializable
data class PageSource(val bid: String, val file: String, val w: Int, val h: Int, val bytes: Long, val origin: String)

/** [crop] is the stored crop JSON (Codecs), null = uncropped. */
@Serializable
data class PageGeometry(val rotation: Int, val crop: String?)

@Serializable
data class PageLook(val filter: String, val brightness: Float, val contrast: Float)

@Serializable
@SerialName("p")
data class PageBody(
    val doc: Clocked<String>,                 // document syncId
    val source: Clocked<PageSource>,
    val geometry: Clocked<PageGeometry>,
    val look: Clocked<PageLook>,
) : RecordBody

/** [lines] is the stored line JSON (Codecs). [editedAt] null = OCR output. */
@Serializable
data class TextContent(
    val script: String,
    val text: String,
    val lines: String,
    val imageW: Int,
    val imageH: Int,
    val engine: String,
    val recognizedAt: Long,
    val editedAt: Long?,
)

/**
 * A page's text record. [content] null = the text was cleared (a retake). [basis] is the later of the page's source
 * and geometry clocks when the text was made; [clock] is the text's own clock.
 */
@Serializable
@SerialName("t")
data class TextBody(val content: TextContent?, val basis: Hlc, val clock: Hlc) : RecordBody

// ---- push --------------------------------------------------------------------------------------------------------

/** [cr] is the creation clock; [localVer] is captured for [PushAck.Record]. */
data class OutgoingRecord(
    val key: RecordKey,
    val cr: Hlc,
    val body: RecordBody,
    val localVer: Long,
    val baseSeq: Long,
    val sentAt: Long?,
)

data class OutgoingTombstone(val key: RecordKey, val clock: Hlc, val baseSeq: Long)

/** [ownTrash]: this phone trashed it (the trashedAt clock is this device's), so its own retention applies. */
data class PurgeCandidate(
    val syncId: String,
    val baseSeq: Long,
    val trashedAt: Clocked<Long?>,
    val ownTrash: Boolean,
    val markedAt: Long,
)

sealed interface PushAck {
    /** The record was written at [seq]; it is clean unless it changed after [localVer] was read. */
    data class Record(val key: RecordKey, val seq: Long, val localVer: Long) : PushAck
    /** The tombstone was written at [seq]; null = nothing was written (the server had no record, or a tombstone). */
    data class Tombstone(val key: RecordKey, val seq: Long?) : PushAck
    /**
     * The purge candidate became a tombstone at [seq]: the document is deleted here through the normal delete path,
     * which tombstones its pages and text, and its own tombstone is marked pushed.
     */
    data class Purged(val syncId: String, val seq: Long) : PushAck
    /** The server's copy did not allow the purge; the mark is dropped (the caller applies the server's record). */
    data class PurgeCancelled(val syncId: String) : PushAck
}

// ---- pull --------------------------------------------------------------------------------------------------------

data class IncomingRecord(val key: RecordKey, val seq: Long, val cr: Hlc, val body: RecordBody)

/** Only tombstones that decrypted reach this point (§5.4). */
data class IncomingTombstone(val key: RecordKey, val seq: Long, val clock: Hlc)

/**
 * [absent]: syncIds a full reconcile found missing from the server; folders and documents waiting for one of them
 * as their parent go to the root (§5.4).
 */
data class IncomingBatch(
    val records: List<IncomingRecord> = emptyList(),
    val tombstones: List<IncomingTombstone> = emptyList(),
    val absent: Set<String> = emptySet(),
)

/** Downloaded sources by bid (= fileKey), each a file in loose staging; ones no page takes stay there for the sweep. */
data class FileMoves(val staged: Map<String, File> = emptyMap())

/**
 * [applied]: records written (fields that lost to a newer local clock count too). [deleted]: entities removed by
 * tombstones. [pending]: records now waiting. [dropped]: text records for an older basis. [needBlobs]: sources the
 * waiting pages need.
 */
data class ApplyResult(val applied: Int, val deleted: Int, val pending: Int, val dropped: Int, val needBlobs: Set<String>)

// ---- state -------------------------------------------------------------------------------------------------------

enum class SyncMode { OFF, ON, PURGING, NEEDS_KEY, INCOMPLETE, FROZEN, UNAVAILABLE }

enum class DetachReason { SIGN_OUT, BACKUP_OFF, DEVICE_REMOVED, BACKUP_RESET, TRANSFER, ACCOUNT_GONE }

enum class BlobState { LOCAL, UPLOADING, UPLOADED, REMOTE, DOWNLOADING, MISSING, WAITING_GC }

/** sync_state (§5.3). */
data class SyncStateRow(
    val accountBound: Boolean = false,
    val boundUid: String? = null,
    val deviceId: String? = null,
    val boundBackupId: String? = null,
    val pendingBackupId: String? = null,
    val backupOn: Boolean = false,
    val useMobileData: Boolean = false,
    val onlyWhileCharging: Boolean = false,
    val mode: SyncMode = SyncMode.OFF,
    val detachReason: DetachReason? = null,
    val detachedAt: Hlc? = null,
    val purgeRequestedAt: Long? = null,
    val cursor: Long = 0,
    val maxAckedSeq: Long = 0,
    val serverEpoch: Long = 0,
    val keyEpoch: Long = 0,
    val compactedSeen: Long = 0,
    val lastPassAt: Long? = null,
    val lastFullReconcileAt: Long? = null,
    val serverTimeAt: Long? = null,
    val serverTimeElapsed: Long? = null,
    val restoredAt: Long? = null,
    val restoreAllowance: Long? = null,
    val blobOkSeen: Boolean = false,
    val breakerDay: Long? = null,
    val breakerReads: Long = 0,
    val breakerWrites: Long = 0,
    val breakerUpBytes: Long = 0,
    val breakerDownBytes: Long = 0,
)

/** A page source to upload: [source] is pages/<fileKey>/<sourceFile>. */
data class BlobWork(
    val fileKey: String,
    val source: File,
    val sourceBytes: Long,
    val state: BlobState,
    val sessionUri: String?,
    val encSize: Long?,
    val md5: String?,
    val attempts: Int,
)

data class HeldTombstone(val key: RecordKey, val clock: Hlc)

data class LocalRecordInfo(val key: RecordKey, val baseSeq: Long, val dirty: Boolean, val tombstone: Boolean)

data class SyncCounts(
    val rows: Int,
    val dirty: Int,
    val tombstones: Int,
    val heldTombstones: Int,
    val purgeMarks: Int,
    val pending: Int,
    val blobs: Map<BlobState, Int>,
    val events: Int,
)
