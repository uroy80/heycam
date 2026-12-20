package heycam.core.account.di

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import heycam.core.account.ACCOUNT_PREFERENCES
import heycam.core.account.AccountRepository
import heycam.core.account.BuildConfig
import heycam.core.account.CredentialManagerPhoneCredentials
import heycam.core.account.EntitlementRepository
import heycam.core.account.FirebaseAccountRepository
import heycam.core.account.FirebaseBootstrap
import heycam.core.account.PhoneCredentials
import heycam.core.account.ProfilePhoto
import heycam.core.account.UnavailableAccountRepository
import heycam.core.account.UnavailableEntitlementRepository
import heycam.core.common.ApplicationScope
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import heycam.core.domain.account.AccountSummary
import java.io.File
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope

/**
 * Design §3.6: Firebase where `BuildConfig.ACCOUNTS_ENABLED` (heycam.accountsEnabled) is on, otherwise
 * [UnavailableAccountRepository]: signed out, with no Account screens. Tests swap this module out with
 * @TestInstallIn and FakeAccountModule from :core:testing.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AccountModule {
    @Binds
    abstract fun phoneCredentials(impl: CredentialManagerPhoneCredentials): PhoneCredentials

    /** Settings and Library read the same account through :core:domain. */
    @Binds
    abstract fun accountSummary(impl: AccountRepository): AccountSummary

    companion object {
        @Provides
        @Singleton
        fun accountRepository(
            @ApplicationContext context: Context,
            network: NetworkMonitor,
            phone: PhoneCredentials,
            log: HeycamLog,
            @ApplicationScope scope: CoroutineScope,
        ): AccountRepository {
            if (!BuildConfig.ACCOUNTS_ENABLED) return UnavailableAccountRepository(isAvailable = false)
            val bootstrap = FirebaseBootstrap(context)
            return FirebaseAccountRepository(
                firebase = { bootstrap.auth },
                marks = context.getSharedPreferences(ACCOUNT_PREFERENCES, Context.MODE_PRIVATE),
                network = network,
                phone = phone,
                picture = ProfilePhoto(File(context.noBackupFilesDir, "profile"), network, log, scope),
                log = log,
                scope = scope,
            )
        }

        @Provides
        @Singleton
        fun entitlementRepository(): EntitlementRepository = UnavailableEntitlementRepository()
    }
}
