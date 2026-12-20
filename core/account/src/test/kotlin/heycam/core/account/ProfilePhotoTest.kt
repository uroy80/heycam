package heycam.core.account

import android.graphics.Bitmap
import com.google.common.truth.Truth.assertThat
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfilePhotoTest {
    @get:Rule val temp = TemporaryFolder()

    private val folder by lazy { File(temp.root, "profile") }
    private val asked = mutableListOf<String>()
    private val online = CompletableDeferred<Unit>()
    private var answer: () -> ByteArray = { png(96) }

    private val network = object : NetworkMonitor {
        override suspend fun awaitOnline() = online.await()
        override fun isOnline() = online.isCompleted
    }
    private val log = object : HeycamLog {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) = Unit
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }

    private fun png(side: Int) = ByteArrayOutputStream()
        .also { Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        .toByteArray()

    private fun TestScope.photo(): ProfilePhoto {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return ProfilePhoto(folder, network, log, TestScope(dispatcher).also { backgroundScopes += it }, dispatcher) { asked += it; answer() }
    }

    private val backgroundScopes = mutableListOf<TestScope>()

    @Test
    fun downloadsOnceAndForgetsAtSignOut() = runTest {
        val photo = photo()
        photo.show(LINK)
        assertThat(photo.bitmap.value).isNull() // offline: waits
        assertThat(asked).isEmpty()

        online.complete(Unit)
        assertThat(photo.bitmap.value!!.width).isEqualTo(96)
        assertThat(asked).containsExactly("https://lh3.googleusercontent.com/a/ada=s192-c")

        val nextStart = photo()
        nextStart.show(LINK)
        assertThat(nextStart.bitmap.value).isNotNull()
        assertThat(asked).hasSize(1) // from the phone

        nextStart.show(null)
        assertThat(nextStart.bitmap.value).isNull()
        assertThat(folder.exists()).isFalse()
    }

    @Test
    fun anotherPictureReplacesTheKeptOne() = runTest {
        online.complete(Unit)
        val photo = photo()
        photo.show(LINK)
        photo.show("https://lh3.googleusercontent.com/a/eve=s96-c")
        assertThat(asked).hasSize(2)
        assertThat(folder.list()).hasLength(1)
    }

    @Test
    fun aFailedOrBrokenDownloadShowsNothingAndKeepsNothing() = runTest {
        online.complete(Unit)
        listOf<() -> ByteArray>({ throw IOException() }, { "not a picture".toByteArray() }, { png(3000) }).forEach {
            answer = it
            val photo = photo()
            photo.show(LINK)
            assertThat(photo.bitmap.value).isNull()
            assertThat(folder.exists()).isFalse()
        }
        assertThat(asked).hasSize(3)
    }

    @Test
    fun onlyGooglesPictureServerOverHttps() = runTest {
        online.complete(Unit)
        listOf(
            "http://lh3.googleusercontent.com/a/ada", "https://example.com/ada.png", "https://googleusercontent.com.example.com/a",
            "https://evilgoogleusercontent.com/a", "https://lh3.googleusercontent.com@example.com/a", "https://lh3.googleusercontent.com:8443/a",
            "file:///data/data/in.edgr.heycam/x", "not a link", "",
        ).forEach { link ->
            val photo = photo()
            photo.show(link)
            assertThat(photo.bitmap.value).isNull()
        }
        assertThat(asked).isEmpty()
        assertThat(pictureAddress("https://lh3.googleusercontent.com/a/ada")).isEqualTo("https://lh3.googleusercontent.com/a/ada")
    }

    private companion object {
        const val LINK = "https://lh3.googleusercontent.com/a/ada=s96-c"
    }
}
