package heycam.core.crypto

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.common.truth.Truth.assertThat
import heycam.core.common.AndroidHeycamLog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Account-sync design §11.3: the recovery key in Block Store through [BlockStoreRecoveryKeyBackup]. Skipped where
 * Play services are missing. An emulator without a screen lock has no end-to-end encryption, so the plumbing is
 * tested with an instance that stores anyway; the app's own instance must agree with `isAvailable()`. The logcat line
 * records whether end-to-end encryption was available, for the API 28 question in design §13.3.
 */
@RunWith(AndroidJUnit4::class)
class BlockStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val log = AndroidHeycamLog(debugEnabled = true)
    private val uid = "BlockStoreTest00000000000000"
    private val backupId = "0123456789abcdef0123456789abcdef"
    private val anyEncryption = BlockStoreRecoveryKeyBackup(context, log, requireEndToEnd = false)

    @After
    fun cleanUp() = runBlocking<Unit> { anyEncryption.delete(uid) }

    @Test
    fun storesRetrievesAndDeletesTheRecoveryKey() = runBlocking<Unit> {
        val play = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
        assumeTrue("Block Store needs Google Play services", play == ConnectionResult.SUCCESS)
        val endToEnd = anyEncryption.isAvailable()
        log.w("BlockStoreTest", "API ${Build.VERSION.SDK_INT}: Block Store end-to-end encryption available = $endToEnd")

        anyEncryption.delete(uid)
        assertThat(anyEncryption.load(uid)).isNull()

        // The app saves only where Block Store encrypts end to end (design §6.1).
        val first = SavedRecoveryKey(backupId, 1, RecoveryKey.generate())
        assertThat(BlockStoreRecoveryKeyBackup(context, log).save(uid, first)).isEqualTo(endToEnd)

        assertThat(anyEncryption.save(uid, first)).isTrue()
        val loaded = anyEncryption.load(uid)!!
        assertThat(loaded.backupId).isEqualTo(backupId)
        assertThat(loaded.epoch).isEqualTo(1)
        assertThat(loaded.recoveryKey).isEqualTo(first.recoveryKey)

        // A newer key replaces the entry; one entry per account.
        val second = SavedRecoveryKey(backupId, 2, RecoveryKey.generate())
        assertThat(anyEncryption.save(uid, second)).isTrue()
        assertThat(anyEncryption.load(uid)!!.recoveryKey).isEqualTo(second.recoveryKey)

        // A reset elsewhere deletes the entry only when it names the old backup (design §5.10 BACKUP_RESET).
        assertThat(anyEncryption.delete(uid, onlyFor = "fedcba9876543210fedcba9876543210")).isTrue()
        assertThat(anyEncryption.load(uid)).isNotNull()
        assertThat(anyEncryption.delete(uid, onlyFor = backupId)).isTrue()
        assertThat(anyEncryption.load(uid)).isNull()
    }
}
