package heycam.core.crypto

import java.io.File
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The unlocked keys of one backup ([KeyVault.unlock]). Every ciphertext is bound to [uid], [backupId] and its own id
 * (design §6.1), so a record never opens as another record, a tombstone or a record of another backup. Ids are checked
 * against their formats (design §5.2); a malformed one is a bug and throws IllegalArgumentException.
 */
class BackupKeys internal constructor(val uid: String, val backupId: String, internal val bundle: DataKeyBundle) {
    /** A record's `ct` (design §5.4); [payload] is already JSON and gzip. */
    fun sealRecord(rid: String, payload: ByteArray): ByteArray = bundle.recordAead.encrypt(payload, Ad.record(uid, backupId, rid))

    /** @throws GeneralSecurityException when [ciphertext] is not this backup's record [rid], unaltered. */
    fun openRecord(rid: String, ciphertext: ByteArray): ByteArray = bundle.recordAead.decrypt(ciphertext, Ad.record(uid, backupId, rid))

    /** A tombstone's `ct`: deletes are authenticated, so a forged one deletes nothing (design §5.4). */
    fun sealTombstone(rid: String, payload: ByteArray): ByteArray = bundle.recordAead.encrypt(payload, Ad.tombstone(uid, backupId, rid))

    /** @throws GeneralSecurityException when [ciphertext] is not this backup's tombstone for [rid]. */
    fun openTombstone(rid: String, ciphertext: ByteArray): ByteArray =
        bundle.recordAead.decrypt(ciphertext, Ad.tombstone(uid, backupId, rid))

    /** `devices/{deviceId}.ct` (design §6.3): the server never sees the model. */
    fun sealDeviceLabel(deviceId: String, label: DeviceLabel): ByteArray =
        bundle.recordAead.encrypt(json.encodeToString(DeviceLabel.serializer(), label).toByteArray(Charsets.UTF_8), Ad.device(uid, backupId, deviceId))

    /** @throws GeneralSecurityException when it does not decrypt as this backup's label for [deviceId]. */
    fun openDeviceLabel(deviceId: String, ciphertext: ByteArray): DeviceLabel {
        val bytes = bundle.recordAead.decrypt(ciphertext, Ad.device(uid, backupId, deviceId))
        return try {
            json.decodeFromString(DeviceLabel.serializer(), bytes.toString(Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            throw GeneralSecurityException("not a device label", e)
        }
    }

    /**
     * Encrypts a page image for blob [bid] with StreamingAEAD (design §5.5). Neither stream is closed. Every call gives
     * different bytes of the same length ([blobCiphertextSize]): a fresh salt and nonce prefix in the header.
     *
     * When it throws, what reached [ciphertext] has no final segment and never decrypts, so part of a page can never
     * pass for the whole page. Discard it all the same ([encryptBlobFile] does).
     *
     * @return the number of ciphertext bytes written.
     * @throws IOException when reading [plaintext] or writing [ciphertext] fails.
     */
    fun encryptBlob(bid: String, plaintext: InputStream, ciphertext: OutputStream): Long {
        val counted = CountingOutputStream(ciphertext)
        val encrypting = bundle.blobAead.newEncryptingStream(counted, Ad.blob(uid, backupId, bid))
        plaintext.copyTo(encrypting, BUFFER)
        // Not in a finally: closing writes the final segment, which would seal whatever was read before a failure as
        // a complete blob.
        encrypting.close()
        return counted.count
    }

    /**
     * Decrypts blob [bid]. Neither stream is closed. Bytes may reach [plaintext] before the end is checked, so write it
     * somewhere disposable ([decryptBlobFile] does).
     *
     * @throws BlobDecryptionException when the ciphertext is not this backup's blob [bid] or was cut short or altered.
     * @throws IOException when reading [ciphertext] or writing [plaintext] fails.
     */
    fun decryptBlob(bid: String, ciphertext: InputStream, plaintext: OutputStream): Long {
        val source = SourceStream(ciphertext)
        val decrypting = try {
            bundle.blobAead.newDecryptingStream(source, Ad.blob(uid, backupId, bid))
        } catch (e: GeneralSecurityException) {
            throw BlobDecryptionException(e)
        }
        var total = 0L
        decrypting.use {
            val buffer = ByteArray(BUFFER)
            while (true) {
                val read = try {
                    it.read(buffer)
                } catch (e: IOException) {
                    // Tink reports a segment that fails to authenticate as an IOException; only the source's own
                    // failures are real I/O.
                    if (source.failed) throw e else throw BlobDecryptionException(e)
                }
                if (read < 0) break
                plaintext.write(buffer, 0, read)
                total += read
            }
        }
        return total
    }

    /**
     * Encrypts [source] to [target] (design §5.5 step 1: `noBackupFilesDir/sync/up/<bid>.enc`). [target] appears only
     * complete: a crash midway leaves no file that could be uploaded half written.
     */
    fun encryptBlobFile(bid: String, source: File, target: File): EncryptedBlob {
        val partial = partialOf(target)
        try {
            val md5 = MessageDigest.getInstance("MD5")
            val size = source.inputStream().use { input ->
                partial.outputStream().use { out ->
                    val digesting = DigestOutputStream(out, md5)
                    encryptBlob(bid, input, digesting).also { digesting.flush(); out.fd.sync() }
                }
            }
            moveInto(partial, target)
            return EncryptedBlob(size, Base64.getEncoder().encodeToString(md5.digest()))
        } finally {
            partial.delete()
        }
    }

    /** Decrypts [source] to [target], which appears only when every segment authenticated. Throws as [decryptBlob]. */
    fun decryptBlobFile(bid: String, source: File, target: File) {
        val partial = partialOf(target)
        try {
            source.inputStream().use { input ->
                partial.outputStream().use { out -> decryptBlob(bid, input, out).also { out.fd.sync() } }
            }
            moveInto(partial, target)
        } finally {
            partial.delete()
        }
    }

    companion object {
        /** AES256_GCM_HKDF_1MB: 1 header-length byte, a 32-byte salt and a 7-byte nonce prefix. */
        private const val HEADER = 40L
        private const val SEGMENT = 1L shl 20
        private const val TAG = 16L
        private const val BUFFER = 64 * 1024
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * The ciphertext size of a [plaintextSize]-byte blob: the header, the plaintext, and a 16-byte tag for each
         * 1 MiB ciphertext segment (the first segment also holds the header; an empty blob is one empty segment).
         * The same for every encryption, which the Storage rules' size check and the heal path rely on (design §5.8).
         */
        fun blobCiphertextSize(plaintextSize: Long): Long {
            require(plaintextSize >= 0) { "size must not be negative" }
            val plaintextPerSegment = SEGMENT - TAG
            val segments = maxOf(1L, (plaintextSize + HEADER + plaintextPerSegment - 1) / plaintextPerSegment)
            return HEADER + plaintextSize + segments * TAG
        }

        private fun partialOf(target: File) = File(target.parentFile, target.name + ".part")

        private fun moveInto(partial: File, target: File) {
            if (!partial.renameTo(target)) {
                target.delete()
                if (!partial.renameTo(target)) throw IOException("could not move the finished file into place")
            }
        }
    }

    /** Remembers whether the ciphertext source itself failed, to tell I/O errors from authentication failures. */
    private class SourceStream(input: InputStream) : FilterInputStream(input) {
        var failed = false
            private set

        override fun read(): Int = guard { super.read() }

        override fun read(b: ByteArray, off: Int, len: Int): Int = guard { super.read(b, off, len) }

        override fun skip(n: Long): Long = guard { super.skip(n) }

        /** The caller owns the stream. */
        override fun close() = Unit

        private inline fun <T> guard(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            failed = true
            throw e
        }
    }

    /** Counts what reaches the caller's stream and leaves it open when Tink closes the encrypting stream. */
    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }

        override fun close() = flush()
    }
}

/** An encrypted blob as `blobs/{bid}` records it (design §5.5): its size and the base64 MD5 that Storage reports. */
data class EncryptedBlob(val size: Long, val md5: String)

/** What `devices/{deviceId}.ct` holds (design §6.3). */
@Serializable
data class DeviceLabel(val label: String, val appVersion: String)
