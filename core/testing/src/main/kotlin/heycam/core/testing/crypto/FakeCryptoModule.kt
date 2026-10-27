package heycam.core.testing.crypto

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import heycam.core.crypto.KeyVault
import heycam.core.crypto.LocalKeyWrap
import heycam.core.crypto.RecoveryKeyBackup
import heycam.core.crypto.di.CryptoModule
import java.io.File
import javax.inject.Singleton

/**
 * In every Hilt test that has :core:testing, keys stay out of the Android Keystore and Block Store (design §3.6):
 * [FakeKeyVault] in a fresh cache directory, [FakeLocalKeyWrap] and [FakeRecoveryKeyBackup]. Tests reach them by
 * injecting the interfaces and casting.
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [CryptoModule::class])
object FakeCryptoModule {
    @Provides
    @Singleton
    fun localKeyWrap(): FakeLocalKeyWrap = FakeLocalKeyWrap()

    @Provides
    fun localKeyWrapBinding(fake: FakeLocalKeyWrap): LocalKeyWrap = fake

    @Provides
    @Singleton
    fun keyVault(@ApplicationContext context: Context, wrap: FakeLocalKeyWrap): KeyVault =
        FakeKeyVault(File(context.cacheDir, "fake-key-vault").apply { deleteRecursively() }, wrap)

    @Provides
    @Singleton
    fun recoveryKeyBackup(): RecoveryKeyBackup = FakeRecoveryKeyBackup()
}
