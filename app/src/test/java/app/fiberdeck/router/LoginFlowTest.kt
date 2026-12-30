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
        requestPacingMs = 0,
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
    fun `script failure is non-fatal and later scripts still load`() {
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(loginPage)
                req.path == "/js/a.js" -> throw SocketException("Connection reset")
                req.path.startsWith("/js/") -> response("// js")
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
        // v1.0.4: one failed script no longer hides the rest — the rid
        // construction may live in any of them.
        assertEquals(
            listOf("/js/a.js", "/js/b.js", "/js/c.js", "/js/d.js"),
            scriptGets.map { it.path },
        )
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
        // Scripts sequentially, close-after-response (cap is 8 since v1.0.4).
        val scriptGets = transport.requests.filter { it.path.startsWith("/js/") }
        assertEquals(4, scriptGets.size)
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

    // Fixture matching the user's actual plain HG8245 diagnostics
    // (v1.0.4, 2026-12-30): inline JS in / with GetRandCnt,
    // txt_Username/txt_Password, hex_md5, base64encode, login.cgi;
    // external /js/md5.js + jquery; NO rid/RndSecurityFormat markers.
    private val embeddedTokenPage = """
        <html><head>
        <script src="/js/md5.js"></script>
        <script src="/js/lib/jquery.min.js"></script>
        <script>
        function GetRandCnt() {return 'a1b2c3d4e5f60708'}
        function base64encode(str) { return str; }
        function SubmitForm() {
            var Username = document.getElementById('txt_Username');
            var Password = document.getElementById('txt_Password');
            var Language = 'english';
            var cnt = GetRandCnt();
            var Form = new webSubmitForm();
            Form.addParameter('UserName', Username.value);
            Form.addParameter('PassWord', base64encode(Password.value));
            Form.addParameter('Language', Language);
            Form.addParameter('x.X_HW_Token', cnt);
            Form.setAction('login.cgi?RequestFile=html/index.asp');
            Form.submit();
            return true;
        }
        </script></head>
        <body><input id="txt_Username">
        <input id="txt_Password" type="password"></body></html>
    """.trimIndent()

    @Test
    fun `embedded GetRandCnt token form submits exact body once`() {
        val scheme = LoginSchemeDetector.detect(
            embeddedTokenPage,
            listOf("function hex_md5(s){return s;}", "// jquery"),
        )
        assertEquals(LoginMode.EMBEDDED_TOKEN_FORM, scheme.mode)
        assertEquals(PasswordTransform.BASE64, scheme.transform)
        assertEquals("x.X_HW_Token", scheme.tokenField)
        assertEquals("a1b2c3d4e5f60708", scheme.embeddedToken)
        assertEquals(
            "/login.cgi?RequestFile=html/index.asp", scheme.submitPath(),
        )
        assertEquals(listOf("RequestFile"), scheme.loginQueryKeys())

        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(embeddedTokenPage)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path == "/js/lib/jquery.min.js" -> response("// jquery")
                req.path.startsWith("/login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc:Language:english:id=1")
                    response("<html>index.asp</html>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        // No token endpoint probe: it 404s on this firmware.
        assertEquals(
            0,
            transport.requests.count { it.path.contains("GetRandCount") },
        )
        val submits = transport.requests.filter { it.path.startsWith("/login.cgi") }
        assertEquals(1, submits.size)
        assertEquals("POST", submits.single().method)
        assertEquals(
            "/login.cgi?RequestFile=html/index.asp", submits.single().path,
        )
        // password "secret" -> base64 c2VjcmV0, nonce as token field.
        assertEquals(
            "UserName=telecomadmin&PassWord=c2VjcmV0&Language=english" +
                "&x.X_HW_Token=a1b2c3d4e5f60708",
            submits.single().body,
        )
    }

    @Test
    fun `embedded variant without addParameter token still uses nonce`() {
        val page = embeddedTokenPage.replace(
            "Form.addParameter('x.X_HW_Token', cnt);", "",
        )
        val scheme = LoginSchemeDetector.detect(page)
        assertEquals(LoginMode.EMBEDDED_TOKEN_FORM, scheme.mode)
        assertEquals("x.X_HW_Token", scheme.tokenField)
        assertEquals("a1b2c3d4e5f60708", scheme.embeddedToken)
    }

    @Test
    fun `nonce parse variants and transform order`() {
        val assigned = embeddedTokenPage.replace(
            "function GetRandCnt() {return 'a1b2c3d4e5f60708'}",
            "var GetRandCnt = function() { return (\"ffee001122334455\"); };",
        )
        assertEquals(
            "ffee001122334455",
            LoginSchemeDetector.detect(assigned).embeddedNonce,
        )
        val base64Md5 = embeddedTokenPage.replace(
            "base64encode(Password.value)",
            "base64encode(hex_md5(Password.value))",
        )
        val scheme = LoginSchemeDetector.detect(base64Md5)
        assertEquals(PasswordTransform.BASE64_OF_MD5_HEX, scheme.transform)
        // base64 of md5hex("admin") = base64("21232f297a57a5a743894a0e4a801fc3")
        assertEquals(
            "MjEyMzJmMjk3YTU3YTVhNzQzODk0YTBlNGE4MDFmYzM=",
            scheme.encodePassword("admin"),
        )
        val md5Base64 = embeddedTokenPage.replace(
            "base64encode(Password.value)",
            "hex_md5(base64encode(Password.value))",
        )
        assertEquals(
            PasswordTransform.MD5_HEX_OF_BASE64,
            LoginSchemeDetector.detect(md5Base64).transform,
        )
    }

    @Test
    fun `embedded token rejection diagnostics show scheme without values`() {
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(embeddedTokenPage)
                req.path.startsWith("/js/") -> response("// js")
                req.path.startsWith("/login.cgi") -> response(
                    "<html><head><title>Login</title></head>" +
                        "<input id=\"txt_Password\"></html>",
                )
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected BadCredentials")
        } catch (e: RouterException.BadCredentials) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("chosen mode: EMBEDDED_TOKEN_FORM"))
            assertTrue(diag.contains("GetRandCnt nonce found"))
            assertTrue(diag.contains("token field x.X_HW_Token"))
            assertTrue(diag.contains("password transform BASE64"))
            assertTrue(diag.contains("form action /login.cgi"))
            assertTrue(diag.contains("query keys RequestFile"))
            assertTrue(diag.contains("shape: login form again"))
            assertTrue(diag.contains("title: Login"))
            // Redaction: no username, password, nonce, query value.
            assertTrue(!diag.contains("telecomadmin"))
            assertTrue(!diag.contains("secret"))
            assertTrue(!diag.contains("a1b2c3d4e5f60708"))
            assertTrue(!diag.contains("html/index.asp"))
        }
        assertEquals(
            1,
            transport.requests.count { it.path.startsWith("/login.cgi") },
        )
    }

    @Test
    fun `nonce return variable concat and assignment variants`() {
        val returnVar = embeddedTokenPage.replace(
            "function GetRandCnt() {return 'a1b2c3d4e5f60708'}",
            "function GetRandCnt() { var RandCnt = '0011223344556677';" +
                " return RandCnt; }",
        )
        assertEquals(
            "0011223344556677",
            LoginSchemeDetector.detect(returnVar).embeddedNonce,
        )
        assertEquals(
            LoginMode.EMBEDDED_TOKEN_FORM,
            LoginSchemeDetector.detect(returnVar).mode,
        )
        val concat = embeddedTokenPage.replace(
            "function GetRandCnt() {return 'a1b2c3d4e5f60708'}",
            "function GetRandCnt() { return 'aabb' + \"ccdd\" + '11223344'; }",
        )
        assertEquals(
            "aabbccdd11223344",
            LoginSchemeDetector.detect(concat).embeddedNonce,
        )
        val outerAssign = embeddedTokenPage.replace(
            "function GetRandCnt() {return 'a1b2c3d4e5f60708'}",
            "var myNonceValue = 'deadbeef00112233';" +
                " function GetRandCnt() { return myNonceValue; }",
        )
        assertEquals(
            "deadbeef00112233",
            LoginSchemeDetector.detect(outerAssign).embeddedNonce,
        )
        val windowAssign = embeddedTokenPage.replace(
            "function GetRandCnt() {return 'a1b2c3d4e5f60708'}",
            "window.GetRandCnt = function() { return 'cafe001122334455'; };",
        )
        assertEquals(
            "cafe001122334455",
            LoginSchemeDetector.detect(windowAssign).embeddedNonce,
        )
        // Shape diagnostics: kind + length, never the value.
        val shape = LoginSchemeDetector.getRandCntShape(returnVar)
        assertTrue(shape.contains("return variable RandCnt"))
        assertTrue(shape.contains("len 16"))
        assertTrue(!shape.contains("0011223344556677"))
    }

    @Test
    fun `nonce salted password transform detected from expression`() {
        val salted = embeddedTokenPage.replace(
            "base64encode(Password.value)",
            "base64encode(hex_md5(Password.value) + cnt)",
        )
        val scheme = LoginSchemeDetector.detect(salted)
        assertEquals(PasswordTransform.BASE64_MD5_NONCE, scheme.transform)
        assertEquals(LoginMode.EMBEDDED_TOKEN_FORM, scheme.mode)
        // Token field must not be misread as the PassWord parameter.
        assertEquals("x.X_HW_Token", scheme.tokenField)
        val body = scheme.formBody("telecomadmin", "secret", scheme.embeddedToken)
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest("secret".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val expected = java.util.Base64.getEncoder().encodeToString(
            (md5 + "a1b2c3d4e5f60708").toByteArray(Charsets.UTF_8),
        )
        assertTrue(body.contains("PassWord=$expected"))
    }

    @Test
    fun `waiting interstitial refresh to index is success`() {
        val waiting = "<html><head><title>Waiting...</title>" +
            "<meta http-equiv=\"refresh\" content=\"1; url=/index.asp\">" +
            "</head><body>Please wait</body></html>"
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(embeddedTokenPage)
                req.path.startsWith("/js/") -> response("// js")
                req.path.startsWith("/login.cgi") -> response(waiting)
                req.path == "/index.asp" -> {
                    fake.setCookie("Cookie", "sid=abc:Language:english:id=1")
                    response("<frameset></frameset>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(
            1,
            transport.requests.count { it.path.startsWith("/login.cgi") },
        )
        assertEquals(
            1,
            transport.requests.count { it.path == "/index.asp" },
        )
    }

    @Test
    fun `waiting interstitial back to login form is rejection`() {
        val waiting = "<html><head><title>Waiting...</title>" +
            "<script>window.location.replace('/');</script>" +
            "</head><body>Please wait</body></html>"
        var rootFetches = 0
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> {
                    rootFetches++
                    response(embeddedTokenPage)
                }
                req.path.startsWith("/js/") -> response("// js")
                req.path.startsWith("/login.cgi") -> response(waiting)
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected BadCredentials")
        } catch (e: RouterException.BadCredentials) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("title: Waiting..."))
            assertTrue(diag.contains("waiting follow 1: GET /"))
            assertTrue(diag.contains("scripts seen:"))
            assertTrue(diag.contains("/js/lib/jquery.min.js"))
            assertTrue(diag.contains("library bundle"))
            assertTrue(diag.contains("inline functions:"))
            assertTrue(diag.contains("SubmitForm"))
            assertTrue(diag.contains("addParameter fields:"))
            assertTrue(diag.contains("GetRandCnt definition: return literal"))
            assertTrue(!diag.contains("a1b2c3d4e5f60708"))
            assertTrue(!diag.contains("secret"))
        }
        // Exactly one credential attempt; waiting follow is a GET.
        assertEquals(
            1,
            transport.requests.count { it.path.startsWith("/login.cgi") },
        )
        assertEquals(2, rootFetches)
    }

    // v1.0.6 diagnostics fixture: GetRandCnt returns a 4-digit
    // NUMBER, no addParameter — SubmitForm builds the submit via
    // stModifyUserInfo + hidden-field assignments.
    private val numericNoncePage = """
        <html><head>
        <script src="/js/md5.js"></script>
        <script src="/js/lib/jquery.min.js"></script>
        <script>
        function GetRandCnt() { return 1234; }
        function base64encode(str) { return str; }
        function stModifyUserInfo(UserName, PassWord, Language, Token) {
            this.UserName = UserName;
            this.PassWord = PassWord;
            this.Language = Language;
            this.x.X_HW_Token = Token;
        }
        function SubmitForm() {
            var Username = document.getElementById('txt_Username');
            var Password = document.getElementById('txt_Password');
            var cnt = GetRandCnt();
            var pwd = base64encode(Password.value);
            var info = new stModifyUserInfo(Username.value, pwd, 'english', cnt);
            document.getElementById('UserName').value = info.UserName;
            document.getElementById('PassWord').value = info.PassWord;
            document.getElementById('Language').value = info.Language;
            document.getElementById('x.X_HW_Token').value = cnt;
            document.forms[0].action = 'login.cgi?RequestFile=html/index.asp';
            document.forms[0].submit();
            return true;
        }
        </script></head>
        <body><form method="post">
        <input id="txt_Username"><input id="txt_Password" type="password">
        <input type="hidden" id="UserName"><input type="hidden" id="PassWord">
        <input type="hidden" id="Language">
        <input type="hidden" id="x.X_HW_Token">
        </form></body></html>
    """.trimIndent()

    @Test
    fun `numeric GetRandCnt nonce submits exact body once`() {
        val scheme = LoginSchemeDetector.detect(numericNoncePage)
        assertEquals(LoginMode.EMBEDDED_TOKEN_FORM, scheme.mode)
        // 4-digit numeric nonce accepted verbatim (v1.0.6 rejected
        // it with a length>=8 guard and sent no attempt).
        assertEquals("1234", scheme.embeddedNonce)
        assertEquals("1234", scheme.embeddedToken)
        assertEquals("return number len 4", scheme.getRandCntShape)
        assertEquals(PasswordTransform.BASE64, scheme.transform)
        assertEquals("x.X_HW_Token", scheme.tokenField)
        assertTrue(scheme.submitFieldNames.contains("UserName"))
        assertTrue(scheme.submitFieldNames.contains("PassWord"))
        assertTrue(scheme.submitFieldNames.contains("x.X_HW_Token"))

        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(numericNoncePage)
                req.path.startsWith("/js/") -> response("// js")
                req.path.startsWith("/login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc:Language:english:id=1")
                    response("<html>index.asp</html>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter { it.path.startsWith("/login.cgi") }
        assertEquals(1, submits.size)
        assertEquals(
            "UserName=telecomadmin&PassWord=c2VjcmV0" +
                "&Language=english&x.X_HW_Token=1234",
            submits.single().body,
        )
    }

    @Test
    fun `numeric nonce rejection diagnostics redact nonce value`() {
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(numericNoncePage)
                req.path.startsWith("/js/") -> response("// js")
                req.path.startsWith("/login.cgi") -> response(
                    "<html><head><title>Login</title></head>" +
                        "<input id=\"txt_Password\"></html>",
                )
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected BadCredentials")
        } catch (e: RouterException.BadCredentials) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("chosen mode: EMBEDDED_TOKEN_FORM"))
            assertTrue(diag.contains("GetRandCnt nonce found (return number len 4)"))
            assertTrue(diag.contains("token field x.X_HW_Token"))
            assertTrue(diag.contains("fields "))
            assertTrue(diag.contains("UserName"))
            assertTrue(diag.contains("submit assignment fields:"))
            // Redaction: nonce value, username, password absent.
            assertTrue(!diag.contains("telecomadmin"))
            assertTrue(!diag.contains("secret"))
        }
        assertEquals(
            1,
            transport.requests.count { it.path.startsWith("/login.cgi") },
        )
    }

    @Test
    fun `unreadable GetRandCnt sends no credential attempt`() {
        val page = embeddedTokenPage.replace(
            "function GetRandCnt() {return 'a1b2c3d4e5f60708'}",
            "function GetRandCnt() { return computeNonceFromServer(); }",
        )
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(page)
                req.path.startsWith("/js/") -> response("// js")
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected SchemeNotUnderstood")
        } catch (e: RouterException.SchemeNotUnderstood) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("GetRandCnt nonce not found"))
            assertTrue(diag.contains("return expression unresolved"))
            assertTrue(diag.contains("no credential attempt sent"))
            assertTrue(!diag.contains("secret"))
        }
        assertEquals(
            0,
            transport.requests.count { it.path.startsWith("/login.cgi") },
        )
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

    @Test
    fun `frameset stub leads to real login page with external rid script`() {
        val stub = """
            <html><head><title>HG8245</title></head>
            <frameset><frame src="html/login.asp"></frameset></html>
        """.trimIndent()
        val realPage = """
            <html><head><title>Login</title></head>
            <input id="txt_Username"><input id="txt_Password" type="password">
            <script src="../js/login.js"></script>
            <script>function GetRandCnt() { return 'aabbccdd11223344' }</script>
            </html>
        """.trimIndent()
        val ridScript = """
            function SubmitForm() {
                var cnt = GetRandCnt();
                document.cookie = "Cookie=rid=" + RndSecurityFormat(cnt)
                    + RndSecurityFormat(Username.value + cnt)
                    + ":Language:english:id=-1;path=/";
                window.location.replace('/login.cgi');
            }
        """.trimIndent()
        val transport = FakeTransport { req, fake ->
            when (req.path) {
                "/" -> response(stub)
                "/html/login.asp" -> response(realPage)
                "/js/login.js" -> response(ridScript)
                "/login.cgi" -> {
                    fake.setCookie("Cookie", "sid=abc:Language:english:id=1")
                    response("<frameset></frameset>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
        assertEquals(
            0,
            transport.requests.count { it.path.contains("GetRandCount") },
        )
    }

    @Test
    fun `nonce in fifth script still triggers cookie rid mode`() {
        val page = """
            <html><input id="txt_Username"><input id="txt_Password">
            <script src="/js/1.js"></script><script src="/js/2.js"></script>
            <script src="/js/3.js"></script><script src="/js/4.js"></script>
            <script src="/js/5.js"></script>
            <script>document.cookie = "Cookie=rid=" + RndSecurityFormat(cnt);</script>
            </html>
        """.trimIndent()
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(page)
                req.path == "/js/5.js" ->
                    response("function GetRandCnt(){return 'deadbeefcafebabe'}")
                req.path.startsWith("/js/") -> response("// plain")
                req.path.contains("login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc")
                    response("<frameset></frameset>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        assertEquals("GET", submits.single().method)
        assertTrue(submits.single().cookieAtSend!!.contains("rid="))
    }

    @Test
    fun `marker variants nonce assignment plus rid without RndSecurityFormat`() {
        val page = """
            <html><input id="txt_Username"><input id="txt_Password">
            <script>
            var RandCnt = '0123456789abcdef';
            function go() {
                document.cookie = "Cookie=rid=" + sha256(RandCnt)
                    + ":Language:english:id=-1";
                location.href = '/login.cgi';
            }
            </script></html>
        """.trimIndent()
        val scheme = LoginSchemeDetector.detect(page)
        assertEquals(LoginMode.COOKIE_RID, scheme.mode)
        assertEquals("0123456789abcdef", scheme.embeddedNonce)
    }

    @Test
    fun `meta refresh and redirect location are followed`() {
        val stub = """
            <html><head><meta http-equiv="refresh" content="0; url=/login.asp"></head></html>
        """.trimIndent()
        assertEquals(
            listOf("/login.asp"),
            LoginSchemeDetector.embeddedLinks(stub, "/"),
        )
        val transport = FakeTransport { req, fake ->
            when (req.path) {
                "/" -> HttpResponse(
                    302, mapOf("Location" to listOf("/login.asp")),
                    ByteArray(0),
                )
                "/login.asp" -> response(
                    "<html><form action='login.cgi'>" +
                        "<input name='UserName'><input name='PassWord'></form></html>",
                )
                "/login.cgi" -> {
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
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `rejected login diagnostics are decisive and redacted`() {
        val page = """
            <html><head><title>HG8245 Login</title></head>
            <input id="txt_Username"><input id="txt_Password">
            <script src="/js/login.js"></script>
            <script>function GetRandCnt() { return 'supersecretnonce99' }</script>
            </html>
        """.trimIndent()
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(page)
                req.path == "/js/login.js" -> response(
                    "document.cookie='Cookie=rid='+RndSecurityFormat(cnt);",
                )
                req.path.contains("login.cgi") -> response(page) // rejected
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected BadCredentials")
        } catch (e: RouterException.BadCredentials) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("fetch / -> HTTP 200"))
            assertTrue(diag.contains("page title: HG8245 Login"))
            assertTrue(diag.contains("GetRandCnt"))
            assertTrue(diag.contains("chosen mode: COOKIE_RID"))
            assertTrue(diag.contains("submit GET /login.cgi"))
            // Redaction: no username, password, nonce, or hashes.
            assertTrue(!diag.contains("telecomadmin"))
            assertTrue(!diag.contains("secret"))
            assertTrue(!diag.contains("supersecretnonce99"))
            assertTrue(!Regex("[0-9a-f]{32,}").containsMatchIn(diag))
        }
        assertEquals(
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    // v1.0.8: fixture matching v1.0.7 diagnostics exactly — only
    // DivErrPage parsed. Recipe ambiguous => ZERO credential submits.
    @Test
    fun `ambiguous embedded recipe sends no credential attempt`() {
        val page = """
            <html><head><script src="/js/md5.js"></script>
            <script src="/js/lib/jquery.min.js"></script>
            <script>
            function GetRandCnt() {return 1234}
            function stModifyUserInfo(a,b) { this.X = a; }
            function SetDivValue(id,v) {}
            function SubmitForm() {
                SetDivValue('DivErrPage', '');
                return true;
            }
            function LoadFrame() {}
            var x = 'txt_Username txt_Password hex_md5 base64encode login.cgi';
            </script></head>
            <body><input id="txt_Username">
            <input id="txt_Password" type="password"></body></html>
        """.trimIndent()
        val transport = FakeTransport { req, _ ->
            when (req.path) {
                "/" -> response(page)
                "/js/md5.js" -> response("function hex_md5(s){return s;}")
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected SchemeNotUnderstood")
        } catch (e: RouterException.SchemeNotUnderstood) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("recipe ambiguous"))
            assertTrue(diag.contains("no credential attempt sent"))
            assertTrue(diag.contains("form inputs: txt_Username, txt_Password"))
            assertTrue(diag.contains("stModifyUserInfo: params(a,b)"))
            assertTrue(!diag.contains("secret"))
        }
        assertEquals(
            0,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `jquery ajax object recipe submits exact body once`() {
        val page = """
            <html><script src="/js/md5.js"></script>
            <script>
            function GetRandCnt() {return 9876}
            function SubmitForm() {
                var cnt = GetRandCnt();
                $.ajax({
                    url: 'login.cgi',
                    type: 'POST',
                    data: {
                        UserName: document.getElementById('txt_Username').value,
                        PassWord: base64encode(hex_md5(document.getElementById('txt_Password').value)),
                        Language: 'english',
                        'x.X_HW_Token': cnt
                    }
                });
            }
            var y = 'txt_Username txt_Password login.cgi';
            </script>
            <body><input id="txt_Username">
            <input id="txt_Password" type="password"></body></html>
        """.trimIndent()
        val scheme = LoginSchemeDetector.detect(page)
        assertEquals(LoginMode.EMBEDDED_TOKEN_FORM, scheme.mode)
        assertTrue(scheme.recipeConfident)
        assertEquals(
            "base64encode(hex_md5(pwd))", scheme.passwordExprShape,
        )
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(page)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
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
        val submits = transport.requests.filter { it.path.contains("login.cgi") }
        assertEquals(1, submits.size)
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest("secret".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val expectedPwd = java.util.Base64.getEncoder()
            .encodeToString(md5.toByteArray())
        assertEquals(
            "UserName=telecomadmin&PassWord=$expectedPwd" +
                "&Language=english&x.X_HW_Token=9876",
            submits.single().body,
        )
    }

    @Test
    fun `waiting refresh target followed with empty reply retry`() {
        var indexCalls = 0
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(embeddedTokenPage)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path.startsWith("/login.cgi") -> response(
                    "<html><head><title>Waiting...</title>" +
                        "<meta http-equiv='refresh' " +
                        "content='0;url=/html/index.asp'></head></html>",
                )
                req.path == "/html/index.asp" -> {
                    indexCalls++
                    if (indexCalls == 1) {
                        throw java.io.EOFException("empty reply")
                    }
                    fake.setCookie("Cookie", "sid=abc")
                    response("<frameset><frame src='menu.asp'></frameset>")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        assertEquals(2, indexCalls)
        assertEquals(
            1,
            transport.requests.count { it.path.startsWith("/login.cgi") },
        )
        val full = c.fullDiagnostics()
        assertTrue(full.contains("waiting refresh: delay 0s"))
        assertTrue(!full.contains("secret"))
        assertTrue(!full.contains("a1b2c3d4e5f60708"))
    }

    // v1.0.9: location.href URL-build recipe submits via GET query.
    @Test
    fun `location href url build recipe submits get once`() {
        val page = """
            <html><script src="/js/md5.js"></script>
            <script>
            function GetRandCnt() {return 4321}
            function SubmitForm() {
                var user = document.getElementById('txt_Username').value;
                var pwd = document.getElementById('txt_Password').value;
                var cnt = GetRandCnt();
                window.location.href = 'login.cgi?UserName=' + user +
                    '&PassWord=' + base64encode(hex_md5(pwd) + cnt) +
                    '&Language=english&x.X_HW_Token=' + cnt;
            }
            </script>
            <body><form id="loginForm">
            <input id="txt_Username"><input id="txt_Password" type="password">
            </form></body></html>
        """.trimIndent()
        val scheme = LoginSchemeDetector.detect(page)
        assertTrue(scheme.urlQueryRecipe)
        assertTrue(scheme.recipeConfident)
        assertEquals("GET", scheme.submitMethod)
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(page)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path.startsWith("/login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter {
            it.path.startsWith("/login.cgi")
        }
        assertEquals(1, submits.size)
        assertEquals("GET", submits.single().method)
        val md5 = java.security.MessageDigest.getInstance("MD5")
            .digest("secret".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val expectedPwd = java.util.Base64.getEncoder()
            .encodeToString((md5 + "4321").toByteArray())
            .replace("=", "=")
        assertTrue(
            submits.single().path.contains(
                "UserName=telecomadmin&PassWord=$expectedPwd" +
                    "&Language=english&x.X_HW_Token=4321",
            ),
        )
    }

    // v1.0.9: plain form + form.action assignment + element-variable
    // password transform + runtime-created hidden token input.
    @Test
    fun `form action assignment with created hidden token submits once`() {
        val page = """
            <html><script src="/js/md5.js"></script>
            <script>
            function GetRandCnt() {return 5678}
            function SubmitForm() {
                var p = document.getElementById('txt_Password');
                p.value = base64encode(hex_md5(p.value));
                var i = document.createElement('input');
                i.type = 'hidden';
                i.name = 'x.X_HW_Token';
                i.value = GetRandCnt();
                document.getElementById('loginForm').appendChild(i);
                document.getElementById('loginForm').action = 'login.cgi';
                document.getElementById('loginForm').submit();
            }
            </script>
            <body><form id="loginForm" method="post">
            <input name="UserName" id="txt_Username">
            <input name="PassWord" id="txt_Password" type="password">
            </form></body></html>
        """.trimIndent()
        val scheme = LoginSchemeDetector.detect(page)
        assertTrue(scheme.recipeConfident)
        val transport = FakeTransport { req, fake ->
            when {
                req.path == "/" -> response(page)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path.startsWith("/login.cgi") -> {
                    fake.setCookie("Cookie", "sid=abc")
                    response("index.asp")
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter {
            it.path.startsWith("/login.cgi")
        }
        assertEquals(1, submits.size)
        assertEquals("POST", submits.single().method)
        assertTrue(submits.single().body!!.contains("x.X_HW_Token=5678"))
        assertTrue(submits.single().body!!.contains("UserName=telecomadmin"))
    }

    // v1.0.9: ambiguous recipe => zero submits, and diagnostics carry
    // a redacted SubmitForm skeleton (nonce digits masked, structure
    // preserved, no credentials).
    @Test
    fun `ambiguous recipe diagnostics include redacted skeleton`() {
        val page = """
            <html><head><script src="/js/md5.js"></script>
            <script src="/js/lib/jquery.min.js"></script>
            <script>
            function GetRandCnt() {return 1234}
            function stModifyUserInfo(domain,UserName,UserLevel) {
                this.domain = domain;
                this.UserName = UserName;
                this.UserLevel = UserLevel;
            }
            function SetDivValue(id,v) {}
            function SubmitForm() {
                var u = document.getElementById('txt_Username').value;
                var p = document.getElementById('txt_Password').value;
                if (!isValidAscii(u)) { alert('bad user name here ok'); return; }
                SetDivValue('DivErrPage', '');
                doSomethingMystery(u, p, 'a very long literal string value here');
            }
            function LoadFrame() { init(); }
            function init() {}
            var x = 'txt_Username txt_Password hex_md5 base64encode login.cgi';
            </script></head>
            <body><form id="f1" method="post">
            <input id="txt_Username">
            <input id="txt_Password" type="password">
            </form></body></html>
        """.trimIndent()
        val transport = FakeTransport { req, _ ->
            when (req.path) {
                "/" -> response(page)
                "/js/md5.js" -> response("function hex_md5(s){return s;}")
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected SchemeNotUnderstood")
        } catch (e: RouterException.SchemeNotUnderstood) {
            val diag = e.diagnostics!!
            assertTrue(diag.contains("no credential attempt sent"))
            assertTrue(diag.contains("redacted login JS skeleton"))
            assertTrue(diag.contains("function SubmitForm()"))
            assertTrue(diag.contains("doSomethingMystery"))
            assertTrue(diag.contains("form: form(name=-,id=f1"))
            assertTrue(diag.contains("interesting literals:"))
            // Nonce digits and long literals masked; no credentials.
            assertTrue(!diag.contains("1234"))
            assertTrue(!diag.contains("secret"))
            assertTrue(!diag.contains("a very long literal"))
            assertTrue(diag.contains("…len"))
        }
        assertEquals(
            0,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }
    // v1.1.0: cookie-tid login, skeleton-proven on the user's plain
    // HG8245. Fixture replicates the redacted SubmitForm tail.
    private val cookieTidPage = """
        <html><head><script src="/js/md5.js"></script>
        <script src="/js/lib/jquery.min.js"></script>
        <script>
        var LoginTimes = 0;
        var Var_DefaultLang = 'english';
        var Language = 'english';
        function GetRandCnt() {return 1234}
        function MD5(s) { return hex_md5(s); }
        function stModifyUserInfo(domain,UserName,UserLevel) {
            this.domain = domain;
            this.UserName = UserName;
            this.UserLevel = UserLevel;
        }
        function SubmitForm() {
            var Username = document.getElementById('txt_Username');
            var Password = document.getElementById('txt_Password');
            var cookie = document.cookie;
            if ("" != cookie) {
                var date = new Date();
                date.setTime(date.getTime() - 10000);
                var cookie22 = cookie + ";expires=" + date.toGMTString();
                document.cookie = cookie22;
            }
            var cnt = GetRandCnt();
            var cookie2 = "Cookie=" + "tid=" + MD5("" + cnt) + MD5(Username.value + cnt ) + MD5(MD5(Password.value) + cnt) + ":" + "Language:" + Language + ":" + "id=-1;path=/";
            document.cookie = cookie2;
            Username.disabled = true;
            Password.disabled = true;
            window.location.replace('/login.cgi');
            return true;
        }
        function LoadFrame() { init(); }
        function init() {}
        </script></head>
        <body><input id="txt_Username">
        <input id="txt_Password" type="password"></body></html>
    """.trimIndent()

    private fun md5Hex(value: String): String =
        java.security.MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `cookie-tid recipe parses exactly and skeleton keeps cookie line`() {
        val scheme = LoginSchemeDetector.detect(cookieTidPage)
        assertEquals(LoginMode.COOKIE_TID, scheme.mode)
        assertTrue(scheme.recipeConfident)
        assertEquals("GET", scheme.submitMethod)
        assertEquals("/login.cgi", scheme.loginPath)
        assertEquals(
            "'Cookie='+'tid='+MD5(''+cnt)+MD5(username+cnt)" +
                "+MD5(MD5(password)+cnt)+':'+'Language:'+Language" +
                "+':'+'id=-1;path=/'",
            scheme.cookieRecipeShape,
        )
        val expected = "tid=" + md5Hex("1234") +
            md5Hex("telecomadmin1234") +
            md5Hex(md5Hex("secret") + "1234") +
            ":Language:english:id=-1"
        assertEquals(
            "Cookie" to expected,
            scheme.tidCookie("telecomadmin", "secret"),
        )
        // Masking regression: cookie expression verbatim, nonce masked.
        assertTrue(scheme.skeleton.contains("MD5(\"\" + cnt)"))
        assertTrue(scheme.skeleton.contains("MD5(Username.value + cnt )"))
        assertTrue(scheme.skeleton.contains("\"id=-1;path=/\""))
        assertTrue(!scheme.skeleton.contains("1234"))
        assertTrue(!scheme.cookieRecipeShape.contains("secret"))
    }

    @Test
    fun `cookie-tid login sends exact cookie once and reuses it`() {
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(cookieTidPage)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path == "/login.cgi" ->
                    response("<html><frameset></frameset></html>")
                req.path == "/html/deviceinfo.asp" ->
                    response("<html>device info page</html>")
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        assertTrue(c.loggedIn)
        val submits = transport.requests.filter {
            it.path.contains("login.cgi")
        }
        assertEquals(1, submits.size)
        assertEquals("GET", submits.single().method)
        val expectedCookie = "Cookie=tid=" + md5Hex("1234") +
            md5Hex("telecomadmin1234") +
            md5Hex(md5Hex("secret") + "1234") +
            ":Language:english:id=-1"
        assertEquals(expectedCookie, submits.single().cookieAtSend)
        // Session persistence: feature fetch carries the tid cookie.
        kotlinx.coroutines.runBlocking {
            c.withPanelSession { it.fetchRaw("/html/deviceinfo.asp") }
        }
        val feature = transport.requests.last {
            it.path == "/html/deviceinfo.asp"
        }
        assertEquals(expectedCookie, feature.cookieAtSend)
        assertEquals(
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `unparseable tid expression sends no attempt`() {
        val page = cookieTidPage.replace(
            "MD5(MD5(Password.value) + cnt)",
            "mysteryHash(Password.value, cnt)",
        )
        val transport = FakeTransport { req, _ ->
            when (req.path) {
                "/" -> response(page)
                "/js/md5.js" -> response("function hex_md5(s){return s;}")
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected SchemeNotUnderstood")
        } catch (e: RouterException.SchemeNotUnderstood) {
            assertTrue(
                e.diagnostics!!.contains("no credential attempt sent"),
            )
            assertTrue(!e.diagnostics!!.contains("secret"))
        }
        assertEquals(
            0,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `cookie-tid rejection returns login page and fails once`() {
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(cookieTidPage)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path == "/login.cgi" -> response(cookieTidPage)
                else -> response("", 404)
            }
        }
        try {
            client(transport).loginLocked()
            fail("expected BadCredentials")
        } catch (e: RouterException.BadCredentials) {
            assertTrue(!e.diagnostics!!.contains("secret"))
        }
        assertEquals(
            1,
            transport.requests.count { it.path.contains("login.cgi") },
        )
    }

    @Test
    fun `53 byte 404 session expiry relogins once and retries read once`() {
        var featureHits = 0
        val transport = FakeTransport { req, _ ->
            when {
                req.path == "/" -> response(cookieTidPage)
                req.path == "/js/md5.js" ->
                    response("function hex_md5(s){return s;}")
                req.path == "/login.cgi" ->
                    response("<html><frameset></frameset></html>")
                req.path == "/html/status/deviceinfo.asp" -> {
                    featureHits++
                    if (featureHits == 1) {
                        response("x".repeat(53), 404)
                    } else {
                        response("<html>device info page</html>")
                    }
                }
                else -> response("", 404)
            }
        }
        val c = client(transport)
        c.loginLocked()
        val (code, _) = kotlinx.coroutines.runBlocking {
            c.withPanelSession {
                it.fetchRaw("/html/status/deviceinfo.asp")
            }
        }
        assertEquals(200, code)
        // v2.0.0: login verification consumes the 53-byte hit, the
        // re-login verify reads it OK, then the feature read itself.
        assertEquals(3, featureHits)
        // Initial login + exactly one silent re-login, never a loop.
        assertEquals(
            2,
            transport.requests.count { it.path.contains("login.cgi") },
        )
        // Confirmed page cache survives the expiry.
        assertEquals(
            "/html/status/deviceinfo.asp",
            c.identifiedPages["device information"],
        )
        assertEquals(
            "/html/security/macfilter.asp",
            c.identifiedPages["mac filter"],
        )
    }
}
