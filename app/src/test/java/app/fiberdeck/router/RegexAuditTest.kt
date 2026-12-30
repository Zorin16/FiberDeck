package app.fiberdeck.router

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.2.0: Android's ICU regex engine rejects escapes the JVM accepts
 * (macBlock died on `\{([^}]+)}`). Scan every Regex literal in the
 * main sources: each must compile and contain no Android-invalid
 * escape (`\{`, `\}`, `\$` outside a character class).
 */
class RegexAuditTest {

    private fun mainSourceDir(): File {
        val candidates = listOf(
            File("app/src/main/java"),
            File("src/main/java"),
            File("../app/src/main/java"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("main source dir not found from ${File(".").absolutePath}")
    }

    @Test
    fun everyRegexLiteralCompilesAndIsAndroidSafe() {
        val rawLiteral = Regex("""Regex\(\s*\"\"\"(.*?)\"\"\"""", RegexOption.DOT_MATCHES_ALL)
        var checked = 0
        mainSourceDir().walkTopDown()
            .filter { it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                rawLiteral.findAll(text).forEach { match ->
                    val pattern = match.groupValues[1]
                    // String templates make the literal non-static.
                    if (pattern.contains('$') && !pattern.contains("[$]")) {
                        return@forEach
                    }
                    checked++
                    assertFalse(
                        "${file.name}: Android-invalid escape in /$pattern/",
                        pattern.contains("\\{") || pattern.contains("\\}") ||
                            pattern.contains("\\$"),
                    )
                    // Must compile (JVM check; ICU-invalid escapes are
                    // caught by the assertion above).
                    Regex(pattern)
                }
            }
        assertTrue("expected many patterns, checked $checked", checked > 40)
    }

    @Test
    fun placeholderPatternMatchesBracedVars() {
        val recipe = SubmitRecipe(
            functionName = "Add",
            actionTemplate = "add.cgi?x={domain}&RequestFile={file}",
            parameters = emptyList(),
        )
        assertEquals(listOf("domain", "file"), recipe.placeholders)
    }

    @Test
    fun accountPage404IsNotSessionExpiry() {
        assertFalse(
            RouterClient.isExpiryShape("/html/management/account.asp", 404, 47),
        )
        assertFalse(
            RouterClient.isExpiryShape("/html/management/account.asp", 404, 53),
        )
        // Confirmed status page 404/47 still means dead session.
        assertTrue(
            RouterClient.isExpiryShape("/html/status/waninfo.asp", 404, 47),
        )
        // Guessed path 404/47 stays "not present".
        assertFalse(
            RouterClient.isExpiryShape("/html/guess.asp", 404, 47),
        )
    }

    @Test
    fun dnsParsesAllMainDnssShapes() {
        val shapes = listOf(
            "var MainDnss = new Array('1.1.1.1','8.8.8.8');",
            "var MainDnss = ['1.1.1.1', '8.8.8.8'];",
            "var MainDnss = '1.1.1.1,8.8.8.8';",
            "MainDnss[0] = '1.1.1.1'; MainDnss[1] = '8.8.8.8';",
            "var DnsServerList = new Array(\"1.1.1.1\",\"8.8.8.8\");",
        )
        for (shape in shapes) {
            val dns = Parsers.dnsServersFromVars(
                Parsers.varAssignments(shape), shape,
            )
            assertEquals(shape, listOf("1.1.1.1", "8.8.8.8"), dns)
        }
    }

    @Test
    fun menuHarvestFindsBareAndQuotedPaths() {
        val menu = """
            var menu = [html/wlan/wlanbasic.asp, 'html/security/parentalcontrol.asp',
              "../dhcp/dhcpstatic.asp", "html/management/reset.asp"];
        """.trimIndent()
        val paths = Parsers.harvestAspPaths(menu, "/js/asp/getMenuArray.asp")
        assertTrue(paths.any { it.endsWith("wlanbasic.asp") })
        assertTrue(paths.any { it.endsWith("parentalcontrol.asp") })
        assertTrue(paths.any { it.endsWith("dhcpstatic.asp") })
        assertTrue(paths.any { it.endsWith("reset.asp") })
    }
}
