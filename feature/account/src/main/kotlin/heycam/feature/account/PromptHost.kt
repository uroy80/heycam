package heycam.feature.account

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import heycam.core.account.AuthError
import heycam.core.account.AuthResult
import heycam.core.account.GoogleIdToken
import heycam.core.account.GooglePurpose
import heycam.core.account.PhoneCredentials

/**
 * The Activity showing a screen right now, for Credential Manager's prompts (Google's account picker, the password
 * save). PhoneCredentials takes an Activity per call and never keeps it, so a view model keeps this instead: the
 * screen attaches its Activity while it is shown ([AttachPromptHost]), a call reads it only when its prompt opens,
 * a call that outlives a rotation prompts on the new Activity, and a closed screen leaves none behind.
 */
class PromptHost {
    @Volatile private var activity: Context? = null

    /** The Activity to prompt on, or null while no screen shows this view model. */
    val current: Context? get() = activity

    fun attach(activity: Context) {
        this.activity = activity
    }

    /** Forgets [activity] unless another one has replaced it since. */
    fun detach(activity: Context) {
        if (this.activity === activity) this.activity = null
    }
}

/** Lends this screen's Activity to [host] while the screen is shown. */
@Composable
internal fun AttachPromptHost(host: PromptHost) {
    val activity = LocalActivity.current
    if (activity != null) {
        DisposableEffect(host, activity) {
            host.attach(activity)
            onDispose { host.detach(activity) }
        }
    }
}

/** Google's account picker over [host]'s Activity. With no screen to show it on, nothing is shown: [AuthError.Cancelled]. */
internal suspend fun PhoneCredentials.googleIdToken(host: PromptHost, purpose: GooglePurpose): AuthResult<GoogleIdToken> {
    val activity = host.current ?: return AuthResult.Failed(AuthError.Cancelled)
    return googleIdToken(activity, purpose)
}
