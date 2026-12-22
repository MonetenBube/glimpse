package app.glimpse.providers

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.TelephonyManager
import android.telephony.euicc.EuiccManager
import app.glimpse.R
import app.glimpse.model.Device
import app.glimpse.model.DisplayHint
import app.glimpse.model.Signal
import app.glimpse.model.SignalCategory
import app.glimpse.model.str
import kotlinx.coroutines.delay
import java.net.URI
import java.net.SocketTimeoutException
import java.net.Socket
import java.net.InetSocketAddress
import java.net.InetAddress
import java.net.Inet4Address
import java.net.DatagramSocket
import java.net.DatagramPacket
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

object NetworkProvider : SignalProvider {
    override val category = SignalCategory.NETWORK

    private fun transports(caps: NetworkCapabilities): List<String> = listOf(
        NetworkCapabilities.TRANSPORT_WIFI to "Wi-Fi",
        NetworkCapabilities.TRANSPORT_CELLULAR to str(R.string.net_network_transport_cellular_value),
        NetworkCapabilities.TRANSPORT_ETHERNET to "Ethernet",
        NetworkCapabilities.TRANSPORT_VPN to "VPN",
        NetworkCapabilities.TRANSPORT_BLUETOOTH to "Bluetooth",
    ).filter { caps.hasTransport(it.first) }.map { it.second }

    @Suppress("DEPRECATION")
    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val lp = net?.let { cm.getLinkProperties(it) }

        add("transport", str(R.string.net_network_transport_name), str(R.string.net_network_transport_why)) {
            caps?.let { transports(it).joinToString(" + ") } ?: str(R.string.net_network_transport_offline_value)
        }
        add("vpn", str(R.string.net_network_vpn_name), str(R.string.net_network_vpn_why)) {
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        }
        add("interface", str(R.string.net_network_interface_name), str(R.string.net_network_interface_why)) { lp?.interfaceName }
        tags("addresses", str(R.string.net_network_addresses_name), str(R.string.net_network_addresses_why)) {
            lp?.linkAddresses?.map { it.toString() }
        }
        tags("dns", str(R.string.net_network_dns_name), str(R.string.net_network_dns_why)) {
            lp?.dnsServers?.map { it.hostAddress ?: it.toString() }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            add("privateDns", str(R.string.net_network_private_dns_name), str(R.string.net_network_private_dns_why)) {
                lp?.let {
                    if (it.isPrivateDnsActive) {
                        it.privateDnsServerName ?: str(R.string.net_network_private_dns_auto_value)
                    } else {
                        str(R.string.common_off)
                    }
                }
            }
        }
        add("domains", str(R.string.net_network_domains_name), str(R.string.net_network_domains_why)) { lp?.domains }
        add("proxy", str(R.string.net_network_proxy_name), str(R.string.net_network_proxy_why)) {
            lp?.httpProxy?.let { "${it.host}:${it.port}" } ?: str(R.string.net_network_proxy_none_value)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            add("mtu", str(R.string.net_network_mtu_name), str(R.string.net_network_mtu_why)) { lp?.mtu?.takeIf { it > 0 } }
        }
        pairs("bandwidth", str(R.string.net_network_bandwidth_name), str(R.string.net_network_bandwidth_why), DisplayHint.COMPOUND) {
            caps?.let {
                listOf(
                    str(R.string.net_network_bandwidth_down_label) to "${it.linkDownstreamBandwidthKbps / 1000} Mbps",
                    str(R.string.net_network_bandwidth_up_label) to "${it.linkUpstreamBandwidthKbps / 1000} Mbps",
                )
            }
        }
        pairs("data", str(R.string.net_network_data_name), str(R.string.net_network_data_why), DisplayHint.COMPOUND) {
            listOf(
                str(R.string.net_network_data_metered_label) to cm.isActiveNetworkMetered,
                str(R.string.net_network_data_saver_label) to when (cm.restrictBackgroundStatus) {
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> str(R.string.common_on)
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> str(R.string.net_network_data_saver_exempt_value)
                    else -> str(R.string.common_off)
                },
            )
        }
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            pairs("wifi", str(R.string.net_network_wifi_name), str(R.string.net_network_wifi_why)) {
                val info = wifi.connectionInfo
                listOf(
                    str(R.string.net_network_wifi_band_label) to when (info.frequency) {
                        in 2400..2500 -> "2.4 GHz"
                        in 4900..5900 -> "5 GHz"
                        in 5925..7125 -> "6 GHz"
                        else -> null
                    },
                    str(R.string.net_network_wifi_frequency_label) to "${info.frequency} MHz",
                    str(R.string.net_network_wifi_signal_label) to "${info.rssi} dBm",
                    str(R.string.net_network_wifi_link_speed_label) to "${info.linkSpeed} Mbps",
                    str(R.string.net_network_wifi_standard_label) to if (Build.VERSION.SDK_INT >= 30) wifiStandard(info.wifiStandard) else null,
                    str(R.string.net_network_wifi_network_name_label) to info.ssid,
                )
            }
        }
        pairs("wifiHardware", str(R.string.net_network_wifi_hardware_name), str(R.string.net_network_wifi_hardware_why)) {
            listOf(
                "5 GHz" to wifi.is5GHzBandSupported,
                "6 GHz" to if (Build.VERSION.SDK_INT >= 30) wifi.is6GHzBandSupported else null,
                "Wi-Fi 6" to if (Build.VERSION.SDK_INT >= 30) wifi.isWifiStandardSupported(ScanResult.WIFI_STANDARD_11AX) else null,
                "Wi-Fi 7" to if (Build.VERSION.SDK_INT >= 33) wifi.isWifiStandardSupported(ScanResult.WIFI_STANDARD_11BE) else null,
            )
        }
        tags("interfaces", str(R.string.net_network_interfaces_name), str(R.string.net_network_interfaces_why)) {
            NetworkInterface.getNetworkInterfaces()?.toList()?.filter { runCatching { it.isUp }.getOrDefault(false) }?.map { it.name }
        }
    }

    private fun wifiStandard(standard: Int): String = when (standard) {
        ScanResult.WIFI_STANDARD_LEGACY -> "802.11a/b/g"
        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4"
        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5"
        ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6"
        8 -> "Wi-Fi 7"
        else -> str(R.string.common_unknown)
    }
}

object CarrierProvider : SignalProvider {
    override val category = SignalCategory.CARRIER

    override suspend fun collect(ctx: Context): List<Signal> = buildSignals(category) {
        val noun = Device.noun
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        if (tm == null || !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            add("none", str(R.string.net_carrier_none_name), str(R.string.net_carrier_none_why, noun)) {
                str(R.string.common_not_present)
            }
            return@buildSignals
        }
        add("phoneType", str(R.string.net_carrier_phone_type_name), str(R.string.net_carrier_phone_type_why)) {
            when (tm.phoneType) {
                TelephonyManager.PHONE_TYPE_GSM -> "GSM"
                TelephonyManager.PHONE_TYPE_CDMA -> "CDMA"
                TelephonyManager.PHONE_TYPE_SIP -> "SIP"
                else -> str(R.string.net_carrier_phone_type_none_value)
            }
        }
        add("network", str(R.string.net_carrier_network_name), str(R.string.net_carrier_network_why, noun)) {
            tm.networkOperatorName.takeIf { it.isNotBlank() }?.let { "$it (${tm.networkOperator})" }
        }
        add("networkCountry", str(R.string.net_carrier_network_country_name), str(R.string.net_carrier_network_country_why)) {
            tm.networkCountryIso.uppercase().takeIf { it.isNotBlank() }
        }
        add("sim", str(R.string.net_carrier_sim_name), str(R.string.net_carrier_sim_why)) {
            tm.simOperatorName.takeIf { it.isNotBlank() }?.let { "$it (${tm.simOperator})" }
        }
        add("simCountry", str(R.string.net_carrier_sim_country_name), str(R.string.net_carrier_sim_country_why)) {
            tm.simCountryIso.uppercase().takeIf { it.isNotBlank() }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            add("carrierId", str(R.string.net_carrier_carrier_id_name), str(R.string.net_carrier_carrier_id_why)) {
                tm.simCarrierIdName?.let { "$it (${tm.simCarrierId})" }
            }
        }
        add("simState", str(R.string.net_carrier_sim_state_name), str(R.string.net_carrier_sim_state_why)) {
            when (tm.simState) {
                TelephonyManager.SIM_STATE_READY -> str(R.string.net_carrier_sim_state_ready_value)
                TelephonyManager.SIM_STATE_ABSENT -> str(R.string.net_carrier_sim_state_absent_value)
                TelephonyManager.SIM_STATE_PIN_REQUIRED -> str(R.string.net_carrier_sim_state_pin_value)
                TelephonyManager.SIM_STATE_PUK_REQUIRED -> str(R.string.net_carrier_sim_state_puk_value)
                TelephonyManager.SIM_STATE_NETWORK_LOCKED -> str(R.string.net_carrier_sim_state_network_locked_value)
                else -> str(R.string.common_unknown)
            }
        }
        add("roaming", str(R.string.net_carrier_roaming_name), str(R.string.net_carrier_roaming_why)) { tm.isNetworkRoaming }
        add("slots", str(R.string.net_carrier_slots_name), str(R.string.net_carrier_slots_why, noun)) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 30) tm.activeModemCount else tm.phoneCount
        }
        if (Build.VERSION.SDK_INT >= 28) {
            add("esim", str(R.string.net_carrier_esim_name), str(R.string.net_carrier_esim_why, noun)) {
                ctx.getSystemService(EuiccManager::class.java)?.isEnabled ?: false
            }
        }
        pairs("capabilities", str(R.string.net_carrier_capabilities_name), str(R.string.net_carrier_capabilities_why)) {
            listOf(
                str(R.string.net_carrier_capabilities_voice_label) to tm.isVoiceCapable,
                "SMS" to tm.isSmsCapable,
                str(R.string.net_carrier_capabilities_privileges_label) to tm.hasCarrierPrivileges(),
            )
        }
    }
}

object LocalNetworkProvider : SignalProvider {
    override val category = SignalCategory.LOCAL_NETWORK

    /** Service type to label. A getter so the labels follow the current language. */
    private val serviceTypes: List<Pair<String, String>>
        get() = listOf(
            "_googlecast._tcp" to str(R.string.net_localnet_svc_googlecast_name),
            "_androidtvremote2._tcp" to "Android TV",
            "_airplay._tcp" to "AirPlay",
            "_raop._tcp" to str(R.string.net_localnet_svc_raop_name),
            "_companion-link._tcp" to str(R.string.net_localnet_svc_companion_name),
            "_spotify-connect._tcp" to "Spotify Connect",
            "_sonos._tcp" to "Sonos",
            "_amzn-wplay._tcp" to "Amazon Fire TV",
            "_hap._tcp" to str(R.string.net_localnet_svc_hap_name),
            "_matter._tcp" to str(R.string.net_localnet_svc_matter_name),
            "_hue._tcp" to "Philips Hue",
            "_ipp._tcp" to str(R.string.net_localnet_svc_ipp_name),
            "_smb._tcp" to str(R.string.net_localnet_svc_smb_name),
            "_workstation._tcp" to str(R.string.net_localnet_svc_workstation_name),
            "_ssh._tcp" to str(R.string.net_localnet_svc_ssh_name),
            "_http._tcp" to str(R.string.net_localnet_svc_http_name),
        )

    /** Android allows an app 10 searches at a time up to Android 14, and 200 from Android 15. */
    private val searchesAtOnce: Int get() = if (Build.VERSION.SDK_INT >= 35) serviceTypes.size else 8

    override suspend fun collect(ctx: Context): List<Signal> = coroutineScope {
        // UPnP runs alongside the mDNS scan below, which takes five to eight seconds.
        val upnpJob = async { runCatching { Ssdp.discover() }.getOrDefault(emptyList()) }
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val found = ConcurrentHashMap<String, MutableSet<String>>()
        val failed = ConcurrentHashMap.newKeySet<String>()
        val lock = wifi.createMulticastLock("glimpse-scan").apply { setReferenceCounted(false) }
        val listeners = serviceTypes.map { (type, _) ->
            object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) {
                    val name = info.serviceName.replace("\\032", " ")
                    found.getOrPut(type) { ConcurrentHashMap.newKeySet() }.add(name)
                }

                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    failed += type
                }

                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit
                override fun onServiceLost(info: NsdServiceInfo?) = Unit
            }
        }
        val rounds = serviceTypes.zip(listeners).chunked(searchesAtOnce)
        val upnp: List<Ssdp.UpnpDevice>
        try {
            runCatching { lock.acquire() }
            for (round in rounds) {
                val started = mutableListOf<NsdManager.DiscoveryListener>()
                try {
                    round.forEach { (type, listener) ->
                        runCatching {
                            nsd.discoverServices(type.first, NsdManager.PROTOCOL_DNS_SD, listener)
                            started += listener
                        }.onFailure { failed += type.first }
                    }
                    delay(if (rounds.size == 1) 5_000L else 4_000L)
                } finally {
                    started.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
                }
            }
            upnp = upnpJob.await()
        } finally {
            runCatching { lock.release() }
        }
        val gateway = runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            cm.getLinkProperties(cm.activeNetwork)?.routes
                ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress
        }.getOrNull()

        val total = found.values.sumOf { it.size } + upnp.size
        buildSignals(category) {
            add("total", str(R.string.net_localnet_total_name), str(R.string.net_localnet_total_why)) { total }
            if (total == 0) {
                add("none", str(R.string.net_localnet_none_name), str(R.string.net_localnet_none_why)) {
                    str(R.string.net_localnet_none_value)
                }
            }
            upnp.forEachIndexed { i, d ->
                val router = d.isRouter || d.host == gateway
                val title = d.friendlyName
                    ?: listOfNotNull(d.manufacturer, d.model).joinToString(" ").ifEmpty { d.host }
                pairs(
                    "upnp.$i", if (router) str(R.string.net_localnet_upnp_router_name, title) else title,
                    str(R.string.net_localnet_upnp_why),
                ) {
                    listOf(
                        str(R.string.net_localnet_upnp_type_label) to
                            (if (router) str(R.string.net_localnet_upnp_type_router_value) else Ssdp.typeLabel(d.type)),
                        str(R.string.net_localnet_upnp_maker_label) to d.manufacturer,
                        str(R.string.net_localnet_upnp_model_label) to
                            listOfNotNull(d.model, d.modelNumber).distinct().joinToString(" ").ifEmpty { null },
                        str(R.string.net_localnet_upnp_serial_label) to d.serial,
                        str(R.string.net_localnet_upnp_software_label) to d.server,
                        str(R.string.net_localnet_upnp_address_label) to d.host,
                    )
                }
            }
            for ((type, label) in serviceTypes) {
                val names = found[type]?.sorted() ?: continue
                tags("svc.$type", label, str(R.string.net_localnet_svc_why, type)) { names }
            }
            if (failed.size == serviceTypes.size) {
                add("blocked", str(R.string.net_localnet_blocked_name), str(R.string.net_localnet_blocked_why)) {
                    str(R.string.net_localnet_blocked_value)
                }
            }
        }
    }
}

/**
 * Finds UPnP devices such as smart TVs, speakers, media servers, and routers with an
 * SSDP search, then reads each one's self-description. Descriptions are only fetched
 * from the private address that answered, over a plain socket.
 */
object Ssdp {
    data class UpnpDevice(
        val host: String,
        val friendlyName: String?,
        val manufacturer: String?,
        val model: String?,
        val modelNumber: String?,
        val serial: String?,
        val type: String?,
        val server: String?,
    ) {
        val isRouter: Boolean get() = type?.contains("InternetGatewayDevice", ignoreCase = true) == true
        val completeness: Int get() = listOf(friendlyName, manufacturer, model, serial).count { it != null }
    }

    private const val GROUP = "239.255.255.250"

    suspend fun discover(listenMs: Long = 3_000): List<UpnpDevice> = withContext(Dispatchers.IO) {
        val answers = LinkedHashMap<String, Pair<String, String?>>() // location -> (address, SERVER header)
        DatagramSocket().use { socket ->
            socket.soTimeout = 400
            val search = "M-SEARCH * HTTP/1.1\r\nHOST: $GROUP:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n".toByteArray()
            val group = InetAddress.getByName(GROUP)
            repeat(2) { socket.send(DatagramPacket(search, search.size, group, 1900)) }
            val buffer = ByteArray(4096)
            val end = System.currentTimeMillis() + listenMs
            while (System.currentTimeMillis() < end && answers.size < 32) {
                ensureActive()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val host = packet.address?.hostAddress ?: continue
                val headers = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    .split("\r\n").drop(1)
                    .mapNotNull { line ->
                        val colon = line.indexOf(':')
                        if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
                    }
                    .toMap()
                val location = headers["location"] ?: continue
                if (location !in answers) answers[location] = host to headers["server"]
            }
        }
        answers.entries
            .map { (location, info) -> async { describe(location, info.first, info.second) } }
            .awaitAll()
            .filterNotNull()
            .groupBy { it.host }
            .map { (_, list) -> list.maxBy { it.completeness } }
            .sortedWith(compareBy({ !it.isRouter }, { it.friendlyName ?: it.host }))
    }

    fun typeLabel(type: String?): String? = when (val t = type?.split(':')?.getOrNull(3)) {
        null -> null
        "InternetGatewayDevice" -> str(R.string.net_localnet_upnp_type_router_value)
        "MediaRenderer" -> str(R.string.net_localnet_upnp_type_renderer_value)
        "MediaServer" -> str(R.string.net_localnet_upnp_type_server_value)
        "dial" -> str(R.string.net_localnet_upnp_type_dial_value)
        "ZonePlayer" -> str(R.string.net_localnet_upnp_type_sonos_value)
        "WFADevice" -> str(R.string.net_localnet_upnp_type_wfa_value)
        "Basic" -> str(R.string.net_localnet_upnp_type_basic_value)
        else -> t
    }

    private fun describe(location: String, host: String, server: String?): UpnpDevice? {
        val uri = runCatching { URI(location) }.getOrNull() ?: return null
        if (uri.scheme != "http" || uri.host != host) return null
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
        if (address !is Inet4Address || !(address.isSiteLocalAddress || address.isLinkLocalAddress)) return null
        val xml = httpGet(uri) ?: return UpnpDevice(host, null, null, null, null, null, null, server)
        fun tag(name: String) = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)
            ?.groupValues?.get(1)?.let(::unescape)?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
        return UpnpDevice(
            host, tag("friendlyName"), tag("manufacturer"), tag("modelName"),
            tag("modelNumber"), tag("serialNumber"), tag("deviceType"), server,
        )
    }

    private fun httpGet(uri: URI, maxBytes: Int = 64 * 1024, budgetMs: Long = 3_000): String? = runCatching {
        Socket().use { socket ->
            val port = if (uri.port > 0) uri.port else 80
            socket.connect(InetSocketAddress(uri.host, port), 2_000)
            socket.soTimeout = 2_000
            val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            socket.getOutputStream().write("GET $path HTTP/1.0\r\nHost: ${uri.host}:$port\r\nConnection: close\r\n\r\n".toByteArray())
            val input = socket.getInputStream()
            val out = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            val deadline = System.currentTimeMillis() + budgetMs
            while (out.size() < maxBytes && System.currentTimeMillis() < deadline) {
                val n = input.read(chunk)
                if (n < 0) break
                out.write(chunk, 0, n)
            }
            val text = out.toString("UTF-8")
            val split = text.indexOf("\r\n\r\n")
            if (split < 0 || !text.substringBefore("\r\n").contains(" 200")) null else text.substring(split + 4)
        }
    }.getOrNull()

    private fun unescape(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")
}
