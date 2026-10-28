package heycam.feature.account

import heycam.core.sync.BackupController
import heycam.core.sync.BackupResult
import heycam.core.sync.KeyConfirmResult
import heycam.core.sync.TurnOnResult
import heycam.core.testing.sync.FakeBackupController
import kotlinx.coroutines.CompletableDeferred

/**
 * [fake] on a slow network: the calls a user confirms wait at [gate] before the fake answers, so a test can leave the
 * screen while one is under way. With [keyComesLater], Start over ends as the real one can, before the new key is
 * there; the test then hands the key out itself.
 */
internal class HeldBackupController(
    private val fake: FakeBackupController,
    private val keyComesLater: Boolean = false,
) : BackupController by fake {
    val gate = CompletableDeferred<Unit>()

    override suspend fun turnOn(): TurnOnResult = held { fake.turnOn() }

    override suspend fun confirmRecoveryKey(lastGroup: String): KeyConfirmResult = held { fake.confirmRecoveryKey(lastGroup) }

    override suspend fun turnOff(): BackupResult = held { fake.turnOff() }

    override suspend fun deleteBackup(): BackupResult = held { fake.deleteBackup() }

    override suspend fun removeDevice(deviceId: String): BackupResult = held { fake.removeDevice(deviceId) }

    override suspend fun startOver(): BackupResult = held {
        fake.startOver().also { if (keyComesLater) fake.keyToShow.value = null }
    }

    private suspend fun <T> held(call: suspend () -> T): T {
        gate.await()
        return call()
    }
}
