package heycam.core.designsystem

/**
 * The owner's copy rule (2026-10-29) for the app's strings, the Play listing and the web pages: no reassurance
 * filler. What is sent where, deletion and retention are facts for the privacy policy and Data safety, stated plainly;
 * the app, the listing and the other pages link there instead of repeating them. [CopyRuleTest] lists what the
 * patterns catch, and the policy's plain statements they let through.
 */
internal object CopyRule {
    private const val PHONE = """(your|this|the) (phones?|devices?)\b"""

    /** Lower-case copy matches none of these. */
    private val filler = listOf(
        Regex("""\b(stays?|kept|remains?|lives?|only) on $PHONE"""),
        Regex("""\b(recogni[sz]ed|processed|scanned) on $PHONE"""),
        Regex("""\b(doesn't|does not|don't|do not|won't|will not|never) leave $PHONE"""),
        Regex("""\bnever (leaves?|uploads?|sees?|shares?)\b"""),
        Regex("""\b(on[- ]device|offline) only\b|\bonly on[- ]device\b"""),
        Regex("""\bwe (never|don't|do not|can't|cannot|won't|will not) (see|read|access|look at)\b"""),
        Regex("""\b((is|are) not|isn't|aren't) (sent|uploaded|shared) to us\b"""),
        Regex("""\bnothing (is |gets )?(uploaded|sent|shared|tracked)\b"""),
        Regex("""\byour (data|scans|documents|files) (is |are )?(safe|secure)\b"""),
        Regex("""\bno (tracking|trackers)\b"""),
        Regex("""\b100 ?%"""),
        Regex("""\bprivate\b"""),
    )

    /** A retention period, such as "30 days": only the privacy policy and the deletion page give them. */
    private val retention = Regex("""\b\d+ (hours?|days?|weeks?|months?|years?)\b""")

    /** The phrases in [copy] that break the rule. */
    fun fillerIn(copy: String): List<String> = filler.mapNotNull { it.find(normal(copy))?.value }

    /** The first retention period in [copy], or null. */
    fun retentionIn(copy: String): String? = retention.find(normal(copy))?.value

    /** Lower case, with typographic apostrophes as plain ones. */
    private fun normal(copy: String) = copy.lowercase().replace('’', '\'')
}
