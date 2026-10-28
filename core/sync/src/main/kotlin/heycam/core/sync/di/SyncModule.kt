package heycam.core.sync.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import heycam.core.account.AccountRepository
import heycam.core.common.HeycamLog
import heycam.core.domain.backup.BackupStatus
import heycam.core.sync.BackupController
import heycam.core.sync.SyncScheduler
import heycam.core.sync.UnavailableBackupController
import heycam.core.sync.WorkManagerSyncScheduler
import javax.inject.Singleton

/**
 * Design §3.6. Until the engine arrives (wave 3) the controller is [UnavailableBackupController]; SyncBootstrap and
 * HeycamWorkerFactory are injected directly. Tests swap this module out with @TestInstallIn and FakeSyncModule from
 * :core:testing.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    @Binds
    abstract fun scheduler(impl: WorkManagerSyncScheduler): SyncScheduler

    /** Settings and Library read the same status through :core:domain. */
    @Binds
    abstract fun backupStatus(impl: BackupController): BackupStatus

    companion object {
        @Provides
        @Singleton
        fun backupController(account: AccountRepository, scheduler: SyncScheduler, log: HeycamLog): BackupController =
            UnavailableBackupController(account, scheduler, log)
    }
}
