package heycam.core.crypto

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The situations of account-sync design §6.2, each phone a [TinkKeyVault] with its own files and Keystore. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyVaultTest {
    @get:Rule val temp = TemporaryFolder()

    private val uid = "ExampleUid0000000000000000a1"
    private val rid = "00112233445566778899aabbccddeeff"
    private val log = TestLog()

    private inner class Phone(name: String, private val scope: TestScope) {
        val dir = File(temp.root, name)
        val wrap = JvmKeyWrap()
        val vault = restarted()

        /** The process restarts: same files, same Keystore, nothing in memory. */
        fun restarted() = TinkKeyVault(dir, wrap, UnconfinedTestDispatcher(scope.testScheduler), log)
    }

    private suspend fun KeyVault.keys(backupId: String): BackupKeys = (unlock(uid, backupId) as Unlock.Unlocked).keys

    @Test
    fun firstPhoneTurnsOnBackup() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        assertThat(created.backupId).matches("[0-9a-f]{32}")
        assertThat(created.serverKeys.backupId).isEqualTo(created.backupId)
        assertThat(created.serverKeys.epoch).isEqualTo(1)
        assertThat(created.serverKeys.kdf).isEqualTo("hkdf-sha256-v1")
        assertThat(a.vault.stored(uid)).isEqualTo(StoredKeys(created.backupId, 1))
        // The bundle is on the phone (pending until the create transaction commits); the recovery key is not.
        val file = File(a.dir, "keys-$uid.json")
        val text = file.readText()
        assertThat(text).startsWith("""{"v":1,"backupId":"${created.backupId}","epoch":1,"keys":{"a":""")
        assertThat(text).doesNotContain(created.recoveryKey.text)
        assertThat(a.wrap.exists(TinkKeyVault.aliasOf(uid))).isTrue()
        val sealed = a.vault.keys(created.backupId).sealRecord(rid, "scan".toByteArray())
        assertThat(a.restarted().keys(created.backupId).openRecord(rid, sealed)).isEqualTo("scan".toByteArray())
        assertThat(log.lines.joinToString()).doesNotContain(created.recoveryKey.text)
    }

    @Test
    fun theSecondOfTwoPhonesDiscardsItsBundleAndJoinsWithTheFirstKey() = runTest {
        val a = Phone("a", this)
        val b = Phone("b", this)
        val first = a.vault.createBackup(uid)
        val second = b.vault.createBackup(uid)
        assertThat(second.backupId).isNotEqualTo(first.backupId)
        // B's create transaction is denied: it discards its bundle and joins with A's key.
        b.vault.forget(uid)
        assertThat(b.vault.stored(uid)).isNull()
        val joined = b.vault.restore(uid, first.recoveryKey, first.serverKeys)
        assertThat(joined).isInstanceOf(Restore.Opened::class.java)
        val sealed = a.vault.keys(first.backupId).sealRecord(rid, "page".toByteArray())
        assertThat(b.vault.keys(first.backupId).openRecord(rid, sealed)).isEqualTo("page".toByteArray())
    }

    @Test
    fun samePhoneAfterSignOutUnlocksSilentlyOnlyForItsBackup() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        val again = a.restarted()
        assertThat(again.unlock(uid, created.backupId)).isInstanceOf(Unlock.Unlocked::class.java)
        assertThat(again.unlock(uid, "fedcba9876543210fedcba9876543210")).isEqualTo(Unlock.OtherBackup(created.backupId))
        assertThat(again.unlock("OtherUid00000000000000000000", created.backupId)).isEqualTo(Unlock.NoKeys)
    }

    @Test
    fun newPhoneRestoresFromTheRecoveryKeyOrABlockStoreCopy() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        val sealed = a.vault.keys(created.backupId).sealRecord(rid, "x".toByteArray())

        val typed = (RecoveryKey.parse(created.recoveryKey.formatted().lowercase()) as ParsedRecoveryKey.Valid).key
        val b = Phone("b", this)
        assertThat(b.vault.unlock(uid, created.backupId)).isEqualTo(Unlock.NoKeys)
        assertThat(b.vault.restore(uid, RecoveryKey.generate(), created.serverKeys)).isEqualTo(Restore.WrongKey)
        val opened = b.vault.restore(uid, typed, created.serverKeys) as Restore.Opened
        assertThat(opened.keys.openRecord(rid, sealed)).isEqualTo("x".toByteArray())
        assertThat(b.restarted().unlock(uid, created.backupId)).isInstanceOf(Unlock.Unlocked::class.java)

        val saved = SavedRecoveryKey.decode(SavedRecoveryKey(created.backupId, 1, created.recoveryKey).encode())!!
        assertThat(saved.opens(created.serverKeys)).isTrue()
        val c = Phone("c", this)
        assertThat(c.vault.restore(uid, saved.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)
    }

    @Test
    fun aDamagedOrForeignServerCopyDoesNotOpen() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        val b = Phone("b", this)
        val server = created.serverKeys
        val flipped = server.wrapped.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        assertThat(b.vault.restore(uid, created.recoveryKey, ServerKeys(server.backupId, 1, flipped, server.commit))).isEqualTo(Restore.WrongKey)
        assertThat(b.vault.restore(uid, created.recoveryKey, ServerKeys(server.backupId, 2, server.wrapped, server.commit))).isEqualTo(Restore.WrongKey)
        assertThat(b.vault.restore(uid, created.recoveryKey, ServerKeys("fedcba9876543210fedcba9876543210", 1, server.wrapped, server.commit)))
            .isEqualTo(Restore.WrongKey)
        assertThat(b.vault.restore(uid, created.recoveryKey, ServerKeys(server.backupId, 1, "junk".toByteArray(), server.commit))).isEqualTo(Restore.WrongKey)
        assertThat(b.vault.restore(uid, created.recoveryKey, ServerKeys(server.backupId, 1, server.wrapped, server.commit, kdf = "argon2-v9")))
            .isEqualTo(Restore.UnknownFormat)
        assertThat(b.vault.stored(uid)).isNull()
    }

    @Test
    fun aMalformedServerCopyIsAnAnswerNotACrash() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        val server = created.serverKeys
        val malformed = listOf(
            ServerKeys("BAD", 0, server.wrapped, server.commit),
            ServerKeys("0123456789ABCDEF0123456789ABCDEF", 2, server.wrapped, server.commit),
            ServerKeys("${created.backupId}|1", 2, server.wrapped, server.commit),
            ServerKeys(created.backupId, 0, server.wrapped, server.commit),
            ServerKeys(created.backupId, -3, server.wrapped, server.commit),
        )
        for (bad in malformed) {
            assertThat(a.vault.restore(uid, created.recoveryKey, bad)).isEqualTo(Restore.UnknownFormat)
            assertThat(a.vault.check(uid, bad)).isEqualTo(KeyCheck.Unverified(bad.epoch))
            assertThat(a.vault.rotate(uid, bad)).isNull()
        }
        assertThat(a.vault.rotate(uid, ServerKeys(created.backupId, Int.MAX_VALUE, server.wrapped, server.commit))).isNull()

        // A wrapped bundle that is not one is a key that does not open it, on a phone with keys or without.
        val b = Phone("b", this)
        val junk = listOf("", "[]", "{}", """{"a":"%%%","s":"","m":""}""", """{"a":"","s":"","m":""}""", """{"a":"AAAA","s":"AAAA","m":"AAAA"}""")
        for (wrapped in junk) {
            val copy = ServerKeys(created.backupId, 1, wrapped.toByteArray(), server.commit)
            assertThat(a.vault.restore(uid, created.recoveryKey, copy)).isEqualTo(Restore.WrongKey)
            assertThat(b.vault.restore(uid, created.recoveryKey, copy)).isEqualTo(Restore.WrongKey)
        }
        assertThat(a.vault.stored(uid)).isEqualTo(StoredKeys(created.backupId, 1))
        assertThat(b.vault.stored(uid)).isNull()
    }

    @Test
    fun keysThisPhoneCannotKeepAreReportedAndChangeNothing() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)

        // The Keystore fails: a restore says so and a new backup throws. The keys are never kept unwrapped (§6.1).
        val b = Phone("b", this)
        b.wrap.broken = true
        assertThat(b.vault.restore(uid, created.recoveryKey, created.serverKeys)).isEqualTo(Restore.NotStored)
        assertThat(runCatching { b.vault.createBackup(uid) }.exceptionOrNull()).isInstanceOf(GeneralSecurityException::class.java)
        b.wrap.broken = false
        assertThat(b.vault.stored(uid)).isNull()
        assertThat(b.vault.unlock(uid, created.backupId)).isEqualTo(Unlock.NoKeys)

        // The key file cannot be written (a directory is in the way): the same, the old file stays, a retry works.
        val c = Phone("c", this)
        val blocked = File(c.dir, "keys-$uid.json.part").also { it.mkdirs() }
        assertThat(c.vault.restore(uid, created.recoveryKey, created.serverKeys)).isEqualTo(Restore.NotStored)
        assertThat(c.vault.stored(uid)).isNull()
        assertThat(c.vault.restore(uid, created.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)
        blocked.mkdirs()
        assertThat(runCatching { c.vault.createBackup(uid) }.exceptionOrNull()).isInstanceOf(IOException::class.java)
        blocked.mkdirs()
        assertThat(c.vault.adoptEpoch(uid, created.backupId, 2)).isFalse()
        assertThat(c.restarted().stored(uid)).isEqualTo(StoredKeys(created.backupId, 1))
        assertThat(c.restarted().unlock(uid, created.backupId)).isInstanceOf(Unlock.Unlocked::class.java)
        assertThat(c.dir.list()!!.toList()).containsExactly("keys-$uid.json") // no partial file left
    }

    @Test
    fun aNewRecoveryKeyKeepsTheDataKeysAndOtherPhonesAdoptItSilently() = runTest {
        val a = Phone("a", this)
        val b = Phone("b", this)
        val created = a.vault.createBackup(uid)
        b.vault.restore(uid, created.recoveryKey, created.serverKeys)
        val sealed = a.vault.keys(created.backupId).sealRecord(rid, "before".toByteArray())

        val rotation = a.vault.rotate(uid, created.serverKeys)!!
        assertThat(rotation.serverKeys.epoch).isEqualTo(2)
        assertThat(rotation.serverKeys.backupId).isEqualTo(created.backupId)
        assertThat(rotation.recoveryKey).isNotEqualTo(created.recoveryKey)
        assertThat(a.vault.stored(uid)!!.epoch).isEqualTo(1) // nothing changes until the write succeeded
        assertThat(a.vault.adoptEpoch(uid, created.backupId, 2)).isTrue()
        assertThat(a.vault.check(uid, rotation.serverKeys)).isEqualTo(KeyCheck.Current)

        // B verifies the commitment with K_c, adopts the epoch, and keeps working with the same keys.
        assertThat(b.vault.check(uid, created.serverKeys)).isEqualTo(KeyCheck.Current)
        assertThat(b.vault.check(uid, rotation.serverKeys)).isEqualTo(KeyCheck.Rotated(2))
        assertThat(b.vault.adoptEpoch(uid, created.backupId, 2)).isTrue()
        assertThat(b.vault.check(uid, rotation.serverKeys)).isEqualTo(KeyCheck.Current)
        assertThat(b.vault.keys(created.backupId).openRecord(rid, sealed)).isEqualTo("before".toByteArray())

        // The old key no longer opens keys/recovery; the new one does, on a new phone.
        val c = Phone("c", this)
        assertThat(c.vault.restore(uid, created.recoveryKey, rotation.serverKeys)).isEqualTo(Restore.WrongKey)
        assertThat(c.vault.restore(uid, rotation.recoveryKey, rotation.serverKeys)).isInstanceOf(Restore.Opened::class.java)
        assertThat(c.vault.stored(uid)).isEqualTo(StoredKeys(created.backupId, 2))
        // A server rolled back to epoch 1 changes nothing for a phone at epoch 2.
        assertThat(c.vault.check(uid, created.serverKeys)).isEqualTo(KeyCheck.Current)
    }

    @Test
    fun aKeyChangeThatDoesNotVerifyStopsAndIsAdoptedOnlyForTheSameBundle() = runTest {
        val a = Phone("a", this)
        val b = Phone("b", this)
        val created = a.vault.createBackup(uid)
        b.vault.restore(uid, created.recoveryKey, created.serverKeys)

        // Someone with the account but without the bundle writes their own keys/recovery at epoch 2.
        val forger = Phone("forger", this)
        val forged = forger.vault.createBackup(uid)
        val forgedOnBackup = forger.vault.rotate(uid, forged.serverKeys)!!.let { rotation ->
            // Re-label it for the victim's backup: the forger can choose any backupId for their own wrap.
            ServerKeys(created.backupId, 2, rotation.serverKeys.wrapped, rotation.serverKeys.commit)
        }
        assertThat(b.vault.check(uid, forgedOnBackup)).isEqualTo(KeyCheck.Unverified(2))
        assertThat(b.vault.restore(uid, created.recoveryKey, forgedOnBackup)).isEqualTo(Restore.WrongKey)

        // A forged wrap of another bundle under a key the forger knows opens, but is not adopted.
        val foreign = forger.vault.keys(forged.backupId).bundle
        val forgerKey = RecoveryKey.generate()
        val wrapped = foreign.wrap(Kek.aead(forgerKey, uid), Ad.bundle(uid, created.backupId, 2)).toBytes()
        val other = ServerKeys(created.backupId, 2, wrapped, Commitment.compute(foreign, uid, created.backupId, 2, wrapped))
        assertThat(b.vault.check(uid, other)).isEqualTo(KeyCheck.Unverified(2))
        assertThat(b.vault.restore(uid, forgerKey, other)).isEqualTo(Restore.DifferentKeys)
        assertThat(b.vault.stored(uid)).isEqualTo(StoredKeys(created.backupId, 1))

        // An honest rotation whose commitment got damaged: the new key holds this phone's bundle, so it is adopted.
        val rotation = a.vault.rotate(uid, created.serverKeys)!!
        val damaged = ServerKeys(created.backupId, 2, rotation.serverKeys.wrapped, ByteArray(37))
        assertThat(b.vault.check(uid, damaged)).isEqualTo(KeyCheck.Unverified(2))
        assertThat(b.vault.restore(uid, rotation.recoveryKey, damaged)).isInstanceOf(Restore.Opened::class.java)
        assertThat(b.vault.stored(uid)).isEqualTo(StoredKeys(created.backupId, 2))
    }

    @Test
    fun startOverMakesANewBackupThatOldKeysCannotRead() = runTest {
        val a = Phone("a", this)
        val old = a.vault.createBackup(uid)
        val oldSealed = a.vault.keys(old.backupId).sealRecord(rid, "old".toByteArray())
        val b = Phone("b", this)
        b.vault.restore(uid, old.recoveryKey, old.serverKeys)

        a.vault.forget(uid)
        val fresh = a.vault.createBackup(uid)
        assertThat(fresh.backupId).isNotEqualTo(old.backupId)
        val freshKeys = a.vault.keys(fresh.backupId)
        assertThat(runCatching { freshKeys.openRecord(rid, oldSealed) }.isFailure).isTrue()
        // B still holds the old backup's keys: they never unlock the new one, and its old key never opens it.
        assertThat(b.vault.unlock(uid, fresh.backupId)).isEqualTo(Unlock.OtherBackup(old.backupId))
        assertThat(b.vault.check(uid, fresh.serverKeys)).isEqualTo(KeyCheck.NoKeys)
        assertThat(b.vault.restore(uid, old.recoveryKey, fresh.serverKeys)).isEqualTo(Restore.WrongKey)
        assertThat(b.vault.rotate(uid, fresh.serverKeys)).isNull()
        assertThat(b.vault.restore(uid, fresh.recoveryKey, fresh.serverKeys)).isInstanceOf(Restore.Opened::class.java)
    }

    @Test
    fun aLostOrBrokenKeystoreAsksForTheRecoveryKeyAndNeverFallsBack() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)

        // Reinstall: the file may come back, the Keystore key does not.
        a.wrap.loseKeys()
        assertThat(a.restarted().unlock(uid, created.backupId)).isEqualTo(Unlock.KeystoreFailed)
        a.wrap.broken = true
        assertThat(a.restarted().unlock(uid, created.backupId)).isEqualTo(Unlock.KeystoreFailed)
        a.wrap.broken = false

        val fresh = a.restarted()
        assertThat(fresh.restore(uid, created.recoveryKey, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)
        assertThat(a.restarted().unlock(uid, created.backupId)).isInstanceOf(Unlock.Unlocked::class.java)
    }

    @Test
    fun theKeyFileIsBoundToItsAccountAndBackup() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        val file = File(a.dir, "keys-$uid.json")
        // Relabelled for another backup: the Keystore wrap's associated data no longer matches.
        val otherId = "fedcba9876543210fedcba9876543210"
        file.writeText(file.readText().replace(created.backupId, otherId))
        assertThat(a.restarted().unlock(uid, otherId)).isEqualTo(Unlock.KeystoreFailed)
        file.writeText("{not json")
        assertThat(a.restarted().unlock(uid, created.backupId)).isEqualTo(Unlock.NoKeys)
        assertThat(a.restarted().stored(uid)).isNull()
    }

    @Test
    fun unlockingAgainDoesNotGoBackToTheKeystore() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        val vault = a.restarted()
        vault.unlock(uid, created.backupId)
        val unwraps = a.wrap.unwraps
        repeat(5) { vault.unlock(uid, created.backupId) }
        assertThat(a.wrap.unwraps).isEqualTo(unwraps)
    }

    @Test
    fun forgettingDeletesTheFileAndTheKeystoreKey() = runTest {
        val a = Phone("a", this)
        val created = a.vault.createBackup(uid)
        a.vault.forget(uid)
        assertThat(File(a.dir, "keys-$uid.json").exists()).isFalse()
        assertThat(a.dir.list()!!.toList()).isEmpty()
        assertThat(a.wrap.exists(TinkKeyVault.aliasOf(uid))).isFalse()
        assertThat(a.vault.unlock(uid, created.backupId)).isEqualTo(Unlock.NoKeys)
        assertThat(a.vault.adoptEpoch(uid, created.backupId, 2)).isFalse()
        a.vault.forget(uid) // twice is fine
    }

    @Test
    fun namesFollowTheDesign() {
        assertThat(TinkKeyVault.aliasOf(uid)).isEqualTo("heycam_dkb_$uid")
        assertThat(BlockStoreRecoveryKeyBackup.keyOf(uid)).isEqualTo("heycam_rk_$uid")
    }
}
