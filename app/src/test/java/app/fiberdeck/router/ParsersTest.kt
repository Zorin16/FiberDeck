package app.fiberdeck.router

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParsersTest {

    @Test
    fun `extracts USERDevice constructor args in order`() {
        val html = """
            <script>
            var UserDevinfo = new Array(
              new USERDevice("InternetGatewayDevice.LANDevice.1.Hosts.Host.1",
                "192.168.100.5","AA:BB:CC:DD:EE:FF","SSID1","IPv4","DHCP",
                "Online","WLAN","01:02:03","Galaxy Phone","1","0","Phone"),
              null);
            </script>
        """.trimIndent()
        val objects = Parsers.jsObjects(html, "USERDevice")
        assertEquals(1, objects.size)
        val args = objects[0].args
        assertEquals("192.168.100.5", args[1])
        assertEquals("AA:BB:CC:DD:EE:FF", args[2])
        assertEquals("SSID1", args[3])
        assertEquals("Online", args[6])
        assertEquals("Galaxy Phone", args[9])
    }

    @Test
    fun `decodes hex escapes in constructor args`() {
        // Panel escapes '.' as \x2e, ':' as \x3a, '-' as \x2d in strings.
        val html = """new USERDevice("x","192\x2e168\x2e100\x2e5","AA\x3aBB","SSID1")"""
        val args = Parsers.jsObjects(html, "USERDevice")[0].args
        assertEquals("192.168.100.5", args[1])
        assertEquals("AA:BB", args[2])
    }

    @Test
    fun `label values from html table`() {
        val html = """
            <table>
              <tr><td>Product Name:</td><td>HG8245</td></tr>
              <tr><td>RX Optical Power:</td><td>-19.5 dBm</td></tr>
              <tr><td>Working Voltage:</td><td>3300 mV</td></tr>
            </table>
        """.trimIndent()
        val labels = Parsers.labelValues(html)
        assertEquals("HG8245", labels["product name"])
        assertEquals(-19.5, Parsers.parseDouble(labels["rx optical power"])!!, 0.001)
        assertEquals(3300, Parsers.parseInt(labels["working voltage"]))
    }

    @Test
    fun `duration parsing`() {
        assertEquals(3723L, Parsers.parseDurationSeconds("01:02:03"))
        assertEquals(90061L, Parsers.parseDurationSeconds("1 days 01:01:01"))
        assertEquals(300L, Parsers.parseDurationSeconds("300"))
        assertNull(Parsers.parseDurationSeconds("not a duration"))
        assertNull(Parsers.parseDurationSeconds(null))
    }

    @Test
    fun `mac and ip shape helpers`() {
        assertEquals("AA:BB:CC:DD:EE:FF", Parsers.findMac("mac aa-bb-cc-dd-ee-ff end"))
        assertEquals("192.168.100.1", Parsers.findIpv4("gateway 192.168.100.1 mask"))
        assertNull(Parsers.findIpv4("999.999.999.999"))
    }

    @Test
    fun `st constructor definition maps fields exactly`() {
        val html = """
            <script>
            function stDeviceInfo(domain,SerialNumber,HardwareVersion,SoftwareVersion,ModelName)
            { this.domain = domain; this.SerialNumber = SerialNumber;
              this.HardwareVersion = HardwareVersion;
              this.SoftwareVersion = SoftwareVersion; this.ModelName = ModelName; }
            var DeviceInfo = new stDeviceInfo("InternetGatewayDevice.DeviceInfo",
              "4857544312345678","VER.A","V1R006C00S100","HG8245");
            function stOpticInfo(domain,RxPower,TxPower,Voltage,Temperature,BiasCurrent)
            { this.domain = domain; this.RxPower = RxPower; this.TxPower = TxPower;
              this.Voltage = Voltage; this.Temperature = Temperature;
              this.BiasCurrent = BiasCurrent; }
            var OpticInfo = new stOpticInfo("x","-19.42","2.31","3298","41","12");
            </script>
        """.trimIndent()
        val records = Parsers.jsRecords(html)
        val device = records.first { it.constructor == "stDeviceInfo" }
        assertEquals("HG8245", device.fields["ModelName"])
        assertEquals("V1R006C00S100", device.fields["SoftwareVersion"])
        val optic = records.first { it.constructor == "stOpticInfo" }
        assertEquals("-19.42", optic.fields["RxPower"])
        assertEquals("2.31", optic.fields["TxPower"])
    }

    @Test
    fun `USERDevice record fields map by definition`() {
        val html = """
            <script>
            function USERDevice(domain,IpAddr,MacAddr,Port,IpType,DevType,DevStatus,PortType,Time,HostName)
            { this.domain=domain; this.IpAddr=IpAddr; this.MacAddr=MacAddr;
              this.Port=Port; this.DevStatus=DevStatus; this.PortType=PortType;
              this.Time=Time; this.HostName=HostName; }
            var UserDevinfo = new Array(new USERDevice("d","192.168.100.5",
              "AA:BB:CC:DD:EE:FF","SSID1","IPv4","DHCP","Online","WLAN",
              "01:02:03","Galaxy Phone"), null);
            </script>
        """.trimIndent()
        val record = Parsers.jsRecords(html).single()
        assertEquals("192.168.100.5", record.fields["IpAddr"])
        assertEquals("Galaxy Phone", record.fields["HostName"])
        assertEquals("Online", record.fields["DevStatus"])
    }

    @Test
    fun `CurrentWan property assignments parse and templates are rejected`() {
        val html = """
            <script>
            var CurrentWan = new Object();
            CurrentWan.Name = '1_INTERNET_R_VID_100';
            CurrentWan.Status = 'Connected';
            CurrentWan.IPv4IPAddress = '10.20.30.40';
            CurrentWan.Gateway = '10.20.30.1';
            CurrentWan.DNSServers = '8.8.8.8,1.1.1.1';
            document.write('<td>Status</td><td>'+ChangeLanguageWanStatus(CurrentWan.Status)+'</td>');
            document.write('<td>IP</td><td>'+CurrentWan.IPv4IPAddress+'</td>');
            </script>
            <table><tr><td>Status:</td><td>'+ChangeLanguageWanStatus('Disconnected')+'</td></tr></table>
        """.trimIndent()
        val props = Parsers.propertyAssignments(html)["CurrentWan"]!!
        assertEquals("Connected", props["Status"])
        assertEquals("10.20.30.40", props["IPv4IPAddress"])
        // Raw JS template fragments never become label values.
        val labels = Parsers.labelValues(html)
        assertNull(labels["status"])
        assertNull(Parsers.cleanValue("'+ChangeLanguageWanStatus(CurrentWan.Status)+'"))
        assertNull(Parsers.cleanValue("'+CurrentWan.IPv4IPAddress + '"))
        assertNull(Parsers.cleanValue("'+/-/+'"))
        assertEquals("Connected", Parsers.cleanValue("Connected"))
    }

    @Test
    fun `frameset sources and menu links harvest recursively by path`() {
        val index = """
            <frameset><frame src="html/top.asp"><frame name="menu" src="/html/menu.asp">
            <frame src="../main.asp"></frameset>
        """.trimIndent()
        assertEquals(
            listOf("/html/top.asp", "/html/menu.asp", "/main.asp"),
            Parsers.frameSources(index, "/index.asp"),
        )
        val menu = """
            <a href="../status/deviceinfo.asp">Device</a>
            <script>var m = ['/html/wlan/wlanbasic.asp','html/security/ipoutgoing.asp'];</script>
        """.trimIndent()
        val links = Parsers.harvestAspPaths(menu, "/html/frame/menu.asp")
        assertEquals(true, links.contains("/html/status/deviceinfo.asp"))
        assertEquals(true, links.contains("/html/wlan/wlanbasic.asp"))
        assertEquals(true, links.contains("/html/security/ipoutgoing.asp"))
    }

    @Test
    fun `page shape diagnostics redact values`() {
        val html = """
            <script>
            function stDeviceInfo(domain,SerialNumber,ModelName)
            { this.domain=domain; this.SerialNumber=SerialNumber; this.ModelName=ModelName; }
            var d = new stDeviceInfo("InternetGatewayDevice.DeviceInfo","4857544312345678","HG8245");
            CurrentWan.Status = 'Connected';
            CurrentWan.IPv4IPAddress = '10.20.30.40';
            </script>
        """.trimIndent()
        val shape = Parsers.pageShapeLines(html).joinToString("\n")
        assertEquals(true, shape.contains("def stDeviceInfo(domain,SerialNumber,ModelName)"))
        assertEquals(true, shape.contains("enum:Connected"))
        assertEquals(true, shape.contains("ipv4"))
        assertEquals(false, shape.contains("4857544312345678"))
        assertEquals(false, shape.contains("10.20.30.40"))
        assertEquals(false, shape.contains("HG8245"))
    }


    @Test
    fun `V1R006 opticinfo shape parses rev and trans optic power`() {
        // Exact confirmed shape: stOpticInfo(domain,transOpticPower,
        // revOpticPower,voltage,temperature,bias,rfRxPower,rfOutputPower)
        val html = """
            <script>
            function stOpticInfo(domain,transOpticPower,revOpticPower,voltage,temperature,bias,rfRxPower,rfOutputPower)
            { this.domain=domain; this.transOpticPower=transOpticPower;
              this.revOpticPower=revOpticPower; this.voltage=voltage;
              this.temperature=temperature; this.bias=bias;
              this.rfRxPower=rfRxPower; this.rfOutputPower=rfOutputPower; }
            var OpticInfo = new stOpticInfo(
              "InternetGatewayDevice.X_HW_DEBUG.AMP.OpticInfo",
              "2.31","-19.42","3298","41","12","--","--");
            </script>
        """.trimIndent()
        val info = RouterClient("192.168.100.1", "u", "p").parseOptical(html)!!
        assertEquals(-19.42, info.rxPowerDbm!!, 0.001)
        assertEquals(2.31, info.txPowerDbm!!, 0.001)
        assertEquals(3298, info.voltageMv)
        assertEquals(41, info.temperatureC)
        assertEquals(12, info.biasCurrentMa)
    }

    @Test
    fun `V1R006 waninfo dhcpmainst shape is connected with packets`() {
        val html = """
            <script>
            function dhcpmainst(domain,enable,x)
            { this.domain=domain; this.enable=enable; }
            function PONPackageInfo(x,PacketsSent,PacketsReceived)
            { this.PacketsSent=PacketsSent; this.PacketsReceived=PacketsReceived; }
            function stLanHostInfo(domain,ipaddr,subnetmask)
            { this.domain=domain; this.ipaddr=ipaddr; this.subnetmask=subnetmask; }
            var a = new dhcpmainst(
              "InternetGatewayDevice.WANDevice.1.WANConnectionDevice.1.WANIPConnection.1_INTERNET_R_VID_100",
              "1","");
            var b = new PONPackageInfo("x","123456","654321");
            var c = new stLanHostInfo("x","192.168.100.1","255.255.255.0");
            </script>
        """.trimIndent()
        val wan = RouterClient("192.168.100.1", "u", "p").parseWan(html)!!
        assertEquals(1, wan.size)
        assertEquals("Connected", wan[0].status)
        assertEquals(true, wan[0].isConnected)
        assertEquals(123456L, wan[0].packetsSent)
        assertEquals(654321L, wan[0].packetsReceived)
        // LAN host address must not be mislabelled as the WAN IP.
        assertEquals(null, wan[0].ipAddress)
    }

    @Test
    fun `USERDevice confirmed shape renders name ip mac online wifi`() {
        val html = """
            <script>
            function USERDevice(Domain,IpAddr,MacAddr,Port,IpType,DevType,DevStatus,PortType,Time,HostName)
            { this.Domain=Domain; this.IpAddr=IpAddr; this.MacAddr=MacAddr;
              this.Port=Port; this.IpType=IpType; this.DevType=DevType;
              this.DevStatus=DevStatus; this.PortType=PortType;
              this.Time=Time; this.HostName=HostName; }
            var d = new Array(new USERDevice("d","192.168.100.5",
              "AA:BB:CC:DD:EE:FF","SSID1","DHCP","Phone","Online","WIFI",
              "3600","Galaxy Phone"), null);
            </script>
        """.trimIndent()
        val devices = RouterClient("192.168.100.1", "u", "p")
            .parseUserDevices(html)!!
        assertEquals(1, devices.size)
        assertEquals("Galaxy Phone", devices[0].displayName)
        assertEquals("192.168.100.5", devices[0].ipAddress)
        assertEquals(true, devices[0].online)
        assertEquals(LinkType.WIFI, devices[0].linkType)
    }

    @Test
    fun `unquoted frame and href paths are harvested`() {
        val index = "<frameset><frame src=/html/top.asp>" +
            "<frame name=menu src=../html/menu.asp></frameset>" +
            "<a href=/html/amp/wlanbasic/wlanbasic.asp>WLAN</a>"
        assertEquals(
            listOf("/html/top.asp", "/html/menu.asp"),
            Parsers.frameSources(index, "/index.asp"),
        )
        assertEquals(
            true,
            Parsers.harvestAspPaths(index, "/index.asp")
                .contains("/html/amp/wlanbasic/wlanbasic.asp"),
        )
        assertEquals(
            listOf("/js/menu.js"),
            Parsers.scriptSources(
                "<script src=/js/menu.js></script>", "/index.asp",
            ),
        )
    }

    @Test
    fun `menu array paths harvest`() {
        val menu = """
            var menuArray = new Array(
              new Array("WLAN","html/amp/wlanbasic/wlanbasic.asp"),
              new Array("DHCP","/html/lan/dhcpserver.asp"),
              new Array("MAC","html/security/macfilter.asp"));
        """.trimIndent()
        val paths = Parsers.harvestAspPaths(menu, "/js/asp/getMenuArray.asp")
        assertEquals(true, paths.contains("/html/amp/wlanbasic/wlanbasic.asp"))
        assertEquals(true, paths.contains("/html/lan/dhcpserver.asp"))
        assertEquals(true, paths.contains("/html/security/macfilter.asp"))
    }

    @Test
    fun `wan common script enriches dhcpmainst connection`() {
        val html = """
            <script>
            function dhcpmainst(domain,enable,x)
            { this.domain=domain; this.enable=enable; }
            function stWanInfo(domain,Name,Status,IPv4IPAddress,SubnetMask,
              DefaultGateway,VLANID,ConnectionUpTime,BytesSent,BytesReceived)
            { this.domain=domain; this.Name=Name; this.Status=Status;
              this.IPv4IPAddress=IPv4IPAddress; this.SubnetMask=SubnetMask;
              this.DefaultGateway=DefaultGateway; this.VLANID=VLANID;
              this.ConnectionUpTime=ConnectionUpTime;
              this.BytesSent=BytesSent; this.BytesReceived=BytesReceived; }
            var a = new dhcpmainst("x.INTERNET_R_VID_100","1","");
            var w = new stWanInfo("x","1_INTERNET_R_VID_100","Connected",
              "10.20.30.40","255.255.255.0","10.20.30.1","100","7200",
              "123456789","987654321");
            var MainDnss = new Array("8.8.8.8","1.1.1.1");
            </script>
        """.trimIndent()
        val wan = RouterClient("192.168.100.1", "u", "p").parseWan(html)!!
        val internet = wan.first { it.isConnected }
        assertEquals("10.20.30.40", internet.ipAddress)
        assertEquals("10.20.30.1", internet.gateway)
        assertEquals("255.255.255.0", internet.subnetMask)
        assertEquals("100", internet.vlanId)
        assertEquals(7200L, internet.uptimeSeconds)
        assertEquals(123456789L, internet.bytesSent)
        assertEquals(listOf("8.8.8.8", "1.1.1.1"), internet.dnsServers)
    }

    @Test
    fun `var assignments cpu mem uptime dns`() {
        val vars = Parsers.varAssignments(
            "var cpuUsed = '17'; var memUsed = 42; " +
                "var dev_uptime = '90061'; " +
                "var MainDnss = new Array('8.8.8.8','1.1.1.1');",
        )
        assertEquals("17", vars["cpuUsed"])
        assertEquals("42", vars["memUsed"])
        assertEquals("90061", vars["dev_uptime"])
        assertEquals("8.8.8.8,1.1.1.1", vars["MainDnss"])
    }

    @Test
    fun `stWlan status page parses read only ssid`() {
        val html = """
            <script>
            function stWlan(domain,enable,name,ssid,BeaconType,BasicEncrypt,
              BasicAuth,WPAEncrypt,WPAAuth,IEEE11iEncrypt,IEEE11iAuth,
              WPAand11iEncrypt,WPAand11iAuth,Channel)
            { this.domain=domain; this.enable=enable; this.name=name;
              this.ssid=ssid; this.BeaconType=BeaconType;
              this.BasicEncrypt=BasicEncrypt; this.BasicAuth=BasicAuth;
              this.WPAEncrypt=WPAEncrypt; this.WPAAuth=WPAAuth;
              this.IEEE11iEncrypt=IEEE11iEncrypt;
              this.IEEE11iAuth=IEEE11iAuth;
              this.WPAand11iEncrypt=WPAand11iEncrypt;
              this.WPAand11iAuth=WPAand11iAuth; this.Channel=Channel; }
            var w = new stWlan(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1",
              "1","SSID1","HomeNet","11i","None","None","TKIP",
              "PSKAuthentication","AES","PSKAuthentication","TKIPandAES",
              "PSKAuthentication","6");
            </script>
        """.trimIndent()
        val state = WifiControl.parseWlanStatus("/html/status/wlaninfo.asp", html)!!
        assertEquals(1, state.ssids.size)
        assertEquals("HomeNet", state.ssids[0].name)
        assertEquals(true, state.ssids[0].enabled)
        assertEquals(6, state.ssids[0].channel)
        assertEquals("11i", state.ssids[0].beaconType)
        // Status page is read-only: no domain, no password.
        assertEquals(null, state.ssids[0].domain)
        assertEquals(null, state.ssids[0].password)
        assertEquals(true, state.radioEnabled)
    }

    @Test
    fun `stPacketInfo and LANStats counters parse`() {
        val wlan = """
            <script>
            function stPacketInfo(domain,totalBytesSent,totalPacketsSent,
              totalBytesReceived,totalPacketsReceived)
            { this.domain=domain; this.totalBytesSent=totalBytesSent;
              this.totalPacketsSent=totalPacketsSent;
              this.totalBytesReceived=totalBytesReceived;
              this.totalPacketsReceived=totalPacketsReceived; }
            var p = new stPacketInfo(
              "InternetGatewayDevice.LANDevice.1.WLANConfiguration.1.Stats",
              "1000000000","2000000","3000000000","4000000");
            </script>
        """.trimIndent()
        val counters = TrafficCounters.parsePage("/html/status/wlaninfo.asp", wlan)
        assertEquals(1, counters.size)
        assertEquals(3000000000L, counters[0].rxBytes)
        assertEquals(1000000000L, counters[0].txBytes)
        assertEquals(CounterScope.SSID, counters[0].scope)

        val eth = """
            <script>
            function LANStats(domain,txPackets,txBytes,rxPackets,rxBytes)
            { this.domain=domain; this.txPackets=txPackets;
              this.txBytes=txBytes; this.rxPackets=rxPackets;
              this.rxBytes=rxBytes; }
            var e = new LANStats(
              "InternetGatewayDevice.LANDevice.1.LANEthernetInterfaceConfig.1.Stats",
              "100","5000000","200","9000000");
            </script>
        """.trimIndent()
        val lan = TrafficCounters.parsePage("/html/status/ethinfo.asp", eth)
        assertEquals(1, lan.size)
        assertEquals(9000000L, lan[0].rxBytes)
        assertEquals(5000000L, lan[0].txBytes)
        assertEquals(CounterScope.LAN_PORT, lan[0].scope)
    }

    @Test
    fun `empty and garbage pages yield no objects`() {
        assertEquals(0, Parsers.jsObjects("<html><body>404</body></html>").size)
        assertEquals(0, Parsers.labelValues("").size)
    }

    @Test
    fun `WanPPP online status packets dns uptime retained`() {
        val html = """
            <script>
            function WanPPP(domain,Status,ConnectionStatus,Name,ServiceList,
              IPAddress,Gateway,SubnetMask,VlanID,Pri8021,Uptime)
            { this.domain=domain; this.Status=Status;
              this.ConnectionStatus=ConnectionStatus; this.Name=Name;
              this.ServiceList=ServiceList; this.IPAddress=IPAddress;
              this.Gateway=Gateway; this.SubnetMask=SubnetMask;
              this.VlanID=VlanID; this.Pri8021=Pri8021;
              this.Uptime=Uptime; }
            function PONPackageInfo(x,PacketsSent,PacketsReceived)
            { this.PacketsSent=PacketsSent;
              this.PacketsReceived=PacketsReceived; }
            var w = new WanPPP("x","ONLINE","Connected",
              "1_INTERNET_R_VID_1","INTERNET","10.0.0.2","10.0.0.1",
              "255.255.255.255","1","0","11520");
            var p = new PONPackageInfo("x","690371","1814469");
            var DnsServerList = new Array("8.8.8.8","1.1.1.1");
            </script>
        """.trimIndent()
        val wan = RouterClient("192.168.100.1", "u", "p").parseWan(html)!!
        val internet = wan.first { it.isInternet }
        assertEquals(true, internet.isConnected)
        assertEquals(690371L, internet.packetsSent)
        assertEquals(1814469L, internet.packetsReceived)
        assertEquals(listOf("8.8.8.8", "1.1.1.1"), internet.dnsServers)
        assertEquals(11520L, internet.uptimeSeconds)
        assertEquals("1 / 0", internet.vlanId)
    }

    @Test
    fun `traffic candidates are confirmed pages only`() {
        assertEquals(
            listOf(
                "/html/status/wlaninfo.asp",
                "/html/status/ethinfo.asp",
                "/html/status/waninfo.asp",
            ),
            TrafficCounters.staticCandidates,
        )
    }
}
