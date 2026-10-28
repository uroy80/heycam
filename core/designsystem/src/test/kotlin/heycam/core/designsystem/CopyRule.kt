package heycam.core.designsystem

/**
 * The owner's copy rule (2026-10-29) for the Play listing and the web pages: no reassurance filler. What is sent
 * where, deletion and retention are facts for the privacy policy and Data safety, stated plainly; the listing and
 * the other pages link there instead of repeating them.
 */
internal object CopyRule {
    /** Lower-case copy matches none of these. */
    private val filler = listOf(
        Regex("""\bstays? on (your|this|the) (phone|device)\b"""),
        Regex("""\bnever (leaves?|uploads?|sees?|shares?)\b"""),
        Regex("""\bwe (never|don't|do not|can't|cannot) see\b"""),
        Regex("""\bnothing (is |gets )?(uploaded|sent|shared|tracked)\b"""),
        Regex("""\bno (tracking|trackers)\b"""),
        Regex("""\b100 ?%"""),
        Regex("""\bprivate\b"""),
    )

    /** A retention period, such as "30 days": only the privacy policy and the deletion page give them. */
    private val retention = Regex("""\b\d+ (hours?|days?|weeks?|months?|years?)\b""")

    /** The phrases in [copy] that break the rule. */
    fun fillerIn(copy: String): List<String> = filler.mapNotNull { it.find(copy.lowercase())?.value }

    /** The first retention period in [copy], or null. */
    fun retentionIn(copy: String): String? = retention.find(copy.lowercase())?.value
}
