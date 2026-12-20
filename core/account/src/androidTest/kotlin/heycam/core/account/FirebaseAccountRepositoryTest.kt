package heycam.core.account

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import heycam.core.common.HeycamLog
import heycam.core.domain.NetworkMonitor
import heycam.core.domain.account.Account
import heycam.core.domain.account.AccountState
import heycam.core.domain.account.SignInMethod
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real Firebase Auth SDK against the Auth emulator on this computer (never a real project). Start it first, from
 * firebase/: `npx --no firebase emulators:start --only auth --project demo-heycam`.
 */
@RunWith(AndroidJUnit4::class)
class FirebaseAccountRepositoryTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val marks: SharedPreferences = context.getSharedPreferences("account-test", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob())
    private val pictures = File(context.cacheDir, "account-test-profile")
    private val asked = CopyOnWriteArrayList<String>()
    private var online = true
    private var cleared = 0
    private lateinit var auth: FirebaseAuth

    private val phone = object : PhoneCredentials {
        override fun isGoogleAvailable() = true
        override suspend fun googleIdToken(activity: Context, purpose: GooglePurpose) = AuthResult.Failed(AuthError.Cancelled)
        override suspend fun savePassword(activity: Context, email: String, password: String) = false
        override suspend fun clear() { cleared++ }
    }
    private val network = object : NetworkMonitor {
        override suspend fun awaitOnline() = Unit
        override fun isOnline() = online
    }
    private val log = object : HeycamLog {
        override fun d(tag: String, message: String) = Unit
        override fun w(tag: String, message: String, error: Throwable?) = Unit
        override fun e(tag: String, message: String, error: Throwable?) = Unit
    }

    private fun repository(firebase: () -> FirebaseAuth = { auth }) =
        FirebaseAccountRepository(firebase, marks, network, phone, ProfilePhoto(pictures, network, log, scope) { asked += it; picture() }, log, scope)

    @Before
    fun freshEmulator() {
        if (Build.VERSION.SDK_INT >= 37) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, "android.permission.ACCESS_LOCAL_NETWORK")
        }
        request("DELETE", "emulator/v1/projects/$PROJECT/accounts")
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == PROJECT } ?: FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder().setProjectId(PROJECT).setApplicationId("1:1:android:1").setApiKey("demo").build(),
            PROJECT,
        ).also { FirebaseAuth.getInstance(it).useEmulator(HOST, PORT) }
        auth = FirebaseAuth.getInstance(app)
        auth.signOut()
        marks.edit(commit = true) { clear() }
        pictures.deleteRecursively()
    }

    @After fun stop() = scope.cancel()

    @Test
    fun emailAccountFromCreationToDeletion() = runBlocking<Unit> {
        val repository = repository()
        val created = repository.createAccount(EMAIL, PASSWORD).account()
        assertThat(created.email).isEqualTo(EMAIL)
        assertThat(created.emailVerified).isFalse()
        assertThat(created.methods).containsExactly(SignInMethod.PASSWORD)
        assertThat(repository.state.value).isEqualTo(AccountState.SignedIn(created))

        // The verification email went out; opening its link and "I've verified" makes the account verified.
        openLink("VERIFY_EMAIL")
        assertThat(repository.reload().account().emailVerified).isTrue()
        assertThat((repository.state.value as AccountState.SignedIn).account.emailVerified).isTrue()

        // The next start of the app finds the account again.
        val next = repository()
        assertThat((next.state.first { it != AccountState.Loading } as AccountState.SignedIn).account.uid).isEqualTo(created.uid)

        repository.signOut()
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(cleared).isEqualTo(1)
        assertThat(repository.signIn(EMAIL, "not the password")).isEqualTo(AuthResult.Failed(AuthError.WrongCredentials))
        assertThat(repository.createAccount(EMAIL, PASSWORD)).isEqualTo(AuthResult.Failed(AuthError.EmailInUse))
        assertThat(repository.signIn(EMAIL, PASSWORD).account().uid).isEqualTo(created.uid)

        assertThat(repository.reauthenticateWithPassword("not the password")).isEqualTo(AuthResult.Failed(AuthError.WrongCredentials))
        assertThat(repository.reauthenticateWithPassword(PASSWORD)).isEqualTo(AuthResult.Done(Unit))
        assertThat(repository.deleteAccount()).isEqualTo(AuthResult.Done(Unit))
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        assertThat(repository.signIn(EMAIL, PASSWORD)).isEqualTo(AuthResult.Failed(AuthError.WrongCredentials))
    }

    @Test
    fun googleAccountSignsInAndChecksWhoConfirms() = runBlocking<Unit> {
        val repository = repository()
        val account = repository.signInWithGoogle(google("g1", "ada@gmail.com")).account()
        assertThat(account.emailVerified).isTrue()
        assertThat(account.methods).containsExactly(SignInMethod.GOOGLE)
        assertThat(account.name).isEqualTo("Ada Lovelace")
        withTimeout(5_000) { repository.photo.first { it != null } }
        assertThat(asked).containsExactly("https://lh3.googleusercontent.com/a/g1=s192-c")
        assertThat(repository.reauthenticateWithGoogle(google("g2", "eve@gmail.com")))
            .isEqualTo(AuthResult.Failed(AuthError.WrongAccount("ada@gmail.com")))
        assertThat(repository.reauthenticateWithGoogle(google("g1", "ada@gmail.com"))).isEqualTo(AuthResult.Done(Unit))

        repository.signOut()
        withTimeout(5_000) { repository.photo.first { it == null } }
        withTimeout(5_000) { while (pictures.exists()) delay(20) }
    }

    @Test
    fun googleConnectsToAPasswordAccount() = runBlocking<Unit> {
        val repository = repository()
        repository.createAccount(EMAIL, PASSWORD).account()
        val linked = repository.linkGoogle(google("g1", EMAIL)).account()
        assertThat(linked.methods).containsExactly(SignInMethod.PASSWORD, SignInMethod.GOOGLE)
        assertThat(linked.name).isEqualTo("Ada Lovelace")
    }

    @Test
    fun resetSaysTheSameWhetherOrNotTheAccountExists() = runBlocking<Unit> {
        val repository = repository()
        assertThat(repository.sendPasswordReset("nobody@example.com")).isEqualTo(AuthResult.Done(Unit))
        repository.createAccount(EMAIL, PASSWORD)
        assertThat(repository.sendPasswordReset(EMAIL)).isEqualTo(AuthResult.Done(Unit))
        assertThat(request("GET", "emulator/v1/projects/$PROJECT/oobCodes")).contains("PASSWORD_RESET")
    }

    @Test
    fun offlineAndSignedOutNeverStartFirebase() = runBlocking<Unit> {
        val repository = repository(firebase = { error("Firebase started") })
        assertThat(repository.state.value).isEqualTo(AccountState.SignedOut)
        repository.signOut()
        online = false
        assertThat(repository.signIn(EMAIL, PASSWORD)).isEqualTo(AuthResult.Failed(AuthError.Offline))
    }

    private fun AuthResult<Account>.account(): Account {
        assertThat(this).isInstanceOf(AuthResult.Done::class.java)
        return (this as AuthResult.Done).value
    }

    private fun picture() = ByteArrayOutputStream()
        .also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        .toByteArray()

    /** The emulator takes a Google token as its plain claims. */
    private fun google(id: String, email: String) = GoogleIdToken("""{"sub":"$id","email":"$email","email_verified":true,"name":"Ada Lovelace","picture":"https://lh3.googleusercontent.com/a/$id=s96-c"}""", email)

    private fun openLink(type: String) {
        val codes = request("GET", "emulator/v1/projects/$PROJECT/oobCodes")
        val code = Regex(""""oobCode":\s*"([^"]+)"[^}]*"requestType":\s*"$type"|"requestType":\s*"$type"[^}]*"oobCode":\s*"([^"]+)"""").find(codes)
        val value = checkNotNull(code) { "no $type email in $codes" }.groupValues.drop(1).first { it.isNotEmpty() }
        request("GET", "emulator/action?mode=verifyEmail&lang=en&oobCode=$value&apiKey=demo")
    }

    private fun request(method: String, path: String): String {
        val connection = URL("http://$HOST:$PORT/$path").openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        connection.setRequestProperty("Authorization", "Bearer owner")
        return connection.inputStream.bufferedReader().use { it.readText() }
    }

    private companion object {
        const val HOST = "10.0.2.2"
        const val PORT = 9099
        const val PROJECT = "demo-heycam"
        const val EMAIL = "ada@example.com"
        const val PASSWORD = "correct horse battery"
    }
}
