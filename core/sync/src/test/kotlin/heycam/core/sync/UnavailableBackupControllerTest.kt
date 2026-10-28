package heycam.core.sync

import com.google.common.truth.Truth.assertThat
import heycam.core.account.AccountRepository
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GoogleIdToken
import heycam.core.common.HeycamLog
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.backup.BackupState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The backup binding before the sync engine (design §3.4, §12.1): backup is off and cannot go on, scheduled work is
 * cancelled at every start, and sign-out and account deletion still do their account half.
 */
class UnavailableBackupControllerTest {
    private val account = RecordingAccount()
    private val scheduler = object : SyncScheduler {
        var cancels = 0
        var failing = false

        override fun cancelAll() {
            if (failing) throw IllegalStateException("WorkManager is not initialized properly")
            cancels++
        }
    }
    private val warnings = mutableListOf<String>()
    private val log = object : HeycamLog {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) { warnings += message }
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }
    private val controller = UnavailableBackupController(account, scheduler, log)

    @Test
    fun backupIsOffAndStaysOff() = runTest {
        assertThat(controller.isAvailable).isFalse()
        assertThat(controller.state.value).isEqualTo(BackupState.Off)
        assertThat(controller.keyToShow.value).isNull()
        assertThat(controller.question.value).isNull()
        assertThat(controller.turnOn()).isEqualTo(TurnOnResult.Failed(BackupError.Unavailable))
        assertThat(controller.confirmRecoveryKey("TV0W")).isEqualTo(KeyConfirmResult.Failed(BackupError.Unavailable))
        assertThat(controller.enterRecoveryKey("7K3M Q9XA")).isEqualTo(KeyEntryResult.Failed(BackupError.Unavailable))
        assertThat(controller.devices()).isEqualTo(DevicesResult.Failed(BackupError.Unavailable))
        listOf(
            controller.turnOff(), controller.deleteBackup(), controller.startOver(), controller.newRecoveryKey(),
            controller.checkBackup(), controller.removeDevice("a".repeat(32)),
            controller.answer(BackupQuestion.DeleteFromBackup(3), yes = true),
        ).forEach { assertThat(it).isEqualTo(BackupResult.Failed(BackupError.Unavailable)) }
        assertThat(controller.unsyncedChanges()).isEqualTo(0)
        assertThat(controller.diagnostics()).isEmpty()
        assertThat(controller.state.value).isEqualTo(BackupState.Off)
    }

    @Test
    fun everyStartCancelsScheduledWork() {
        controller.onAppStart()
        controller.onAppStart()
        assertThat(scheduler.cancels).isEqualTo(2)
    }

    @Test
    fun aStartBeforeWorkManagerIsReadyIsNotACrash() {
        scheduler.failing = true
        controller.onAppStart()
        assertThat(warnings).containsExactly("Backup work not cancelled: IllegalStateException")
    }

    @Test
    fun signOutAndAccountDeletionDoTheAccountHalf() = runTest {
        controller.signOut(removeKey = true, removeRestoredScans = true)
        assertThat(account.calls).containsExactly("signOut")

        account.deleteResult = AuthResult.Failed(AuthError.RecentLoginRequired)
        assertThat(controller.deleteAccount()).isEqualTo(BackupResult.Failed(BackupError.Auth(AuthError.RecentLoginRequired)))
        account.deleteResult = AuthResult.Done(Unit)
        assertThat(controller.deleteAccount()).isEqualTo(BackupResult.Done)
        assertThat(account.calls).containsExactly("signOut", "deleteAccount", "deleteAccount").inOrder()
    }

    private class RecordingAccount : AccountRepository {
        val calls = mutableListOf<String>()
        var deleteResult: AuthResult<Unit> = AuthResult.Done(Unit)

        override val isAvailable = true
        override val state = MutableStateFlow<AccountState>(AccountState.SignedOut)

        override suspend fun signOut() {
            calls += "signOut"
        }

        override suspend fun deleteAccount(): AuthResult<Unit> {
            calls += "deleteAccount"
            return deleteResult
        }

        override suspend fun signInWithGoogle(token: GoogleIdToken): AuthResult<Account> = unused()
        override suspend fun createAccount(email: String, password: String): AuthResult<Account> = unused()
        override suspend fun signIn(email: String, password: String): AuthResult<Account> = unused()
        override suspend fun sendVerificationEmail(): AuthResult<Unit> = unused()
        override suspend fun reload(): AuthResult<Account> = unused()
        override suspend fun sendPasswordReset(email: String): AuthResult<Unit> = unused()
        override suspend fun linkGoogle(token: GoogleIdToken): AuthResult<Account> = unused()
        override suspend fun reauthenticateWithPassword(password: String): AuthResult<Unit> = unused()
        override suspend fun reauthenticateWithGoogle(token: GoogleIdToken): AuthResult<Unit> = unused()

        private fun unused(): Nothing = throw AssertionError("not part of backup's account half")
    }
}
