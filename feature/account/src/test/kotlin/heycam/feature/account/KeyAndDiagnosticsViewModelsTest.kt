package heycam.feature.account

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.sync.BackupError
import heycam.core.testing.common.MainDispatcherRule
import heycam.core.testing.common.TestDispatcherProvider
import heycam.core.testing.data.FakeFileStore
import heycam.core.testing.sync.FakeBackupController
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The recovery key's Done, Copy and Save as file, and the diagnostics share (design §4.6, §4.9, §11.1). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class KeyAndDiagnosticsViewModelsTest {
    @get:Rule val main = MainDispatcherRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val backup = FakeBackupController()

    @Before
    fun freshFileProvider() {
        // FileProvider caches each authority's roots per process; Robolectric gives every test a new cache directory.
        (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
    }

    private fun keyViewModel() = RecoveryKeyViewModel(backup, context, TestDispatcherProvider())

    @Test
    fun theKeyIsShownUntilItsLastGroupIsTyped() = runTest {
        backup.keyToShow.value = FakeBackupController.KEY
        val vm = keyViewModel()
        assertThat(vm.state.value.groups).isEqualTo(FakeBackupController.KEY.groups)
        assertThat(vm.keyText()).isEqualTo("0W4F BAV7 8M6F MFC7 CZKS 1V34 FMX6 9DKF")
        vm.moves.test {
            vm.setLastGroup("FMX6")
            vm.confirm()
            assertThat(vm.state.value.problem).isEqualTo(KeyProblem.Mismatch)

            vm.setLastGroup("9dkf") // any case
            assertThat(vm.state.value.problem).isNull()
            vm.confirm()
            assertThat(awaitItem()).isEqualTo(KeyMove.DONE)
        }
        assertThat(vm.state.value.groups).isNull() // gone from memory once confirmed
        assertThat(vm.keyText()).isNull()
    }

    @Test
    fun aFailedConfirmKeepsTheKey() = runTest {
        backup.keyToShow.value = FakeBackupController.KEY
        val vm = keyViewModel()
        backup.online = false
        vm.setLastGroup("9DKF")
        vm.confirm()
        assertThat(vm.state.value.problem).isEqualTo(KeyProblem.Failed(BackupError.Offline))
        assertThat(vm.state.value.groups).isEqualTo(FakeBackupController.KEY.groups)
    }

    @Test
    fun saveAsFileWritesTheKeyAndNothingElse() = runTest {
        backup.keyToShow.value = FakeBackupController.KEY
        val vm = keyViewModel()
        val picked = Uri.parse("content://com.android.externalstorage.documents/document/primary%3Aheycam-recovery-key.txt")
        val written = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(picked, written)
        vm.moves.test {
            vm.saveTo(picked)
            assertThat(awaitItem()).isEqualTo(KeyMove.SAVED_TO_FILE)
        }
        assertThat(written.toString(Charsets.UTF_8)).isEqualTo("heycam recovery key\n0W4F BAV7 8M6F MFC7 CZKS 1V34 FMX6 9DKF\n")
    }

    @Test
    fun aFileThatCannotBeWrittenSaysSo() = runTest {
        backup.keyToShow.value = FakeBackupController.KEY
        val vm = keyViewModel()
        val picked = Uri.parse("content://com.android.externalstorage.documents/document/primary%3Afull.txt")
        shadowOf(context.contentResolver).registerOutputStream(
            picked,
            object : OutputStream() {
                override fun write(b: Int) = throw IOException("disk full")
            },
        )
        vm.saveTo(picked)
        assertThat(vm.state.value.problem).isEqualTo(KeyProblem.NotSaved)
    }

    @Test
    fun diagnosticsShareAPlainTextFileThroughTheExportsProvider() = runTest {
        backup.diagnosticsText = "heycam backup diagnostics\nversion 7 (0.2.0)\nrows dirty 3\n"
        val vm = BackupDiagnosticsViewModel(backup, FakeFileStore(context.cacheDir), TestDispatcherProvider(), context)
        assertThat(vm.state.value.text).isEqualTo(backup.diagnosticsText)
        assertThat(vm.state.value.busy).isFalse()
        vm.shares.test {
            vm.share()
            val chooser = awaitItem()
            assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
            @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertThat(send.type).isEqualTo("text/plain")
            assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
            @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertThat(uri.authority).isEqualTo("${context.packageName}.exports")
            val clip: ClipData = send.clipData!!
            assertThat(clip.getItemAt(0).uri).isEqualTo(uri)
            val file = File(File(context.cacheDir, "exports"), uri.path!!.removePrefix("/exports/"))
            assertThat(file.name).isEqualTo("heycam-backup-diagnostics.txt")
            assertThat(file.readText()).isEqualTo(backup.diagnosticsText)
        }
        assertThat(vm.state.value.shareFailed).isFalse()
    }

    @Test
    fun noAppForTheShareSaysSo() = runTest {
        val vm = BackupDiagnosticsViewModel(backup, FakeFileStore(context.cacheDir), TestDispatcherProvider(), context)
        vm.shareFailed()
        assertThat(vm.state.value.shareFailed).isTrue()
    }
}
