package heycam.core.crypto

import java.security.SecureRandom

/**
 * Associated data for every ciphertext (account-sync design §6.1). Each names the account and the backup, so
 * ciphertext from one backup is never accepted into another, plus the one item it belongs to, so a server cannot
 * swap two records, two blobs or a record and a tombstone. Every part is checked against its id format first; none
 * can contain the "|" separator, so the encoding is unambiguous.
 */
internal object Ad {
    fun record(uid: String, backupId: String, rid: String) = ad("rec", uid, backupId, Ids.requireRecordId(rid))

    fun tombstone(uid: String, backupId: String, rid: String) = ad("del", uid, backupId, Ids.requireRecordId(rid))

    fun blob(uid: String, backupId: String, bid: String) = ad("blob", uid, backupId, Ids.requireBlobId(bid))

    fun device(uid: String, backupId: String, deviceId: String) = ad("dev", uid, backupId, Ids.requireDeviceId(deviceId))

    /** The data key bundle wrapped by the recovery key (`keys/recovery.wrapped`). */
    fun bundle(uid: String, backupId: String, epoch: Int) = ad("dkb", uid, backupId, Ids.requireEpoch(epoch))

    /** The rotation commitment's prefix; SHA-256 of the wrapped bundle follows it (design §6.1). */
    fun commitment(uid: String, backupId: String, epoch: Int) = ad("rk", uid, backupId, Ids.requireEpoch(epoch)) + '|'.code.toByte()

    /** The bundle in this phone's key file, wrapped by the Keystore. The epoch can move on without a re-wrap. */
    fun local(uid: String, backupId: String) = ad("local", uid, backupId)

    private fun ad(kind: String, uid: String, backupId: String, vararg rest: String): ByteArray =
        (listOf("edgr/heycam/$kind/v1", Ids.requireUid(uid), Ids.requireBackupId(backupId)) + rest)
            .joinToString("|").toByteArray(Charsets.UTF_8)
}

/** The id formats of design §5.2 and §5.10. */
internal object Ids {
    /** Firebase Auth uids are 28 letters and digits; custom ones are at most 128 characters. Also a file-name part. */
    private val UID = Regex("[A-Za-z0-9_-]{1,128}")
    private val HEX32 = Regex("[0-9a-f]{32}")
    /** A 32-hex syncId; text records carry a "t" suffix. */
    private val RECORD = Regex("[0-9a-f]{32}t?")
    /** A page's fileKey, as validated by :core:data's PageFiles. */
    private val BLOB = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    fun requireUid(value: String) = value.also { require(UID.matches(it)) { "not a uid" } }

    fun requireBackupId(value: String) = value.also { require(isBackupId(it)) { "not a backupId" } }

    fun isBackupId(value: String) = HEX32.matches(value)

    fun requireRecordId(value: String) = value.also { require(RECORD.matches(it)) { "not a record id" } }

    fun requireBlobId(value: String) = value.also { require(BLOB.matches(it)) { "not a blob id" } }

    fun requireDeviceId(value: String) = value.also { require(HEX32.matches(it)) { "not a device id" } }

    fun requireEpoch(value: Int) = value.also { require(it >= 1) { "epochs start at 1" } }.toString()

    /** 32 hex characters from [random] (design §5.10 step 1). */
    fun newBackupId(random: SecureRandom): String = hex(ByteArray(16).also(random::nextBytes))

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) {
            append(HEX_DIGITS[(byte.toInt() shr 4) and 0xf])
            append(HEX_DIGITS[byte.toInt() and 0xf])
        }
    }

    private const val HEX_DIGITS = "0123456789abcdef"
}
