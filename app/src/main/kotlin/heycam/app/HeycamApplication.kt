package heycam.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import heycam.core.sync.SyncBootstrap
import javax.inject.Inject

@HiltAndroidApp
class HeycamApplication : Application() {
    @Inject lateinit var syncBootstrap: SyncBootstrap
    @Inject lateinit var startup: AppStartup

    override fun onCreate() {
        super.onCreate()
        // WorkManager first (the manifest removes its own initializer), before anything can schedule work.
        syncBootstrap.initialize()
        startup.run()
    }
}
