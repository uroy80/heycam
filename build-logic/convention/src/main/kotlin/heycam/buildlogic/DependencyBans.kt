package heycam.buildlogic

/**
 * PLAN P2 (account-sync design §3.5): no analytics, crash reporting, performance monitoring, messaging, remote config
 * or ads SDK, and none of what they bring along (Firebase Installations and the IID). checkModuleGraph only sees
 * what a module declares; `:app:checkReleaseDependencies` resolves the release runtime classpath and fails when one of
 * these arrives transitively, for example with a Firebase or Play services update.
 */
object DependencyBans {
    private val bannedFirebase = listOf(
        "firebase-analytics", "firebase-crashlytics", "firebase-perf", "firebase-messaging", "firebase-installations",
        "firebase-iid", "firebase-config", "firebase-inappmessaging", "firebase-dynamic-links", "firebase-functions",
    )
    private val bannedPlayServices = listOf("play-services-measurement", "play-services-ads")

    /** True for an artifact heycam must never ship, given as its Maven group and name. */
    fun isBanned(group: String, name: String): Boolean = when (group) {
        "com.google.firebase" -> bannedFirebase.any { name.startsWith(it) }
        "com.google.android.gms" -> bannedPlayServices.any { name.startsWith(it) }
        else -> false
    }

    /** The banned artifacts among [modules] ("group:name" or "group:name:version"), sorted, without duplicates. */
    fun violations(modules: Collection<String>): List<String> = modules
        .map { it.split(':').take(2).joinToString(":") }
        .filter { coordinates ->
            val group = coordinates.substringBefore(':')
            val name = coordinates.substringAfter(':', missingDelimiterValue = "")
            isBanned(group, name)
        }
        .distinct()
        .sorted()
}
