package heycam.core.designsystem

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

/**
 * The owner's copy rule ([CopyRule]) on every string the app shows or reads out: the string resources of app and of
 * every core and feature module (strings, plurals, the tile and the shortcuts). No reassurance filler, no retention
 * periods, and short lines: a screen gets at most one short line, and an error says what happened and what to do.
 * The build passes the repository root as `heycam.rootDir`.
 */
class AppCopyTest {
    private val root = File(checkNotNull(System.getProperty("heycam.rootDir")) { "heycam.rootDir is not set" })

    /** "module/name" to the text as shown: Android's escapes undone, placeholders kept. */
    private val strings: Map<String, String> = buildMap {
        val modules = listOf(root.resolve("app")) +
            listOf("core", "feature").flatMap { root.resolve(it).listFiles()?.filter(File::isDirectory).orEmpty() }
        modules.forEach { module ->
            val values = module.resolve("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            values.flatMap { it.listFiles { file -> file.extension == "xml" }.orEmpty().toList() }.forEach { file ->
                val resources = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
                val name = module.relativeTo(root).invariantSeparatorsPath
                resources.elements("string").filter { it.getAttribute("translatable") != "false" }.forEach {
                    put("$name/${it.getAttribute("name")}", shown(it.textContent))
                }
                resources.elements("plurals").forEach { plural ->
                    plural.elements("item").forEach {
                        put("$name/${plural.getAttribute("name")}#${it.getAttribute("quantity")}", shown(it.textContent))
                    }
                }
            }
        }
    }

    @Test
    fun everyModuleWithStringsIsRead() {
        val modules = strings.keys.map { it.substringBeforeLast('/') }.toSet()
        assertThat(modules).containsAtLeast("app", "core/designsystem", "feature/account", "feature/library", "feature/settings")
        assertThat(strings.size).isAtLeast(500)
    }

    @Test
    fun noReassuranceFillerOrRetentionPeriods() {
        strings.forEach { (name, text) ->
            assertWithMessage("%s", "$name: \"$text\"").that(CopyRule.fillerIn(text)).isEmpty()
            assertWithMessage("%s", "$name: \"$text\"").that(CopyRule.retentionIn(text)).isNull()
        }
    }

    /** One short line each, of at most two sentences: what happened and what to do, for an error. */
    @Test
    fun linesStayShort() {
        strings.forEach { (name, text) ->
            assertWithMessage("%s", "$name: \"$text\" has a line break").that(text).doesNotContain("\n")
            assertWithMessage("%s", "$name: \"$text\"").that(text.length).isAtMost(MAX_LINE)
            assertWithMessage("%s", "$name: \"$text\" has more than two sentences")
                .that(Regex("""[.!?](\s|$)""").findAll(text).count()).isAtMost(2)
        }
    }

    private companion object {
        const val MAX_LINE = 70

        fun Element.elements(tag: String): List<Element> =
            getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

        /** What aapt2 makes of a resource string: \' and \" as quotes, \n as a line break. */
        fun shown(raw: String) = raw.trim().replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
    }
}
