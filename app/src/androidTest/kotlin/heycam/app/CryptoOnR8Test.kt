package heycam.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import heycam.core.common.AndroidHeycamLog
import heycam.core.crypto.DeviceLabel
import heycam.core.crypto.KeyCheck
import heycam.core.crypto.KeystoreLocalKeyWrap
import heycam.core.crypto.ParsedRecoveryKey
import heycam.core.crypto.RecoveryKey
import heycam.core.crypto.Restore
import heycam.core.crypto.TinkKeyVault
import heycam.core.crypto.Unlock
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Account-sync design §3.7: Tink inside the app as R8 ships it (AGP 9's strict full mode has stripped constructors
 * before). Through the public KeyVault API on the real Android Keystore: generate a backup's three keysets, wrap them
 * for the server and for this phone, parse both back, encrypt and decrypt a record, a tombstone, a device label and a
 * page blob, and verify a key rotation's commitment. It runs in debug runs too; it matters with
 * -Pheycam.testBuildType=release. The RecordCodec round trip joins it with the sync engine.
 */
@RunWith(AndroidJUnit4::class)
class CryptoOnR8Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.noBackupFilesDir, "crypto-on-r8-test").apply { deleteRecursively() }
    private val uid = "CryptoOnR8Test00000000000000"
    private val wrap = KeystoreLocalKeyWrap()
    private val log = AndroidHeycamLog(debugEnabled = false)

    private fun vault() = TinkKeyVault(dir, wrap, Dispatchers.IO, log)

    @After
    fun cleanUp() = runBlocking {
        vault().forget(uid)
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun keysetsWrapParseEncryptAndDecrypt() = runBlocking<Unit> {
        val created = vault().createBackup(uid)
        val keys = (vault().unlock(uid, created.backupId) as Unlock.Unlocked).keys // a fresh vault reads the key file

        val rid = "00112233445566778899aabbccddeeff"
        val payload = """{"k":"doc","t":"Receipts"}""".toByteArray()
        assertThat(keys.openRecord(rid, keys.sealRecord(rid, payload))).isEqualTo(payload)
        assertThat(keys.openTombstone(rid, keys.sealTombstone(rid, payload))).isEqualTo(payload)
        val label = DeviceLabel(label = "Pixel 8", appVersion = "0.2.0")
        assertThat(keys.openDeviceLabel("a".repeat(32), keys.sealDeviceLabel("a".repeat(32), label))).isEqualTo(label)

        val page = ByteArray(1_300_000) { (it * 31).toByte() } // more than one 1 MiB StreamingAEAD segment
        val bid = UUID.randomUUID().toString()
        val sealed = ByteArrayOutputStream().also { keys.encryptBlob(bid, page.inputStream(), it) }.toByteArray()
        val opened = ByteArrayOutputStream().also { keys.decryptBlob(bid, sealed.inputStream(), it) }.toByteArray()
        assertThat(opened).isEqualTo(page)

        // The server's copy opens with the recovery key as the user would type it, and is the same bundle.
        val typed = (RecoveryKey.parse(created.recoveryKey.formatted().lowercase()) as ParsedRecoveryKey.Valid).key
        assertThat(vault().restore(uid, typed, created.serverKeys)).isInstanceOf(Restore.Opened::class.java)

        // "New recovery key": the commitment verifies on a phone that holds the bundle.
        val rotation = checkNotNull(vault().rotate(uid, created.serverKeys))
        assertThat(vault().check(uid, rotation.serverKeys)).isEqualTo(KeyCheck.Rotated(2))
        assertThat(vault().adoptEpoch(uid, created.backupId, 2)).isTrue()
        assertThat(vault().check(uid, rotation.serverKeys)).isEqualTo(KeyCheck.Current)
    }
}
