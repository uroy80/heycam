package heycam.feature.account

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.AndroidEntryPoint
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf

/**
 * The host for tests of the real graph: hiltViewModel() needs an @AndroidEntryPoint activity. It lives in the test
 * sources only, so [RegisterActivity] adds it to Robolectric's package manager before the compose rule starts it.
 */
@AndroidEntryPoint
class HiltTestActivity : ComponentActivity()

/** Declares [activity] to the package manager, as a manifest entry would. Put it before the compose rule. */
class RegisterActivity(private val activity: Class<out Activity>) : ExternalResource() {
    override fun before() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, activity))
    }
}
