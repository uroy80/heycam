package heycam.core.sync

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import heycam.core.common.HeycamLog
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * When WorkManager starts (design §3.4, §12.1): always in a build with backup, which notes it on the phone; in a
 * build without backup only where that note is, to cancel what a build with backup scheduled. A release without
 * backup on a phone that never had one leaves WorkManager off: no work database, nothing at boot.
 */
@RunWith(RobolectricTestRunner::class)
class SyncBootstrapTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val note = File(context.noBackupFilesDir, SyncBootstrap.STARTED_NOTE)
    private val warnings = mutableListOf<String>()
    private val log = object : HeycamLog {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) { warnings += message }
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }

    private fun bootstrap(backupEnabled: Boolean) = SyncBootstrap(context, HeycamWorkerFactory(), log, backupEnabled)

    @Before fun freshPhone() {
        note.delete()
    }

    @Test
    fun withoutBackupOnAPhoneThatNeverHadItWorkManagerStaysOff() {
        assertThat(bootstrap(backupEnabled = false).needed()).isFalse()
        assertThat(note.exists()).isFalse()
    }

    @Test
    fun withBackupItStartsAndNotesIt() {
        assertThat(bootstrap(backupEnabled = true).needed()).isTrue()
        assertThat(note.exists()).isTrue()
        assertThat(bootstrap(backupEnabled = true).needed()).isTrue() // the next start too
        assertThat(warnings).isEmpty()
    }

    @Test
    fun withoutBackupAfterABuildWithBackupItStartsToCancelItsWork() {
        bootstrap(backupEnabled = true).needed()
        assertThat(bootstrap(backupEnabled = false).needed()).isTrue()
    }

    @Test
    fun aNoteThatCannotBeWrittenIsNotACrash() {
        val unwritable = object : ContextWrapper(context) { // a folder that is not there: createNewFile throws
            override fun getNoBackupFilesDir() = File(context.noBackupFilesDir, "absent/deeper")
        }
        assertThat(SyncBootstrap(unwritable, HeycamWorkerFactory(), log, backupEnabled = true).needed()).isTrue()
        assertThat(warnings).containsExactly("WorkManager start not noted: IOException")
    }
}
