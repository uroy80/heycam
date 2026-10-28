package heycam.core.testing.sync

import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.domain.account.AccountState
import heycam.core.domain.backup.BackupState
import heycam.core.sync.BackupError
import heycam.core.sync.BackupResult
import heycam.core.sync.KeyConfirmResult
import heycam.core.sync.KeyEntryResult
import heycam.core.sync.TurnOnResult
import heycam.core.testing.account.FakeAccountRepository
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The backup fake walks the screens' paths (account-sync design §4.6, §5.10, §6.2, §8.1). */
class SyncFakesTest {
    private val accounts = FakeAccountRepository()
    private val backup = FakeBackupController(account = accounts)

    @Test
    fun newBackupShowsTheKeyAndConfirmsItsLastGroup() = runTest {
        assertThat(backup.turnOn()).isEqualTo(TurnOnResult.ShowRecoveryKey)
        assertThat(backup.keyToShow.value).isEqualTo(FakeBackupController.KEY)
        assertThat(backup.confirmRecoveryKey("QR8S")).isEqualTo(KeyConfirmResult.Mismatch)
        assertThat(backup.confirmRecoveryKey("tv0w")).isEqualTo(KeyConfirmResult.Saved)
        assertThat(backup.keyToShow.value).isNull()
        assertThat(backup.state.value).isInstanceOf(BackupState.UpToDate::class.java)
    }

    @Test
    fun aKeyTypedWithTheUsualSlips() = runTest {
        backup.turnOnResult = TurnOnResult.EnterRecoveryKey
        assertThat(backup.turnOn()).isEqualTo(TurnOnResult.EnterRecoveryKey)
        assertThat(backup.enterRecoveryKey("7K3M Q9XA")).isEqualTo(KeyEntryResult.Typo)
        assertThat(backup.enterRecoveryKey("7K3M-Q9XA-B2CD-EF4G-HJ5K-MN6P-QR8S-TV0X")).isEqualTo(KeyEntryResult.WrongKey)
        assertThat(backup.enterRecoveryKey("7k3m q9xa b2cd ef4g hj5k mn6p qr8s tvow")).isEqualTo(KeyEntryResult.Unlocked)
    }

    @Test
    fun offlineAndScriptedFailures() = runTest {
        backup.online = false
        assertThat(backup.turnOn()).isEqualTo(TurnOnResult.Failed(BackupError.Offline))
        assertThat(backup.deleteBackup()).isEqualTo(BackupResult.Failed(BackupError.Offline))
        backup.online = true
        backup.failNext = BackupError.TooManyPhones(10)
        assertThat(backup.turnOn()).isEqualTo(TurnOnResult.Failed(BackupError.TooManyPhones(10)))
        assertThat(backup.deleteBackup()).isEqualTo(BackupResult.Done)
        assertThat(backup.state.value).isInstanceOf(BackupState.Deleting::class.java)
    }

    @Test
    fun signOutAndDeletionReachTheAccount() = runTest {
        accounts.signInAs("ada@example.com")
        backup.signOut(removeKey = true, removeRestoredScans = false)
        assertThat(accounts.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(backup.calls).contains("signOut(removeKey=true, removeRestoredScans=false)")

        accounts.signInAs("ada@example.com")
        accounts.failNext = AuthError.RecentLoginRequired
        assertThat(backup.deleteAccount()).isEqualTo(BackupResult.Failed(BackupError.Auth(AuthError.RecentLoginRequired)))
        assertThat(backup.deleteAccount()).isEqualTo(BackupResult.Done)
        assertThat(accounts.state.value).isEqualTo(AccountState.SignedOut)
    }

    @Test
    fun aBuildWithoutBackupRefusesEveryBackupCall() = runTest {
        val off = FakeBackupController(isAvailable = false)
        assertThat(off.turnOn()).isEqualTo(TurnOnResult.Failed(BackupError.Unavailable))
        assertThat(off.newRecoveryKey()).isEqualTo(BackupResult.Failed(BackupError.Unavailable))
    }

    @Test
    fun aBuildWithoutBackupStillDeletesTheAccount() = runTest {
        val off = FakeBackupController(isAvailable = false, account = accounts)
        accounts.signInAs("ada@example.com")
        assertThat(off.deleteAccount()).isEqualTo(BackupResult.Done)
        assertThat(accounts.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(accounts.calls).contains("deleteAccount")
    }
}
