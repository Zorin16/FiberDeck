package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiControlTest {

    private val basicHtml = """
        <html><head><title>WLAN Basic Configuration</title></head><body>
        <input type="hidden" id="onttoken" value="tok123">
        <script>
        function stWlan(Domain, Enable, SSID, SSIDAdvertisementEnabled, BeaconType,
            IEEE11iAuthenticationMode, IEEE11iEncryptionModes, Channel, AutoChannelEnable)
        { this.Domain = Domain; this.SSID = SSID; }
        var wlanList = new Array(
          new stWlan("InternetGatewayDevice.LANDevice.1.WLANConfiguration.1",
            "1","HomeNet","1","11i","PSKAuthentication","AESEncryption","6","0"),
          new stWlan("InternetGatewayDevice.LANDevice.1.WLANConfiguration.2",
            "0","GuestNet","1","11i","PSKAuthentication","AESEncryption","6","0"),
          null);
        function stPreSharedKey(Domain, KeyPassphrase)
        { this.Domain = Domain; this.KeyPassphrase = KeyPassphrase; }
        var keyList = new Array(
          new stPreSharedKey("InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.PreSharedKey.1","secret123"),
          new stPreSharedKey("InternetGatewayDevice.LANDevice.1.WLANConfiguration.2.PreSharedKey.1","guestpass"),
          null);
        var X_HW_WlanEnable = '1';
        function Apply() {
          var Form = new webSubmitForm();
          Form.addParameter('x.Enable', getCheckVal('Enable'));
          Form.addParameter('x.SSID', getValue('SSID'));
          Form.addParameter('x.SSIDAdvertisementEnabled', getCheckVal('Broadcast'));
          Form.addParameter('y.KeyPassphrase', getValue('KeyPassphrase'));
          Form.addParameter('x.X_HW_WlanEnable', getCheckVal('WlanEnable'));
          Form.setAction('set.cgi?x=InternetGatewayDevice.LANDevice.1.WLANConfiguration.1&y=InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.PreSharedKey.1&RequestFile=html/wlan/wlanbasic.asp');
        }
        </script>
        <div>WLAN Basic Configuration SSID Enable WLAN</div>
        </body></html>
    """.trimIndent()

    private val basicPage = PanelWrite.parsePage("/html/wlan/wlanbasic.asp", basicHtml)

    @Test
    fun `wlan basic page identified and parsed with guest ssid`() {
        assertTrue(WifiControl.isWlanBasicPage(basicPage))
        val wlan = WifiControl.parseWlanState(basicPage, null)
        assertEquals(true, wlan.radioEnabled)
        assertEquals(2, wlan.ssids.size)
        val main = wlan.mainSsid!!
        assertEquals("HomeNet", main.name)
        assertEquals(true, main.enabled)
        assertEquals(true, main.broadcast)
        assertEquals("11i", main.beaconType)
        assertEquals(6, main.channel)
        assertEquals(false, main.autoChannel)
        assertEquals("secret123", main.password)
        assertTrue(main.passwordDomain!!.endsWith("WLANConfiguration.1.PreSharedKey.1"))
        val guest = wlan.guestSsid!!
        assertEquals("GuestNet", guest.name)
        assertEquals(false, guest.enabled)
        // Password is redacted from toString.
        assertFalse(main.toString().contains("secret123"))
        assertFalse(SsidChanges(password = "secret123").toString().contains("secret123"))
    }

    @Test
    fun `mac filter page is not a wlan basic page`() {
        val macPage = PanelWrite.parsePage(
            "/html/security/wlanmacfilter.asp",
            """
            <html><body><div>WLAN MAC Filter Configuration SSID</div>
            <script>
            function stMacFilter(Domain, SSIDIndex, SourceMACAddress)
            { this.Domain = Domain; }
            var list = new Array(new stMacFilter(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.X_HW_MacFilter.1",
              "1","AA:BB:CC:DD:EE:FF"), null);
            </script></body></html>
            """.trimIndent(),
        )
        assertFalse(WifiControl.isWlanBasicPage(macPage))
        assertFalse(WifiControl.isWlanAdvancedPage(macPage))
    }

    @Test
    fun `ssid write plan uses page fields and y password object`() {
        val wlan = WifiControl.parseWlanState(basicPage, null)
        val plan = WifiControl.planSsidWrite(
            basicPage, wlan.mainSsid!!,
            SsidChanges(name = "NewNet", password = "newpass123", broadcast = false),
        )
        val ok = plan as PlanResult.Ok
        assertEquals(
            "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1",
            ok.plan.xPath,
        )
        assertEquals(
            listOf("SSID" to "NewNet", "SSIDAdvertisementEnabled" to "0"),
            ok.plan.fields,
        )
        assertTrue(ok.plan.yPath!!.endsWith("WLANConfiguration.1.PreSharedKey.1"))
        assertEquals(listOf("KeyPassphrase" to "newpass123"), ok.plan.yFields)
        // Plan toString must not leak the password value.
        assertFalse(ok.plan.toString().contains("newpass123"))
    }

    @Test
    fun `ssid enable field is not the broadcast field`() {
        val wlan = WifiControl.parseWlanState(basicPage, null)
        val plan = WifiControl.planSsidWrite(
            basicPage, wlan.guestSsid!!, SsidChanges(enabled = true),
        ) as PlanResult.Ok
        assertEquals(listOf("Enable" to "1"), plan.plan.fields)
    }

    @Test
    fun `ssid write unavailable without domain`() {
        val orphan = SsidConfig(
            index = 1, domain = null, enabled = true, name = "X",
            broadcast = true, beaconType = null, authMode = null,
            encryption = null, password = null, passwordDomain = null,
            channel = null, autoChannel = null, fields = emptyMap(),
        )
        val page = PanelWrite.parsePage("/html/wlan/wlanbasic.asp", "<html></html>")
        assertTrue(
            WifiControl.planSsidWrite(page, orphan, SsidChanges(name = "Y"))
                is PlanResult.Unavailable,
        )
    }

    @Test
    fun `radio channel and advanced plans`() {
        val wlan = WifiControl.parseWlanState(basicPage, null)
        val radio = WifiControl.planRadioWrite(basicPage, false) as PlanResult.Ok
        assertEquals("InternetGatewayDevice.LANDevice.1", radio.plan.xPath)
        assertEquals(listOf("X_HW_WlanEnable" to "0"), radio.plan.fields)

        val manual = WifiControl.planChannelWrite(
            basicPage, wlan, auto = false, channel = 11,
        ) as PlanResult.Ok
        assertEquals(
            listOf("AutoChannelEnable" to "0", "Channel" to "11"),
            manual.plan.fields,
        )
        val auto = WifiControl.planChannelWrite(
            basicPage, wlan, auto = true, channel = null,
        ) as PlanResult.Ok
        assertEquals(listOf("AutoChannelEnable" to "1"), auto.plan.fields)

        // No TX power field on this page: unavailable, not guessed.
        assertTrue(
            WifiControl.planAdvancedWrite(basicPage, wlan, txPower = "100")
                is PlanResult.Unavailable,
        )
    }

    @Test
    fun `advanced page parsed with select options`() {
        val advancedHtml = """
            <html><body><div>WLAN Advanced Configuration Channel</div>
            <input type="hidden" id="onttoken" value="tok">
            <select id="TxPower">
              <option value="20">20%</option>
              <option value="100" selected>100%</option>
            </select>
            <select id="ChannelBandwidth">
              <option value="20" selected>20 MHz</option>
              <option value="40">40 MHz</option>
            </select>
            <script>
            function stWlanAdv(Domain, Channel, AutoChannelEnable, X_HW_TxPower, ChannelBandwidth)
            { this.Domain = Domain; }
            var list = new Array(new stWlanAdv(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1",
              "1","1","100","20"), null);
            Form.addParameter('x.X_HW_TxPower', getValue('TxPower'));
            Form.addParameter('x.ChannelBandwidth', getValue('ChannelBandwidth'));
            </script></body></html>
        """.trimIndent()
        val advancedPage =
            PanelWrite.parsePage("/html/wlan/wlanadvanced.asp", advancedHtml)
        assertTrue(WifiControl.isWlanAdvancedPage(advancedPage))
        val wlan = WifiControl.parseWlanState(basicPage, advancedPage)
        assertEquals("100", wlan.txPower)
        assertEquals(mapOf("20%" to "20", "100%" to "100"), wlan.txPowerOptions)
        assertEquals("20", wlan.width)
        val plan = WifiControl.planAdvancedWrite(
            advancedPage, wlan, txPower = "20", width = "40",
        ) as PlanResult.Ok
        assertEquals(
            listOf("X_HW_TxPower" to "20", "ChannelBandwidth" to "40"),
            plan.plan.fields,
        )
    }

    @Test
    fun `verify ssid changes confirmed mismatch unconfirmed`() {
        val wlan = WifiControl.parseWlanState(basicPage, null)
        val main = wlan.mainSsid!!
        assertTrue(
            WifiControl.verifySsidChanges(
                main.copy(name = "NewNet", password = "newpass123"),
                SsidChanges(name = "NewNet", password = "newpass123"),
                "Main Wi-Fi",
            ) is WriteResult.Confirmed,
        )
        val mismatch = WifiControl.verifySsidChanges(
            main, SsidChanges(password = "newpass123"), "Main Wi-Fi",
        )
        assertTrue(mismatch is WriteResult.Failed)
        assertFalse(mismatch.message.contains("newpass123"))
        assertFalse(mismatch.message.contains("secret123"))
        assertTrue(
            WifiControl.verifySsidChanges(
                main.copy(password = null),
                SsidChanges(password = "newpass123"),
                "Main Wi-Fi",
            ) is WriteResult.SentButUnconfirmed,
        )
        assertTrue(
            WifiControl.verifySsidChanges(
                null, SsidChanges(name = "NewNet"), "Main Wi-Fi",
            ) is WriteResult.SentButUnconfirmed,
        )
    }

    @Test
    fun `validation rules`() {
        assertNull(WifiControl.validateSsidName("HomeNet"))
        assertNotNull(WifiControl.validateSsidName(""))
        assertNotNull(WifiControl.validateSsidName("x".repeat(33)))
        assertNotNull(WifiControl.validateSsidName(" padded"))
        assertNull(WifiControl.validateWifiPassword("12345678"))
        assertNotNull(WifiControl.validateWifiPassword("short"))
        assertNotNull(WifiControl.validateWifiPassword("x".repeat(64)))
        assertNotNull(WifiControl.wifiPasswordWarning("pässword123"))
        assertNull(WifiControl.validateLoginPassword("old", "newpass", "newpass"))
        assertNotNull(WifiControl.validateLoginPassword("old", "old", "old"))
        assertNotNull(WifiControl.validateLoginPassword("old", "new", "different"))
    }

    @Test
    fun `qr payload escaping`() {
        assertEquals(
            "WIFI:T:WPA;S:HomeNet;P:secret123;;",
            WifiControl.wifiQrPayload("HomeNet", "secret123", hidden = false),
        )
        assertEquals(
            """WIFI:T:WPA;S:My\;Net\,5\:G;P:p\\a\;s\,s\:w\"ord;H:true;;""",
            WifiControl.wifiQrPayload(
                "My;Net,5:G", "p\\a;s,s:w\"ord", hidden = true,
            ),
        )
        assertEquals(
            "WIFI:T:nopass;S:OpenNet;;",
            WifiControl.wifiQrPayload("OpenNet", null, hidden = false, openNetwork = true),
        )
    }

    @Test
    fun `frequency to channel`() {
        assertEquals(1, WifiControl.frequencyToChannel(2412))
        assertEquals(6, WifiControl.frequencyToChannel(2437))
        assertEquals(11, WifiControl.frequencyToChannel(2462))
        assertEquals(13, WifiControl.frequencyToChannel(2472))
        assertEquals(14, WifiControl.frequencyToChannel(2484))
        assertNull(WifiControl.frequencyToChannel(5180))
    }

    @Test
    fun `channel recommendation prefers 1 6 11 and excludes own ssid`() {
        fun ap(ssid: String, channel: Int, rssi: Int) =
            WifiControl.NearbyNetwork(ssid, "AA:BB:CC:DD:EE:FF", channel, rssi)
        // Heavy congestion on 1 and 6, clear 11.
        val networks = listOf(
            ap("Neighbour1", 1, -45),
            ap("Neighbour2", 2, -50),
            ap("Neighbour3", 6, -48),
            ap("HomeNet", 11, -30), // own router, excluded
        )
        val rec = WifiControl.recommendChannel(networks, 1, setOf("HomeNet"))
        assertEquals(11, rec.channel)
        assertFalse(rec.stayOnCurrent)
        // Already on clear 11: stay.
        val stay = WifiControl.recommendChannel(networks, 11, setOf("HomeNet"))
        assertEquals(11, stay.channel)
        assertTrue(stay.stayOnCurrent)
        // Empty environment: best is one of 1/6/11 with zero scores.
        val empty = WifiControl.recommendChannel(emptyList(), null)
        assertTrue(empty.channel in listOf(1, 6, 11))
        assertTrue(empty.scores.values.all { it == 0.0 })
        // Overlap: a channel-3 AP congests 1 and 6 but not 11.
        val scores = WifiControl.congestionScores(listOf(ap("N", 3, -50)))
        assertTrue(scores.getValue(1) > 0)
        assertTrue(scores.getValue(6) > 0)
        assertEquals(0.0, scores.getValue(11), 0.001)
    }

    @Test
    fun `parental detection and toggle plan`() {
        val page = PanelWrite.parsePage(
            "/html/security/parentalcontrol.asp",
            """
            <html><body><div>Parental Control</div>
            <input type="hidden" id="onttoken" value="tok">
            <script>
            function stParentalTemplate(Domain, Name, Enable)
            { this.Domain = Domain; }
            var list = new Array(new stParentalTemplate(
              "InternetGatewayDevice.X_HW_Security.ParentalControl.Template.1",
              "Kids", "1"), null);
            Form.addParameter('x.Enable', getCheckVal('Enable'));
            </script></body></html>
            """.trimIndent(),
        )
        assertEquals(ParentalKind.PARENTAL_CONTROL, WifiControl.isParentalPage(page))
        val state = WifiControl.parseParental(page, ParentalKind.PARENTAL_CONTROL)
        assertEquals(1, state.templates.size)
        assertEquals("Kids", state.templates[0].name)
        assertEquals(true, state.templates[0].enabled)
        val plan = WifiControl.planParentalToggle(
            page, state.templates[0], enabled = false,
        ) as PlanResult.Ok
        assertEquals(listOf("Enable" to "0"), plan.plan.fields)
        assertNull(WifiControl.isParentalPage(basicPage))
    }

    @Test
    fun `system tools page identification`() {
        val tools = PanelWrite.parsePage(
            "/html/management/reset.asp",
            """
            <html><body><div>System Tools Reboot</div>
            <input type="hidden" id="onttoken" value="tok">
            <script>
            Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_DEBUG.SMP.DM.ResetBoard&RequestFile=html/management/reset.asp');
            </script></body></html>
            """.trimIndent(),
        )
        assertTrue(WifiControl.isSystemToolsPage(tools))
        assertFalse(WifiControl.isSystemToolsPage(basicPage))
    }

    @Test
    fun `login password form plain encoding`() {
        val page = PanelWrite.parsePage(
            "/html/management/modifypassword.asp",
            """
            <html><body><div>Modify Login Password</div>
            <input type="hidden" id="onttoken" value="tok">
            <input type="password" id="OldPassword">
            <input type="password" id="NewPassword">
            <input type="password" id="ConfirmPassword">
            <script>
            function Apply() {
              var Form = new webSubmitForm();
              Form.addParameter('x.OldPassword', getValue('OldPassword'));
              Form.addParameter('x.NewPassword', getValue('NewPassword'));
              Form.addParameter('x.ConfirmPassword', getValue('ConfirmPassword'));
              Form.addParameter('x.UserName', 'telecomadmin');
              Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_Security.User.1&RequestFile=html/management/modifypassword.asp');
            }
            </script></body></html>
            """.trimIndent(),
        )
        assertTrue(WifiControl.isLoginPasswordPage(page))
        val form = WifiControl.parseLoginPasswordForm(page)!!
        assertEquals("OldPassword", form.oldField)
        assertEquals("NewPassword", form.newField)
        assertEquals("ConfirmPassword", form.confirmField)
        assertEquals(PasswordEncoding.PLAIN, form.encoding)
        assertEquals(listOf("UserName" to "telecomadmin"), form.extraFields)
        assertTrue(form.xPath.contains("User.1"))
    }

    @Test
    fun `login password form base64 encoding`() {
        val page = PanelWrite.parsePage(
            "/html/management/modifypassword.asp",
            """
            <html><body><div>Modify Login Password</div>
            <input type="password" id="OldPassword">
            <input type="password" id="NewPassword">
            <script>
            function Apply() {
              var Form = new webSubmitForm();
              Form.addParameter('x.OldPass', base64encode(getValue('OldPassword')));
              Form.addParameter('x.NewPass', base64encode(getValue('NewPassword')));
              Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_Security&RequestFile=html/management/modifypassword.asp');
            }
            </script></body></html>
            """.trimIndent(),
        )
        val form = WifiControl.parseLoginPasswordForm(page)!!
        assertEquals(PasswordEncoding.BASE64, form.encoding)
        assertEquals("OldPass", form.oldField)
        assertEquals("NewPass", form.newField)
    }

    @Test
    fun `login password form unknown encoding is rejected`() {
        val page = PanelWrite.parsePage(
            "/html/management/modifypassword.asp",
            """
            <html><body><div>Modify Login Password</div>
            <input type="password" id="OldPassword">
            <input type="password" id="NewPassword">
            <script>
            function Apply() {
              var Form = new webSubmitForm();
              Form.addParameter('x.OldPassword', transformA());
              Form.addParameter('x.NewPassword', transformB());
              Form.setAction('set.cgi?x=InternetGatewayDevice.X_HW_Security&RequestFile=html/management/modifypassword.asp');
            }
            </script></body></html>
            """.trimIndent(),
        )
        assertNull(WifiControl.parseLoginPasswordForm(page))
    }

    @Test
    fun `wlaninfo status page is not wlan basic and parses security`() {
        val statusPage = PanelWrite.parsePage(
            "/html/status/wlaninfo.asp",
            """
            <html><body><div>WLAN Information</div>
            <script>
            function stWlan(domain,enable,name,ssid,BeaconType,BasicEncrypt,
              BasicAuth,WPAEncrypt,WPAAuth,IEEE11iEncrypt,IEEE11iAuth,
              WPAand11iEncrypt,WPAand11iAuth,Channel)
            { this.domain=domain; this.enable=enable; this.ssid=ssid;
              this.BeaconType=BeaconType; this.Channel=Channel; }
            var w = new stWlan(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1",
              "1","SSID1","HomeNet","11i","None","None","TKIP",
              "PSKAuthentication","AES","PSKAuthentication","TKIPandAES",
              "PSKAuthentication","6");
            function stPacketInfo(domain,totalBytesSent,totalPacketsSent,
              totalBytesReceived,totalPacketsReceived) {}
            var p = new stPacketInfo(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.Stats",
              "1000","10","3000","30");
            </script></body></html>
            """.trimIndent(),
        )
        // Misidentifying this as WLAN Basic blocked the status
        // fallback and could be cached as the basic page.
        assertFalse(WifiControl.isWlanBasicPage(statusPage))
        val state = WifiControl.parseWlanStatus(
            "/html/status/wlaninfo.asp", statusPage.html,
        )!!
        assertEquals("HomeNet", state.ssids[0].name)
        assertEquals(6, state.ssids[0].channel)
        assertEquals("PSKAuthentication", state.ssids[0].authMode)
        assertEquals("AES", state.ssids[0].encryption)
    }
}
