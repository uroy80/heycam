package heycam.feature.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.CreationExtras
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import heycam.core.account.AuthError
import heycam.core.domain.backup.BackupState
import heycam.core.sync.BackupDevice
import heycam.core.sync.BackupError
import heycam.core.sync.TurnOnResult
import heycam.core.sync.TypedRecoveryKey
import heycam.core.testing.account.FakeAccountRepository
import heycam.core.testing.common.MainDispatcherRule
import heycam.core.testing.common.TestClock
import heycam.core.testing.sync.FakeBackupController
import java.time.Duration
import kotlin.reflect.KClass
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Turning backup on, entering a key on a new phone and the Devices screen, against the backup fake (design §11.1). */
class BackupFlowViewModelsTest {
    @get:Rule val main = MainDispatcherRule()

    private val clock = TestClock()
    private val account = FakeAccountRepository().apply { signInAs("ada@example.com") }
    private val backup = FakeBackupController(account = account, clock = clock)

    @Test
    fun turnOnGoesWhereTheControllerSays() = runTest {
        val vm = BackupDisclosureViewModel(backup)
        vm.moves.test {
            backup.turnOnResult = TurnOnResult.ShowRecoveryKey
            vm.turnOn()
            assertThat(awaitItem()).isEqualTo(TurnOnMove.RECOVERY_KEY)
            assertThat(backup.keyToShow.value).isEqualTo(FakeBackupController.KEY)

            backup.turnOnResult = TurnOnResult.EnterRecoveryKey
            vm.turnOn()
            assertThat(awaitItem()).isEqualTo(TurnOnMove.ENTER_KEY)

            backup.turnOnResult = TurnOnResult.On
            vm.turnOn()
            assertThat(awaitItem()).isEqualTo(TurnOnMove.ACCOUNT)

            // The "Add this phone's scans?" question waits on the Account screen.
            backup.turnOnResult = TurnOnResult.Ask
            vm.turnOn()
            assertThat(awaitItem()).isEqualTo(TurnOnMove.ACCOUNT)
        }
        assertThat(vm.state.value.busy).isFalse()
    }

    @Test
    fun aFailedTurnOnStaysWithItsLine() = runTest {
        val vm = BackupDisclosureViewModel(backup)
        vm.moves.test {
            backup.online = false
            vm.turnOn()
            assertThat(vm.state.value.error).isEqualTo(BackupError.Offline)

            backup.online = true
            backup.failNext = BackupError.TooManyPhones(10)
            vm.turnOn()
            assertThat(vm.state.value.error).isEqualTo(BackupError.TooManyPhones(10))
            expectNoEvents()
        }
        assertThat(backup.state.value).isEqualTo(BackupState.Off) // nothing turned on
    }

    @Test
    fun backDuringTheTurnOnLetsItFinish() = runTest {
        // Consent was given; Back while the server answers leaves the new key waiting on the Account screen.
        val held = HeldBackupController(backup)
        val store = ViewModelStore()
        val vm = ViewModelProvider.create(store, factory { BackupDisclosureViewModel(held) })[BackupDisclosureViewModel::class]
        vm.turnOn()
        assertThat(vm.state.value.busy).isTrue()
        store.clear()
        held.gate.complete(Unit)
        assertThat(backup.keyToShow.value).isEqualTo(FakeBackupController.KEY)
    }

    @Test
    fun aKeyIsReadAsItIsTyped() = runTest {
        val vm = EnterRecoveryKeyViewModel(backup)
        vm.type("0w4f bav7 8")
        assertThat(vm.state.value.read).isEqualTo(TypedRecoveryKey.Partial(9))
        assertThat(vm.state.value.canUnlock).isFalse()
        assertThat(vm.state.value.problem).isNull()

        vm.type("0W4F BAV7 8U") // U is never in a key
        assertThat(vm.state.value.problem).isEqualTo(EnterKeyProblem.Typo)

        vm.type("0W4F-BAV7-8M6F-MFC7-CZKS-1V34-FMX6-9DKG") // the checksum catches the last character
        assertThat(vm.state.value.problem).isEqualTo(EnterKeyProblem.Typo)
        assertThat(vm.state.value.canUnlock).isFalse()
        vm.unlock()
        assertThat(backup.calls).doesNotContain("enterRecoveryKey") // nothing to try

        vm.type("ow4f bav7 8m6f mfc7 czks iv34 fmx6 9dkf")
        assertThat(vm.state.value.read).isEqualTo(TypedRecoveryKey.Complete(FakeBackupController.KEY.groups))
        assertThat(vm.state.value.canUnlock).isTrue()
    }

    @Test
    fun unlockOpensTheBackupOrSaysWhy() = runTest {
        val vm = EnterRecoveryKeyViewModel(backup)
        vm.moves.test {
            vm.type(FakeBackupController.OTHER_KEY)
            vm.unlock()
            assertThat(vm.state.value.problem).isEqualTo(EnterKeyProblem.WrongKey)

            vm.type(FakeBackupController.KEY.groups.joinToString(" "))
            backup.online = false
            vm.unlock()
            assertThat(vm.state.value.problem).isEqualTo(EnterKeyProblem.Failed(BackupError.Offline))

            backup.online = true
            vm.unlock()
            assertThat(awaitItem()).isEqualTo(EnterKeyMove.Unlocked)
        }
        assertThat(backup.state.value).isInstanceOf(BackupState.UpToDate::class.java)
    }

    @Test
    fun lostKeyStartsOverAfterAFreshSignIn() = runTest {
        val vm = EnterRecoveryKeyViewModel(backup)
        vm.moves.test {
            backup.failNext = BackupError.Auth(AuthError.RecentLoginRequired)
            vm.startOver()
            assertThat(awaitItem()).isEqualTo(EnterKeyMove.Reauthenticate)

            vm.startOver()
            assertThat(awaitItem()).isEqualTo(EnterKeyMove.NewKey)
        }
        assertThat(backup.calls).containsExactly("startOver", "startOver")
    }

    @Test
    fun startOverWaitsHereForTheNewKey() = runTest {
        // The real Start over ends when the purge is asked for; the key comes once the old backup is gone.
        val held = HeldBackupController(backup, keyComesLater = true).apply { gate.complete(Unit) }
        val vm = EnterRecoveryKeyViewModel(held)
        vm.type(FakeBackupController.KEY.groups.joinToString(" "))
        vm.moves.test {
            vm.startOver()
            assertThat(vm.state.value.startingOver).isTrue()
            assertThat(vm.state.value.canUnlock).isFalse()
            expectNoEvents()

            backup.keyToShow.value = FakeBackupController.KEY
            assertThat(awaitItem()).isEqualTo(EnterKeyMove.NewKey)
        }
    }

    @Test
    fun startOverOfflineChangesNothing() = runTest {
        val vm = EnterRecoveryKeyViewModel(backup)
        backup.online = false
        vm.moves.test {
            vm.startOver()
            expectNoEvents()
        }
        assertThat(vm.state.value.problem).isEqualTo(EnterKeyProblem.Failed(BackupError.Offline))
        assertThat(vm.state.value.startingOver).isFalse()
        assertThat(backup.keyToShow.value).isNull()
    }

    @Test
    fun devicesLoadAndRemoveOtherPhonesOnly() = runTest {
        val other = BackupDevice("b".repeat(32), "Pixel 7a", isThisPhone = false, lastSeen = clock.now.minus(Duration.ofDays(3)))
        backup.devices.value = backup.devices.value + other
        val vm = DevicesViewModel(backup, clock)
        assertThat(vm.state.value.devices!!.map { it.label }).containsExactly("Pixel 8", "Pixel 7a").inOrder()
        assertThat(vm.state.value.max).isEqualTo(FakeBackupController.MAX_DEVICES)
        assertThat(vm.state.value.capReached).isFalse()

        vm.remove(vm.state.value.devices!!.first { it.isThisPhone }) // this phone turns backup off instead
        assertThat(backup.calls).doesNotContain("removeDevice(${"a".repeat(32)})")

        vm.remove(other)
        assertThat(backup.calls).contains("removeDevice(${other.id})")
        assertThat(vm.state.value.devices!!.map { it.label }).containsExactly("Pixel 8")
        assertThat(vm.state.value.busy).isFalse()
    }

    @Test
    fun devicesOfflineCanTryAgain() = runTest {
        backup.online = false
        val vm = DevicesViewModel(backup, clock)
        assertThat(vm.state.value.devices).isNull()
        assertThat(vm.state.value.error).isEqualTo(BackupError.Offline)
        backup.online = true
        vm.load()
        assertThat(vm.state.value.error).isNull()
        assertThat(vm.state.value.devices).hasSize(1)
    }

    @Test
    fun removingOfflineKeepsTheRow() = runTest {
        val other = BackupDevice("b".repeat(32), "Pixel 7a", isThisPhone = false, lastSeen = clock.now)
        backup.devices.value = backup.devices.value + other
        val vm = DevicesViewModel(backup, clock)
        backup.online = false
        vm.remove(other)
        assertThat(vm.state.value.error).isEqualTo(BackupError.Offline)
        assertThat(vm.state.value.devices!!.map { it.label }).containsExactly("Pixel 8", "Pixel 7a").inOrder()
        assertThat(vm.state.value.busy).isFalse()
    }

    @Test
    fun aConfirmedRemoveFinishesWhenTheScreenGoesAway() = runTest {
        val other = BackupDevice("b".repeat(32), "Pixel 7a", isThisPhone = false, lastSeen = clock.now)
        backup.devices.value = backup.devices.value + other
        val held = HeldBackupController(backup)
        val store = ViewModelStore()
        val vm = ViewModelProvider.create(store, factory { DevicesViewModel(held, clock) })[DevicesViewModel::class]
        vm.remove(other)
        store.clear()
        held.gate.complete(Unit)
        assertThat(backup.devices.value.map { it.label }).containsExactly("Pixel 8")
    }

    @Test
    fun theCapCountsOnlyWhenThisPhoneIsLeftOut() = runTest {
        backup.devices.value = (1..10).map { BackupDevice("$it".padStart(32, '0'), "Phone $it", isThisPhone = false, lastSeen = clock.now) }
        assertThat(DevicesViewModel(backup, clock).state.value.capReached).isTrue()

        backup.devices.value = backup.devices.value.dropLast(1) + BackupDevice("a".repeat(32), "Pixel 8", isThisPhone = true, lastSeen = clock.now)
        assertThat(DevicesViewModel(backup, clock).state.value.capReached).isFalse()
    }

    private fun factory(create: () -> ViewModel) = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T = create() as T
    }
}
