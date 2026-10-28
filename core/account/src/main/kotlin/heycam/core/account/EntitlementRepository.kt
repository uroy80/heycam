package heycam.core.account

import java.time.Instant

/**
 * The signed-in user's plan (account-sync design §9.1): `entitlements/{uid}`, written only by the server. A missing
 * document means [Entitlement.FREE].
 */
interface EntitlementRepository {
    /** One read from the server; null when signed out or it could not be read (keep the last value you had). */
    suspend fun read(): Entitlement?
}

data class Entitlement(val plan: Plan, val quotaBytes: Long, val maxDevices: Int, val until: Instant?) {
    companion object {
        /** No entitlement document: 1 GiB and 10 phones (design §5.9). */
        val FREE = Entitlement(Plan.FREE, quotaBytes = 1L shl 30, maxDevices = 10, until = null)
    }
}

enum class Plan { FREE, PRO }
