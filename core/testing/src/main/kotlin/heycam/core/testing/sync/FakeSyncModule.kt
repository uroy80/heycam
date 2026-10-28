package heycam.core.testing.sync

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import heycam.core.domain.backup.BackupStatus
import heycam.core.sync.BackupController
import heycam.core.sync.SyncScheduler
import heycam.core.sync.di.SyncModule
import heycam.core.testing.account.FakeAccountRepository
import javax.inject.Singleton

/**
 * In every Hilt test that has :core:testing, backup is [FakeBackupController] over [FakeAccountRepository], and no
 * WorkManager work is ever scheduled (design §3.6). Tests inject [FakeBackupController] to drive it.
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [SyncModule::class])
object FakeSyncModule {
    @Provides
    @Singleton
    fun fakeBackupController(account: FakeAccountRepository): FakeBackupController = FakeBackupController(account = account)

    @Provides
    fun backupController(fake: FakeBackupController): BackupController = fake

    @Provides
    fun backupStatus(fake: FakeBackupController): BackupStatus = fake

    @Provides
    @Singleton
    fun syncScheduler(): SyncScheduler = RecordingSyncScheduler()
}
