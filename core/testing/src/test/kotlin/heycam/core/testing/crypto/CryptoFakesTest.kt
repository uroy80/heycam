package heycam.core.testing.crypto

import com.google.common.truth.Truth.assertThat
import heycam.core.crypto.KeyCheck
import heycam.core.crypto.Restore
import heycam.core.crypto.SavedRecoveryKey
import heycam.core.crypto.Unlock
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CryptoFakesTest {
    @get:Rule val temp = TemporaryFolder()

    private val uid = "FakeUid000000000000000000000"
    private val rid = "00112233445566778899aabbccddeeff"

    private fun phone(name: String) = FakeKeyVault(File(temp.root, name))

    @Test
    fun theFakeVaultUsesRealKeys() = runTest {
        val a = phone("a")
        val b = phone("b")
        val created = a.createBackup(uid)
        val sealed = (a.unlock(uid, created.backupId) as Unlock.Unlocked).keys.sealRecord(rid, "page".toByteArray())

        assertThat(b.restore(uid, created.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)
        val keys = (b.unlock(uid, created.backupId) as Unlock.Unlocked).keys
        assertThat(keys.openRecord(rid, sealed)).isEqualTo("page".toByteArray())
        assertThat(b.check(uid, created.serverKeys)).isEqualTo(KeyCheck.Current)
        assertThat(b.calls).containsExactly("restore", "unlock", "check").inOrder()
    }

    @Test
    fun answersCanBeScriptedOnce() = runTest {
        val a = phone("a")
        val created = a.createBackup(uid)
        a.nextUnlock = Unlock.KeystoreFailed
        assertThat(a.unlock(uid, created.backupId)).isEqualTo(Unlock.KeystoreFailed)
        assertThat(a.unlock(uid, created.backupId)).isInstanceOf(Unlock.Unlocked::class.java)
        a.nextRestore = Restore.WrongKey
        assertThat(a.restore(uid, created.recoveryKey, created.serverKeys)).isEqualTo(Restore.WrongKey)
        assertThat(a.restore(uid, created.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)
    }

    @Test
    fun aLostKeystoreKeyAsksForTheRecoveryKey() = runTest {
        val wrap = FakeLocalKeyWrap()
        val created = FakeKeyVault(File(temp.root, "a"), wrap).createBackup(uid)
        wrap.loseKeys()
        val reinstalled = FakeKeyVault(File(temp.root, "a"), wrap)
        assertThat(reinstalled.unlock(uid, created.backupId)).isEqualTo(Unlock.KeystoreFailed)
        assertThat(reinstalled.restore(uid, created.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)
        wrap.broken = true
        assertThat(FakeKeyVault(File(temp.root, "a"), wrap).unlock(uid, created.backupId)).isEqualTo(Unlock.KeystoreFailed)
    }

    @Test
    fun blockStoreKeepsOneEntryPerAccount() = runTest {
        val created = phone("a").createBackup(uid)
        val blockStore = FakeRecoveryKeyBackup()
        val entry = SavedRecoveryKey(created.backupId, 1, created.recoveryKey)
        assertThat(blockStore.save(uid, entry)).isTrue()
        assertThat(blockStore.load(uid)!!.recoveryKey).isEqualTo(created.recoveryKey)

        // A replacement phone restored from the Google backup finds it and unlocks without typing.
        val newPhone = blockStore.restoredCopy()
        val saved = newPhone.load(uid)!!
        assertThat(saved.opens(created.serverKeys)).isTrue()
        assertThat(phone("b").restore(uid, saved.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)

        assertThat(blockStore.delete(uid, onlyFor = "fedcba9876543210fedcba9876543210")).isTrue()
        assertThat(blockStore.load(uid)).isNotNull()
        assertThat(blockStore.delete(uid, onlyFor = created.backupId)).isTrue()
        assertThat(blockStore.load(uid)).isNull()
        assertThat(newPhone.load(uid)).isNotNull()

        val noPlay = FakeRecoveryKeyBackup(available = false)
        assertThat(noPlay.save(uid, entry)).isFalse()
        assertThat(noPlay.load(uid)).isNull()
    }
}
