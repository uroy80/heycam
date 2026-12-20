package heycam.core.account

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The picture on the signed-in Google account. Downloaded once from Google's picture server, the one request heycam
 * makes itself (ImportRules), then read from [folder] until sign-out deletes it. Without a connection it waits for
 * one; a failed download is tried again at the next start. Never an error: the screens show the initial instead.
 */
class ProfilePhoto(
    private val folder: File,
    private val network: NetworkMonitor,
    private val log: HeycamLog,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val download: (address: String) -> ByteArray = ::downloadPicture,
) {
    private val mutableBitmap = MutableStateFlow<Bitmap?>(null)
    val bitmap: StateFlow<Bitmap?> = mutableBitmap.asStateFlow()

    private val links = MutableSharedFlow<String?>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        // collectLatest waits for the cancelled download to end, so nothing is written after a sign-out's delete.
        scope.launch { links.distinctUntilChanged().collectLatest(::load) }
    }

    /** Shows the picture at [link]; null (signed out, or an account without one) removes it from the phone. */
    fun show(link: String?) {
        links.tryEmit(link)
    }

    private suspend fun load(link: String?) {
        mutableBitmap.value = null
        val address = link?.let(::pictureAddress)
        if (address == null) {
            withContext(io) { folder.deleteRecursively() }
            return
        }
        val file = File(folder, sha256(address))
        val kept = withContext(io) { if (file.isFile) decode(file.readBytesOrNull()) else null }
        if (kept != null) {
            mutableBitmap.value = kept
            return
        }
        network.awaitOnline()
        val bytes = withContext(io) {
            try {
                download(address)
            } catch (e: IOException) {
                log.w(TAG, "Picture not downloaded: ${e.javaClass.simpleName}") // never the link (P3)
                null
            }
        }
        val fresh = withContext(io) { decode(bytes)?.also { keep(file, bytes!!) } }
        mutableBitmap.value = fresh
    }

    private fun keep(file: File, bytes: ByteArray) {
        try {
            folder.deleteRecursively() // the picture before this one
            folder.mkdirs()
            file.writeBytes(bytes)
        } catch (e: IOException) { // a full phone: shown now, downloaded again next time
            log.w(TAG, "Picture not kept: ${e.javaClass.simpleName}")
            file.delete()
        }
    }

    private fun File.readBytesOrNull(): ByteArray? = try {
        readBytes()
    } catch (_: IOException) {
        null
    }

    private fun decode(bytes: ByteArray?): Bitmap? {
        if (bytes == null) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..MAX_SIDE || bounds.outHeight !in 1..MAX_SIDE) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "ProfilePhoto"
        const val MAX_SIDE = 2048
    }
}

private const val PICTURE_HOST = "googleusercontent.com"
private val SIZE = Regex("""=s\d+(-c)?$""")

/** [link] at the size heycam shows, or null when it is not an https link to Google's picture server. */
internal fun pictureAddress(link: String): String? {
    val uri = try {
        URI(link)
    } catch (_: URISyntaxException) {
        return null
    }
    val host = uri.host?.lowercase() ?: return null
    val google = host == PICTURE_HOST || host.endsWith(".$PICTURE_HOST")
    if (!google || !uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null || uri.port != -1) return null
    return link.replace(SIZE, "=s192-c")
}

private const val MAX_BYTES = 1 shl 20
private const val TIMEOUT_MS = 10_000

private fun downloadPicture(address: String): ByteArray {
    val connection = URL(address).openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false // nowhere but the host checked above
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.setRequestProperty("User-Agent", "heycam") // the default names the phone model
        if (connection.responseCode != HttpsURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
        val bytes = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                bytes.write(buffer, 0, read)
                if (bytes.size() > MAX_BYTES) throw IOException("Too large")
            }
        }
        return bytes.toByteArray()
    } finally {
        connection.disconnect()
    }
}
