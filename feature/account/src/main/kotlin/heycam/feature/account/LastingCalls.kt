package heycam.feature.account

import heycam.core.common.ApplicationScope
import heycam.core.common.DispatcherProvider
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

/**
 * Calls that must finish once started, whatever happens to the screen that started them. Sign-out and account
 * deletion run several steps (design §4.5, §8.1); stopping between two of them could leave a deleted account with
 * its keys still on the phone. They run on the app's scope, on the main thread like the screen (the account and
 * backup calls are main-safe); the screen only waits for the answer, and stops waiting when it closes.
 */
@Singleton
class LastingCalls internal constructor(private val scope: CoroutineScope, private val context: CoroutineContext) {
    @Inject constructor(@ApplicationScope scope: CoroutineScope, dispatchers: DispatcherProvider) : this(scope, dispatchers.main)

    /** Runs [block] to its end even if the caller is cancelled meanwhile; the caller gets its result if still there. */
    suspend fun <T> run(block: suspend () -> T): T = scope.async(context) { block() }.await()
}
