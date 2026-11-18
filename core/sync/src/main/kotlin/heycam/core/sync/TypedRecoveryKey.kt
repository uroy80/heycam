package heycam.core.sync

import heycam.core.crypto.ParsedRecoveryKey
import heycam.core.crypto.RecoveryKey

/**
 * What the user has typed or pasted on EnterRecoveryKeyRoute so far, read with the recovery key's own typing rules
 * (account-sync design §4.6, §6.1): any case, spaces and hyphens, I or L for 1, O for 0. The screens cannot see
 * :core:crypto, so this is their way to its parser. It only reads; [BackupController.enterRecoveryKey] unlocks.
 */
sealed interface TypedRecoveryKey {
    /** All [LENGTH] characters and the checksum matches: [groups] as the key is printed, 8 groups of 4. */
    data class Complete(val groups: List<String>) : TypedRecoveryKey

    /** Fewer than [LENGTH] characters so far, every one of them valid. */
    data class Partial(val characters: Int) : TypedRecoveryKey

    /**
     * A character the key never has, too many characters, or a checksum that does not match: "That key has a typo.
     * Check each group."
     */
    data object Typo : TypedRecoveryKey

    companion object {
        /** Characters in a key, separators not counted. */
        const val LENGTH = RecoveryKey.LENGTH

        fun read(typed: String): TypedRecoveryKey = when (val parsed = RecoveryKey.parse(typed)) {
            is ParsedRecoveryKey.Valid -> Complete(parsed.key.groups)
            is ParsedRecoveryKey.Incomplete -> Partial(parsed.characters)
            ParsedRecoveryKey.Typo -> Typo
        }
    }
}
