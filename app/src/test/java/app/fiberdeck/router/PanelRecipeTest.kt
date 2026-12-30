package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelRecipeTest {

    private val macFilterPage = """
        <html><head><title>MAC Filter</title></head><body>
        <input type="hidden" id="onttoken" value="tok123">
        <select id="MacFilterMode" name="MacFilterMode">
          <option value="0" selected>Blacklist</option>
          <option value="1">Whitelist</option>
        </select>
        <input type="checkbox" id="MacFilterEnable" value="1">
        <select id="SsidIndex"><option value="1" selected>SSID1</option></select>
        <input type="text" id="MacAddr" value="">
        <script>
        function stMacFilter(domain,MACAddress){this.domain=domain;this.MACAddress=MACAddress;}
        var macList = new stMacFilter("InternetGatewayDevice.X_HW_Security.MacFilter.1","AA:BB:CC:DD:EE:FF");
        function AddMacFilter() {
            var Form = new webSubmitForm();
            Form.setAction('add.cgi?x=InternetGatewayDevice.X_HW_Security.MacFilter'
                + '&RequestFile=html/security/macfilter.asp');
            Form.addParameter('x.MACAddress', getValue('MacAddr'));
            Form.addParameter('x.SsidIndex', getValue('SsidIndex'));
            Form.addParameter('x.X_HW_Token', getValue('onttoken'));
            Form.submit();
        }
        function ApplyMacFilter() {
            var Form = new webSubmitForm();
            Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_Security'
                + '&RequestFile=html/security/macfilter.asp');
            Form.addParameter('x.MacFilterEnable', getCheckVal('MacFilterEnable'));
            Form.addParameter('x.MacFilterMode', getValue('MacFilterMode'));
            Form.addParameter('x.X_HW_Token', getValue('onttoken'));
            Form.submit();
        }
        function DeleteMacFilter(domain) {
            var Form = new webSubmitForm();
            Form.setAction('del.cgi?x=' + domain
                + '&RequestFile=html/security/macfilter.asp');
            Form.addParameter('x.X_HW_Token', getValue('onttoken'));
            Form.submit();
        }
        </script></body></html>
    """.trimIndent()

    @Test
    fun `mac filter recipes parsed with fields and controls`() {
        val recipes = PanelRecipe.parseSubmitRecipes(macFilterPage)
        val add = PanelRecipe.recipeFor(recipes, CgiKind.ADD, "MacFilter")
        assertTrue(add!!.proven)
        assertEquals(
            "InternetGatewayDevice.X_HW_Security.MacFilter",
            add.xPathTemplate,
        )
        assertTrue(add.hasField("MACAddress"))
        assertEquals(
            "MacAddr",
            add.parameters.first { it.field == "MACAddress" }.controlId,
        )
        val set = PanelRecipe.recipeFor(recipes, CgiKind.SET, "Enable", "Mode")
        assertTrue(set!!.proven)
        assertTrue(set.hasField("MacFilterEnable"))
        assertTrue(set.hasField("MacFilterMode"))

        val controls = PanelRecipe.parseControls(macFilterPage)
        val mode = PanelRecipe.controlFor(controls, "MacFilterMode")
        assertEquals("Blacklist", mode!!.selectedLabel)
        assertEquals("0", mode.currentValue)
        val enable = PanelRecipe.controlFor(controls, "MacFilterEnable")
        assertEquals(false, enable!!.checked)
        assertEquals("0", enable.currentValue)
    }

    @Test
    fun `delete recipe resolves domain placeholder only when known`() {
        val recipes = PanelRecipe.parseSubmitRecipes(macFilterPage)
        val del = PanelRecipe.recipeFor(recipes, CgiKind.DEL, "MacFilter")
        assertEquals(listOf("domain"), del!!.placeholders)
        assertNull(del.resolveAction(emptyMap()))
        val resolved = del.resolveAction(
            mapOf("domain" to "InternetGatewayDevice.X_HW_Security.MacFilter.1"),
        )
        assertTrue(resolved!!.startsWith("del.cgi?x=InternetGatewayDevice"))
        assertTrue(resolved.contains("RequestFile=html/security/macfilter.asp"))
    }

    @Test
    fun `ambiguous page yields no proven recipe`() {
        val html = """
            <html><body><script>
            function DoSomething() { alert('hi'); }
            </script></body></html>
        """.trimIndent()
        val recipes = PanelRecipe.parseSubmitRecipes(html)
        assertNull(PanelRecipe.recipeFor(recipes, CgiKind.ADD, "MacFilter"))
        assertNull(PanelRecipe.recipeFor(recipes, CgiKind.SET, "Enable"))
    }

    @Test
    fun `recipe summary is redacted`() {
        val page = PanelWrite.parsePage(
            "/html/security/macfilter.asp",
            macFilterPage,
        )
        val summary = PanelRecipe.summaryLines("macfilter", page)
            .joinToString("\n")
        assertTrue(summary.contains("AddMacFilter"))
        assertTrue(summary.contains("x.MACAddress"))
        assertFalse(summary.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(summary.contains("tok123"))
    }

    @Test
    fun `ip filter config recipe with right and policy`() {
        val html = """
            <html><body>
            <input type="hidden" id="onttoken" value="tok">
            <select id="IpFilterInPolicy">
              <option value="0">Whitelist</option>
              <option value="1" selected>Blacklist</option>
            </select>
            <script>
            function ApplyIpFilter() {
                var Form = new webSubmitForm();
                Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_Security'
                    + '&RequestFile=html/security/ipincoming.asp');
                Form.addParameter('x.IpFilterInRight', getCheckVal('IpFilterInRight'));
                Form.addParameter('x.IpFilterInPolicy', getValue('IpFilterInPolicy'));
                Form.addParameter('x.X_HW_Token', getValue('onttoken'));
                Form.submit();
            }
            </script></body></html>
        """.trimIndent()
        val recipes = PanelRecipe.parseSubmitRecipes(html)
        val set = PanelRecipe.recipeFor(recipes, CgiKind.SET, "IpFilterInRight")
        assertTrue(set!!.proven)
        assertTrue(set.hasField("IpFilterInPolicy"))
        val page = PanelWrite.parsePage("/html/security/ipincoming.asp", html)
        assertEquals("1", blacklistValueForTest(page))
    }

    private fun blacklistValueForTest(page: PanelPage): String? =
        page.selectOptions["blacklist"]
}
