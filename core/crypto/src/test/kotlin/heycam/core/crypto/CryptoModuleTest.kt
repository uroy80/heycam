package heycam.core.crypto

import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The production Hilt graph of :core:crypto (design §3.6) builds without touching the Keystore or Block Store. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class CryptoModuleTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var vault: KeyVault
    @Inject lateinit var vaultAgain: KeyVault
    @Inject lateinit var wrap: LocalKeyWrap
    @Inject lateinit var recoveryKeyBackup: RecoveryKeyBackup

    @Before fun inject() = hilt.inject()

    @Test
    fun oneInstancePerRole() {
        assertThat(vault).isInstanceOf(TinkKeyVault::class.java)
        assertThat(vaultAgain).isSameInstanceAs(vault)
        assertThat(wrap).isInstanceOf(KeystoreLocalKeyWrap::class.java)
        assertThat(recoveryKeyBackup).isInstanceOf(BlockStoreRecoveryKeyBackup::class.java)
    }
}
