package heycam.core.data

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import heycam.core.common.Clock
import heycam.core.common.DispatcherProvider
import heycam.core.common.HeycamLog
import heycam.core.data.db.DocumentEntity
import heycam.core.data.db.FolderEntity
import heycam.core.data.db.HeycamDatabase
import heycam.core.data.db.PageEntity
import heycam.core.data.db.PageTextEntity
import heycam.core.data.db.SyncBlobEntity
import heycam.core.data.db.SyncEventEntity
import heycam.core.data.db.SyncFieldEntity
import heycam.core.data.db.SyncPendingEntity
import heycam.core.data.db.SyncRowEntity
import heycam.core.data.db.SyncStateEntity
import heycam.core.data.db.SyncTombstoneEntity
import heycam.core.model.DocumentId
import heycam.core.model.TextStatus
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Milliseconds since boot, deep sleep included (SystemClock.elapsedRealtime in the app). */
internal fun interface ElapsedRealtime { fun millis(): Long }

/**
 * [SyncStore] over heycam.db. The capture triggers (db/SyncTriggers.kt) record local changes; this class reads them
 * for the push and writes what the server sent, with capture off, in one transaction per call.
 */
@Singleton
internal class RoomSyncStore @Inject constructor(
    private val db: HeycamDatabase,
    private val fileStore: FileStore,
    private val dirs: StorageDirs,
    private val lock: StorageLock,
    private val clock: Clock,
    private val elapsed: ElapsedRealtime,
    private val dispatchers: DispatcherProvider,
    private val log: HeycamLog,
) : SyncStore {

    private val folderDao = db.folderDao()
    private val docDao = db.documentDao()
    private val pageDao = db.pageDao()
    private val textDao = db.pageTextDao()
    private val syncDao = db.syncDao()

    // ---- state -------------------------------------------------------------------------------------------------------

    override suspend fun state(): SyncStateRow = withContext(dispatchers.io) { syncDao.state().toRow() }

    override suspend fun updateState(block: (SyncStateRow) -> SyncStateRow) = withContext(dispatchers.io) {
        db.withWriteTransaction { syncDao.saveState(block(syncDao.state().toRow()).toEntity()) }
    }

    override suspend fun bindDevice(deviceId: String) = withContext(dispatchers.io) {
        require(deviceId.isNotEmpty()) { "device id is empty" }
        db.withWriteTransaction {
            syncDao.setDev(deviceId)
            syncDao.saveState(syncDao.state().copy(deviceId = deviceId))
            syncDao.claimRows(deviceId)
            syncDao.claimFields(deviceId)
            syncDao.claimTombstones(deviceId)
        }
    }

    // ---- push --------------------------------------------------------------------------------------------------------

    override suspend fun dirtyRecords(limit: Int): List<OutgoingRecord> = withContext(dispatchers.io) {
        if (limit <= 0) return@withContext emptyList()
        db.withWriteTransaction {
            val dev = syncDao.ctx().dev
            val out = mutableListOf<OutgoingRecord>()
            var skipped = 0
            while (out.size < limit) {
                // Returned and skipped rows stay dirty, so they are paged past; rows marked clean drop out by themselves.
                val rows = syncDao.dirtyRows(limit - out.size, out.size + skipped)
                if (rows.isEmpty()) break
                for (row in rows) {
                    when (val record = outgoing(row, dev)) {
                        null -> skipped++
                        LOCAL_ONLY -> syncDao.markClean(row.entity, row.syncId)
                        else -> out += record
                    }
                }
            }
            out
        }
    }

    /** The record for a dirty row; [LOCAL_ONLY] for text that stays on this phone; null when its row is gone. */
    private suspend fun outgoing(row: SyncRowEntity, dev: String): OutgoingRecord? {
        val key = RecordKey(RecordKind.of(row.entity), row.syncId)
        val clocks = clocks(row)
        val body: RecordBody = when (key.kind) {
            RecordKind.FOLDER -> {
                val folder = folderDao.get(row.localId) ?: return null
                val parent = folder.parentId?.let { folderDao.get(it)?.syncId }
                FolderBody(Clocked(folder.name, clocks["name"]), Clocked(parent, clocks["parent"]))
            }
            RecordKind.DOCUMENT -> {
                val doc = docDao.get(row.localId) ?: return null
                documentBody(doc, clocks)
            }
            RecordKind.PAGE -> {
                val page = pageDao.get(row.localId) ?: return null
                val doc = docDao.get(page.documentId) ?: return null
                pageBody(page, doc.syncId, clocks)
            }
            RecordKind.TEXT -> {
                val page = pageDao.get(row.localId) ?: return null
                val pageRow = syncDao.row(PAGE, page.syncId) ?: return null
                val basis = basisOf(clocks(pageRow))
                val text = textDao.get(page.id)
                // §5.1: OCR text is pushed only by the phone that owns the basis, or when the user edited it.
                if (text?.textEditedAt == null && basis.dev != dev) return LOCAL_ONLY
                // Text read or typed before the page's current source or geometry: every other phone drops text for
                // an older basis (§5.4), so it stays here, clean. OCR saved for the new edits stamps it again
                // (sync_page_text_au), as does an edit. With auto-text off nothing re-reads it, so text typed before
                // a crop or turn stays on this phone only.
                if (text != null && clocks[TEXT_FIELD] < basis) return LOCAL_ONLY
                TextBody(text?.let(::textContent), basis, clocks[TEXT_FIELD])
            }
        }
        return OutgoingRecord(key, row.cr(), body, row.localVer, row.baseSeq, row.sentAt)
    }

    private suspend fun documentBody(doc: DocumentEntity, clocks: Clocks): DocumentBody {
        val local = pageDao.pagesOf(doc.id).map { it.syncId }
        return DocumentBody(
            title = Clocked(doc.title, clocks["title"]),
            folder = Clocked(doc.folderId?.let { folderDao.get(it)?.syncId }, clocks["folder"]),
            pinned = Clocked(doc.pinned, clocks["pinned"]),
            trashedAt = Clocked(doc.trashedAt, clocks["trashedAt"]),
            scriptOverride = Clocked(doc.scriptOverride, clocks["scriptOverride"]),
            updatedAt = Clocked(doc.updatedAt, clocks["updatedAt"]),
            // Pages still on their way keep their places, so a local reorder cannot push them out (§5.4); deleted
            // ones never come back this way.
            pageOrder = Clocked(withAnchors(local, anchorOf(doc.syncId)?.let { withoutDeleted(it) }), clocks["pageOrder"]),
            createdAt = doc.createdAt,
        )
    }

    override suspend fun unpushedTombstones(limit: Int): List<OutgoingTombstone> = withContext(dispatchers.io) {
        syncDao.unpushedTombstones(limit).map { OutgoingTombstone(it.key(), it.hlc(), it.baseSeq) }
    }

    override suspend fun purgeCandidates(limit: Int): List<PurgeCandidate> = withContext(dispatchers.io) {
        db.withReadTransaction {
            val dev = syncDao.ctx().dev
            syncDao.purgeMarks(limit).mapNotNull { mark ->
                val doc = docDao.bySyncId(mark.syncId) ?: return@mapNotNull null
                val row = syncDao.row(DOCUMENT, mark.syncId) ?: return@mapNotNull null
                val trashedAt = clocks(row)["trashedAt"]
                PurgeCandidate(mark.syncId, row.baseSeq, Clocked(doc.trashedAt, trashedAt), trashedAt.dev == dev, mark.markedAt)
            }
        }
    }

    override suspend fun markSent(items: List<RecordKey>) = withContext(dispatchers.io) {
        if (items.isEmpty()) return@withContext
        db.withWriteTransaction {
            val at = clock.now().toEpochMilli()
            items.forEach { syncDao.markSent(it.kind.code, it.syncId, at) }
        }
    }

    override suspend fun markPushed(acks: List<PushAck>) = withContext(dispatchers.io) {
        if (acks.isEmpty()) return@withContext
        lock.withLock {
            withContext(NonCancellable) {
                val doomed = db.withWriteTransaction {
                    val doomed = mutableListOf<String>()
                    for (ack in acks) when (ack) {
                        is PushAck.Record -> syncDao.markPushed(ack.key.kind.code, ack.key.syncId, ack.seq, ack.localVer)
                        is PushAck.Tombstone ->
                            if (ack.seq == null) syncDao.deleteTombstone(ack.key.kind.code, ack.key.syncId)
                            else syncDao.markTombstonePushed(ack.key.kind.code, ack.key.syncId, ack.seq)
                        is PushAck.Purged -> docDao.bySyncId(ack.syncId)?.let { doc ->
                            // The normal delete path, capture on: the document's pages and text are tombstoned for
                            // later pushes, and its own tombstone is already on the server.
                            doomed += pageDao.pagesOf(doc.id).map { it.fileKey }
                            textDao.deleteForDocuments(listOf(doc.id))
                            docDao.delete(listOf(doc.id))
                            syncDao.markTombstonePushed(DOCUMENT, ack.syncId, ack.seq)
                        }
                        is PushAck.PurgeCancelled -> syncDao.deletePurge(ack.syncId)
                    }
                    doomed
                }
                doomed.forEach { FileOps.delete(fileStore.pageDir(it)) }
            }
        }
    }

    // ---- pull --------------------------------------------------------------------------------------------------------

    override suspend fun apply(batch: IncomingBatch, files: FileMoves): ApplyResult = withContext(dispatchers.io) {
        batch.records.forEach { require(it.body.kind == it.key.kind) { "record ${it.key.rid}: body is not a ${it.key.kind}" } }
        files.staged.forEach { (bid, file) ->
            require(PageFiles.isFileKey(bid)) { "not a blob id" }
            require(file.isFile && FileOps.isInside(dirs.looseStaging, file)) { "downloaded files must be in loose staging" }
        }
        lock.withLock {
            // As in RoomDocumentRepository.withFileMoves: once the lock is held, rows and files are saved or rolled
            // back together, even if the caller is cancelled.
            withContext(NonCancellable) {
                val moves = StagedMoves(log, TAG)
                val outcome: Outcome = try {
                    db.withWriteTransaction { Applier(batch, files, moves).run() }
                } catch (t: Throwable) {
                    moves.rollback()
                    throw t
                }
                outcome.deadDirs.forEach { FileOps.delete(fileStore.pageDir(it)) }
                outcome.result
            }
        }
    }

    override suspend fun observeHlc(remote: Hlc) = withContext(dispatchers.io) {
        db.withWriteTransaction {
            val ctx = syncDao.ctx()
            val estimate = serverEstimate(syncDao.state()) ?: (clock.now().toEpochMilli() + ctx.wallOffset)
            if (remote.wall > estimate + FAR_FUTURE_MS) {
                // Used verbatim for merging, but it must not drag this phone's clock a day or more ahead (§5.4).
                event("clock_ahead", null)
            } else if (remote.wall > ctx.hlcWall || (remote.wall == ctx.hlcWall && remote.counter > ctx.hlcCounter)) {
                syncDao.setHlc(remote.wall, remote.counter)
            }
        }
    }

    /** The latest server time read back, moved on by the time elapsed since; null before any was read. */
    private fun serverEstimate(state: SyncStateEntity): Long? {
        val at = state.serverTimeAt ?: return null
        val then = state.serverTimeElapsed ?: return null
        return at + (elapsed.millis() - then)
    }

    override suspend fun setWallOffset(offsetMs: Long) = withContext(dispatchers.io) {
        syncDao.setWallOffset(minOf(0L, offsetMs))
    }

    override suspend fun tick(): Hlc = withContext(dispatchers.io) {
        db.withWriteTransaction {
            syncDao.bumpHlc()
            syncDao.ctx().let { Hlc(it.hlcWall, it.hlcCounter, it.dev) }
        }
    }

    // ---- blobs -------------------------------------------------------------------------------------------------------

    override suspend fun blobsToUpload(limit: Int): List<BlobWork> = withContext(dispatchers.io) {
        db.withWriteTransaction {
            syncDao.deleteOrphanBlobs()
            syncDao.blobsToUpload(limit).map { row ->
                BlobWork(
                    fileKey = row.fileKey,
                    source = File(fileStore.pageDir(row.fileKey), row.sourceFile),
                    sourceBytes = row.sourceBytes,
                    state = enumOr(row.state, BlobState.LOCAL),
                    sessionUri = row.sessionUri,
                    encSize = row.encSize,
                    md5 = row.md5,
                    attempts = row.attempts,
                )
            }
        }
    }

    override suspend fun blobsToDownload(limit: Int): List<String> = withContext(dispatchers.io) {
        db.withWriteTransaction {
            syncDao.deleteOrphanBlobs()
            syncDao.blobsToDownload(limit)
        }
    }

    /**
     * Null arguments keep what is stored. LOCAL starts over: the stored session, size and md5 are cleared, because a
     * re-encrypted file differs in every byte and must never resume an old upload session (§5.5).
     */
    override suspend fun setBlobState(
        fileKey: String,
        state: BlobState,
        sessionUri: String?,
        encSize: Long?,
        md5: String?,
        error: String?,
    ) = withContext(dispatchers.io) {
        db.withWriteTransaction {
            val old = syncDao.blob(fileKey)
            val fresh = state == BlobState.LOCAL
            syncDao.saveBlob(
                SyncBlobEntity(
                    fileKey = fileKey,
                    state = state.name,
                    encSize = encSize ?: old?.encSize.takeUnless { fresh },
                    md5 = md5 ?: old?.md5.takeUnless { fresh },
                    sessionUri = sessionUri ?: old?.sessionUri.takeUnless { fresh },
                    attempts = when {
                        error != null -> (old?.attempts ?: 0) + 1
                        state == BlobState.UPLOADED || state == BlobState.REMOTE -> 0
                        else -> old?.attempts ?: 0
                    },
                    lastError = error ?: old?.lastError.takeUnless { state == BlobState.UPLOADED || state == BlobState.REMOTE },
                    updatedAt = clock.now().toEpochMilli(),
                ),
            )
        }
    }

    // ---- detach, reset, removal ----------------------------------------------------------------------------------

    override suspend fun detach(reason: DetachReason, detachedAt: Hlc) = withContext(dispatchers.io) {
        db.withWriteTransaction {
            if (reason == DetachReason.BACKUP_RESET || reason == DetachReason.ACCOUNT_GONE) resetLocked()
            var state = syncDao.state().copy(
                backupOn = false,
                mode = SyncMode.OFF.name,
                detachReason = reason.name,
                detachedWall = detachedAt.wall,
                detachedCounter = detachedAt.counter,
                detachedDev = detachedAt.dev,
            )
            when (reason) {
                DetachReason.SIGN_OUT -> state = state.copy(accountBound = false)
                DetachReason.ACCOUNT_GONE -> state = state.copy(accountBound = false, boundUid = null)
                DetachReason.TRANSFER -> {
                    // The device id belonged to the old phone; this one gets its own, and claims what it makes until then.
                    state = state.copy(accountBound = false, deviceId = null)
                    syncDao.setDev("")
                }
                else -> Unit
            }
            syncDao.saveState(state)
        }
    }

    override suspend fun heldTombstones(): List<HeldTombstone> = withContext(dispatchers.io) {
        syncDao.heldTombstones().map { HeldTombstone(it.key(), it.hlc()) }
    }

    override suspend fun releaseHeld(deleteFromBackup: Boolean) = withContext(dispatchers.io) {
        if (deleteFromBackup) syncDao.releaseHeld() else syncDao.dropHeld()
    }

    override suspend fun removeDownloaded(): Int = withContext(dispatchers.io) {
        lock.withLock {
            withContext(NonCancellable) {
                val (count, doomed) = db.withWriteTransaction { removeDownloadedLocked() }
                doomed.forEach { FileOps.delete(fileStore.pageDir(it)) }
                count
            }
        }
    }

    /** Deletes, with capture off (no tombstones), what another phone made; see [SyncStore.removeDownloaded]. */
    private suspend fun removeDownloadedLocked(): Pair<Int, List<String>> {
        syncDao.setApplying(true)
        val dev = syncDao.ctx().dev
        val foreign = syncDao.rows().filter { it.createdDev != dev && it.entity != TEXT }.groupBy({ it.entity }, { it.localId })
        val foreignPages = foreign[PAGE].orEmpty().toSet()
        val doomed = mutableListOf<String>()
        var count = 0
        val touched = mutableSetOf<Long>()
        for (page in pageDao.get(foreignPages.toList())) {
            doomed += page.fileKey
            forgetPage(page)
            textDao.delete(listOf(page.id))
            pageDao.delete(listOf(page.id))
            touched += page.documentId
            count++
        }
        for (docId in foreign[DOCUMENT].orEmpty()) {
            val doc = docDao.get(docId) ?: continue
            if (pageDao.pagesOf(doc.id).isNotEmpty()) continue        // it still holds pages made here
            forget(DOCUMENT, doc.syncId)
            syncDao.deletePurge(doc.syncId)
            docDao.delete(listOf(doc.id))
            touched -= doc.id
            count++
        }
        touched.forEach { docId -> renumber(docId, pageDao.pagesOf(docId)) }
        // Folders bottom-up: one that still holds a document or a folder made here stays.
        val foreignFolders = foreign[FOLDER].orEmpty().toMutableSet()
        var removed: Boolean
        do {
            removed = false
            val all = folderDao.all()
            for (folder in all.filter { it.id in foreignFolders }) {
                val inUse = all.any { it.parentId == folder.id } || docDao.countInFolder(folder.id) > 0
                if (inUse) continue
                forget(FOLDER, folder.syncId)
                folderDao.delete(folder.id)
                foreignFolders -= folder.id
                removed = true
                count++
            }
        } while (removed)
        syncDao.deleteAllPending()
        syncDao.deleteDownloadBlobs()
        syncDao.saveState(syncDao.state().copy(cursor = 0))
        syncDao.setApplying(false)
        return count to doomed
    }

    override suspend fun resetForNewAccount() = withContext(dispatchers.io) {
        db.withWriteTransaction { resetLocked() }
    }

    private suspend fun resetLocked() {
        syncDao.unpushAll()
        syncDao.deleteBlobs()
        syncDao.deleteTombstones()
        syncDao.deletePurges()
        syncDao.deleteAllPending()
        syncDao.saveState(
            syncDao.state().copy(
                cursor = 0, maxAckedSeq = 0, keyEpoch = 0, boundBackupId = null,
                // Per backup as well: the next backup's first restore gets its own allowance (§5.9), and only a blob
                // of that backup proves the key before one is marked bad (§5.8).
                compactedSeen = 0, restoredAt = null, restoreAllowance = null, blobOkSeen = false,
            ),
        )
    }

    override suspend fun localRecordIndex(): Map<String, LocalRecordInfo> = withContext(dispatchers.io) {
        db.withReadTransaction {
            val index = LinkedHashMap<String, LocalRecordInfo>()
            syncDao.rows().forEach { row ->
                val key = RecordKey(RecordKind.of(row.entity), row.syncId)
                index[key.rid] = LocalRecordInfo(key, row.baseSeq, dirty = row.localVer > row.pushedVer, tombstone = false)
            }
            syncDao.tombstones().forEach { t ->
                val key = t.key()
                index[key.rid] = LocalRecordInfo(key, t.baseSeq, dirty = !t.pushed, tombstone = true)
            }
            index
        }
    }

    override suspend fun counts(): SyncCounts = withContext(dispatchers.io) {
        db.withReadTransaction {
            val c = syncDao.counts()
            val blobs = syncDao.blobCounts().associate { enumOr(it.state, BlobState.LOCAL) to it.count }
            SyncCounts(c.rowCount, c.dirty, c.tombstones, c.heldTombstones, c.purgeMarks, c.pending, blobs, c.events)
        }
    }

    override suspend fun recordEvent(kind: String, code: String?) = withContext(dispatchers.io) {
        db.withWriteTransaction { event(kind, code) }
    }

    private suspend fun event(kind: String, code: String?) {
        syncDao.insertEvent(SyncEventEntity(at = clock.now().toEpochMilli(), kind = kind, code = code))
        syncDao.trimEvents(EVENTS_KEPT)
    }

    override fun observeNotBackedUp(): Flow<Set<DocumentId>> =
        syncDao.observeNotBackedUp().map { ids -> ids.mapTo(mutableSetOf(), ::DocumentId) }.distinctUntilChanged()

    // ---- shared helpers ------------------------------------------------------------------------------------------

    /** Field clocks of one record; a field never stamped has the creation clock. */
    private class Clocks(val cr: Hlc, fields: List<SyncFieldEntity>) {
        private val byName = fields.associate { it.field to Hlc(it.wall, it.counter, it.dev) }
        operator fun get(field: String): Hlc = byName[field] ?: cr
    }

    private suspend fun clocks(row: SyncRowEntity) = Clocks(row.cr(), syncDao.fields(row.entity, row.syncId))

    /** §5.1: the later of the page's source and geometry clocks. */
    private fun basisOf(page: Clocks): Hlc = maxOf(page["source"], page["geometry"])

    /** The pageOrder last received for a document whose pages have not all arrived yet (kept in sync_pending). */
    private suspend fun anchorOf(docSyncId: String): List<String>? =
        syncDao.pendingByRid(docSyncId)?.let { runCatching { decode(it.payload).body as? DocumentBody }.getOrNull() }?.pageOrder?.value

    /** [pageIds] without the pages deleted for good here (a tombstone, this phone's or received). */
    private suspend fun withoutDeleted(pageIds: List<String>): List<String> {
        if (pageIds.isEmpty()) return pageIds
        val dead = syncDao.deleted(PAGE, pageIds.distinct()).toSet()
        return if (dead.isEmpty()) pageIds else pageIds.filter { it !in dead }
    }

    private suspend fun forget(entity: String, syncId: String) {
        syncDao.deleteFields(entity, syncId)
        syncDao.deleteRow(entity, syncId)
    }

    private suspend fun forgetPage(page: PageEntity) {
        forget(PAGE, page.syncId)
        forget(TEXT, page.syncId)
    }

    private suspend fun renumber(documentId: Long, ordered: List<PageEntity>) {
        pageDao.parkIndices(documentId)
        ordered.forEachIndexed { i, page -> pageDao.setIndex(page.id, i) }
    }

    private fun pageBody(page: PageEntity, docSyncId: String, clocks: Clocks) = PageBody(
        doc = Clocked(docSyncId, clocks["doc"]),
        source = Clocked(page.source(), clocks["source"]),
        geometry = Clocked(page.geometry(), clocks["geometry"]),
        look = Clocked(page.look(), clocks["look"]),
    )

    private fun textContent(text: PageTextEntity) = TextContent(
        script = text.script,
        text = text.text,
        lines = text.linesJson,
        imageW = text.imageW,
        imageH = text.imageH,
        engine = text.engine,
        recognizedAt = text.recognizedAt,
        editedAt = text.textEditedAt,
    )

    // ---- apply -------------------------------------------------------------------------------------------------------

    private class Outcome(val result: ApplyResult, val deadDirs: List<String>)

    private sealed interface Step {
        data object Applied : Step
        data object Dropped : Step
        data class Wait(val waitsFor: String) : Step
    }

    /**
     * One apply() call: tombstones first (a delete is final), then every received or waiting record in kind order,
     * repeated until nothing more applies; then page order, the waiting list and the folder repairs.
     */
    private inner class Applier(private val batch: IncomingBatch, private val files: FileMoves, private val moves: StagedMoves) {
        private val now = clock.now().toEpochMilli()
        private val candidates = LinkedHashMap<String, Waiting>()
        private val waits = HashMap<String, String>()
        private val stored = HashMap<String, SyncPendingEntity>()
        /** Waiting document records whose document is here: kept only to place pages still on their way. */
        private val anchors = HashSet<String>()
        private val deadDirs = mutableListOf<String>()
        private val needBlobs = mutableSetOf<String>()
        /** Page order of each touched document before this call, by page syncId. */
        private val orderBefore = HashMap<Long, List<String>>()
        /** Documents whose received pageOrder is at least as new as the local one: that list orders their pages. */
        private val orderWinners = HashMap<Long, List<String>>()
        /** Document records applied in this call, kept as anchors while some of their pages are still missing. */
        private val appliedDocs = HashMap<String, Waiting>()
        /** Fields set to the root because their parent is gone from the server: stamped as local changes. */
        private val rootRepairs = mutableListOf<Pair<String, String>>()
        /**
         * What the server no longer has (a full reconcile's absent set, folders deleted in this call): a record waiting
         * for one of these folders goes to the root, and no order list waits for one of these pages.
         */
        private val gone = HashSet(batch.absent)
        private var foldersChanged = false
        private var tempIndex = Int.MIN_VALUE / 2
        private var applied = 0
        private var deleted = 0
        private var dropped = 0

        suspend fun run(): Outcome {
            syncDao.setApplying(true)
            syncDao.pending().forEach { p ->
                val waiting = runCatching { decode(p.payload) }.getOrNull()
                if (waiting == null) {
                    // Never block the feed on one unreadable entry; a full reconcile brings the record back.
                    syncDao.deletePending(p.rid)
                    event("pending_unreadable", p.kind)
                    return@forEach
                }
                stored[p.rid] = p
                candidates[p.rid] = waiting
                if (p.kind == DOCUMENT && docDao.bySyncId(p.rid) != null) anchors += p.rid
            }
            for (r in batch.records) {
                val old = candidates[r.key.rid]
                if (old == null || old.seq <= r.seq) {
                    candidates[r.key.rid] = Waiting(r.key.kind.code, r.key.syncId, r.seq, r.cr, r.body, now)
                    anchors -= r.key.rid
                }
            }
            batch.tombstones.sortedBy { KINDS.indexOf(it.key.kind.code) }.forEach { applyTombstone(it) }
            // A delete made here or received earlier wins over a received record (tombstones are final, §5.4).
            candidates.values.filter { locallyDeleted(it) }.forEach {
                candidates.remove(it.rid)
                dropped++
            }

            var progress = true
            while (progress) {
                progress = false
                for (kind in KINDS) {
                    for (record in candidates.values.filter { it.kind == kind }) {
                        when (val step = applyRecord(record)) {
                            Step.Applied -> {
                                candidates.remove(record.rid)
                                waits.remove(record.rid)
                                if (record.rid !in anchors) applied++
                                progress = true
                            }
                            Step.Dropped -> {
                                candidates.remove(record.rid)
                                dropped++
                            }
                            is Step.Wait -> waits[record.rid] = step.waitsFor
                        }
                    }
                }
            }

            orderPages()
            saveWaiting()
            syncDao.setApplying(false)
            // Repairs are local changes: the triggers stamp and dirty them, so every phone ends with the same result.
            rootRepairs.forEach { (entity, syncId) -> stampLocal(entity, syncId, if (entity == FOLDER) "parent" else "folder") }
            if (foldersChanged) repairFolders()
            val result = ApplyResult(applied, deleted, candidates.size, dropped, needBlobs)
            return Outcome(result, deadDirs)
        }

        // ---- tombstones ----

        private suspend fun locallyDeleted(w: Waiting): Boolean = when (val body = w.body) {
            is PageBody -> syncDao.tombstone(PAGE, w.syncId) != null || syncDao.tombstone(DOCUMENT, body.doc.value) != null
            is TextBody -> syncDao.tombstone(PAGE, w.syncId) != null
            else -> syncDao.tombstone(w.kind, w.syncId) != null
        }

        /**
         * The server has the delete, so nothing is left to push. Its row is kept, pushed, like this phone's own pushed
         * deletes (and dropped with them after the compaction horizon, §5.7): a record that arrives in a later call,
         * such as a page order another phone wrote before it saw the delete, then never waits for what is gone.
         */
        private suspend fun applyTombstone(t: IncomingTombstone) {
            val entity = t.key.kind.code
            val syncId = t.key.syncId
            syncDao.saveTombstone(
                SyncTombstoneEntity(entity, syncId, t.clock.wall, t.clock.counter, t.clock.dev, pushed = true, baseSeq = t.seq, held = false),
            )
            candidates.remove(t.key.rid)
            when (t.key.kind) {
                RecordKind.FOLDER -> {
                    folderDao.bySyncId(syncId)?.let { deleteFolder(it) }
                    gone += syncId
                }
                RecordKind.DOCUMENT -> {
                    docDao.bySyncId(syncId)?.let { deleteDocument(it) }
                    candidates.values.filter { (it.body as? PageBody)?.doc?.value == syncId }.forEach {
                        candidates.remove(it.rid)
                        candidates.remove(it.syncId + "t")
                    }
                }
                RecordKind.PAGE -> {
                    pageDao.bySyncId(syncId)?.let { deletePage(it) }
                    candidates.remove(syncId + "t")
                    // A deleted page no longer holds a place in any order list still waiting for its pages.
                    candidates.values.filter { (it.body as? DocumentBody)?.pageOrder?.value?.contains(syncId) == true }.forEach {
                        val body = it.body as DocumentBody
                        candidates[it.rid] = it.copy(body = body.copy(pageOrder = body.pageOrder.copy(value = body.pageOrder.value - syncId)))
                    }
                }
                RecordKind.TEXT -> pageDao.bySyncId(syncId)?.let { page ->
                    textDao.delete(listOf(page.id))
                    resetTextStatus(page)
                }
            }
            forget(entity, syncId)
        }

        /** Documents inside go to the root and sub-folders up a level, as local changes; the folder itself goes. */
        private suspend fun deleteFolder(folder: FolderEntity) {
            val parent = folder.parentId?.takeIf { folderDao.get(it) != null }
            syncDao.setApplying(false)
            docDao.moveAllFromFolder(folder.id, null)
            folderDao.reparentChildren(folder.id, parent)
            syncDao.setApplying(true)
            folderDao.delete(folder.id)
            foldersChanged = true
            deleted++
        }

        private suspend fun deleteDocument(doc: DocumentEntity) {
            for (page in pageDao.pagesOf(doc.id)) {
                deadDirs += page.fileKey
                forgetPage(page)
            }
            syncDao.deletePurge(doc.syncId)
            textDao.deleteForDocuments(listOf(doc.id))
            docDao.delete(listOf(doc.id))
            orderBefore.remove(doc.id)
            orderWinners.remove(doc.id)
            deleted++
        }

        private suspend fun deletePage(page: PageEntity) {
            touch(page.documentId)
            deadDirs += page.fileKey
            forgetPage(page)
            textDao.delete(listOf(page.id))
            pageDao.delete(listOf(page.id))
            deleted++
        }

        // ---- records ----

        private suspend fun applyRecord(w: Waiting): Step = when (val body = w.body) {
            is FolderBody -> applyFolder(w, body)
            is DocumentBody -> applyDocument(w, body)
            is PageBody -> applyPage(w, body)
            is TextBody -> applyText(w, body)
        }

        private suspend fun applyFolder(w: Waiting, body: FolderBody): Step {
            val parentSyncId = body.parent.value
            val parent = parentSyncId?.let { folderDao.bySyncId(it) }
            val toRoot = parentSyncId != null && parent == null && folderGone(parentSyncId)
            if (parentSyncId != null && parent == null && !toRoot) return Step.Wait("parent:$parentSyncId")
            val existing = folderDao.bySyncId(w.syncId)
            val merge = Merge(FOLDER, w, existing?.let { syncDao.row(FOLDER, w.syncId) })
            val name = merge.pick("name", body.name, existing?.name)
            val parentId = merge.pick("parent", Clocked(parent?.id, body.parent.clock), existing?.parentId)
            val folder = existing?.copy(name = name, parentId = parentId)
                ?: FolderEntity(name = name, parentId = parentId, createdAt = w.cr.wall, syncId = w.syncId)
            val id = when {
                existing == null -> folderDao.insert(folder)
                folder != existing -> folder.id.also { folderDao.update(folder) }
                else -> existing.id
            }
            merge.save(id)
            if (toRoot && folder.parentId == null) rootRepairs += FOLDER to w.syncId
            foldersChanged = true
            return Step.Applied
        }

        private suspend fun applyDocument(w: Waiting, body: DocumentBody): Step {
            val folderSyncId = body.folder.value
            val folder = folderSyncId?.let { folderDao.bySyncId(it) }
            val toRoot = folderSyncId != null && folder == null && folderGone(folderSyncId)
            if (folderSyncId != null && folder == null && !toRoot) return Step.Wait("parent:$folderSyncId")
            val existing = docDao.bySyncId(w.syncId)
            // A document row is inserted only when its first page is here (§5.4); deleted pages are not waited for.
            if (existing == null && body.pageOrder.value.isNotEmpty() && !hasArrivingPage(w.syncId)) {
                livePages(body.pageOrder.value).firstOrNull()?.let { return Step.Wait("page:$it") }
            }
            val merge = Merge(DOCUMENT, w, existing?.let { syncDao.row(DOCUMENT, w.syncId) })
            val title = merge.pick("title", body.title, existing?.title)
            val folderId = merge.pick("folder", Clocked(folder?.id, body.folder.clock), existing?.folderId)
            val pinned = merge.pick("pinned", body.pinned, existing?.pinned)
            val trashedAt = merge.pick("trashedAt", body.trashedAt, existing?.trashedAt)
            val script = merge.pick("scriptOverride", body.scriptOverride, existing?.scriptOverride)
            val updatedAt = merge.maxRegister("updatedAt", body.updatedAt, existing?.updatedAt)
            val orderWins = merge.register("pageOrder", body.pageOrder.clock)
            val doc = existing?.copy(
                title = title, folderId = folderId, pinned = pinned, trashedAt = trashedAt, scriptOverride = script,
                updatedAt = updatedAt,
            ) ?: DocumentEntity(
                title = title, folderId = folderId, createdAt = body.createdAt, updatedAt = updatedAt, pinned = pinned,
                trashedAt = trashedAt, scriptOverride = script, syncId = w.syncId,
            )
            val id = when {
                existing == null -> docDao.insert(doc).also { orderBefore[it] = emptyList() }
                doc != existing -> doc.id.also { docDao.update(doc) }
                else -> existing.id
            }
            merge.save(id)
            // A restore or a new trash time elsewhere cancels this phone's purge mark.
            if (existing != null && existing.trashedAt != trashedAt) syncDao.deletePurge(w.syncId)
            if (toRoot && doc.folderId == null) rootRepairs += DOCUMENT to w.syncId
            touch(id)
            if (orderWins) orderWinners[id] = body.pageOrder.value
            appliedDocs[w.syncId] = w
            return Step.Applied
        }

        private suspend fun applyPage(w: Waiting, body: PageBody): Step {
            val existing = pageDao.bySyncId(w.syncId)
            val row = existing?.let { syncDao.row(PAGE, w.syncId) }
            val local = row?.let { clocks(it) }
            val source = body.source.value
            if (!PageFiles.isFileKey(source.bid) || !PageFiles.isSourceName(source.file)) return Step.Dropped
            // The source is asked for first: a new document is inserted only once one of its pages can be.
            val sourceWins = existing == null || local == null || body.source.clock > local["source"]
            if (sourceWins && existing?.fileKey != source.bid && !blobHere(source)) {
                needBlobs += source.bid
                if (syncDao.blob(source.bid)?.state !in setOf(BlobState.DOWNLOADING.name, BlobState.MISSING.name)) {
                    syncDao.saveBlob(SyncBlobEntity(fileKey = source.bid, state = BlobState.REMOTE.name, updatedAt = now))
                }
                return Step.Wait("blob:${source.bid}")
            }
            val docWins = existing == null || local == null || body.doc.clock > local["doc"]
            val doc = docDao.bySyncId(body.doc.value)
            if (docWins && doc == null) return Step.Wait("parent:${body.doc.value}")
            val merge = Merge(PAGE, w, row)
            val documentId = merge.pick("doc", Clocked(doc?.id, body.doc.clock), existing?.documentId)!!
            val chosenSource = merge.pick("source", body.source, existing?.source())!!
            val geometry = merge.pick("geometry", body.geometry, existing?.geometry())!!
            val look = merge.pick("look", body.look, existing?.look())!!
            if (existing == null || existing.fileKey != chosenSource.bid) placeSource(chosenSource)

            val page: PageEntity
            if (existing == null) {
                page = PageEntity(
                    documentId = documentId, pageIndex = tempIndex--, fileKey = chosenSource.bid,
                    sourceFile = chosenSource.file, sourceW = chosenSource.w, sourceH = chosenSource.h,
                    sourceBytes = chosenSource.bytes, origin = chosenSource.origin, rotation = geometry.rotation,
                    filter = look.filter, cropJson = geometry.crop, brightness = look.brightness, contrast = look.contrast,
                    editsVersion = 0, renderVersion = null, renderFile = null, renderW = 0, renderH = 0, renderBytes = 0,
                    thumbFile = null, textStatus = TextStatus.PENDING.name, textScript = null, syncId = w.syncId,
                )
                touch(documentId)
                merge.save(pageDao.insert(page))
            } else {
                val sourceChanged = existing.source() != chosenSource
                val geometryChanged = existing.geometry() != geometry
                val lookChanged = existing.look() != look
                val moved = existing.documentId != documentId
                if (moved) {
                    touch(existing.documentId)
                    touch(documentId)
                }
                val editsVersion = existing.editsVersion + if (sourceChanged || geometryChanged || lookChanged) 1 else 0
                var status = existing.textStatus
                if (sourceChanged || geometryChanged) {
                    // The text was read from another image or crop: OCR runs again unless a text record for the new
                    // basis arrives (the text phase below).
                    textDao.delete(listOf(existing.id))
                    if (status != TextStatus.SKIPPED.name) status = TextStatus.PENDING.name
                } else if (lookChanged) {
                    textDao.setEditsVersion(existing.id, editsVersion)
                }
                if (sourceChanged && existing.fileKey != chosenSource.bid) deadDirs += existing.fileKey
                page = existing.copy(
                    documentId = documentId, pageIndex = if (moved) tempIndex-- else existing.pageIndex,
                    fileKey = chosenSource.bid, sourceFile = chosenSource.file, sourceW = chosenSource.w,
                    sourceH = chosenSource.h, sourceBytes = chosenSource.bytes, origin = chosenSource.origin,
                    rotation = geometry.rotation, cropJson = geometry.crop, filter = look.filter,
                    brightness = look.brightness, contrast = look.contrast, editsVersion = editsVersion, textStatus = status,
                )
                if (page != existing) pageDao.update(page)
                merge.save(existing.id)
            }
            return Step.Applied
        }

        private suspend fun applyText(w: Waiting, body: TextBody): Step {
            val page = pageDao.bySyncId(w.syncId) ?: return Step.Wait("page:${w.syncId}")
            val pageRow = syncDao.row(PAGE, w.syncId) ?: return Step.Wait("page:${w.syncId}")
            val basis = basisOf(clocks(pageRow))
            if (body.basis < basis) return Step.Dropped                      // text for an older image or crop
            if (body.basis > basis) return Step.Wait("page:${w.syncId}")     // the page change it was made for is not here yet
            val row = syncDao.row(TEXT, w.syncId)
            val localClock = row?.let { clocks(it)[TEXT_FIELD] }
            val local = textDao.get(page.id)?.takeIf { localClock != null && localClock >= basis }
            // Same basis: the user's text beats OCR, then the later clock wins (§5.4).
            val remoteWins = when {
                local == null || localClock == null -> true
                (body.content?.editedAt != null) != (local.textEditedAt != null) -> body.content?.editedAt != null
                else -> body.clock > localClock
            }
            val localWins = local != null && localClock != null && !remoteWins && localClock != body.clock
            if (remoteWins) {
                val content = body.content
                if (content == null) {
                    textDao.delete(listOf(page.id))
                    resetTextStatus(page)
                } else {
                    textDao.upsert(
                        PageTextEntity(
                            pageId = page.id, documentId = page.documentId, script = content.script, text = content.text,
                            linesJson = content.lines, imageW = content.imageW, imageH = content.imageH,
                            editsVersion = page.editsVersion, engine = content.engine, recognizedAt = content.recognizedAt,
                            textEditedAt = content.editedAt,
                        ),
                    )
                    val status = if (content.text.isBlank()) TextStatus.EMPTY else TextStatus.DONE
                    pageDao.setTextResult(page.id, status.name, content.script)
                }
                // Each phone makes its own text row, so a local row's creation clock is not the record's.
                if (row != null || body.clock != w.cr) {
                    syncDao.saveField(SyncFieldEntity(TEXT, w.syncId, TEXT_FIELD, body.clock.wall, body.clock.counter, body.clock.dev))
                }
            }
            saveRow(TEXT, w, page.id, row, localWins)
            return Step.Applied
        }

        private suspend fun resetTextStatus(page: PageEntity) {
            if (page.textStatus != TextStatus.SKIPPED.name) pageDao.setTextResult(page.id, TextStatus.PENDING.name, page.textScript)
        }

        // ---- files ----

        /** True when the source is already in its page directory or was downloaded for this call. */
        private fun blobHere(source: PageSource): Boolean =
            source.bid in files.staged || File(fileStore.pageDir(source.bid), source.file).isFile

        private suspend fun placeSource(source: PageSource) {
            val target = File(fileStore.pageDir(source.bid), source.file)
            files.staged[source.bid]?.takeIf { it.isFile && !target.isFile }?.let { moves.move(it, target) }
            syncDao.saveBlob(SyncBlobEntity(fileKey = source.bid, state = BlobState.REMOTE.name, updatedAt = now))
        }

        /** Whether some waiting page of this document can be inserted now (its source is here). */
        private fun hasArrivingPage(docSyncId: String): Boolean =
            candidates.values.any { w -> (w.body as? PageBody)?.let { it.doc.value == docSyncId && blobHere(it.source.value) } == true }

        /** [pageIds] without the pages gone for good: deleted here (made or received) or missing from the server. */
        private suspend fun livePages(pageIds: List<String>): List<String> = withoutDeleted(pageIds).filter { it !in gone }

        /** A folder deleted for good (received, or made here and not held) or missing from the server. */
        private suspend fun folderGone(syncId: String): Boolean = syncId in gone || syncDao.deleted(FOLDER, listOf(syncId)).isNotEmpty()

        // ---- page order ----

        private suspend fun touch(documentId: Long) {
            if (documentId !in orderBefore) orderBefore[documentId] = pageDao.pagesOf(documentId).map { it.syncId }
        }

        /**
         * §5.4: the winning pageOrder list orders the pages; live pages missing from it go after, by creation clock.
         * When the local list is newer, pages that arrived take their places from the last received list.
         */
        private suspend fun orderPages() {
            for ((docId, before) in orderBefore) {
                val doc = docDao.get(docId) ?: continue
                val pages = pageDao.pagesOf(docId)
                val live = pages.associateBy { it.syncId }
                val anchor = ((appliedDocs[doc.syncId] ?: candidates[doc.syncId])?.body as? DocumentBody)?.pageOrder?.value
                val register = orderWinners[docId] ?: withAnchors(before.filter { it in live }, anchor?.let { livePages(it) })
                val listed = register.filter { it in live }.distinct()
                val rest = (live.keys - listed.toSet()).map { id -> id to (syncDao.row(PAGE, id)?.cr() ?: ZERO) }
                    .sortedWith(compareBy({ it.second }, { it.first })).map { it.first }
                val order = (listed + rest).map { live.getValue(it) }
                if (order.map { it.id } != pages.sortedBy { it.pageIndex }.map { it.id } || pages.any { it.pageIndex < 0 }) {
                    renumber(docId, order)
                }
            }
        }

        // ---- waiting list ----

        private suspend fun saveWaiting() {
            // Documents that arrived with pages still missing keep their list as an anchor (§5.4). A page deleted for
            // good never arrives, so it is not waited for, whichever call its delete came in.
            for ((syncId, w) in appliedDocs) {
                val doc = docDao.bySyncId(syncId) ?: continue
                val here = pageDao.pagesOf(doc.id).map { it.syncId }.toSet()
                val missing = livePages((w.body as DocumentBody).pageOrder.value.filter { it !in here }).firstOrNull() ?: continue
                candidates[w.rid] = w
                waits[w.rid] = "page:$missing"
            }
            for (rid in stored.keys - candidates.keys) syncDao.deletePending(rid)
            for ((rid, w) in candidates) {
                val waitsFor = waits[rid] ?: continue
                val old = stored[rid]
                if (old != null && old.seq == w.seq && old.waitsFor == waitsFor && w.body == decode(old.payload).body) continue
                syncDao.savePending(SyncPendingEntity(rid, w.kind, w.seq, waitsFor, encode(w), old?.receivedAt ?: w.receivedAt))
            }
            // Anchors are applied records, not waiting ones.
            appliedDocs.keys.forEach { if (it in candidates && docDao.bySyncId(it) != null) candidates.remove(it) }
        }

        // ---- repairs ----

        private suspend fun stampLocal(entity: String, syncId: String, field: String) {
            syncDao.bumpHlc()
            val c = syncDao.ctx()
            syncDao.saveField(SyncFieldEntity(entity, syncId, field, c.hlcWall, c.hlcCounter, c.dev))
            syncDao.bumpLocalVer(entity, syncId)
        }

        /**
         * The same deterministic repair on every phone (§5.4): a cycle sends the latest move to the root, a folder
         * nested deeper than [FolderRepository.MAX_DEPTH] moves up to the deepest allowed level, and of folders side
         * by side with the same name (ignoring case) the lowest syncId keeps it while the others get " (2)", " (3)".
         */
        private suspend fun repairFolders() {
            breakCycles()
            limitDepth()
            renameClashes()
        }

        private suspend fun breakCycles() {
            while (true) {
                val all = folderDao.all().associateBy { it.id }
                val cycle = all.values.firstNotNullOfOrNull { start -> cycleFrom(start, all) } ?: return
                val clocks = cycle.associateWith { parentClock(it) }
                val latest = cycle.maxWith(compareBy({ clocks.getValue(it) }, { it.syncId }))
                folderDao.update(latest.copy(parentId = null))
            }
        }

        private fun cycleFrom(start: FolderEntity, all: Map<Long, FolderEntity>): List<FolderEntity>? {
            val seen = LinkedHashSet<Long>()
            var current: FolderEntity? = start
            while (current != null) {
                if (!seen.add(current.id)) return seen.dropWhile { it != current!!.id }.map(all::getValue)
                current = current.parentId?.let(all::get)
            }
            return null
        }

        private suspend fun parentClock(folder: FolderEntity): Hlc =
            syncDao.row(FOLDER, folder.syncId)?.let { clocks(it)["parent"] } ?: ZERO

        private suspend fun limitDepth() {
            while (true) {
                val all = folderDao.all().associateBy { it.id }
                val chains = all.values.associateWith { f -> generateSequence(f) { it.parentId?.let(all::get) }.toList().asReversed() }
                val (folder, chain) = chains.entries.filter { it.value.size > FolderRepository.MAX_DEPTH }
                    .minWithOrNull(compareBy({ it.value.size }, { it.key.syncId }))?.toPair() ?: return
                folderDao.update(folder.copy(parentId = chain[FolderRepository.MAX_DEPTH - 2].id))
            }
        }

        private suspend fun renameClashes() {
            val all = folderDao.all()
            for (siblings in all.groupBy { it.parentId }.values) {
                val taken = siblings.mapTo(mutableSetOf()) { folderNameKey(it.name) }
                for (group in siblings.groupBy { folderNameKey(it.name) }.values.filter { it.size > 1 }) {
                    group.sortedBy { it.syncId }.drop(1).forEach { folder ->
                        var n = 2
                        var name: String
                        do name = suffixed(folder.name, n++) while (folderNameKey(name) in taken)
                        taken += folderNameKey(name)
                        folderDao.update(folder.copy(name = name))
                    }
                }
            }
        }

        private fun suffixed(name: String, n: Int): String {
            val suffix = " ($n)"
            val room = Names.MAX_FOLDER - suffix.length
            val base = if (name.codePointCount(0, name.length) <= room) name else name.substring(0, name.offsetByCodePoints(0, room))
            return base.trimEnd() + suffix
        }

        // ---- field merge ----

        /**
         * Per-field last-writer-wins against the local clocks: a received field is taken only when its clock is newer,
         * and then its clock is stored verbatim. A local field with a newer clock keeps the row dirty.
         */
        private inner class Merge(private val entity: String, private val w: Waiting, private val row: SyncRowEntity?) {
            private var local: Clocks? = null
            private val writes = mutableListOf<SyncFieldEntity>()
            private var localWins = false

            private suspend fun localClocks(): Clocks? = row?.let { local ?: clocks(it).also { c -> local = c } }

            @Suppress("UNCHECKED_CAST") // current is null only for a new row, which always takes the received value
            suspend fun <T> pick(field: String, remote: Clocked<T>, current: T?): T {
                val mine = localClocks()?.get(field) ?: return remote.value.also { write(field, remote.clock) }
                return when {
                    remote.clock > mine -> remote.value.also { write(field, remote.clock) }
                    remote.clock < mine -> { localWins = true; current as T }
                    else -> current as T
                }
            }

            /** updatedAt: the larger value wins whatever the clocks say (commutative, §5.4). */
            suspend fun maxRegister(field: String, remote: Clocked<Long>, current: Long?): Long {
                val mine = localClocks()?.get(field)
                if (mine == null || remote.clock > mine) write(field, remote.clock)
                if (current != null && current > remote.value) localWins = true
                return maxOf(current ?: remote.value, remote.value)
            }

            /** True when the received register is at least as new as the local one. */
            suspend fun register(field: String, remote: Hlc): Boolean {
                val mine = localClocks()?.get(field) ?: return true.also { write(field, remote) }
                if (remote > mine) write(field, remote) else if (remote < mine) localWins = true
                return remote >= mine
            }

            private fun write(field: String, clock: Hlc) {
                if (row == null && clock == w.cr) return              // a new row's unstamped field: cr is its clock
                writes += SyncFieldEntity(entity, w.syncId, field, clock.wall, clock.counter, clock.dev)
            }

            suspend fun save(localId: Long) {
                writes.forEach { syncDao.saveField(it) }
                saveRow(entity, w, localId, row, localWins)
            }
        }

        private suspend fun saveRow(entity: String, w: Waiting, localId: Long, row: SyncRowEntity?, localWins: Boolean) {
            if (row == null) {
                syncDao.insertRow(
                    SyncRowEntity(
                        entity = entity, syncId = w.syncId, localId = localId, createdWall = w.cr.wall,
                        createdCounter = w.cr.counter, createdDev = w.cr.dev, baseSeq = w.seq, localVer = 1, pushedVer = 1,
                    ),
                )
            } else {
                val dirty = row.localVer > row.pushedVer
                syncDao.setRowVersions(
                    entity, w.syncId,
                    baseSeq = maxOf(row.baseSeq, w.seq),
                    localVer = if (localWins && !dirty) row.pushedVer + 1 else row.localVer,
                    pushedVer = if (localWins) row.pushedVer else row.localVer,
                )
            }
        }
    }

    /** A received record, as it waits in sync_pending (JSON, local only). */
    @Serializable
    private data class Waiting(val kind: String, val syncId: String, val seq: Long, val cr: Hlc, val body: RecordBody, val receivedAt: Long) {
        val rid: String get() = RecordKey(RecordKind.of(kind), syncId).rid
    }

    private fun encode(w: Waiting): ByteArray = json.encodeToString(Waiting.serializer(), w).encodeToByteArray()
    private fun decode(payload: ByteArray): Waiting = json.decodeFromString(Waiting.serializer(), payload.decodeToString())

    private companion object {
        const val TAG = "sync"
        const val FOLDER = "f"
        const val DOCUMENT = "d"
        const val PAGE = "p"
        const val TEXT = "t"
        const val TEXT_FIELD = "text"
        val KINDS = listOf(FOLDER, DOCUMENT, PAGE, TEXT)
        const val EVENTS_KEPT = 200
        const val FAR_FUTURE_MS = 24L * 60 * 60 * 1000
        val ZERO = Hlc(0, 0, "")
        val json = Json { ignoreUnknownKeys = true }

        /** Marker: a dirty record that stays on this phone. */
        val LOCAL_ONLY = OutgoingRecord(RecordKey(RecordKind.TEXT, ""), ZERO, TextBody(null, ZERO, ZERO), 0, 0, null)
    }
}

/**
 * The local page order with pages still on their way put back where the last received list had them, so pushing a
 * local reorder keeps them in place (§5.4).
 */
internal fun withAnchors(local: List<String>, anchor: List<String>?): List<String> {
    if (anchor == null) return local
    val result = local.toMutableList()
    anchor.forEachIndexed { i, id -> if (id !in result) result.add(minOf(i, result.size), id) }
    return result
}

internal val RecordBody.kind: RecordKind
    get() = when (this) {
        is FolderBody -> RecordKind.FOLDER
        is DocumentBody -> RecordKind.DOCUMENT
        is PageBody -> RecordKind.PAGE
        is TextBody -> RecordKind.TEXT
    }

private fun SyncRowEntity.cr() = Hlc(createdWall, createdCounter, createdDev)
private fun SyncTombstoneEntity.hlc() = Hlc(wall, counter, dev)
private fun SyncTombstoneEntity.key() = RecordKey(RecordKind.of(entity), syncId)

private fun PageEntity.source() = PageSource(fileKey, sourceFile, sourceW, sourceH, sourceBytes, origin)
private fun PageEntity.geometry() = PageGeometry(rotation, cropJson)
private fun PageEntity.look() = PageLook(filter, brightness, contrast)

private fun SyncStateEntity.toRow() = SyncStateRow(
    accountBound = accountBound, boundUid = boundUid, deviceId = deviceId, boundBackupId = boundBackupId,
    pendingBackupId = pendingBackupId, backupOn = backupOn, useMobileData = useMobileData,
    onlyWhileCharging = onlyWhileCharging, mode = enumOr(mode, SyncMode.OFF), detachReason = enumOrNull<DetachReason>(detachReason),
    detachedAt = if (detachedWall != null && detachedCounter != null && detachedDev != null) Hlc(detachedWall, detachedCounter, detachedDev) else null,
    purgeRequestedAt = purgeRequestedAt, cursor = cursor, maxAckedSeq = maxAckedSeq, serverEpoch = serverEpoch,
    keyEpoch = keyEpoch, compactedSeen = compactedSeen, lastPassAt = lastPassAt, lastFullReconcileAt = lastFullReconcileAt,
    serverTimeAt = serverTimeAt, serverTimeElapsed = serverTimeElapsed, restoredAt = restoredAt,
    restoreAllowance = restoreAllowance, blobOkSeen = blobOkSeen, breakerDay = breakerDay, breakerReads = breakerReads,
    breakerWrites = breakerWrites, breakerUpBytes = breakerUpBytes, breakerDownBytes = breakerDownBytes,
)

private fun SyncStateRow.toEntity() = SyncStateEntity(
    accountBound = accountBound, boundUid = boundUid, deviceId = deviceId, boundBackupId = boundBackupId,
    pendingBackupId = pendingBackupId, backupOn = backupOn, useMobileData = useMobileData,
    onlyWhileCharging = onlyWhileCharging, mode = mode.name, detachReason = detachReason?.name,
    detachedWall = detachedAt?.wall, detachedCounter = detachedAt?.counter, detachedDev = detachedAt?.dev,
    purgeRequestedAt = purgeRequestedAt, cursor = cursor, maxAckedSeq = maxAckedSeq, serverEpoch = serverEpoch,
    keyEpoch = keyEpoch, compactedSeen = compactedSeen, lastPassAt = lastPassAt, lastFullReconcileAt = lastFullReconcileAt,
    serverTimeAt = serverTimeAt, serverTimeElapsed = serverTimeElapsed, restoredAt = restoredAt,
    restoreAllowance = restoreAllowance, blobOkSeen = blobOkSeen, breakerDay = breakerDay, breakerReads = breakerReads,
    breakerWrites = breakerWrites, breakerUpBytes = breakerUpBytes, breakerDownBytes = breakerDownBytes,
)
