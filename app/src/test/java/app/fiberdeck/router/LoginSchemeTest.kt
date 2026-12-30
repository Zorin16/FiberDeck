package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginSchemeTest {

    // Fixture shaped like the plain HG8245 login page: ProductName and
    // Var_DefaultLang vars, a base64encode helper, Submit() fetching the
    // token then posting the form.
    private val hg8245Page = """
        <html><head><title></title>
        <script language="JavaScript">
        var LoginTimes = 0;
        var ProductName = 'HG8245';
        var Var_DefaultLang = 'english';
        var base64EncodeChars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        function base64encode(str) { return str; }
        function Submit() {
            var token = getToken('/asp/GetRandCount.asp');
            var Form = new webSubmitForm();
            Form.addParameter('x.X_HW_Token', token);
            Form.addParameter('UserName', getValue('UserName'));
            Form.addParameter('PassWord', base64encode(getValue('PassWord')));
            Form.addParameter('Language', 'english');
            Form.setAction('login.cgi');
            Form.submit();
        }
        </script></head>
        <body><form id="loginForm">
        <input name="UserName"><input type="password" name="PassWord">
        </form></body></html>
    """.trimIndent()

    @Test
    fun `plain HG8245 page detects base64 and standard fields`() {
        val scheme = LoginSchemeDetector.detect(hg8245Page)
        assertEquals(PasswordTransform.BASE64, scheme.transform)
        assertEquals("UserName", scheme.userField)
        assertEquals("PassWord", scheme.passwordField)
        assertEquals("x.X_HW_Token", scheme.tokenField)
        assertEquals("english", scheme.language)
        assertEquals("/login.cgi", scheme.loginPath)
        assertEquals("/asp/GetRandCount.asp", scheme.tokenPath)
        assertTrue(scheme.preLoginCookie)
        assertEquals("body:Language:english:id=-1", scheme.preLoginCookieValue())
    }

    @Test
    fun `form body keeps base64 padding raw for old CGI parsers`() {
        val scheme = LoginSchemeDetector.detect(hg8245Page)
        // base64 of this password ends with '==' padding.
        val body = scheme.formBody("telecomadmin", "admintelecom1", "abc123")
        assertEquals(
            "UserName=telecomadmin&PassWord=YWRtaW50ZWxlY29tMQ==" +
                "&Language=english&x.X_HW_Token=abc123",
            body,
        )
        assertFalse(body.contains("%3D"))
    }

    @Test
    fun `md5 assignment is detected over helper presence`() {
        val page = hg8245Page.replace(
            "base64encode(getValue('PassWord'))",
            "md5(getValue('PassWord'))",
        )
        val scheme = LoginSchemeDetector.detect(page)
        assertEquals(PasswordTransform.MD5_HEX, scheme.transform)
        assertEquals(
            "21232f297a57a5a743894a0e4a801fc3",
            scheme.encodePassword("admin"),
        )
    }

    @Test
    fun `sha256 assignment in external script is detected`() {
        val page = """
            <script src="safelogin.js"></script>
            <form action="/login.cgi"><input name="UserName">
            <input type="password" name="PassWord"></form>
            <script>var u = '/asp/GetRandCount.asp';</script>
        """.trimIndent()
        val script = """
            function Submit() {
              Form.addParameter('PassWord', sha256(getValue('PassWord')));
            }
        """.trimIndent()
        assertEquals(
            listOf("/safelogin.js"),
            LoginSchemeDetector.scriptSources(page),
        )
        val scheme = LoginSchemeDetector.detect(page, listOf(script))
        assertEquals(PasswordTransform.SHA256_HEX, scheme.transform)
        assertEquals(
            "8c6976e5b5410415bde908bd4dee15dfb167a9c873fc4bb8a81f6f2ab448a918",
            scheme.encodePassword("admin"),
        )
    }

    @Test
    fun `plain assignment is detected`() {
        val page = hg8245Page.replace(
            "base64encode(getValue('PassWord'))",
            "getValue('PassWord')",
        )
        assertEquals(
            PasswordTransform.PLAIN,
            LoginSchemeDetector.detect(page).transform,
        )
    }

    @Test
    fun `unreadable page falls back to documented defaults`() {
        val scheme = LoginSchemeDetector.detect("<html>hello</html>")
        assertEquals(PasswordTransform.BASE64, scheme.transform)
        assertEquals("/login.cgi", scheme.loginPath)
        assertEquals("english", scheme.language)
        assertFalse(LoginSchemeDetector.looksLikeLoginPage("<html>hello</html>"))
        assertTrue(LoginSchemeDetector.looksLikeLoginPage(hg8245Page))
    }
}
