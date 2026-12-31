package io.nekohasekai.sagernet.bg

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ProxyInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.system.OsConstants
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.LOCALHOST
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.VpnRequestActivity
import io.nekohasekai.sagernet.utils.Subnet
import android.net.VpnService as BaseVpnService

class VpnService : BaseVpnService(),
    BaseService.Interface {

    companion object {

        const val PRIVATE_VLAN4_CLIENT = "172.19.0.1"
        const val PRIVATE_VLAN4_ROUTER = "172.19.0.2"
        const val FAKEDNS_VLAN4_CLIENT = "198.18.0.0"
        const val PRIVATE_VLAN6_CLIENT = "fdfe:dcba:9876::1"
        const val PRIVATE_VLAN6_ROUTER = "fdfe:dcba:9876::2"

    }

    var conn: ParcelFileDescriptor? = null

    private var metered = false

    override var upstreamInterfaceName: String? = null

    override suspend fun startProcesses() {
        DataStore.vpnService = this
        super.startProcesses() // launch proxy instance
    }

    override var wakeLock: PowerManager.WakeLock? = null

    @SuppressLint("WakelockTimeout")
    override fun acquireWakeLock() {
        wakeLock = SagerNet.power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sagernet:vpn")
            .apply { acquire() }
    }

    @Suppress("EXPERIMENTAL_API_USAGE")
    override fun killProcesses() {
        EasyTierManager.stop()
        conn?.close()
        conn = null
        super.killProcesses()
    }

    override fun onBind(intent: Intent) = when (intent.action) {
        SERVICE_INTERFACE -> super<BaseVpnService>.onBind(intent)
        else -> super<BaseService.Interface>.onBind(intent)
    }

    override val data = BaseService.Data(this)
    override val tag = "SagerNetVpnService"
    override fun createNotification(profileName: String) =
        ServiceNotification(this, profileName, "service-vpn")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (DataStore.serviceMode == Key.MODE_VPN) {
            if (prepare(this) != null) {
                startActivity(
                    Intent(
                        this, VpnRequestActivity::class.java
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } else return super<BaseService.Interface>.onStartCommand(intent, flags, startId)
        }
        stopRunner()
        return Service.START_NOT_STICKY
    }

    inner class NullConnectionException : NullPointerException(),
        BaseService.ExpectedException {
        override fun getLocalizedMessage() = getString(R.string.reboot_required)
    }

    fun startVpn(tunOptionsJson: String, tunPlatformOptionsJson: String): Int {
//        Logs.d(tunOptionsJson)
//        Logs.d(tunPlatformOptionsJson)
//        val tunOptions = JSONObject(tunOptionsJson)

        // address & route & MTU ...... use NB4A GUI config
        val builder = Builder().setConfigureIntent(SagerNet.configureIntent(this))
            .setSession(getString(R.string.app_name))
            .setMtu(DataStore.mtu)
        val ipv6Mode = DataStore.ipv6Mode

        // address
        builder.addAddress(PRIVATE_VLAN4_CLIENT, 30)
        // Expose EasyTier WireGuard Portal virtual IPv4 (/32) as a secondary TUN address so
        // P2P apps (e.g. Parsec) discover and advertise it without altering the primary TUN IP.
        val etVirtualIpv4 = data.proxy!!.config.easytierVirtualIpv4
        if (etVirtualIpv4.isNotBlank()) {
            val subnet = Subnet.fromString(etVirtualIpv4)
            if (subnet != null && subnet.address.address.size == 4) {
                val primaryV4Range = Subnet.fromString("$PRIVATE_VLAN4_CLIENT/30")!!.toImmutable()
                if (!primaryV4Range.matches(subnet.address.address)) {
                    runCatching {
                        builder.addAddress(subnet.address.hostAddress!!, subnet.prefixSize)
                    }.onFailure {
                        Logs.w("EasyTier: skipped invalid TUN address $etVirtualIpv4", it)
                    }
                } else {
                    Logs.w("EasyTier: skipped TUN address conflicting with $PRIVATE_VLAN4_CLIENT/30: $etVirtualIpv4")
                }
            } else {
                Logs.w("EasyTier: skipped invalid TUN address $etVirtualIpv4")
            }
        }
        if (ipv6Mode != IPv6Mode.DISABLE) {
            builder.addAddress(PRIVATE_VLAN6_CLIENT, 126)
        }
        builder.addDnsServer(PRIVATE_VLAN4_ROUTER)

        // route
        if (DataStore.bypassLan) {
            resources.getStringArray(R.array.bypass_private_route).forEach {
                val subnet = Subnet.fromString(it)!!
                builder.addRoute(subnet.address.hostAddress!!, subnet.prefixSize)
            }
            builder.addRoute(PRIVATE_VLAN4_ROUTER, 32)
            builder.addRoute(FAKEDNS_VLAN4_CLIENT, 15)
            // https://issuetracker.google.com/issues/149636790
            if (ipv6Mode != IPv6Mode.DISABLE) {
                builder.addRoute("2000::", 3)
            }
            // Ensure Tailscale CGNAT CIDRs enter TUN even when bypassLan excludes 100.64.0.0/10.
            if (DataStore.isTailscaleConfigured()) {
                runCatching { builder.addRoute("100.64.0.0", 10) }
                if (ipv6Mode != IPv6Mode.DISABLE) {
                    runCatching { builder.addRoute("fd7a:115c:a1e0::", 48) }
                }
            }
            // Ensure EasyTier virtual/proxy CIDRs enter TUN even when bypassLan excludes RFC1918.
            if (DataStore.isEasyTierConfigured()) {
                EasyTierManager.routeCidrs().forEach { cidr ->
                    val subnet = Subnet.fromString(cidr) ?: return@forEach
                    val isV6 = subnet.address.address.size == 16
                    if (!isV6 || ipv6Mode != IPv6Mode.DISABLE) {
                        runCatching {
                            builder.addRoute(subnet.address.hostAddress!!, subnet.prefixSize)
                        }.onFailure {
                            Logs.w("EasyTier: skipped invalid VPN route $cidr", it)
                        }
                    }
                }
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
            if (ipv6Mode != IPv6Mode.DISABLE) {
                builder.addRoute("::", 0)
            }
        }

        updateUnderlyingNetwork(builder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(metered)

        // app route
        val packageName = packageName
        val proxyApps = DataStore.proxyApps
        var bypass = DataStore.bypass
        val workaroundSYSTEM = false /* DataStore.tunImplementation == TunImplementation.SYSTEM */
        val needBypassRootUid = workaroundSYSTEM || data.proxy!!.config.trafficMap.values.any {
            it[0].hysteriaBean?.protocol == HysteriaBean.PROTOCOL_FAKETCP
        }
        // When EasyTier is configured with global (bypass Per-App Proxy) mode, let all apps enter
        // TUN so EasyTier CIDRs are reachable globally; ConfigBuilder enforces Per-App Proxy for
        // regular sing-box traffic via route.rules / dns.rules instead.
        // Read the flag from ConfigBuildResult so custom full configs (TYPE_CONFIG) that skip
        // ConfigBuilder rule injection never drop Android-level Per-App Proxy filtering.
        val delegatePerAppToCore = data.proxy!!.config.delegatePerAppToCore && !needBypassRootUid

        if (delegatePerAppToCore) {
            Logs.d("EasyTier global mode: delegating per-app proxy filter to sing-box core")
            // Without an IPv6 address/route, Android VpnService blocks AF_INET6 for all VPN apps
            // by default. In EasyTier global mode non-proxied apps (e.g. Parsec) enter TUN only
            // for EasyTier subnets; allow AF_INET6 so their native IPv6 bypasses TUN directly
            // while proxied apps remain IPv4-only via DNS rules.
            if (ipv6Mode == IPv6Mode.DISABLE) {
                builder.allowFamily(OsConstants.AF_INET6)
            }
        } else if (proxyApps || needBypassRootUid) {
            val individual = mutableSetOf<String>()
            val allApps by lazy {
                packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS).filter {
                    when (it.packageName) {
                        packageName -> false
                        "android" -> true
                        else -> it.requestedPermissions?.contains(Manifest.permission.INTERNET) == true
                    }
                }.map {
                    it.packageName
                }
            }
            if (proxyApps) {
                individual.addAll(DataStore.individual.split('\n').filter { it.isNotBlank() })
                if (bypass && needBypassRootUid) {
                    val individualNew = allApps.toMutableList()
                    individualNew.removeAll(individual)
                    individual.clear()
                    individual.addAll(individualNew)
                    bypass = false
                }
            } else {
                individual.addAll(allApps)
                bypass = false
            }

            val added = mutableListOf<String>()

            individual.apply {
                // Allow Matsuri itself using VPN.
                remove(packageName)
                if (!bypass) add(packageName)
            }.forEach {
                try {
                    if (bypass) {
                        builder.addDisallowedApplication(it)
                    } else {
                        builder.addAllowedApplication(it)
                    }
                    added.add(it)
                } catch (ex: PackageManager.NameNotFoundException) {
                    Logs.w(ex)
                }
            }

            if (bypass) {
                Logs.d("Add bypass: ${added.joinToString(", ")}")
            } else {
                Logs.d("Add allow: ${added.joinToString(", ")}")
            }
        }

        // In EasyTier global mode every app is in the VPN; a VPN HTTP proxy would route
        // non-allowlisted apps through mixed-in and skip the tun-in Per-App filter.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DataStore.appendHttpProxy && !delegatePerAppToCore) {
            builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOCALHOST, DataStore.mixedPort))
        }

        metered = DataStore.meteredNetwork
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(metered)
        conn = builder.establish() ?: throw NullConnectionException()

        return conn!!.fd
    }

    fun updateUnderlyingNetwork(builder: Builder? = null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            SagerNet.underlyingNetwork?.let {
                builder?.setUnderlyingNetworks(arrayOf(SagerNet.underlyingNetwork))
                    ?: setUnderlyingNetworks(arrayOf(SagerNet.underlyingNetwork))
            }
        }
    }

    override fun onRevoke() = stopRunner()

    override fun onDestroy() {
        DataStore.vpnService = null
        super.onDestroy()
        data.binder.close()
    }
}