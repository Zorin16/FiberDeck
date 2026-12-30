package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** v2.0.0: login must verify on a real status page (404/47 = unauth). */
class SessionVerifyTest {

    private class FakeTransport(
        private val handler: (String, String?, FakeTransport) -> HttpResponse,
    ) : PanelTransport {
        val paths = mutableListOf<String>()
        val cookiesAtSend = mutableListOf<String?>()
        private val cookies = LinkedHashMap<String, String>()

        override fun request(
            method: String,
            path: String,
            headers: Map<String, String>,
            body: ByteArray?,
            retryOnStaleConnection: Boolean,
            closeAfterResponse: Boolean,
            readTimeoutMs: Int?,
        ): HttpResponse {
            paths += path
            cookiesAtSend += cookieHeader()
            return handler(path, cookieHeader(), this)
        }

        override fun cookieHeader(): String? =
            cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
                .takeIf { it.isNotEmpty() }

        override fun setCookie(name: String, value: String) {
            cookies[name] = value
        }

        override fun clearCookies() = cookies.clear()
        override fun close() {}
    }

    private fun response(body: String, code: Int = 200) = HttpResponse(
        code, emptyMap(), body.toByteArray(Charsets.UTF_8),
    )

    private val loginPage = """
        <html><script>
        function Submit() {
            var token = getToken('/asp/GetRandCount.asp');
            Form.addParameter('PassWord', base64encode(getValue('PassWord')));
            Form.setAction('login.cgi');
        }
        </script></html>
    """.trimIndent()

    private val notFound47 = "x".repeat(47)
    private val deviceInfo =
        "<script>var a = new stDeviceInfo('d','s','h','sw','HG8245');" +
            "var b = new ONTInfo('d','1','ONLINE');</script>"

    private fun client(t: FakeTransport) = RouterClient(
        host = "192.168.100.1",
        username = "telecomadmin",
        password = "secret",
        http = t,
        loginPacingMs = 0,
        retryDelayMs = 0,
        requestPacingMs = 0,
    )

    @Test
    fun `404-47 on deviceinfo fails with exactly one attempt`() {
        var logins = 0
        val t = FakeTransport { path, _, fake ->
            when {
                path == "/" -> response(loginPage)
                path.contains("GetRandCount") -> response("tok123")
                path.contains("login.cgi") -> {
                    logins++
                    fake.setCookie("Cookie", "tid=abc:Language:english:id=-1")
                    response("<frameset><frame src=\"/index.asp\"></frameset>")
                }
                path == "/html/status/deviceinfo.asp" ->
                    response(notFound47, 404)
                else -> response("", 404)
            }
        }
        val c = client(t)
        try {
            c.loginLocked()
            fail("expected BadCredentials")
        } catch (_: RouterException.BadCredentials) {
        }
        assertFalse(c.loggedIn)
        assertEquals(1, logins)
        // Session cookie persisted on the verify fetch.
        val verifyIdx = t.paths.lastIndexOf("/html/status/deviceinfo.asp")
        assertTrue(t.cookiesAtSend[verifyIdx]!!.contains("tid="))
        // Request log carries cookie names, never values.
        assertTrue(c.requestLog.any { it.contains("deviceinfo") })
        assertFalse(c.requestLog.any { it.contains("tid=abc") })
        assertTrue(c.fullDiagnostics().contains("session transitions"))
    }

    @Test
    fun `persistent 404-47 fails login honestly with one attempt`() {
        var logins = 0
        val t = FakeTransport { path, _, fake ->
            when {
                path == "/" -> response(loginPage)
                path.contains("GetRandCount") -> response("tok123")
                path.contains("login.cgi") -> {
                    logins++
                    fake.setCookie("Cookie", "tid=abc")
                    response("<frameset></frameset>")
                }
                path.startsWith("/html/status/") -> response(notFound47, 404)
                else -> response("", 404)
            }
        }
        val c = client(t)
        try {
            c.loginLocked()
            fail("expected BadCredentials")
        } catch (_: RouterException.BadCredentials) {
            // expected
        }
        assertFalse(c.loggedIn)
        assertEquals(1, logins)
    }

    @Test
    fun `verified first login sends exactly one credential attempt`() {
        var logins = 0
        val t = FakeTransport { path, _, fake ->
            when {
                path == "/" -> response(loginPage)
                path.contains("GetRandCount") -> response("tok123")
                path.contains("login.cgi") -> {
                    logins++
                    fake.setCookie("Cookie", "tid=abc")
                    response("<frameset></frameset>")
                }
                path == "/html/status/deviceinfo.asp" -> response(deviceInfo)
                else -> response("", 404)
            }
        }
        val c = client(t)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(1, logins)
    }
}
