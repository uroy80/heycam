package heycam.core.testing.account

import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import heycam.core.account.AccountRepository
import heycam.core.account.EntitlementRepository
import heycam.core.account.PhoneCredentials
import heycam.core.account.di.AccountModule
import heycam.core.domain.account.AccountSummary
import javax.inject.Singleton

/**
 * In every Hilt test that has :core:testing, the account is [FakeAccountRepository] (signed out, sign-in available)
 * and Google's picker is [FakePhoneCredentials]: no test reaches Firebase or Credential Manager (design §3.6). Tests
 * reach the fakes by injecting them by their own types.
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [AccountModule::class])
object FakeAccountModule {
    @Provides
    @Singleton
    fun fakeAccountRepository(): FakeAccountRepository = FakeAccountRepository()

    @Provides
    fun accountRepository(fake: FakeAccountRepository): AccountRepository = fake

    @Provides
    fun accountSummary(fake: FakeAccountRepository): AccountSummary = fake

    @Provides
    @Singleton
    fun fakePhoneCredentials(): FakePhoneCredentials = FakePhoneCredentials()

    @Provides
    fun phoneCredentials(fake: FakePhoneCredentials): PhoneCredentials = fake

    @Provides
    @Singleton
    fun fakeEntitlementRepository(): FakeEntitlementRepository = FakeEntitlementRepository()

    @Provides
    fun entitlementRepository(fake: FakeEntitlementRepository): EntitlementRepository = fake
}
