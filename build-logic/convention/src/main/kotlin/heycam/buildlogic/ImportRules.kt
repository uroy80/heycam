package heycam.buildlogic

/**
 * Source rules of PLAN §3.2 and §3.8, checked by every module's `checkImports` task over its shipped sources
 * (tests are not scanned). Both imports and fully qualified uses count; comment lines are skipped.
 */
object ImportRules {
    data class Violation(val line: Int, val message: String)

    private class Rule(val pattern: Regex, val message: String, val appliesTo: (module: String) -> Boolean)

    private const val NO_NETWORK = "heycam ships no HTTP client of its own (PLAN P1)"

    private val rules = listOf(
        Rule(Regex("""\bjava\.net\.(HttpURLConnection|Socket|ServerSocket|DatagramSocket)\b"""), NO_NETWORK) { true },
        // One exception: :core:account downloads the Google account's picture (ProfilePhoto), over https only.
        Rule(Regex("""\b(java\.net\.URL|javax\.net\.ssl\.HttpsURLConnection)\b"""), NO_NETWORK) { it != ":core:account" },
        Rule(Regex("""\b(okhttp3|io\.ktor)\."""), NO_NETWORK) { true },
        Rule(Regex("""\bandroid\.webkit\.WebView\b"""), "no WebView in heycam") { true },
        Rule(Regex("""\bandroid\.util\.Log\b"""), "log through HeycamLog, not android.util.Log (PLAN P3)") { it != ":core:common" },
        Rule(Regex("""^\s*import\s+android\."""), ":core:model has no android.* imports (D19)") { it == ":core:model" },
        Rule(Regex("""\bcom\.google\.mlkit\."""), "ML Kit belongs only in :core:ocr and :core:scanner") {
            it != ":core:ocr" && it != ":core:scanner"
        },
        Rule(Regex("""\bcom\.tom_roush\."""), "PDFBox belongs only in :core:pdf") { it != ":core:pdf" },
        Rule(Regex("""\bandroidx\.(room3?|sqlite)\."""), "Room and SQLite belong only in :core:data") { it != ":core:data" },
        Rule(Regex("""\b(com\.google\.crypto\.tink|com\.google\.android\.gms\.auth\.blockstore)\."""), "Tink and Block Store belong only in :core:crypto") {
            it != ":core:crypto"
        },
        // Account-sync design §3.5: network requests only through Firebase Auth, Firestore, Storage and App Check, in
        // :core:account and :core:sync, and only for a signed-in user.
        Rule(
            Regex("""\bcom\.google\.firebase\.(analytics|crashlytics|perf|messaging|installations|iid|remoteconfig|inappmessaging|dynamiclinks|functions)\b"""),
            "only Firebase Auth, Firestore, Storage and App Check (PLAN P1, P2)",
        ) { true },
        Rule(Regex("""\bcom\.google\.firebase\."""), "Firebase belongs only in :core:account and :core:sync (PLAN P1)") {
            it != ":core:account" && it != ":core:sync"
        },
        Rule(Regex("""\b(androidx\.credentials|com\.google\.android\.libraries\.identity\.googleid)\."""), "Credential Manager belongs only in :core:account") {
            it != ":core:account"
        },
        Rule(Regex("""\bandroidx\.work\."""), "WorkManager belongs only in :core:sync (PLAN D8)") { it != ":core:sync" },
        Rule(Regex("""\b(setExpedited|setForeground|setForegroundAsync|ForegroundInfo)\b"""), "no expedited or foreground work (PLAN D8)") { true },
    )

    fun violations(module: String, lines: List<String>): List<Violation> {
        val active = rules.filter { it.appliesTo(module) }
        return lines.withIndex()
            .filterNot { (_, line) -> line.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }
            .flatMap { (index, line) ->
                active.filter { it.pattern.containsMatchIn(line) }.map { Violation(index + 1, it.message) }
            }
    }
}
