package heycam.core.crypto.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import heycam.core.common.DispatcherProvider
import heycam.core.common.HeycamLog
import heycam.core.crypto.BlockStoreRecoveryKeyBackup
import heycam.core.crypto.KeyVault
import heycam.core.crypto.KeystoreLocalKeyWrap
import heycam.core.crypto.LocalKeyWrap
import heycam.core.crypto.RecoveryKeyBackup
import heycam.core.crypto.TinkKeyVault
import java.io.File
import javax.inject.Singleton

/** Design §3.6. Tests swap this module out with @TestInstallIn and FakeCryptoModule from :core:testing. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CryptoModule {
    @Binds
    abstract fun localKeyWrap(impl: KeystoreLocalKeyWrap): LocalKeyWrap

    @Binds
    abstract fun recoveryKeyBackup(impl: BlockStoreRecoveryKeyBackup): RecoveryKeyBackup

    companion object {
        /** noBackupFilesDir/sync: neither Google backup nor device transfer copies it (design §4.8, §6.1). */
        @Provides
        @Singleton
        fun keyVault(@ApplicationContext context: Context, wrap: LocalKeyWrap, dispatchers: DispatcherProvider, log: HeycamLog): KeyVault =
            TinkKeyVault(File(context.noBackupFilesDir, "sync"), wrap, dispatchers.io, log)
    }
}
