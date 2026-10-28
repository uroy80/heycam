package heycam.core.sync

import android.content.Context
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts WorkManager with [HeycamWorkerFactory] (design §3.6). The app manifest removes WorkManager's own start-up
 * initializer, so HeycamApplication.onCreate calls [initialize] first, before anything can schedule or run work.
 * It never touches Firebase.
 */
@Singleton
class SyncBootstrap @Inject constructor(
    @ApplicationContext private val context: Context,
    private val factory: HeycamWorkerFactory,
) {
    fun initialize() {
        if (WorkManager.isInitialized()) return
        WorkManager.initialize(
            context,
            Configuration.Builder().setWorkerFactory(factory).setMinimumLoggingLevel(WARN).build(),
        )
    }

    private companion object {
        // android.util.Log.WARN: WorkManager logs warnings and errors only.
        const val WARN = 5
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
        val workManager = WorkManager.getInstance(context)
        SyncWork.ALL.forEach { workManager.cancelUniqueWork(it) }
    }
}
