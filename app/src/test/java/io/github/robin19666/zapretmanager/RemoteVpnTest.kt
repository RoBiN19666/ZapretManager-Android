package io.github.robin19666.zapretmanager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.remote.RemoteVpnPing
import io.github.robin19666.zapretmanager.remote.RemoteVpnPingStore
import io.github.robin19666.zapretmanager.remote.RemoteVpnProfile
import io.github.robin19666.zapretmanager.remote.RemoteVpnStore
import io.github.robin19666.zapretmanager.remote.SingBoxConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class RemoteVpnTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun parsesVlessReality() {
        val link = "vless://123e4567-e89b-12d3-a456-426614174000@example.com:443" +
            "?security=reality&sni=www.google.com&fp=chrome&pbk=abc&sid=01&type=tcp&flow=xtls-rprx-vision" +
            "#Home"
        val profile = RemoteVpnProfile.parseLink(link)
        assertNotNull(profile)
        assertEquals("vless", profile?.protocol)
        assertEquals("example.com", profile?.server)
        assertEquals(443, profile?.port)
        assertTrue(profile?.reality == true)
        assertEquals("abc", profile?.publicKey)
        assertEquals("Home", profile?.name)
    }

    @Test
    fun parsesUrlSafeBase64SubscriptionWithoutPadding() {
        val link = "vless://123e4567-e89b-12d3-a456-426614174000@example.com:443" +
            "?security=tls&sni=example.com#S"
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString((link + "\n").toByteArray())
        val profiles = RemoteVpnProfile.parseSubscription(encoded)
        assertEquals(1, profiles.size)
        assertEquals("example.com", profiles.first().server)
    }

    @Test
    fun keepsPlusInRealityKeyAndReadsAlpn() {
        val link = "vless://123e4567-e89b-12d3-a456-426614174000@example.com:443" +
            "?security=reality&sni=example.com&pbk=ab%2Bcd/ef==&sid=01&type=grpc&serviceName=grpc" +
            "&alpn=h2,http/1.1#R"
        val profile = RemoteVpnProfile.parseLink(link)!!
        assertEquals("ab+cd/ef==", profile.publicKey)
        assertEquals(listOf("h2", "http/1.1"), profile.alpn)
        assertEquals("grpc", profile.serviceName)
    }

    @Test
    fun parsesHysteria2Obfs() {
        val profile = RemoteVpnProfile.parseLink(
            "hysteria2://pass@example.com:443?sni=example.com&obfs=salamander&obfs-password=secret#HY",
        )!!
        assertEquals("salamander", profile.obfs)
        assertEquals("secret", profile.obfsPassword)
    }

    @Test
    fun parsesTrojanWebSocket() {
        val link = "trojan://secret@example.org:8443?security=tls&sni=example.org&type=ws&path=%2Fws&host=cdn.example.org#Work"
        val profile = RemoteVpnProfile.parseLink(link)
        assertNotNull(profile)
        assertEquals("trojan", profile?.protocol)
        assertEquals("/ws", profile?.path)
        assertEquals("cdn.example.org", profile?.host)
        assertEquals("Work", profile?.name)
    }

    @Test
    fun parsesShadowsocks() {
        val userInfo = java.util.Base64.getEncoder().encodeToString("aes-256-gcm:secret".toByteArray())
        val profile = RemoteVpnProfile.parseLink("ss://$userInfo@example.net:8388#SS")
        assertNotNull(profile)
        assertEquals("shadowsocks", profile?.protocol)
        assertEquals("aes-256-gcm", profile?.method)
        assertEquals("secret", profile?.password)
        assertEquals(8388, profile?.port)
    }

    @Test
    fun parsesVmessAndSubscription() {
        val json = JSONObject()
            .put("v", "2")
            .put("ps", "VM")
            .put("add", "vm.example.com")
            .put("port", "443")
            .put("id", "123e4567-e89b-12d3-a456-426614174000")
            .put("aid", "0")
            .put("net", "ws")
            .put("path", "/vm")
            .put("tls", "tls")
            .put("host", "cdn.example.com")
        val vmess = "vmess://" + java.util.Base64.getEncoder().encodeToString(json.toString().toByteArray())
        val profile = RemoteVpnProfile.parseLink(vmess)
        assertEquals("vmess", profile?.protocol)
        assertEquals("ws", profile?.transport)
        assertEquals("/vm", profile?.path)

        val subscription = java.util.Base64.getEncoder().encodeToString(
            (vmess + "\n" +
                "trojan://secret@example.org:8443?security=tls#T").toByteArray(),
        )
        val parsed = RemoteVpnProfile.parseSubscription(subscription)
        assertEquals(2, parsed.size)
    }

    @Test
    fun storeDeduplicatesAndRoundTrips() {
        val link = "vless://123e4567-e89b-12d3-a456-426614174000@example.com:443" +
            "?security=tls&sni=example.com#One"
        val (json, profile) = RemoteVpnStore.addLink("", link)
        assertNotNull(profile)
        val (again, duplicate) = RemoteVpnStore.addLink(json, link)
        assertEquals(1, RemoteVpnStore.profiles(again).size)
        assertNotNull(duplicate)
        val restored = RemoteVpnStore.profiles(again).first()
        assertEquals(profile?.id, restored.id)
        assertEquals("example.com", restored.server)
    }

    @Test
    fun subscriptionMetadataRoundTrips() {
        val sub = io.github.robin19666.zapretmanager.remote.RemoteVpnSubscription(
            name = "tel_homkom",
            url = "https://example.com/sub",
            updatedAt = 1_700_000_000_000L,
            total = 1024L,
            profileIds = listOf("a", "b"),
        )
        val restored = io.github.robin19666.zapretmanager.remote.RemoteVpnSubscription.fromJson(sub.toJson())
        assertEquals("tel_homkom", restored?.name)
        assertEquals(1024L, restored?.total)
        assertEquals(listOf("a", "b"), restored?.profileIds)
    }

    @Test
    fun skipsXhttpProfileThatBreaksWholeSingBoxConfig() {
        val xhttp = RemoteVpnProfile(
            id = "xhttp",
            name = "XHTTP",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            transport = "xhttp",
        )
        val good = xhttp.copy(id = "good", name = "TCP", transport = "tcp")
        val settings = AppSettings(remoteVpnEnabled = true, remoteVpnServices = "YouTube")
        val config = SingBoxConfig.build(context, settings, listOf(xhttp, good))
        assertNotNull(config)
        assertTrue(config!!.contains("remote-good"))
        assertTrue(!config.contains("remote-xhttp"))
        assertEquals(null, SingBoxConfig.build(context, settings, listOf(xhttp)))
    }

    @Test
    fun pingResultsRoundTrip() {
        val encoded = io.github.robin19666.zapretmanager.remote.RemoteVpnPingStore.encode(
            mapOf("a" to 42L, "b" to -1L),
        )
        val decoded = io.github.robin19666.zapretmanager.remote.RemoteVpnPingStore.decode(encoded)
        assertEquals(42L, decoded["a"])
        assertEquals(-1L, decoded["b"])
    }

    @Test
    fun parsesSubscriptionHeaders() {
        val traffic = io.github.robin19666.zapretmanager.remote.RemoteVpnSubscriptionHeaders.traffic(
            "upload=100; download=200; total=1000; expire=1700000000",
        )
        assertEquals(100L, traffic.upload)
        assertEquals(300L, traffic.upload + traffic.download)
        assertEquals(1000L, traffic.total)
        val title = io.github.robin19666.zapretmanager.remote.RemoteVpnSubscriptionHeaders.title(
            "base64:" + java.util.Base64.getEncoder().encodeToString("My VPN".toByteArray()),
        )
        assertEquals("My VPN", title)
    }

    @Test
    fun parsesMultipleLinksAndRenamesProfile() {
        val a = "vless://123e4567-e89b-12d3-a456-426614174000@a.example:443?security=tls&sni=a.example#A"
        val b = "trojan://secret@b.example:8443?security=tls#B"
        val links = RemoteVpnProfile.parseLinks("$a\n\n$b\n")
        assertEquals(2, links.size)
        val (json, added) = RemoteVpnStore.addAll("", links)
        assertEquals(2, added)
        val renamed = RemoteVpnStore.merge(json, links.first().copy(name = "Мой сервер"))
        val profile = RemoteVpnStore.profiles(renamed).first { it.id == links.first().id }
        assertEquals("Мой сервер", profile.name)
    }

    @Test
    fun importIsCappedAtSafeProfileCount() {
        val links = (0 until 250).joinToString("\n") {
            "trojan://secret@example.com:443?sni=example.com#Profile-$it"
        }
        assertEquals(RemoteVpnProfile.MAX_IMPORT_PROFILES, RemoteVpnProfile.parseLinks(links).size)
        assertEquals(RemoteVpnProfile.MAX_IMPORT_PROFILES, RemoteVpnProfile.parseSubscription(links).size)

        val history = RemoteVpnProfile.parseLinks(links)
        val (saved, added) = RemoteVpnStore.addAll("", history)
        assertEquals(30, added)
        assertEquals(30, RemoteVpnStore.profiles(saved).size)
    }

    @Test
    fun configRoutesSelectedServicesToRemoteAndRestToByedpi() {
        val profile = RemoteVpnProfile(
            id = "p1",
            name = "Test",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnActiveId = "p1",
            remoteVpnAuto = false,
        )
        val config = SingBoxConfig.build(context, settings, listOf(profile))
        assertNotNull(config)
        val root = JSONObject(config!!)
        assertEquals(2080, root.getJSONArray("inbounds").getJSONObject(0).getInt("listen_port"))
        val route = root.getJSONObject("route")
        assertEquals("byedpi", route.getString("final"))
        val rules = route.getJSONArray("rules")
        val rule = (0 until rules.length())
            .map { rules.getJSONObject(it) }
            .first { it.optString("outbound") == "proxy" }
        assertEquals("proxy", rule.getString("outbound"))
        assertTrue(rule.getJSONArray("domain_suffix").length() > 0)
    }

    @Test
    fun fullVpnHijacksDnsToDohThroughRemote() {
        val profile = RemoteVpnProfile(
            id = "p1",
            name = "Test",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnAllTraffic = true,
            remoteVpnAuto = false,
            remoteVpnActiveId = "p1",
        )
        val root = JSONObject(
            SingBoxConfig.build(context, settings, listOf(profile), dnsPort = 5353)!!,
        )
        val route = root.getJSONObject("route")
        assertEquals("proxy", route.getString("final"))
        val rules = route.getJSONArray("rules")
        val dnsRule = (0 until rules.length())
            .map { rules.getJSONObject(it) }
            .first { it.optString("action") == "hijack-dns" }
        assertEquals(53, dnsRule.getInt("port"))
        assertTrue(!dnsRule.has("outbound"))
        val dnsServer = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("https", dnsServer.getString("type"))
        assertEquals("proxy", dnsServer.getString("detour"))
        assertEquals("1.1.1.1", dnsServer.getString("server"))
    }

    @Test
    fun balanceModeStartsWithActiveProfile() {
        val dead = RemoteVpnProfile(
            id = "dead",
            name = "Dead",
            protocol = "vless",
            server = "150.241.94.115",
            port = 17477,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
        )
        val active = dead.copy(
            id = "active",
            name = "Active",
            server = "nh3.example.com",
            port = 57821,
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnAllTraffic = true,
            remoteVpnBalance = true,
            remoteVpnActiveId = "active",
        )

        fun firstProxyOutbound(config: String) = JSONObject(config)
            .getJSONArray("outbounds")
            .let { array -> (0 until array.length()).map { array.getJSONObject(it) } }
            .first { it.optString("tag") == "proxy" }
            .getJSONArray("outbounds")
            .getString(0)

        assertEquals(
            "remote-active",
            firstProxyOutbound(SingBoxConfig.build(context, settings, listOf(dead, active))!!),
        )
        assertEquals(
            "remote-active",
            firstProxyOutbound(SingBoxConfig.buildRemoteOnly(context, settings, listOf(dead, active))!!),
        )
    }

    @Test
    fun autoUsesUrlTestWithByedpiAndRemotePerService() {
        val profile = RemoteVpnProfile(
            id = "p1",
            name = "Test",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnActiveId = "p1",
            remoteVpnAuto = true,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        var auto: JSONObject? = null
        for (i in 0 until outbounds.length()) {
            val item = outbounds.getJSONObject(i)
            if (item.optString("tag") == "auto-youtube") auto = item
        }
        assertNotNull(auto)
        assertEquals("urltest", auto?.getString("type"))
        val tags = (0 until auto!!.getJSONArray("outbounds").length())
            .map { auto.getJSONArray("outbounds").getString(it) }
        assertTrue(tags.contains("byedpi"))
        assertTrue(tags.contains("remote-p1"))
        assertTrue(auto.getString("url").startsWith("https://"))
        val rules = root.getJSONObject("route").getJSONArray("rules")
        val rule = (0 until rules.length())
            .map { rules.getJSONObject(it) }
            .first { it.optString("outbound") == "auto-youtube" }
        assertEquals("auto-youtube", rule.getString("outbound"))
    }

    @Test
    fun configHasBootstrapDnsSoSingBoxCanResolveServerDomains() {
        val profile = RemoteVpnProfile(
            id = "p1",
            name = "Test",
            protocol = "vless",
            server = "nh2.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "music.example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnActiveId = "p1",
            remoteVpnAuto = false,
            vpnDns = "8.8.8.8",
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val dns = root.getJSONObject("dns")
        assertEquals("prefer_ipv4", dns.getString("strategy"))
        val server = dns.getJSONArray("servers").getJSONObject(0)
        assertEquals("https", server.getString("type"))
        assertEquals("8.8.8.8", server.getString("server"))
        assertEquals("byedpi", server.getString("detour"))
        assertEquals("dns-bootstrap", root.getJSONObject("route").getString("default_domain_resolver"))
    }

    @Test
    fun remoteOnlyConfigAlsoHasDnsAndByedpiForItsDetour() {
        val profile = RemoteVpnProfile(
            id = "p1",
            name = "Test",
            protocol = "vless",
            server = "nh2.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "music.example.com",
        )
        val settings = AppSettings(remoteVpnEnabled = true, remoteVpnActiveId = "p1")
        val root = JSONObject(SingBoxConfig.buildRemoteOnly(context, settings, listOf(profile))!!)
        assertEquals("proxy", root.getJSONObject("route").getString("final"))
        assertEquals("dns-bootstrap", root.getJSONObject("route").getString("default_domain_resolver"))
        val outbounds = root.getJSONArray("outbounds")
        val tags = (0 until outbounds.length()).map { outbounds.getJSONObject(it).getString("tag") }
        assertTrue(tags.contains("byedpi"))
        assertTrue(tags.contains("remote-p1"))
        assertEquals(
            "byedpi",
            root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("detour"),
        )
    }

    @Test
    fun resolvedServerAddressKeepsOriginalNameForTlsSni() {
        val profile = RemoteVpnProfile(
            id = "vm",
            name = "VM",
            protocol = "vmess",
            server = "vm.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "",
            transport = "ws",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "vm",
            remoteVpnAuto = false,
        )
        val root = JSONObject(
            SingBoxConfig.build(
                context,
                settings,
                listOf(profile),
                resolvedServers = mapOf("vm.example.com" to "203.0.113.7"),
            )!!,
        )
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-vm" }
        assertEquals("203.0.113.7", remote.getString("server"))
        assertEquals("vm.example.com", remote.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun ipv6ServerLiteralLosesUriBrackets() {
        val profile = RemoteVpnProfile(
            id = "v6",
            name = "IPv6",
            protocol = "trojan",
            server = "[2001:db8::1]",
            port = 443,
            password = "secret",
            tls = true,
            sni = "example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "v6",
            remoteVpnAuto = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-v6" }
        assertEquals("2001:db8::1", remote.getString("server"))
    }

    @Test
    fun plainWebSocketKeepsTransportWithoutTls() {
        val profile = RemoteVpnProfile(
            id = "plainws",
            name = "Plain WS",
            protocol = "vmess",
            server = "example.com",
            port = 80,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = false,
            transport = "ws",
            path = "/ws",
            host = "cdn.example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "plainws",
            remoteVpnAuto = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-plainws" }
        assertEquals("ws", remote.getJSONObject("transport").getString("type"))
        assertTrue(!remote.has("tls"))
    }

    @Test
    fun webSocketWithoutHostUsesSniInsteadOfResolvedIp() {
        val profile = RemoteVpnProfile(
            id = "wss",
            name = "WSS",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "cdn.example.com",
            transport = "ws",
            path = "/ws",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "wss",
            remoteVpnAuto = false,
        )
        val root = JSONObject(
            SingBoxConfig.build(
                context,
                settings,
                listOf(profile),
                resolvedServers = mapOf("example.com" to "1.2.3.4"),
            )!!,
        )
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-wss" }
        assertEquals("1.2.3.4", remote.getString("server"))
        assertEquals(
            "cdn.example.com",
            remote.getJSONObject("transport").getJSONObject("headers").getString("Host"),
        )
    }

    @Test
    fun webSocketExplicitHostStillWinsOverSni() {
        val profile = RemoteVpnProfile(
            id = "wss2",
            name = "WSS2",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "cdn.example.com",
            transport = "ws",
            path = "/ws",
            host = "ws.example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "wss2",
            remoteVpnAuto = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-wss2" }
        assertEquals(
            "ws.example.com",
            remote.getJSONObject("transport").getJSONObject("headers").getString("Host"),
        )
    }

    @Test
    fun httpUpgradeWithoutHostUsesSni() {
        val profile = RemoteVpnProfile(
            id = "up",
            name = "Upgrade",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "cdn.example.com",
            transport = "httpupgrade",
            path = "/up",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "up",
            remoteVpnAuto = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-up" }
        assertEquals("cdn.example.com", remote.getJSONObject("transport").getString("host"))
    }

    @Test
    fun rawTransportAliasBecomesPlainTcp() {
        val profile = RemoteVpnProfile(
            id = "raw",
            name = "Raw",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
            transport = "raw",
        )
        assertTrue(profile.supportedBySingBox)
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "raw",
            remoteVpnAuto = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-raw" }
        assertTrue(!remote.has("transport"))
    }

    @Test
    fun unknownTransportProfileIsSkippedWithoutBreakingConfig() {
        val broken = RemoteVpnProfile(
            id = "split",
            name = "SplitHTTP",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            transport = "splithttp",
        )
        assertTrue(!broken.supportedBySingBox)
        val settings = AppSettings(remoteVpnEnabled = true, remoteVpnAuto = false)
        assertEquals(null, SingBoxConfig.build(context, settings, listOf(broken)))
    }

    @Test
    fun splitModeSniffsDomainBeforeDomainRules() {
        val profile = RemoteVpnProfile(
            id = "split",
            name = "Split",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
            transport = "ws",
            path = "/ws",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "split",
            remoteVpnAuto = false,
            remoteVpnAllTraffic = false,
            remoteVpnDomains = "youtube.com",
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val rules = root.getJSONObject("route").getJSONArray("rules")
        assertEquals("sniff", rules.getJSONObject(1).getString("action"))
        assertEquals("proxy", rules.getJSONObject(2).getString("outbound"))
        assertEquals(
            "youtube.com",
            rules.getJSONObject(2).getJSONArray("domain_suffix").getString(0),
        )
    }

    @Test
    fun dnsForSingBoxUsesLocalForwarderInsteadOfSingleDoH() {
        val profile = RemoteVpnProfile(
            id = "p1",
            name = "Test",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "p1",
            remoteVpnAuto = false,
        )
        val root = JSONObject(
            SingBoxConfig.build(context, settings, listOf(profile), listenPort = 2081, dnsPort = 5353)!!,
        )
        val dns = root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals("udp", dns.getString("type"))
        assertEquals("127.0.0.1", dns.getString("server"))
        assertEquals(5353, dns.getInt("server_port"))
        assertTrue(!dns.has("detour"))
        val inbounds = root.getJSONArray("inbounds")
        assertTrue(
            (0 until inbounds.length())
                .none { inbounds.getJSONObject(it).optString("tag") == "probe" },
        )
    }

    @Test
    fun dnsFailoverUpstreamsAreParsedDeduplicatedAndHaveDefaults() {
        val upstreams = io.github.robin19666.zapretmanager.remote.DnsForwarder.upstreams(
            "1.1.1.1, 8.8.8.8:5353, 1.1.1.1",
            "",
        )
        assertEquals(2, upstreams.size)
        assertEquals("1.1.1.1", upstreams[0].address?.hostAddress)
        assertEquals(53, upstreams[0].port)
        assertEquals("8.8.8.8", upstreams[1].address?.hostAddress)
        assertEquals(5353, upstreams[1].port)

        val defaults = io.github.robin19666.zapretmanager.remote.DnsForwarder.upstreams("", "")
        assertTrue(defaults.size >= 2)
    }

    @Test
    fun linkAllowInsecureIsIgnoredWithoutGlobalToggle() {
        val profile = RemoteVpnProfile.parseLink(
            "trojan://secret@example.com:443?sni=example.com&allowInsecure=1#Self-signed",
        )!!
        val unsafe = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = profile.id,
            remoteVpnAuto = false,
            remoteVpnAllowInsecure = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, unsafe, listOf(profile))!!)
        val outbounds = root.getJSONArray("outbounds")
        val remote = (0 until outbounds.length())
            .map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-${profile.id}" }
        assertTrue(!remote.getJSONObject("tls").optBoolean("insecure", false))

        val confirmed = unsafe.copy(remoteVpnAllowInsecure = true)
        val confirmedRoot = JSONObject(SingBoxConfig.build(context, confirmed, listOf(profile))!!)
        val confirmedOutbounds = confirmedRoot.getJSONArray("outbounds")
        val confirmedRemote = (0 until confirmedOutbounds.length())
            .map { confirmedOutbounds.getJSONObject(it) }
            .first { it.optString("tag") == "remote-${profile.id}" }
        assertTrue(confirmedRemote.getJSONObject("tls").getBoolean("insecure"))
    }

    @Test
    fun hysteria2ConfigOmitsUtlsBecauseQuicSupportsOnlyEch() {
        val profile = RemoteVpnProfile(
            id = "hy2",
            name = "HY2",
            protocol = "hysteria2",
            server = "nh2.example.com",
            port = 11015,
            password = "secret",
            tls = true,
            sni = "nh2.example.com",
            fingerprint = "chrome",
            alpn = listOf("h3"),
        )
        assertTrue(profile.usesQuic)
        val settings = AppSettings(remoteVpnEnabled = true, remoteVpnActiveId = "hy2", remoteVpnAuto = false)
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(profile))!!)
        val remote = (0 until root.getJSONArray("outbounds").length())
            .map { root.getJSONArray("outbounds").getJSONObject(it) }
            .first { it.optString("tag") == "remote-hy2" }
        val tls = remote.getJSONObject("tls")
        assertTrue(!tls.has("utls"))
        assertTrue(!tls.has("reality"))
        assertEquals("h3", tls.getJSONArray("alpn").getString(0))
        assertEquals("nh2.example.com", tls.getString("server_name"))
    }

    @Test
    fun quicTransportOmitsUtlsWhileTcpTlsKeepsIt() {
        val quic = RemoteVpnProfile(
            id = "quic",
            name = "QUIC",
            protocol = "vless",
            server = "example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            reality = true,
            publicKey = "key",
            transport = "quic",
            fingerprint = "chrome",
        )
        val tcp = RemoteVpnProfile(
            id = "tcp",
            name = "TCP",
            protocol = "vless",
            server = "example.org",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            fingerprint = "chrome",
        )
        assertTrue(quic.usesQuic)
        assertTrue(!tcp.usesQuic)
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "tcp",
            remoteVpnAuto = false,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(quic, tcp))!!)
        val outbounds = (0 until root.getJSONArray("outbounds").length())
            .map { root.getJSONArray("outbounds").getJSONObject(it) }
        val quicTls = outbounds.first { it.optString("tag") == "remote-quic" }.getJSONObject("tls")
        assertTrue(!quicTls.has("utls"))
        assertTrue(!quicTls.has("reality"))
        val tcpTls = outbounds.first { it.optString("tag") == "remote-tcp" }.getJSONObject("tls")
        assertEquals("chrome", tcpTls.getJSONObject("utls").getString("fingerprint"))
    }

    @Test
    fun pingConfigCreatesInboundPerProfileAndRoutesToItsOutbound() {
        val hy2 = RemoteVpnProfile(
            id = "hy2",
            name = "HY2",
            protocol = "hysteria2",
            server = "nh2.example.com",
            port = 11015,
            password = "secret",
            tls = true,
            sni = "nh2.example.com",
            fingerprint = "chrome",
            alpn = listOf("h3"),
        )
        val tcp = RemoteVpnProfile(
            id = "tcp",
            name = "TCP",
            protocol = "vless",
            server = "example.org",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            fingerprint = "chrome",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "hy2",
            remoteVpnAuto = false,
        )
        val root = JSONObject(
            SingBoxConfig.buildPing(
                settings,
                listOf(hy2, tcp),
                mapOf("hy2" to 21001, "tcp" to 21002),
                resolvedServers = mapOf("nh2.example.com" to "203.0.113.7"),
            )!!,
        )

        val inbounds = root.getJSONArray("inbounds")
        assertEquals(2, inbounds.length())
        val ports = (0 until inbounds.length()).associate { index ->
            val inbound = inbounds.getJSONObject(index)
            inbound.getString("tag") to inbound.getInt("listen_port")
        }
        assertEquals(21001, ports["ping-hy2"])
        assertEquals(21002, ports["ping-tcp"])

        val route = root.getJSONObject("route")
        assertEquals("direct", route.getString("final"))
        val rules = (0 until route.getJSONArray("rules").length())
            .map { route.getJSONArray("rules").getJSONObject(it) }
            .associateBy { it.getJSONArray("inbound").getString(0) }
        assertEquals("remote-hy2", rules["ping-hy2"]?.getString("outbound"))
        assertEquals("remote-tcp", rules["ping-tcp"]?.getString("outbound"))

        val outbounds = (0 until root.getJSONArray("outbounds").length())
            .map { root.getJSONArray("outbounds").getJSONObject(it) }
        val hy2Outbound = outbounds.first { it.getString("tag") == "remote-hy2" }
        assertTrue(!hy2Outbound.getJSONObject("tls").has("utls"))
    }

    @Test
    fun tcpPingDoesNotPretendQuicProfileIsDown() {
        val hy2 = RemoteVpnProfile(
            id = "hy2",
            name = "HY2",
            protocol = "hysteria2",
            server = "nh2.example.com",
            port = 11015,
            password = "secret",
            tls = true,
            sni = "nh2.example.com",
        )
        assertEquals(null, RemoteVpnPing.tcp(hy2))
    }

    @Test
    fun balancePutsPingedProfilesFirstAndUsesSameTestAddress() {
        val dead = RemoteVpnProfile(
            id = "dead",
            name = "Dead",
            protocol = "vless",
            server = "dead.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "dead.example.com",
        )
        val unknown = RemoteVpnProfile(
            id = "unknown",
            name = "Unknown",
            protocol = "vless",
            server = "unknown.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "unknown.example.com",
        )
        val healthy = RemoteVpnProfile(
            id = "healthy",
            name = "Healthy",
            protocol = "vless",
            server = "healthy.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "healthy.example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "dead",
            remoteVpnAuto = false,
            remoteVpnBalance = true,
            remoteVpnPings = RemoteVpnPingStore.encode(
                mapOf("healthy" to 25L, "dead" to -1L),
            ),
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(dead, unknown, healthy))!!)
        val proxy = (0 until root.getJSONArray("outbounds").length())
            .map { root.getJSONArray("outbounds").getJSONObject(it) }
            .first { it.optString("tag") == "proxy" }
        assertEquals("urltest", proxy.getString("type"))
        assertEquals(SingBoxConfig.HEALTH_TEST_URL, proxy.getString("url"))
        val tags = (0 until proxy.getJSONArray("outbounds").length())
            .map { proxy.getJSONArray("outbounds").getString(it) }
        assertEquals(listOf("remote-healthy", "remote-unknown", "remote-dead"), tags)
    }

    @Test
    fun balanceWithoutPingResultsKeepsActiveProfileFirst() {
        val first = RemoteVpnProfile(
            id = "first",
            name = "First",
            protocol = "vless",
            server = "first.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "first.example.com",
        )
        val active = RemoteVpnProfile(
            id = "active",
            name = "Active",
            protocol = "vless",
            server = "active.example.com",
            port = 443,
            uuid = "123e4567-e89b-12d3-a456-426614174000",
            tls = true,
            sni = "active.example.com",
        )
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnActiveId = "active",
            remoteVpnAuto = false,
            remoteVpnBalance = true,
        )
        val root = JSONObject(SingBoxConfig.build(context, settings, listOf(first, active))!!)
        val proxy = (0 until root.getJSONArray("outbounds").length())
            .map { root.getJSONArray("outbounds").getJSONObject(it) }
            .first { it.optString("tag") == "proxy" }
        val tags = (0 until proxy.getJSONArray("outbounds").length())
            .map { proxy.getJSONArray("outbounds").getString(it) }
        assertEquals(listOf("remote-active", "remote-first"), tags)
    }
}
