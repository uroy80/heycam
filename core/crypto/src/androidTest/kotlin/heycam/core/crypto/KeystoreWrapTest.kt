package heycam.core.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import heycam.core.common.AndroidHeycamLog
import java.io.File
import java.security.GeneralSecurityException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Account-sync design §11.3: the real Android Keystore behind [KeystoreLocalKeyWrap] (the JVM tests use an in-memory
 * key). Generate, wrap, unwrap and delete an alias, then the vault's own use of it: a key file that opens after a
 * restart, and asks for the recovery key once its Keystore key is gone.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreWrapTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.noBackupFilesDir, "keystore-wrap-test").apply { deleteRecursively() }
    private val uid = "KeystoreWrapTest000000000000"
    private val alias = TinkKeyVault.aliasOf(uid)
    private val wrap = KeystoreLocalKeyWrap()
    private val log = AndroidHeycamLog(debugEnabled = true)

    @After
    fun cleanUp() {
        wrap.delete(alias)
        dir.deleteRecursively()
    }

    @Test
    fun keystoreKeyWrapsUnwrapsAndIsDeleted() = runBlocking<Unit> {
        wrap.delete(alias)
        assertThat(wrap.exists(alias)).isFalse()

        val secret = ByteArray(64) { it.toByte() }
        val ad = "edgr/heycam/local/v1|test".toByteArray()
        val sealed = wrap.wrap(alias, secret, ad) // generates the key on first use
        assertThat(wrap.exists(alias)).isTrue()
        assertThat(sealed).isNotEqualTo(secret)
        assertThat(wrap.unwrap(alias, sealed, ad)).isEqualTo(secret)
        assertThat(wrap.unwrap(alias, wrap.wrap(alias, secret, ad), ad)).isEqualTo(secret) // the same key again
        assertThrows(GeneralSecurityException::class.java) { wrap.unwrap(alias, sealed, "other".toByteArray()) }

        // The vault on the real Keystore: the bundle opens after a restart, with no recovery key.
        val created = TinkKeyVault(dir, wrap, Dispatchers.IO, log).createBackup(uid)
        val keys = (TinkKeyVault(dir, wrap, Dispatchers.IO, log).unlock(uid, created.backupId) as Unlock.Unlocked).keys
        val rid = "00112233445566778899aabbccddeeff"
        assertThat(keys.openRecord(rid, keys.sealRecord(rid, secret))).isEqualTo(secret)

        // Keystore key gone (a reinstall, or "remove the backup key"): never plaintext, ask for the recovery key.
        wrap.delete(alias)
        assertThat(wrap.exists(alias)).isFalse()
        assertThrows(GeneralSecurityException::class.java) { wrap.unwrap(alias, sealed, ad) }
        assertThat(TinkKeyVault(dir, wrap, Dispatchers.IO, log).unlock(uid, created.backupId)).isEqualTo(Unlock.KeystoreFailed)
        val restored = TinkKeyVault(dir, wrap, Dispatchers.IO, log).restore(uid, created.recoveryKey, created.serverKeys)
        assertThat(restored).isInstanceOf(Restore.Opened::class.java)
        assertThat(TinkKeyVault(dir, wrap, Dispatchers.IO, log).unlock(uid, created.backupId)).isInstanceOf(Unlock.Unlocked::class.java)

        // Forget deletes the alias as well as the file.
        TinkKeyVault(dir, wrap, Dispatchers.IO, log).forget(uid)
        assertThat(wrap.exists(alias)).isFalse()
        assertThat(File(dir, "keys-$uid.json").exists()).isFalse()
    }
}
