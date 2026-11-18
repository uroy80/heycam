package heycam.core.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import heycam.core.domain.backup.BackupStatus
import java.io.File
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The production Hilt graph of :core:sync (design §3.6) before the engine: one controller behind both BackupController
 * and :core:domain's BackupStatus, and WorkManager started by SyncBootstrap with heycam's worker factory.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class SyncModuleTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var controller: BackupController
    @Inject lateinit var status: BackupStatus
    @Inject lateinit var bootstrap: SyncBootstrap
    @Inject lateinit var factory: HeycamWorkerFactory

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before fun inject() = hilt.inject()

    @Test
    fun oneControllerForBackupAndItsStatus() {
        assertThat(controller).isInstanceOf(UnavailableBackupController::class.java)
        assertThat(status).isSameInstanceAs(controller)
        assertThat(status.isAvailable).isFalse()
    }

    @Test
    fun syncBootstrapStartsWorkManagerOnceWithHeycamsFactory() {
        // As on a phone where a build with backup ran, so it starts whatever this build's flag (SyncBootstrapTest).
        File(context.noBackupFilesDir, SyncBootstrap.STARTED_NOTE).createNewFile()
        bootstrap.initialize()
        bootstrap.initialize() // a second call is harmless
        assertThat(WorkManager.isInitialized()).isTrue()
        assertThat(WorkManager.getInstance(context).configuration.workerFactory).isSameInstanceAs(factory)
        controller.onAppStart() // cancels the backup work through WorkManager
    }
}
