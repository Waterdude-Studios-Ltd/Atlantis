package de.waterdu.atlantis.addon.gradle.lang

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests [LangSources.parse] on the example of the spec and on one small file for each build error.
 */
class LangSourceTest {

    /**
     * Checks that the example of the spec gives its prefixes, its entries and groups in file order, and the plural of
     * `time.day`.
     */
    @Test
    fun parsesTheSpecExample() {
        val source = LangSources.parse(SPEC_EXAMPLE, FILE)

        assertEquals(listOf("not_a_player", "gym", "venue", "time"), source.root.map { it.key })
        assertEquals(LangText("Only players can use this command!", null, null), (source.root[0] as LangItem).text)
        assertEquals("<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> ", source.prefixes.success.message)

        val gym = source.root[1] as LangGroup
        val doesntExist = gym.children.single() as LangItem
        assertEquals("gym.doesnt_exist", doesntExist.path)
        assertEquals("%facility% Gym does not exist!", doesntExist.text.message)

        val day = (source.root[3] as LangGroup).children.single() as LangItem
        assertEquals("time.day", day.path)
        assertEquals(LangText("%count% day", null, "s"), day.text)
        assertEquals(emptyList<String>(), source.warnings)
    }

    /**
     * Checks that literal, multi-line and inline-table texts give the same text as basic strings, and that nested
     * groups keep their file order.
     */
    @Test
    fun parsesEveryKindOfString() {
        val source = LangSources.parse(
            withPrefixes(
                """
                [menu.buttons]
                literal = 'C:\path'
                multi = ""${'"'}
                one
                two""${'"'}
                inline = { message = "a %item%", article = "an", plural = "s" }

                [menu.title]
                text = { message = "Title" }
                """.trimIndent()
            ),
            FILE,
        )

        val menu = source.root.single() as LangGroup
        assertEquals(listOf("buttons", "title"), menu.children.map { it.key })
        val buttons = (menu.children[0] as LangGroup).children.map { (it as LangItem).text }
        assertEquals(listOf(LangText("C:\\path", null, null), LangText("one\ntwo", null, null), LangText("a %item%", "an", "s")), buttons)
        assertEquals(LangText("Title", null, null), ((menu.children[1] as LangGroup).children.single() as LangItem).text)
    }

    /**
     * Checks that a byte order mark and Windows line endings are ignored, also in multi-line strings.
     */
    @Test
    fun ignoresByteOrderMarkAndWindowsLineEndings() {
        val source = LangSources.parse("\uFEFF" + withPrefixes("text = \"\"\"\none\ntwo\"\"\"").replace("\n", "\r\n"), FILE)

        assertEquals("one\ntwo", (source.root.single() as LangItem).text.message)
    }

    /**
     * Checks that keys become PascalCase names.
     */
    @Test
    fun pascalCase() {
        assertEquals("DoesntExist", LangSources.pascal("doesnt_exist"))
        assertEquals("A1B", LangSources.pascal("a1_b"))
        assertEquals("NotAPlayer", LangSources.pascal("not_a_player"))
        assertEquals("X", LangSources.pascal("x__"))
    }

    /**
     * Checks that a file without the prefixes table fails.
     */
    @Test
    fun missingPrefixesFails() {
        val errors = errors("a = \"x\"")

        assertEquals(1, errors.size)
        assertTrue(errors[0].startsWith("$FILE: prefixes:"), errors[0])
    }

    /**
     * Checks that a key in the prefixes table other than `prefix`, `success` and `warning` fails, as does a missing
     * one.
     */
    @Test
    fun extraPrefixKeyFails() {
        val errors = errors(
            """
            [prefixes]
            prefix = "a"
            success = "b"
            other = "c"
            """.trimIndent()
        )

        assertEquals(2, errors.size, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: prefixes.other:") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: prefixes.warning:") }, errors.toString())
    }

    /**
     * Checks that keys with an uppercase letter or a leading digit fail, at the top level and in a group.
     */
    @Test
    fun badKeyFails() {
        val errors = errors(
            withPrefixes(
                """
                "Bad-Key" = "x"
                [group]
                1a = "y"
                ok = "z"
                """.trimIndent()
            )
        )

        assertEquals(2, errors.size, errors.toString())
        assertTrue(errors[0].startsWith("$FILE: Bad-Key:"), errors[0])
        assertTrue(errors[1].startsWith("$FILE: group.1a:"), errors[1])
    }

    /**
     * Checks that numbered and one-letter placeholders fail, and named ones pass.
     */
    @Test
    fun oldPlaceholderFails() {
        val errors = errors(
            withPrefixes(
                """
                numbered = "%1 won"
                letter = { message = "x", article = "%p won" }
                named = "%player% won"
                """.trimIndent()
            )
        )

        assertEquals(2, errors.size, errors.toString())
        assertTrue(errors[0].startsWith("$FILE: numbered:") && errors[0].contains("%1"), errors[0])
        assertTrue(errors[1].startsWith("$FILE: letter.article:") && errors[1].contains("%p"), errors[1])
    }

    /**
     * Checks that a legacy code gives a warning and no error, and that `&&` is not a code.
     */
    @Test
    fun legacyCodeWarns() {
        val source = LangSources.parse(
            withPrefixes(
                """
                red = "&cRed"
                escaped = "Tom && Jerry"
                """.trimIndent()
            ),
            FILE,
        )

        assertEquals(1, source.warnings.size, source.warnings.toString())
        assertTrue(source.warnings[0].startsWith("$FILE: red:") && source.warnings[0].contains("&c"), source.warnings[0])
    }

    /**
     * Checks that a name equal to the name of an enclosing group, two siblings with the same name, and the names
     * `MOD` and `PREFIXES` fail.
     */
    @Test
    fun nameClashFails() {
        val errors = errors(
            withPrefixes(
                """
                x1 = "a"
                x_1 = "b"
                m_o_d = "c"
                p_r_e_f_i_x_e_s = "d"
                [gym]
                gym = "e"
                """.trimIndent()
            )
        )

        assertEquals(4, errors.size, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: x_1:") && it.contains("x1") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: m_o_d:") && it.contains("MOD") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: p_r_e_f_i_x_e_s:") && it.contains("PREFIXES") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: gym.gym:") }, errors.toString())
    }

    /**
     * Checks that sibling groups whose names differ only in case, an entry and a group with the same name, a group
     * inside a group of the same name deeper down, and a nested `MOD` fail.
     */
    @Test
    fun nameClashFailsForGroupsAndNesting() {
        val errors = errors(
            withPrefixes(
                """
                x1 = "a"
                [x_1]
                b = "b"
                [ab]
                c = "c"
                [a_b]
                d = "d"
                [a.b.a]
                e = "e"
                [n]
                m_o_d = "f"
                """.trimIndent()
            )
        )

        assertEquals(4, errors.size, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: x_1:") && it.contains("x1") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: a_b:") && it.contains("ab") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: a.b.a:") }, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: n.m_o_d:") && it.contains("MOD") }, errors.toString())
    }

    /**
     * Checks that names that differ only in case from `MOD`, `PREFIXES` or an enclosing group pass, as Java compares
     * these names with case.
     */
    @Test
    fun caseVariantsOfNamesPass() {
        val source = LangSources.parse(
            withPrefixes(
                """
                mod = "a"
                [menu.prefixes]
                b = "b"
                [gym]
                g_y_m = "c"
                """.trimIndent()
            ),
            FILE,
        )

        assertEquals(listOf("mod", "menu", "gym"), source.root.map { it.key })
    }

    /**
     * Checks that a group without entries fails.
     */
    @Test
    fun emptyGroupFails() {
        val errors = errors(withPrefixes("[empty]"))

        assertEquals(1, errors.size, errors.toString())
        assertTrue(errors[0].startsWith("$FILE: empty:"), errors[0])
    }

    /**
     * Checks that a group that holds `message` next to another key fails and names the reserved key.
     */
    @Test
    fun reservedKeyInGroupFails() {
        val errors = errors(
            withPrefixes(
                """
                [g]
                message = "x"
                other = "y"
                """.trimIndent()
            )
        )

        assertEquals(1, errors.size, errors.toString())
        assertTrue(errors[0].startsWith("$FILE: g.message:"), errors[0])
    }

    /**
     * Checks that a number, an array and a table with only an article fail.
     */
    @Test
    fun wrongValueTypeFails() {
        val errors = errors(
            withPrefixes(
                """
                a = 5
                b = ["x"]
                c = { article = "an" }
                """.trimIndent()
            )
        )

        assertEquals(3, errors.size, errors.toString())
        assertTrue(errors[0].startsWith("$FILE: a:") && errors[0].contains("number"), errors[0])
        assertTrue(errors[1].startsWith("$FILE: b:") && errors[1].contains("array"), errors[1])
        assertTrue(errors[2].startsWith("$FILE: c.article:"), errors[2])
    }

    /**
     * Checks that a TOML syntax error names the file and the line.
     */
    @Test
    fun syntaxErrorNamesFileAndLine() {
        val errors = errors("a = \"x\"\nb = \"y\"\nc = = \"z\"\n")

        assertEquals(1, errors.size, errors.toString())
        assertTrue(errors[0].startsWith("$FILE: line 3:"), errors[0])
    }

    /**
     * Checks that one parse reports every error of the file.
     */
    @Test
    fun collectsEveryError() {
        val errors = errors(
            """
            Bad = "x"
            a = 5
            old = "%1"
            """.trimIndent()
        )

        assertEquals(4, errors.size, errors.toString())
        assertTrue(errors.any { it.startsWith("$FILE: prefixes:") }, errors.toString())
    }

    /**
     * Checks that the message of the exception holds every error, one per line.
     */
    @Test
    fun messageListsEveryError() {
        val exception = assertThrows(LangSourceException::class.java) { LangSources.parse("a = 5\nb = 6", FILE) }

        assertEquals(exception.errors.joinToString("\n"), exception.message)
        assertEquals(3, exception.message!!.lines().size)
    }

    /**
     * Parses a file that must fail.
     *
     * @param toml the content of the file
     * @return the errors of the parse
     */
    /**
     * Adds a valid prefixes table to the end of a file.
     *
     * @param toml the content of the file
     * @return the content with the prefixes table
     */
    private fun withPrefixes(toml: String): String = toml + "\n\n" + PREFIXES

    private fun errors(toml: String): List<String> = assertThrows(LangSourceException::class.java) { LangSources.parse(toml, FILE) }.errors

    companion object {

        private const val FILE = "lang.toml"

        private val PREFIXES = """
            [prefixes]
            prefix = "<gray>"
            success = "<green>"
            warning = "<red>"
        """.trimIndent()

        private val SPEC_EXAMPLE = """
            not_a_player = "Only players can use this command!"

            [prefixes]
            prefix = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<gray> "
            success = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> "
            warning = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<red> "

            [gym]
            doesnt_exist = "%facility% Gym does not exist!"

            [venue]
            no_data = "%facility_full_name% has no data for the difficulty %difficulty%."

            [time]
            day = { message = "%count% day", plural = "s" }
        """.trimIndent()
    }
}
