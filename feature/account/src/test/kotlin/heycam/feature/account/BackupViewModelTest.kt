package heycam.feature.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.domain.backup.BackupState
import heycam.core.domain.backup.UnavailableReason
import heycam.core.sync.BackupError
import heycam.core.sync.BackupOptions
import heycam.core.sync.BackupQuestion
import heycam.core.sync.TurnOnResult
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.common.MainDispatcherRule
import heycam.core.testing.common.TestClock
import heycam.core.testing.sync.FakeBackupController
import java.time.Duration
import kotlin.reflect.KClass
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The Backup part of the Account screen against the backup fake (account-sync design §4.6, §5.11, §11.1). */
class BackupViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val clock = TestClock()
    private val account = FakeAccountRepository().apply { signInAs("ada@example.com") }
    private var backup = FakeBackupController(account = account, clock = clock)

    private fun TestScope.viewModel(): BackupViewModel {
        val vm = BackupViewModel(backup, account, clock)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        return vm
    }

    @Test
    fun shownOnlySignedInVerifiedAndInABuildWithBackup() = runTest {
        val vm = viewModel()
        assertThat(vm.state.value.visible).isTrue()

        account.signInAs("bob@example.com", verified = false)
        assertThat(vm.state.value.visible).isFalse() // verification gate, design §4.3

        account.signOut()
        assertThat(vm.state.value.visible).isFalse()

        account.signInAs("ada@example.com")
        backup = FakeBackupController(isAvailable = false, account = account, clock = clock)
        assertThat(viewModel().state.value.visible).isFalse()
    }

    @Test
    fun followsTheController() = runTest {
        val vm = viewModel()
        backup.state.value = BackupState.WaitingForWifi(pagesLeft = 40)
        backup.options.value = BackupOptions(useMobileData = true)
        backup.question.value = BackupQuestion.DeleteFromBackup(documents = 3)
        backup.keyToShow.value = FakeBackupController.KEY
        backup.keyChangedNote.value = true
        with(vm.state.value) {
            assertThat(this.backup).isEqualTo(BackupState.WaitingForWifi(pagesLeft = 40))
            assertThat(options.useMobileData).isTrue()
            assertThat(question).isEqualTo(BackupQuestion.DeleteFromBackup(documents = 3))
            assertThat(keyWaiting).isTrue()
            assertThat(keyChangedNote).isTrue()
            assertThat(now).isEqualTo(clock.now)
        }
    }

    @Test
    fun theClockMovesWhenTheScreenComesBack() = runTest {
        val vm = viewModel()
        clock.now = clock.now.plus(Duration.ofMinutes(5))
        assertThat(vm.state.value.now).isNotEqualTo(clock.now)
        vm.refreshClock()
        assertThat(vm.state.value.now).isEqualTo(clock.now)
    }

    @Test
    fun turnOffCheckAndTheSwitchesReachTheController() = runTest {
        backup.state.value = BackupState.UpToDate(clock.now)
        val vm = viewModel()
        vm.checkBackup()
        vm.setUseMobileData(true)
        vm.setOnlyWhileCharging(true)
        vm.turnOff()
        assertThat(backup.calls).containsExactly("checkBackup", "setUseMobileData(true)", "setOnlyWhileCharging(true)", "turnOff").inOrder()
        assertThat(vm.state.value.backup).isEqualTo(BackupState.Off)
        assertThat(vm.state.value.options).isEqualTo(BackupOptions(useMobileData = true, onlyWhileCharging = true))
    }

    @Test
    fun anOfflineActionShowsItsLineUntilTheNextAction() = runTest {
        val vm = viewModel()
        backup.online = false
        vm.checkBackup()
        assertThat(vm.state.value.error).isEqualTo(BackupError.Offline)
        assertThat(vm.state.value.busy).isFalse()

        backup.online = true
        vm.checkBackup()
        assertThat(vm.state.value.error).isNull()
    }

    @Test
    fun theQuestionsAreAnswered() = runTest {
        val vm = viewModel()
        val question = BackupQuestion.AddScans(scans = 12, email = "ada@example.com")
        backup.question.value = question
        vm.answer(question, yes = false)
        assertThat(backup.calls).containsExactly("answer($question, yes=false)") // Not now: backup stays off
        assertThat(vm.state.value.question).isNull()
    }

    @Test
    fun addScansGoesOnWithTheTurnOn() = runTest {
        val vm = viewModel()
        val question = BackupQuestion.AddScans(scans = 12, email = "ada@example.com")
        vm.moves.test {
            backup.question.value = question
            backup.turnOnResult = TurnOnResult.ShowRecoveryKey // a new backup for this account
            vm.answer(question, yes = true)
            assertThat(awaitItem()).isEqualTo(BackupEvent.OpenRecoveryKey)

            backup.question.value = question
            backup.turnOnResult = TurnOnResult.EnterRecoveryKey // the account's backup, without its key here
            vm.answer(question, yes = true)
            assertThat(awaitItem()).isEqualTo(BackupEvent.OpenEnterKey)

            backup.question.value = question
            backup.turnOnResult = TurnOnResult.Failed(BackupError.NeedsPlayServices)
            vm.answer(question, yes = true)
            expectNoEvents()
        }
        assertThat(vm.state.value.error).isEqualTo(BackupError.NeedsPlayServices)
        assertThat(backup.calls.filter { it == "turnOn" }).hasSize(3)
    }

    @Test
    fun aFailedAnswerStaysInItsQuestion() = runTest {
        val vm = viewModel()
        val question = BackupQuestion.DeleteFromBackup(documents = 3)
        backup.question.value = question
        backup.online = false
        vm.answer(question, yes = true)
        with(vm.state.value) {
            assertThat(this.question).isEqualTo(question) // still asked
            assertThat(error).isEqualTo(BackupError.Offline)
            assertThat(banner).isNull() // the line shows in the question, not behind it
            assertThat(busy).isFalse()
        }
        backup.online = true
        vm.answer(question, yes = true)
        assertThat(vm.state.value.question).isNull()
        assertThat(vm.state.value.error).isNull()
    }

    @Test
    fun deleteBackupAsksForAFreshSignInThenDeletes() = runTest {
        val vm = viewModel()
        vm.moves.test {
            backup.failNext = BackupError.Auth(AuthError.RecentLoginRequired)
            vm.deleteBackup()
            assertThat(awaitItem()).isEqualTo(BackupEvent.Reauthenticate(ReauthReason.DELETE_BACKUP))
            assertThat(vm.state.value.error).isNull() // asking again is not an error

            vm.deleteBackup()
            expectNoEvents()
        }
        assertThat(vm.state.value.backup).isInstanceOf(BackupState.Deleting::class.java)
    }

    @Test
    fun aNewKeyAndStartOverOpenTheKey() = runTest {
        val vm = viewModel()
        vm.moves.test {
            vm.newRecoveryKey()
            assertThat(awaitItem()).isEqualTo(BackupEvent.OpenRecoveryKey)
            backup.keyToShow.value = null

            backup.failNext = BackupError.Auth(AuthError.RecentLoginRequired)
            vm.startOver()
            assertThat(awaitItem()).isEqualTo(BackupEvent.Reauthenticate(ReauthReason.START_OVER))
            vm.startOver()
            assertThat(awaitItem()).isEqualTo(BackupEvent.OpenRecoveryKey)
        }
        assertThat(backup.calls).containsExactly("newRecoveryKey", "startOver", "startOver").inOrder()
    }

    @Test
    fun offlineTheDestructiveActionsChangeNothing() = runTest {
        // Design §4.6 Offline table: no purge request, the old key stays, the mode is unchanged.
        backup.state.value = BackupState.UpToDate(clock.now)
        val vm = viewModel()
        backup.online = false
        vm.moves.test {
            for (action in listOf(vm::deleteBackup, vm::startOver, vm::newRecoveryKey, vm::turnOff, vm::checkBackup)) {
                action()
                assertThat(vm.state.value.error).isEqualTo(BackupError.Offline)
                assertThat(vm.state.value.busy).isFalse()
            }
            expectNoEvents()
        }
        assertThat(backup.calls).containsExactly("deleteBackup", "startOver", "newRecoveryKey", "turnOff", "checkBackup").inOrder()
        assertThat(backup.state.value).isEqualTo(BackupState.UpToDate(clock.now))
        assertThat(backup.keyToShow.value).isNull()
    }

    @Test
    fun aConfirmedDeleteFinishesWhenTheScreenGoesAway() = runTest {
        val held = HeldBackupController(backup)
        val store = ViewModelStore()
        val vm = ViewModelProvider.create(store, factory { BackupViewModel(held, account, clock) })[BackupViewModel::class]
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        vm.deleteBackup()
        assertThat(vm.state.value.busy).isTrue() // the progress line shows meanwhile
        store.clear() // Back, while the request is on its way
        held.gate.complete(Unit)
        assertThat(backup.calls).contains("deleteBackup")
        assertThat(backup.state.value).isInstanceOf(BackupState.Deleting::class.java)
    }

    @Test
    fun anotherFailureIsALineNotAnotherSignIn() = runTest {
        val vm = viewModel()
        vm.moves.test {
            backup.failNext = BackupError.Failed
            vm.newRecoveryKey()
            expectNoEvents()
        }
        assertThat(vm.state.value.error).isEqualTo(BackupError.Failed)
    }

    @Test
    fun deletingForADaySaysSo() = runTest {
        val vm = viewModel()
        backup.state.value = BackupState.Deleting(since = clock.now.minus(Duration.ofHours(23)))
        assertThat(vm.state.value.stillDeleting).isFalse()
        assertThat(vm.state.value.canSwitch).isFalse()
        backup.state.value = BackupState.Deleting(since = clock.now.minus(Duration.ofHours(24)))
        assertThat(vm.state.value.stillDeleting).isTrue()
    }

    @Test
    fun theKeyChangedNoteIsShownOnce() = runTest {
        backup.keyChangedNote.value = true
        val store = ViewModelStore()
        val vm = ViewModelProvider.create(store, factory { BackupViewModel(backup, account, clock) })[BackupViewModel::class]
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        assertThat(vm.state.value.banner).isEqualTo(BackupBanner.KeyChangedNote)
        vm.keyChangedNoteShown() // the screen drew it
        store.clear() // the screen is gone
        assertThat(backup.calls).contains("dismissKeyChangedNote")
        assertThat(backup.keyChangedNote.value).isFalse()
    }

    @Test
    fun aScreenThatNeverShowedTheNoteLeavesIt() = runTest {
        // Before the email is verified the Backup part is hidden: the note waits for a screen that shows it.
        account.signInAs("bob@example.com", verified = false)
        backup.keyChangedNote.value = true
        val store = ViewModelStore()
        val vm = ViewModelProvider.create(store, factory { BackupViewModel(backup, account, clock) })[BackupViewModel::class]
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        assertThat(vm.state.value.banner).isNull()
        store.clear()
        assertThat(backup.calls).doesNotContain("dismissKeyChangedNote")
        assertThat(backup.keyChangedNote.value).isTrue()
    }

    @Test
    fun oneBannerAtATimeTheMostPressingFirst() {
        val now = clock.now
        val shown = BackupUiState(visible = true, backup = BackupState.Removed, keyWaiting = true, keyChangedNote = true, error = BackupError.Offline)
        assertThat(shown.banner).isEqualTo(BackupBanner.Error(BackupError.Offline))
        assertThat(shown.copy(error = null).banner).isEqualTo(BackupBanner.State)
        assertThat(shown.copy(error = null, backup = BackupState.UpToDate(now)).banner).isEqualTo(BackupBanner.KeyWaiting)
        assertThat(shown.copy(error = null, backup = BackupState.UpToDate(now), keyWaiting = false).banner)
            .isEqualTo(BackupBanner.KeyChangedNote)
        assertThat(BackupUiState(visible = true, backup = BackupState.UpToDate(now)).banner).isNull()
        // An error without a line of its own never hides the state's banner.
        assertThat(shown.copy(error = BackupError.Auth(AuthError.Cancelled)).banner).isEqualTo(BackupBanner.State)
        assertThat(shown.copy(visible = false).banner).isNull()
        listOf(
            BackupState.Deleting(now), BackupState.Frozen, BackupState.Unavailable(UnavailableReason.NOT_ALLOWED),
            BackupState.ResetElsewhere, BackupState.NeedsKey(changedElsewhere = false),
        ).forEach { assertThat(BackupUiState(visible = true, backup = it).banner).isEqualTo(BackupBanner.State) }
    }

    @Test
    fun theKeyAndCheckWaitForKeysAndAWritableBackup() {
        val on = BackupUiState(visible = true, backup = BackupState.UpToDate(clock.now))
        assertThat(on.canUseKeys).isTrue()
        assertThat(on.copy(busy = true).canUseKeys).isFalse()
        assertThat(on.copy(backup = BackupState.NeedsKey(changedElsewhere = true)).canUseKeys).isFalse()
        assertThat(on.copy(backup = BackupState.Frozen).canUseKeys).isFalse()
    }

    private fun factory(create: () -> ViewModel) = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T = create() as T
    }
}
