package heycam.core.designsystem

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * The web pages in docs/ (heycam.edgr.in), styled by this module's Broadsheet stylesheet in docs/assets. The site's
 * Content-Security-Policy allows no scripts, no inline styles, no forms and nothing from other origins, so a page
 * that needs one only breaks once it is live. Paragraphs about backup wait between a `<!-- backup-on` line and a
 * `backup-on -->` line until backup ships (docs/RELEASE-CHECKLIST.txt §7), and every check also runs on the pages
 * with those lines removed. The build passes the folder as `heycam.docsDir`.
 */
class SitePagesTest {
    private val docs = File(checkNotNull(System.getProperty("heycam.docsDir")) { "heycam.docsDir is not set" })
    private val stylesheet = docs.resolve("assets/broadsheet.css").readText()

    /** Each page's file by its path on the site: docs/index.html is "/", docs/terms/index.html is "/terms/". */
    private val files = docs.walkTopDown()
        .filter { it.isFile && it.name == "index.html" }
        .associateBy { "/" + it.relativeTo(docs).invariantSeparatorsPath.removeSuffix("index.html") }
        .toSortedMap()

    /** The pages as they are served, and with the backup paragraphs switched on. */
    private val stages = mapOf(
        "served" to files.mapValues { (_, file) -> file.readText() },
        "backup on" to files.mapValues { (_, file) -> switchOn(file.readText()) },
    )

    private fun forEachPage(check: (stage: String, path: String, html: String) -> Unit) =
        stages.forEach { (stage, pages) -> pages.forEach { (path, html) -> check(stage, path, html) } }

    @Test
    fun theSiteHasItsFourPages() {
        assertThat(files.keys).containsExactly("/", "/privacy/", "/terms/", "/delete-account/")
    }

    @Test
    fun everyPageHasTheSiteSkeleton() = forEachPage { stage, path, html ->
        val page = "$path ($stage)"
        assertWithMessage(page).that(html).startsWith("<!doctype html>\n<html lang=\"en\">\n<head>\n")
        listOf(
            """<meta charset="utf-8">""",
            """<meta name="viewport" content="width=device-width, initial-scale=1">""",
            """<link rel="canonical" href="https://heycam.edgr.in$path">""",
            """<link rel="stylesheet" href="/assets/broadsheet.css">""",
            """<link rel="icon" href="/assets/favicon.svg" type="image/svg+xml">""",
        ).forEach { assertWithMessage(page).that(html.substringBefore("</head>")).contains(it) }
        assertWithMessage(page).that(html).containsMatch("<title>([^<]+ · heycam|heycam · [^<]+)</title>")
        assertWithMessage(page).that(html).containsMatch("<meta name=\"description\" content=\"[^\"]+\">")
        assertWithMessage("$page h1 count").that(Regex("<h1[ >]").findAll(withoutComments(html)).count()).isEqualTo(1)
        val footer = html.substringAfter("<footer class=\"colophon\">", "").substringBefore("</footer>")
        listOf("/privacy/", "/terms/", "/delete-account/").forEach {
            assertWithMessage("$page footer links $it").that(footer).contains("href=\"$it\"")
        }
    }

    /** Checked on the files as they are, so text still waiting in a comment is covered too. */
    @Test
    fun pagesNeedNothingTheSiteCspBlocks() {
        files.forEach { (path, file) ->
            val html = file.readText().lowercase()
            listOf("<script", "<style", "<form", "<iframe", "<object", "<embed", "<base").forEach {
                assertWithMessage("$path has $it").that(html).doesNotContain(it)
            }
            assertWithMessage("$path has an inline style or handler")
                .that(html).doesNotContainMatch("<[a-z][^>]*\\s(style|on[a-z]+)\\s*=")
            Regex("""\ssrc\s*=\s*"([^"]*)"""").findAll(html).forEach {
                assertWithMessage("$path loads ${it.groupValues[1]}").that(it.groupValues[1]).matches("/[^/].*")
            }
            Regex("""<link [^>]*href="([^"]*)"""").findAll(html).forEach {
                assertWithMessage("$path links ${it.groupValues[1]}")
                    .that(it.groupValues[1]).matches("/[^/].*|https://heycam\\.edgr\\.in/.*")
            }
        }
        assertThat(stylesheet).doesNotContain("@import")
        Regex("""url\(\s*["']?([^"')]+)""").findAll(stylesheet).forEach {
            val url = it.groupValues[1]
            assertWithMessage("broadsheet.css loads $url").that(url).matches("[a-z0-9./-]+")
        }
    }

    /**
     * Google's branding verification for the sign-in screen (support.google.com/cloud/answer/15549049) wants the
     * home page to describe the app and link its privacy policy, so the link sits in the page, not only the footer.
     */
    @Test
    fun homePageLinksThePolicyInItsBody() {
        val main = files.getValue("/").readText().substringAfter("<main class=\"article\">").substringBefore("</main>")
        assertThat(main).contains("<p class=\"lede\">")
        assertThat(main.substringAfter("<ul class=\"links\">").substringBefore("</ul>"))
            .contains("<li><a href=\"/privacy/\">Privacy policy</a></li>")
    }

    @Test
    fun linksAndAnchorsResolve() = forEachPage { stage, path, html ->
        val visible = withoutComments(html)
        Regex("""href="([^"]*)"""").findAll(visible).map { it.groupValues[1] }.forEach { href ->
            val page = "$path ($stage) links $href"
            when {
                href.startsWith("mailto:") ->
                    assertWithMessage(page).that(href).matches("mailto:support@edgr\\.in(\\?subject=[A-Za-z0-9%]+)?")
                href.startsWith("#") -> assertWithMessage(page).that(visible).contains("id=\"${href.drop(1)}\"")
                href.startsWith("https://heycam.edgr.in/") || href.matches(Regex("/[^/].*|/")) -> {
                    val local = href.removePrefix("https://heycam.edgr.in")
                    val target = local.substringBefore('#')
                    val file = docs.resolve(target.removePrefix("/") + if (target.endsWith("/")) "index.html" else "")
                    assertWithMessage(page).that(file.isFile).isTrue()
                    if ('#' in local) {
                        val anchor = local.substringAfter('#')
                        assertWithMessage(page).that(withoutComments(stages.getValue(stage).getValue(target)))
                            .contains("id=\"$anchor\"")
                    }
                }
                else -> assertWithMessage(page).that(href).startsWith("https://")
            }
        }
    }

    @Test
    fun everyClassIsInTheStylesheet() {
        files.forEach { (path, file) ->
            Regex("""class="([^"]+)"""").findAll(file.readText()).flatMap { it.groupValues[1].split(' ') }.forEach {
                assertWithMessage("$path uses .$it").that(stylesheet).containsMatch("\\.${Regex.escape(it)}(?![\\w-])")
            }
        }
    }

    /**
     * Each marker sits on a line of its own, in pairs, never nested, and nothing between them closes the comment
     * early ("--"), so removing the marker lines is all it takes to publish the backup text.
     */
    @Test
    fun backupParagraphsWaitInWellFormedComments() {
        val blocks = files.mapValues { (path, file) ->
            var open = false
            var count = 0
            file.readLines().forEachIndexed { index, line ->
                val at = "$path line ${index + 1}"
                when (line.trim()) {
                    STAGE_START -> {
                        assertWithMessage("$at opens a block inside a block").that(open).isFalse()
                        open = true
                        count++
                    }
                    STAGE_END -> {
                        assertWithMessage("$at closes no block").that(open).isTrue()
                        open = false
                    }
                    else -> {
                        assertWithMessage("$at has a marker inside other text").that(line)
                            .doesNotContainMatch("backup-on")
                        if (open) assertWithMessage("$at ends the comment early").that(line).doesNotContain("--")
                    }
                }
            }
            assertWithMessage("$path leaves a block open").that(open).isFalse()
            count
        }
        assertThat(blocks.getValue("/")).isEqualTo(0)
        listOf("/privacy/", "/terms/", "/delete-account/").forEach {
            assertWithMessage("$it backup blocks").that(blocks.getValue(it)).isAtLeast(1)
        }
        assertThat(stages.getValue("backup on").getValue("/delete-account/")).contains("<h2 id=\"backup\">")
    }

    /** The owner's copy rule ([CopyRule]) on every page; the home page also gives no retention periods. */
    @Test
    fun copyHasNoReassuranceFiller() = forEachPage { stage, path, html ->
        val words = text(html)
        assertWithMessage("$path ($stage) says").that(CopyRule.fillerIn(words)).isEmpty()
        if (path == "/") assertWithMessage("$path gives a retention period").that(CopyRule.retentionIn(words)).isNull()
    }

    @Test
    fun datedPagesSayTheSameDateTwice() {
        val months = listOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December",
        )
        val lastUpdated = Regex("""Last updated <time datetime="(\d{4})-(\d\d)-(\d\d)">(\d\d?) (\w+) (\d{4})</time>""")
        listOf("/privacy/", "/terms/").forEach { path ->
            val stamp = lastUpdated.find(files.getValue(path).readText())
            assertWithMessage("$path has a Last updated date").that(stamp).isNotNull()
            val (year, month, day, textDay, textMonth, textYear) = stamp!!.destructured
            assertWithMessage(path).that(listOf(textYear, months.indexOf(textMonth) + 1, textDay.toInt()))
                .isEqualTo(listOf(year, month.toInt(), day.toInt()))
        }
    }

    /**
     * Play's account deletion page (support.google.com/googleplay/android-developer/answer/13327111): it names the
     * app and the developer as on Play, puts the request path first, works without the app, and says what is
     * deleted and what is kept.
     */
    @Test
    fun deletionPageHasWhatPlayAsksFor() {
        val served = withoutComments(stages.getValue("served").getValue("/delete-account/"))
        assertThat(served).contains("heycam: Document Scanner · Usham Roy")
        // Signed out, the Settings row reads "Sign in", not "Account".
        assertThat(served).contains("Sign in, then Settings → Account → Delete account")
        assertThat(served).contains("href=\"mailto:support@edgr.in?subject=Delete%20my%20heycam%20account\"")
        assertThat(served).contains("<h2>What is deleted</h2>")
        assertThat(served).contains("<h2>What is kept</h2>")
        val backupOn = withoutComments(stages.getValue("backup on").getValue("/delete-account/"))
        assertThat(backupOn).contains("Settings → Account → Delete backup")
        assertThat(backupOn).contains("href=\"mailto:support@edgr.in?subject=Delete%20my%20heycam%20backup\"")
    }

    private companion object {
        const val STAGE_START = "<!-- backup-on"
        const val STAGE_END = "backup-on -->"

        fun switchOn(html: String) =
            html.lines().filterNot { it.trim() == STAGE_START || it.trim() == STAGE_END }.joinToString("\n")

        fun withoutComments(html: String) = html.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

        /** What a reader sees: no comments, no tags, one space between words. */
        fun text(html: String) = withoutComments(html).replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ")
    }
}
