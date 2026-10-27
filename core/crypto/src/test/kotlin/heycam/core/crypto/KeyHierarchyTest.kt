package heycam.core.crypto

import com.google.common.truth.Truth.assertThat
import com.google.crypto.tink.subtle.Hkdf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Account-sync design §6.1 and §11.1: the key hierarchy, the associated data and the blob format. */
class KeyHierarchyTest {
    @get:Rule val temp = TemporaryFolder()

    private val uid = "ExampleUid0000000000000000a1"
    private val otherUid = "OtherUid00000000000000000000"
    private val backupId = "0123456789abcdef0123456789abcdef"
    private val otherBackupId = "fedcba9876543210fedcba9876543210"
    private val rid = "00112233445566778899aabbccddeeff"
    private val otherRid = "ffeeddccbbaa99887766554433221100"
    private val bid = "6f1c2a3b-4d5e-4f60-8a7b-9c0d1e2f3a4b"
    private val otherBid = "0a1b2c3d-4e5f-4061-8273-94a5b6c7d8e9"
    private val deviceId = "aaaaaaaaaaaaaaaabbbbbbbbbbbbbbbb"
    private val otherDeviceId = "ccccccccccccccccdddddddddddddddd"

    private val bundle = DataKeyBundle.generate()
    private val keys = BackupKeys(uid, backupId, bundle)

    @Test
    fun hkdfIsRfc5869() {
        // RFC 5869 A.1.
        val okm = Hkdf.computeHkdf("HMACSHA256", ByteArray(22) { 0x0b }, ByteArray(13) { it.toByte() }, ByteArray(10) { (0xf0 + it).toByte() }, 42)
        assertThat(hex(okm)).isEqualTo("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
    }

    @Test
    fun kekKnownAnswer() {
        // RK = 00..0f, salt = the uid, info "edgr/heycam/kek/v1": computed with Python's hmac and `openssl kdf … HKDF`.
        val rk = RecoveryKey.fromSecret(ByteArray(16) { it.toByte() })
        assertThat(hex(Kek.derive(rk, uid))).isEqualTo("6f2a053b11e1dda705326d3821126073b2c336e655d488ad76951e91d15c3f60")
        assertThat(hex(Kek.derive(rk, otherUid))).isNotEqualTo(hex(Kek.derive(rk, uid)))
    }

    @Test
    fun theBundleWrapsAndUnwraps() {
        val rk = RecoveryKey.generate()
        val wrapped = bundle.wrap(Kek.aead(rk, uid), Ad.bundle(uid, backupId, 1)).toBytes()
        assertThat(wrapped.size).isAtMost(8192) // the keys/recovery rule (design §7.1)
        val opened = DataKeyBundle.unwrap(WrappedBundle.fromBytes(wrapped), Kek.aead(rk, uid), Ad.bundle(uid, backupId, 1))
        assertThat(opened.sameKeysAs(bundle)).isTrue()
        assertThat(opened.sameKeysAs(DataKeyBundle.generate())).isFalse()
        // The opened keys read what the original sealed.
        assertThat(BackupKeys(uid, backupId, opened).openRecord(rid, keys.sealRecord(rid, "x".toByteArray()))).isEqualTo("x".toByteArray())
    }

    @Test
    fun aWrongRecoveryKeyDoesNotOpenTheBundle() {
        val rk = RecoveryKey.generate()
        val wrapped = WrappedBundle.fromBytes(bundle.wrap(Kek.aead(rk, uid), Ad.bundle(uid, backupId, 1)).toBytes())
        assertThrows(GeneralSecurityException::class.java) {
            DataKeyBundle.unwrap(wrapped, Kek.aead(RecoveryKey.generate(), uid), Ad.bundle(uid, backupId, 1))
        }
        // The same key typed for another account derives another KEK.
        assertThrows(GeneralSecurityException::class.java) {
            DataKeyBundle.unwrap(wrapped, Kek.aead(rk, otherUid), Ad.bundle(otherUid, backupId, 1))
        }
    }

    @Test
    fun theBundleIsBoundToAccountBackupAndEpoch() {
        val rk = RecoveryKey.generate()
        val wrapped = WrappedBundle.fromBytes(bundle.wrap(Kek.aead(rk, uid), Ad.bundle(uid, backupId, 2)).toBytes())
        DataKeyBundle.unwrap(wrapped, Kek.aead(rk, uid), Ad.bundle(uid, backupId, 2))
        listOf(Ad.bundle(otherUid, backupId, 2), Ad.bundle(uid, otherBackupId, 2), Ad.bundle(uid, backupId, 1), Ad.bundle(uid, backupId, 3))
            .forEach { ad -> assertThrows(GeneralSecurityException::class.java) { DataKeyBundle.unwrap(wrapped, Kek.aead(rk, uid), ad) } }
        // Keysets moved between slots are refused even though each one decrypts.
        val swapped = WrappedBundle(a = wrapped.s, s = wrapped.a, m = wrapped.m)
        assertThrows(GeneralSecurityException::class.java) { DataKeyBundle.unwrap(swapped, Kek.aead(rk, uid), Ad.bundle(uid, backupId, 2)) }
    }

    @Test
    fun recordsAreBoundToAccountBackupAndRecord() {
        val payload = "{\"v\":1}".toByteArray()
        val sealed = keys.sealRecord(rid, payload)
        assertThat(keys.openRecord(rid, sealed)).isEqualTo(payload)
        assertThat(keys.openRecord("${rid}t", keys.sealRecord("${rid}t", payload))).isEqualTo(payload)
        assertRefused { keys.openRecord(otherRid, sealed) }
        assertRefused { keys.openRecord("${rid}t", sealed) }
        assertRefused { BackupKeys(otherUid, backupId, bundle).openRecord(rid, sealed) }
        assertRefused { BackupKeys(uid, otherBackupId, bundle).openRecord(rid, sealed) }
        assertRefused { keys.openTombstone(rid, sealed) }
        assertRefused { BackupKeys(uid, backupId, DataKeyBundle.generate()).openRecord(rid, sealed) }
    }

    @Test
    fun tombstonesAreBoundToAccountBackupAndRecord() {
        val body = "{\"v\":1,\"k\":\"d\"}".toByteArray()
        val sealed = keys.sealTombstone(rid, body)
        assertThat(keys.openTombstone(rid, sealed)).isEqualTo(body)
        assertRefused { keys.openTombstone(otherRid, sealed) }
        assertRefused { BackupKeys(otherUid, backupId, bundle).openTombstone(rid, sealed) }
        assertRefused { BackupKeys(uid, otherBackupId, bundle).openTombstone(rid, sealed) }
        assertRefused { keys.openRecord(rid, sealed) }
    }

    @Test
    fun deviceLabelsAreBoundToAccountBackupAndDevice() {
        val label = DeviceLabel("Pixel 8", "0.2.0")
        val sealed = keys.sealDeviceLabel(deviceId, label)
        assertThat(keys.openDeviceLabel(deviceId, sealed)).isEqualTo(label)
        assertThat(sealed.toString(Charsets.ISO_8859_1)).doesNotContain("Pixel")
        assertRefused { keys.openDeviceLabel(otherDeviceId, sealed) }
        assertRefused { BackupKeys(otherUid, backupId, bundle).openDeviceLabel(deviceId, sealed) }
        assertRefused { BackupKeys(uid, otherBackupId, bundle).openDeviceLabel(deviceId, sealed) }
        // The device label is {"label", "appVersion"} JSON (design §6.3).
        val raw = bundle.recordAead.decrypt(sealed, Ad.device(uid, backupId, deviceId)).toString(Charsets.UTF_8)
        assertThat(raw).isEqualTo("""{"label":"Pixel 8","appVersion":"0.2.0"}""")
    }

    @Test
    fun blobsAreBoundToAccountBackupAndBlob() {
        val image = randomBytes(300_000, seed = 1)
        val sealed = encrypt(keys, bid, image)
        assertThat(decrypt(keys, bid, sealed)).isEqualTo(image)
        assertBlobRefused { decrypt(keys, otherBid, sealed) }
        assertBlobRefused { decrypt(BackupKeys(otherUid, backupId, bundle), bid, sealed) }
        assertBlobRefused { decrypt(BackupKeys(uid, otherBackupId, bundle), bid, sealed) }
        assertBlobRefused { decrypt(BackupKeys(uid, backupId, DataKeyBundle.generate()), bid, sealed) }
    }

    @Test
    fun aFlippedBitIsRefused() {
        val record = keys.sealRecord(rid, "payload".toByteArray())
        for (i in record.indices) {
            val flipped = record.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            assertRefused { keys.openRecord(rid, flipped) }
        }
        val image = randomBytes(2 * 1_048_576 + 10, seed = 2)
        val blob = encrypt(keys, bid, image)
        // In the header, in the first, a middle and the last segment, and the very last byte (a tag).
        for (i in listOf(0, 5, 39, 40, 1_000, 1_048_580, 2_097_200, blob.size - 1)) {
            val flipped = blob.copyOf().also { it[i] = (it[i].toInt() xor 0x80).toByte() }
            assertBlobRefused { decrypt(keys, bid, flipped) }
        }
        // Cut short at a segment boundary, or extended: both refused, never a silently shorter image.
        assertBlobRefused { decrypt(keys, bid, blob.copyOf(1_048_576)) }
        assertBlobRefused { decrypt(keys, bid, blob.copyOf(blob.size - 1)) }
        assertBlobRefused { decrypt(keys, bid, blob + ByteArray(1)) }
        assertBlobRefused { decrypt(keys, bid, ByteArray(0)) }
    }

    @Test
    fun streamingRoundTripsAtTheBoundarySizes() {
        for (size in listOf(0, 1, 1_048_575, 1_048_576, 1_048_577)) {
            val image = randomBytes(size, seed = size.toLong())
            val sealed = encrypt(keys, bid, image)
            assertThat(sealed.size.toLong()).isEqualTo(BackupKeys.blobCiphertextSize(size.toLong()))
            assertThat(decrypt(keys, bid, sealed)).isEqualTo(image)
        }
    }

    @Test
    fun thirtyTwoMebibytesRoundTripThroughFiles() {
        val source = temp.newFile("source.jpg")
        val size = 32L * 1_048_576
        source.outputStream().use { out ->
            val random = Random(32)
            val chunk = ByteArray(1_048_576)
            repeat(32) { random.nextBytes(chunk); out.write(chunk) }
        }
        val enc = File(temp.root, "up/$bid.enc").also { it.parentFile!!.mkdirs() }
        val blob = keys.encryptBlobFile(bid, source, enc)
        assertThat(blob.size).isEqualTo(BackupKeys.blobCiphertextSize(size))
        assertThat(enc.length()).isEqualTo(blob.size)
        assertThat(blob.md5).isEqualTo(Base64.getEncoder().encodeToString(digest("MD5", enc)))
        assertThat(File(temp.root, "up").list()!!.toList()).containsExactly("$bid.enc") // no partial file left

        val restored = File(temp.root, "pages/source.jpg").also { it.parentFile!!.mkdirs() }
        keys.decryptBlobFile(bid, enc, restored)
        assertThat(digest("SHA-256", restored)).isEqualTo(digest("SHA-256", source))
    }

    @Test
    fun aBlobThatDoesNotDecryptLeavesNoFile() {
        val enc = temp.newFile("a.enc")
        enc.writeBytes(encrypt(keys, bid, randomBytes(5_000, seed = 3)).also { it[100] = (it[100].toInt() xor 1).toByte() })
        val target = File(temp.root, "out.jpg")
        assertThrows(BlobDecryptionException::class.java) { keys.decryptBlobFile(bid, enc, target) }
        assertThat(target.exists()).isFalse()
        assertThat(temp.root.list()!!.toList()).containsExactly("a.enc")
    }

    @Test
    fun readFailuresAreNotDecryptionFailures() {
        val sealed = encrypt(keys, bid, randomBytes(3_000_000, seed = 4))
        val failing = object : InputStream() {
            private val inner = ByteArrayInputStream(sealed)
            private var served = 0

            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served > 1_500_000) throw IOException("connection reset")
                return inner.read(b, off, len).also { if (it > 0) served += it }
            }
        }
        // An IOException, not BlobDecryptionException: the blob may be fine, so it is not marked bad (design §5.8).
        assertThrows(IOException::class.java) { keys.decryptBlob(bid, failing, ByteArrayOutputStream()) }
    }

    @Test
    fun aSourceThatFailsMidwayLeavesNothingThatDecrypts() {
        // Inside the first segment (only the header went out), and after two whole segments went out.
        for (failAfter in listOf(3_000, 2_500_000)) {
            val image = randomBytes(failAfter + 100_000, seed = failAfter.toLong())
            val failing = object : InputStream() {
                private val inner = ByteArrayInputStream(image, 0, failAfter)

                override fun read(): Int = inner.read().also { if (it < 0) throw IOException("disk read failed") }

                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    inner.read(b, off, len).also { if (it < 0) throw IOException("disk read failed") }
            }
            val out = ByteArrayOutputStream()
            val thrown = assertThrows(IOException::class.java) { keys.encryptBlob(bid, failing, out) }
            assertThat(thrown).hasMessageThat().isEqualTo("disk read failed")
            // Sealing what was read before the failure would make it a whole, authentic blob of part of the page.
            assertThat(out.size().toLong()).isLessThan(BackupKeys.blobCiphertextSize(failAfter.toLong()))
            assertBlobRefused { decrypt(keys, bid, out.toByteArray()) }
        }
    }

    @Test
    fun ciphertextSizeFormula() {
        // H = 40-byte header, S = 1 MiB ciphertext segments, 16-byte tags: P = S − 16 plaintext bytes per segment,
        // the first segment holding P − H.
        val p = 1_048_576L - 16
        val firstSegment = p - 40
        val sizes = listOf(0L, 1, 2, firstSegment - 1, firstSegment, firstSegment + 1, p - 1, p, p + 1, 1_048_575, 1_048_576,
            1_048_577, firstSegment + p - 1, firstSegment + p, firstSegment + p + 1, 3 * p, 5_000_000)
        for (size in sizes) {
            val counted = CountingSink()
            keys.encryptBlob(bid, ZeroStream(size), counted)
            assertThat(counted.count).isEqualTo(BackupKeys.blobCiphertextSize(size))
        }
        assertThat(BackupKeys.blobCiphertextSize(0)).isEqualTo(56)
        assertThat(BackupKeys.blobCiphertextSize(1)).isEqualTo(57)
        assertThat(BackupKeys.blobCiphertextSize(firstSegment)).isEqualTo(1_048_576)
        assertThat(BackupKeys.blobCiphertextSize(firstSegment + 1)).isEqualTo(1_048_576 + 1 + 16)
        assertThat(BackupKeys.blobCiphertextSize(32L * 1_048_576)).isEqualTo(32L * 1_048_576 + 40 + 33 * 16)
        assertThrows(IllegalArgumentException::class.java) { BackupKeys.blobCiphertextSize(-1) }
    }

    @Test
    fun twoEncryptionsHaveTheSameSizeAndDifferentBytes() {
        val image = randomBytes(70_000, seed = 5)
        val first = encrypt(keys, bid, image)
        val second = encrypt(keys, bid, image)
        assertThat(second.size).isEqualTo(first.size)
        assertThat(second).isNotEqualTo(first)
        assertThat(first.copyOfRange(0, 40)).isNotEqualTo(second.copyOfRange(0, 40)) // a fresh salt and nonce prefix
        val record = keys.sealRecord(rid, image)
        val again = keys.sealRecord(rid, image)
        assertThat(again.size).isEqualTo(record.size)
        assertThat(again).isNotEqualTo(record)
    }

    @Test
    fun theRotationCommitmentVerifiesOnlyWithTheRightKey() {
        val wrapped = bundle.wrap(Kek.aead(RecoveryKey.generate(), uid), Ad.bundle(uid, backupId, 2)).toBytes()
        val commit = Commitment.compute(bundle, uid, backupId, 2, wrapped)
        assertThat(commit.size).isAtMost(64) // the keys/recovery rule (design §7.1)
        assertThat(Commitment.verifies(bundle, uid, backupId, 2, wrapped, commit)).isTrue()
        // Another bundle's K_c, as a forger without the bundle would have to use.
        val forged = DataKeyBundle.generate()
        assertThat(Commitment.verifies(forged, uid, backupId, 2, wrapped, commit)).isFalse()
        assertThat(Commitment.verifies(bundle, uid, backupId, 2, wrapped, Commitment.compute(forged, uid, backupId, 2, wrapped))).isFalse()
        // Bound to everything it names.
        assertThat(Commitment.verifies(bundle, otherUid, backupId, 2, wrapped, commit)).isFalse()
        assertThat(Commitment.verifies(bundle, uid, otherBackupId, 2, wrapped, commit)).isFalse()
        assertThat(Commitment.verifies(bundle, uid, backupId, 3, wrapped, commit)).isFalse()
        assertThat(Commitment.verifies(bundle, uid, backupId, 2, wrapped + 0.toByte(), commit)).isFalse()
        assertThat(Commitment.verifies(bundle, uid, backupId, 2, wrapped, commit.copyOf().also { it[10] = (it[10] + 1).toByte() })).isFalse()
    }

    @Test
    fun associatedDataIsExactlyTheDesignedStrings() {
        fun text(bytes: ByteArray) = bytes.toString(Charsets.UTF_8)
        assertThat(text(Ad.record(uid, backupId, rid))).isEqualTo("edgr/heycam/rec/v1|$uid|$backupId|$rid")
        assertThat(text(Ad.tombstone(uid, backupId, "${rid}t"))).isEqualTo("edgr/heycam/del/v1|$uid|$backupId|${rid}t")
        assertThat(text(Ad.blob(uid, backupId, bid))).isEqualTo("edgr/heycam/blob/v1|$uid|$backupId|$bid")
        assertThat(text(Ad.device(uid, backupId, deviceId))).isEqualTo("edgr/heycam/dev/v1|$uid|$backupId|$deviceId")
        assertThat(text(Ad.bundle(uid, backupId, 7))).isEqualTo("edgr/heycam/dkb/v1|$uid|$backupId|7")
        assertThat(text(Ad.commitment(uid, backupId, 7))).isEqualTo("edgr/heycam/rk/v1|$uid|$backupId|7|")
        // Malformed ids are bugs, and could otherwise smuggle a separator in.
        assertThrows(IllegalArgumentException::class.java) { Ad.record("a|b", backupId, rid) }
        assertThrows(IllegalArgumentException::class.java) { Ad.record(uid, backupId.uppercase(), rid) }
        assertThrows(IllegalArgumentException::class.java) { Ad.record(uid, backupId, "$rid|x") }
        assertThrows(IllegalArgumentException::class.java) { Ad.blob(uid, backupId, "../../etc") }
        assertThrows(IllegalArgumentException::class.java) { Ad.device(uid, backupId, "short") }
        assertThrows(IllegalArgumentException::class.java) { Ad.bundle(uid, backupId, 0) }
        assertThrows(IllegalArgumentException::class.java) { keys.sealRecord("not-a-rid", ByteArray(1)) }
    }

    private fun assertRefused(block: () -> Any) {
        assertThrows(GeneralSecurityException::class.java) { block() }
    }

    private fun assertBlobRefused(block: () -> Any) {
        assertThrows(BlobDecryptionException::class.java) { block() }
    }

    private fun encrypt(keys: BackupKeys, bid: String, plaintext: ByteArray): ByteArray =
        ByteArrayOutputStream().also { keys.encryptBlob(bid, ByteArrayInputStream(plaintext), it) }.toByteArray()

    private fun decrypt(keys: BackupKeys, bid: String, ciphertext: ByteArray): ByteArray =
        ByteArrayOutputStream().also { keys.decryptBlob(bid, ByteArrayInputStream(ciphertext), it) }.toByteArray()

    private fun randomBytes(size: Int, seed: Long) = ByteArray(size).also { Random(seed).nextBytes(it) }

    private fun digest(algorithm: String, file: File): ByteArray {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private class ZeroStream(private var left: Long) : InputStream() {
        override fun read(): Int = if (left-- > 0) 0 else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = minOf(len.toLong(), left).toInt()
            b.fill(0, off, off + n)
            left -= n
            return n
        }
    }

    private class CountingSink : OutputStream() {
        var count = 0L

        override fun write(b: Int) {
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            count += len
        }
    }
}
