package app.fiberdeck.router

import java.net.SocketException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Login resilience on old firmware: fallback + stage diagnostics. */
class LoginFlowTest {

    private data class Recorded(
        val method: String,
        val path: String,
        val closeAfterResponse: Boolean,
        val body: String?,
        val cookieAtSend: String?,
    )

    private class FakeTransport(
        private val handler: (Recorded, FakeTransport) -> HttpResponse,
    ) : PanelTransport {
        val requests = mutableListOf<Recorded>()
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
            val recorded = Recorded(
                method, path, closeAfterResponse,
                body?.toString(Charsets.UTF_8), cookieHeader(),
            )
            requests += recorded
            return handler(recorded, this)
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
        <html><script src="/js/a.js"></script>
        <script src="/js/b.js"></script>
        <script src="/js/c.js"></script>
        <script src="/js/d.js"></script>
        <script>
        function Submit() {
            var token = getToken('/asp/GetRandCount.asp');
            Form.addParameter('PassWord', base64encode(getValue('PassWord')));
            Form.setAction('login.cgi');
        }
        </script></html>
    """.trimIndent()

    private fun client(transport: FakeTransport) = RouterClient(
        host = "192.168.100.1",
        username = "telecomadmin",
        password = "secret",
        http = transport,
        loginPacingMs = 0,
        retryDelayMs = 0,
    )

    @Test
    fun `login page timeout falls back to direct token and one submit`() {
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" || req.path == "/login.asp" ->
                    throw SocketTimeoutException("read timed out")
                req.path.contains("GetRandCount") -> response("tok123")
                req.path.contains("login.cgi") -> {
                    fake.setCookie("sid", "abc")
                    response("<html>index.asp</html>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        // Fallback still carries the pre-login cookie on the submit.
        assertTrue(submits.single().cookieAtSend!!.contains("body:Language:english"))
        // Page fetches used Connection: close; token+submit did not.
        assertTrue(
            transport.requests.filter { it.method == "GET" }
                .all { it.closeAfterResponse },
        )
        assertTrue(
            transport.requests.filter { it.method == "POST" }
                .none { it.closeAfterResponse },
        )
    }

    @Test
    fun `script failure is non-fatal and stops further script fetches`() {
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(loginPage)
                req.path == "/js/a.js" -> throw SocketException("Connection reset")
                req.path.contains("GetRandCount") -> response("tok123")
                req.path.contains("login.cgi") -> {
                    fake.setCookie("sid", "abc")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val scriptGets = transport.requests.filter { it.path.startsWith("/js/") }
        assertEquals(listOf("/js/a.js"), scriptGets.map { it.path })
    }

    @Test
    fun `token timeout retries once then succeeds`() {
        var tokenCalls = 0
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(loginPage)
                req.path.startsWith("/js/") -> response("// js")
                req.path.contains("GetRandCount") -> {
                    tokenCalls++
                    if (tokenCalls == 1) throw SocketTimeoutException("timed out")
                    response("tok123")
                }
                req.path.contains("login.cgi") -> {
                    fake.setCookie("sid", "abc")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(2, tokenCalls)
        assertEquals(
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
        // At most 3 scripts, sequentially, close-after-response.
        val scriptGets = transport.requests.filter { it.path.startsWith("/js/") }
        assertEquals(3, scriptGets.size)
        assertTrue(scriptGets.all { it.closeAfterResponse })
    }

    @Test
    fun `token failing twice names token stage and never submits`() {
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" || req.path == "/login.asp" ->
                    throw SocketTimeoutException("timed out")
                req.path.contains("GetRandCount") ->
                    throw SocketTimeoutException("timed out")
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected Unreachable")
        } catch (e: RouterException.Unreachable) {
            assertEquals("token", e.stage)
            assertEquals("timed out", e.kind)
        }
        assertEquals(
            0,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `submit reset names login submit stage with exactly one attempt`() {
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(loginPage)
                req.path.startsWith("/js/") -> response("// js")
                req.path.contains("GetRandCount") -> response("tok123")
                req.path.contains("login.cgi") ->
                    throw SocketException("Connection reset by peer")
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected Unreachable")
        } catch (e: RouterException.Unreachable) {
            assertEquals("login submit", e.stage)
            assertEquals("connection reset", e.kind)
        }
        assertEquals(
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `token 404 submits once without token field and succeeds`() {
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" || req.path == "/login.asp" ->
                    throw SocketTimeoutException("timed out")
                req.path.contains("GetRandCount") -> response("", 404)
                req.path.contains("login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc:Language:english:id=1")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        assertTrue(!submits.single().body!!.contains("X_HW_Token"))
        assertTrue(submits.single().body!!.contains("UserName=telecomadmin"))
    }

    @Test
    fun `old panel cookie rid login uses embedded nonce and one GET`() {
        val oldPage = """
            <html><input id="txt_Username"><input id="txt_Password">
            <script>
            function GetRandCnt() {return 'cbe1603a6d364f7d31acad86d8227dca'}
            function SubmitForm() {
                var Language = 'english';
                var cnt = GetRandCnt();
                var cookie2 = "Cookie=" + "rid=" + RndSecurityFormat("" + cnt)
                    + RndSecurityFormat(Username.value + cnt)
                    + RndSecurityFormat(RndSecurityFormat(hex_md5(Password.value)) + cnt)
                    + ":" + "Language:" + Language + ":" + "id=-1;path=/";
                document.cookie = cookie2;
                window.location.replace('/login.cgi');
            }
            </script></html>
        """.trimIndent()
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(oldPage)
                req.path.contains("login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc:Language:english:id=1")
                    response("<frameset></frameset>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        // No token endpoint probe at all on the old panel.
        assertEquals(
            0,
            transport.requests.count { it.path.contains("GetRandCount") },
        )
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        assertEquals("GET", submits.single().method)
        fun digest(algo: String, v: String) =
            java.security.MessageDigest.getInstance(algo)
                .digest(v.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val cnt = "cbe1603a6d364f7d31acad86d8227dca"
        val expectedRid = digest("SHA-256", cnt) +
            digest("SHA-256", "telecomadmin" + cnt) +
            digest(
                "SHA-256",
                digest("SHA-256", digest("MD5", "secret")) + cnt,
            )
        assertTrue(
            submits.single().cookieAtSend!!
                .contains("rid=$expectedRid:Language:english:id=-1"),
        )
    }

    @Test
    fun `page embedded token is used without token endpoint fetch`() {
        val page = """
            <html><input type="hidden" name="x.X_HW_Token" value="embeddedtok123">
            <script>
            Form.addParameter('PassWord', base64encode(getValue('PassWord')));
            Form.setAction('login.cgi');
            var t = '/asp/GetRandCount.asp';
            </script></html>
        """.trimIndent()
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(page)
                req.path.contains("login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(
            0,
            transport.requests.count { it.path.contains("GetRandCount") },
        )
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        assertTrue(submits.single().body!!.contains("embeddedtok123"))
    }

    @Test
    fun `page without token mechanism submits without token`() {
        val page = """
            <html><form action="login.cgi">
            <input name="UserName"><input name="PassWord">
            </form></html>
        """.trimIndent()
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(page)
                req.path.contains("login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(
            0,
            transport.requests.count { it.path.contains("GetRandCount") },
        )
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        assertTrue(!submits.single().body!!.contains("Token"))
    }

    @Test
    fun `failure kinds are plain and credential-free`() {
        assertEquals("timed out", failureKind(SocketTimeoutException()))
        assertEquals(
            "connection reset",
            failureKind(SocketException("Connection reset")),
        )
        assertEquals(
            "connection refused",
            failureKind(java.net.ConnectException()),
        )
    }
}
