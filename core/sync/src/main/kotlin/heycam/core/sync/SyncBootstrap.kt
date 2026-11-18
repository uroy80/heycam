package heycam.core.sync

import android.content.Context
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import dagger.hilt.android.qualifiers.ApplicationContext
import heycam.core.common.HeycamLog
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts WorkManager with [HeycamWorkerFactory] (design §3.6). The app manifest removes WorkManager's own start-up
 * initializer, so HeycamApplication.onCreate calls [initialize] first, before anything can schedule or run work.
 * It never touches Firebase.
 *
 * A build without backup ([backupEnabled] false) starts WorkManager only on a phone where a build with backup ran
 * before, whose work may still be scheduled: the controller then cancels it (design §12.1). Everywhere else
 * WorkManager stays off, so a release without backup creates no work database and does nothing at boot.
 */
@Singleton
class SyncBootstrap internal constructor(
    private val context: Context,
    private val factory: HeycamWorkerFactory,
    private val log: HeycamLog,
    private val backupEnabled: Boolean,
) {
    @Inject constructor(@ApplicationContext context: Context, factory: HeycamWorkerFactory, log: HeycamLog) :
        this(context, factory, log, BuildConfig.BACKUP_ENABLED)

    fun initialize() {
        if (WorkManager.isInitialized() || !needed()) return
        WorkManager.initialize(
            context,
            Configuration.Builder().setWorkerFactory(factory).setMinimumLoggingLevel(WARN).build(),
        )
    }

    /**
     * Whether WorkManager starts: always with backup, which first notes on this phone that it did; without backup,
     * only where that note is. The note sits beside WorkManager's database in the no-backup files, so it never moves
     * to another phone without it.
     */
    internal fun needed(): Boolean {
        val note = File(context.noBackupFilesDir, STARTED_NOTE)
        if (!backupEnabled) return note.exists()
        try {
            note.createNewFile()
        } catch (e: IOException) { // a later build without backup would not know to cancel this phone's work
            log.w(TAG, "WorkManager start not noted: ${e.javaClass.simpleName}")
        }
        return true
    }

    internal companion object {
        /** In noBackupFilesDir: a build with backup started WorkManager on this phone. */
        const val STARTED_NOTE = "heycam-workmanager-started"
        private const val TAG = "Backup"

        // android.util.Log.WARN: WorkManager logs warnings and errors only.
        private const val WARN = 5
    }
}

/**
 * Creates heycam's workers with their dependencies, by hand (PLAN D11: no hilt-work). There are none until the sync
 * engine arrives (wave 3); null leaves the class to WorkManager's reflection, which fails work it cannot create.
 */
@Singleton
class HeycamWorkerFactory @Inject constructor() : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = null
}

/** WorkManager's unique work names (design §5.9). */
object SyncWork {
    const val NOW = "sync-now"
    const val PERIODIC = "sync-periodic"
    const val BLOBS = "sync-blobs"

    val ALL = listOf(NOW, PERIODIC, BLOBS)
}

/** Schedules backup work (design §5.9). The engine adds the enqueue calls; today it can only stop everything. */
interface SyncScheduler {
    /** Cancels every backup worker, scheduled or running. */
    fun cancelAll()
}

class WorkManagerSyncScheduler @Inject constructor(@ApplicationContext private val context: Context) : SyncScheduler {
    override fun cancelAll() {
        // Not started ([SyncBootstrap]): no build with backup ran on this phone, so nothing was ever scheduled.
        if (!WorkManager.isInitialized()) return
        val workManager = WorkManager.getInstance(context)
        SyncWork.ALL.forEach { workManager.cancelUniqueWork(it) }
    }
}
