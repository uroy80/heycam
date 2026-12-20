package heycam.core.account

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth

/**
 * Starts Firebase the first time it is asked for (account-sync design §3.4): when a sign-in starts, or at process
 * start on a phone that is signed in. Firebase's own start-up provider is removed from the manifest, so signed out
 * there is no Firebase at all.
 */
class FirebaseBootstrap(private val context: Context) {
    /** Reads Firebase's files the first time: never on the main thread. */
    val auth: FirebaseAuth by lazy {
        val options = FirebaseOptions.Builder()
            .setApplicationId(context.getString(R.string.google_app_id))
            .setApiKey(context.getString(R.string.google_api_key))
            .setProjectId(context.getString(R.string.project_id))
            .setGcmSenderId(context.getString(R.string.gcm_defaultSenderId))
            .setStorageBucket(context.getString(R.string.google_storage_bucket))
            .build()
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            ?: FirebaseApp.initializeApp(context, options)
        FirebaseAuth.getInstance(app).apply { useAppLanguage() }
    }
}
