package heycam.core.data

import java.io.File

/**
 * A stand-in for the server's record feed in :core:data's own tests (the real protocol, merge and encryption are
 * :core:sync's): a push gives each record and tombstone the next seq, a pull replays everything after the phone's
 * cursor through [SyncStore.apply], with the page sources it needs staged as downloads.
 */
internal class TestFeed {
    private var seq = 0L
    val records = mutableListOf<IncomingRecord>()
    val tombstones = mutableListOf<IncomingTombstone>()
    private val blobs = mutableMapOf<String, ByteArray>()

    /** Pushes all [phone] has to push, 8 items per transaction as a pass would; returns how many. */
    suspend fun push(phone: DataTestRig): Int {
        var pushed = 0
        while (true) {
            val dirty = phone.sync.dirtyRecords(8)
            val dead = phone.sync.unpushedTombstones(8 - dirty.size)
            if (dirty.isEmpty() && dead.isEmpty()) return pushed
            phone.sync.markSent(dirty.map { it.key } + dead.map { it.key })
            val acks = mutableListOf<PushAck>()
            for (record in dirty) {
                (record.body as? PageBody)?.source?.value?.let { source ->
                    blobs.getOrPut(source.bid) { File(phone.files.pageDir(source.bid), source.file).readBytes() }
                }
                records += IncomingRecord(record.key, ++seq, record.cr, record.body)
                acks += PushAck.Record(record.key, seq, record.localVer)
            }
            for (tombstone in dead) {
                tombstones += IncomingTombstone(tombstone.key, ++seq, tombstone.clock)
                acks += PushAck.Tombstone(tombstone.key, seq)
            }
            phone.sync.markPushed(acks)
            pushed += acks.size
        }
    }

    /** Applies everything after the phone's cursor; [download] decides which sources arrive with it. */
    suspend fun pull(phone: DataTestRig, download: (String) -> Boolean = { true }): ApplyResult {
        val cursor = phone.sync.state().cursor
        val batch = IncomingBatch(records.filter { it.seq > cursor }, tombstones.filter { it.seq > cursor })
        val staged = blobs.filterKeys(download).mapValues { (_, bytes) -> phone.files.newStagedFile("jpg").apply { writeBytes(bytes) } }
        val result = phone.sync.apply(batch, FileMoves(staged))
        phone.sync.updateState { it.copy(cursor = seq) }
        return result
    }
}

/** Signed in with backup on, as this phone's device. */
internal suspend fun DataTestRig.backupOn(deviceId: String) {
    sync.bindDevice(deviceId)
    sync.updateState { it.copy(accountBound = true, backupOn = true, mode = SyncMode.ON) }
}

internal suspend fun DataTestRig.syncRows(): List<List<Any?>> =
    rows("SELECT entity, syncId, localVer, pushedVer, baseSeq FROM sync_row ORDER BY entity, syncId")

internal suspend fun DataTestRig.fieldNames(entity: String, syncId: String): List<String> =
    rows("SELECT field FROM sync_field WHERE entity = ? AND syncId = ? ORDER BY field", entity, syncId).map { it[0] as String }

internal suspend fun DataTestRig.field(entity: String, syncId: String, field: String): Hlc? =
    rows("SELECT wall, counter, dev FROM sync_field WHERE entity = ? AND syncId = ? AND field = ?", entity, syncId, field)
        .singleOrNull()?.let { Hlc(it[0] as Long, (it[1] as Long).toInt(), it[2] as String) }

internal suspend fun DataTestRig.localVer(entity: String, syncId: String): Long? =
    rows("SELECT localVer FROM sync_row WHERE entity = ? AND syncId = ?", entity, syncId).singleOrNull()?.get(0) as Long?

internal suspend fun DataTestRig.tombstoneKeys(): List<String> =
    rows("SELECT entity || ':' || syncId || ':' || held FROM sync_tombstone ORDER BY entity, syncId").map { it[0] as String }

internal suspend fun DataTestRig.syncIdOfDocument(id: Long): String =
    rows("SELECT syncId FROM documents WHERE id = ?", id).single()[0] as String

internal suspend fun DataTestRig.syncIdOfPage(id: Long): String =
    rows("SELECT syncId FROM pages WHERE id = ?", id).single()[0] as String

/** Every sync_* row that mentions [syncIds]: the bookkeeping that must be gone after a delete. */
internal suspend fun DataTestRig.bookkeeping(syncIds: Collection<String>): List<String> = syncIds.flatMap { id ->
    rows(
        "SELECT 'row ' || entity FROM sync_row WHERE syncId = ?1 UNION ALL " +
            "SELECT 'field ' || entity || ' ' || field FROM sync_field WHERE syncId = ?1 UNION ALL " +
            "SELECT 'tombstone ' || entity FROM sync_tombstone WHERE syncId = ?1 UNION ALL " +
            "SELECT 'purge' FROM sync_purge WHERE syncId = ?1",
        id,
    ).map { "$id ${it[0]}" }
}
