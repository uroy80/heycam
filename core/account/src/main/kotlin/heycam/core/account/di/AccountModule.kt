package heycam.core.account.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import heycam.core.account.AccountRepository
import heycam.core.account.BuildConfig
import heycam.core.account.CredentialManagerPhoneCredentials
import heycam.core.account.EntitlementRepository
import heycam.core.account.PhoneCredentials
import heycam.core.account.UnavailableAccountRepository
import heycam.core.account.UnavailableEntitlementRepository
import heycam.core.domain.account.AccountSummary
import javax.inject.Singleton

/**
 * Design §3.6. Until wave 3 binds Firebase, the account is [UnavailableAccountRepository]: signed out, with the
 * Account screens shown only where `BuildConfig.ACCOUNTS_ENABLED` (heycam.accountsEnabled) is on. Tests swap this
 * module out with @TestInstallIn and FakeAccountModule from :core:testing.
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
        fun accountRepository(): AccountRepository = UnavailableAccountRepository(isAvailable = BuildConfig.ACCOUNTS_ENABLED)

        @Provides
        @Singleton
        fun entitlementRepository(): EntitlementRepository = UnavailableEntitlementRepository()
    }
}
