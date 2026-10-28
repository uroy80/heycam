package heycam.buildlogic

/**
 * The two account-sync switches of one build type (account-sync design §3.4, §12.1), from Gradle properties:
 * `-Pheycam.accountsEnabled` (sign-in, the Account screens, account deletion) and `-Pheycam.backupEnabled`
 * (backup and sync). Unset, both are on in debug builds and off in release builds, so a release build is the
 * no-account app unless both are asked for: Gate A builds pass accountsEnabled=true and backupEnabled=false.
 * :core:account and :core:sync turn them into `BuildConfig.ACCOUNTS_ENABLED` and `BuildConfig.BACKUP_ENABLED`.
 */
data class AccountFlags(val accounts: Boolean, val backup: Boolean) {
    companion object {
        const val ACCOUNTS_PROPERTY = "heycam.accountsEnabled"
        const val BACKUP_PROPERTY = "heycam.backupEnabled"

        /** A value other than true or false fails the build rather than silently meaning off; so does backup without sign-in. */
        fun of(accountsProperty: String?, backupProperty: String?, buildType: String): AccountFlags {
            val default = buildType == "debug"
            val accounts = parse(ACCOUNTS_PROPERTY, accountsProperty) ?: default
            val backup = parse(BACKUP_PROPERTY, backupProperty)
            require(backup != true || accounts) { "$BACKUP_PROPERTY=true needs $ACCOUNTS_PROPERTY=true: backup is for signed-in users" }
            return AccountFlags(accounts = accounts, backup = (backup ?: default) && accounts)
        }

        private fun parse(name: String, value: String?): Boolean? = when (value?.trim()?.lowercase()) {
            null -> null
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException("$name must be true or false, got '$value'")
        }
    }
}
