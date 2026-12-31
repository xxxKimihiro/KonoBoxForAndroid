package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.EasyTierManager
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutEasytierBinding
import io.nekohasekai.sagernet.databinding.LayoutEasytierPeerItemBinding
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.snackbar
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class EasyTierFragment : ToolbarFragment(R.layout.layout_easytier),
    Toolbar.OnMenuItemClickListener {

    private var _binding: LayoutEasytierBinding? = null
    private val binding get() = _binding!!
    private var peerAdapter: PeerAdapter? = null
    private var refreshJob: Job? = null
    private var currentLocalIpPlain: String = ""
    private var selectedTab: Int = TAB_STATUS

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = LayoutEasytierBinding.bind(view)

        toolbar.setTitle(R.string.easytier)
        toolbar.inflateMenu(R.menu.easytier_menu)
        toolbar.setOnMenuItemClickListener(this)

        peerAdapter = PeerAdapter { ip -> copyIp(ip) }
        binding.peersRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.peersRecycler.adapter = peerAdapter

        binding.localIpContainer.setOnClickListener {
            if (currentLocalIpPlain.isNotBlank()) {
                copyIp(currentLocalIpPlain)
            }
        }
        binding.btnOpenSettings.setOnClickListener {
            binding.easytierTabs.getTabAt(TAB_SETTINGS)?.select()
        }

        if (childFragmentManager.findFragmentById(R.id.settings_container) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.settings_container, EasyTierPreferenceFragment())
                .commitAllowingStateLoss()
        }

        val initialTab = savedInstanceState?.getInt(KEY_SELECTED_TAB)
            ?: arguments?.getInt(ARG_INITIAL_TAB, TAB_STATUS)
            ?: TAB_STATUS
        selectedTab = if (initialTab == TAB_SETTINGS) TAB_SETTINGS else TAB_STATUS

        binding.easytierTabs.addTab(
            binding.easytierTabs.newTab().setText(R.string.easytier_tab_status),
            selectedTab == TAB_STATUS,
        )
        binding.easytierTabs.addTab(
            binding.easytierTabs.newTab().setText(R.string.easytier_tab_settings),
            selectedTab == TAB_SETTINGS,
        )
        binding.easytierTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                applyTabSelection(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        applyTabSelection(selectedTab)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SELECTED_TAB, selectedTab)
    }

    override fun onResume() {
        super.onResume()
        if (selectedTab == TAB_STATUS) {
            startAutoRefresh()
        }
    }

    override fun onPause() {
        super.onPause()
        stopAutoRefresh()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        stopAutoRefresh()
        peerAdapter = null
        _binding = null
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_easytier_refresh -> {
                refreshOnce()
                true
            }
            else -> false
        }
    }

    private fun applyTabSelection(tab: Int) {
        selectedTab = if (tab == TAB_SETTINGS) TAB_SETTINGS else TAB_STATUS
        val isStatus = selectedTab == TAB_STATUS
        _binding?.let {
            it.statusContainer.isVisible = isStatus
            it.settingsContainer.isVisible = !isStatus
        }
        if (isToolbarReady()) {
            toolbar.menu.findItem(R.id.action_easytier_refresh)?.isVisible = isStatus
        }
        if (isStatus && isResumed) {
            startAutoRefresh()
        } else {
            stopAutoRefresh()
        }
    }

    private fun stopAutoRefresh() {
        refreshJob?.cancel()
        refreshJob = null
    }

    private fun startAutoRefresh() {
        stopAutoRefresh()
        refreshJob = runOnDefaultDispatcher {
            while (isActive) {
                val snapshot = fetchStatusSnapshot()
                onMainDispatcher {
                    if (_binding != null && isAdded && isResumed && selectedTab == TAB_STATUS) {
                        renderSnapshot(snapshot)
                    }
                }
                delay(3000L)
            }
        }
    }

    private fun refreshOnce() {
        if (selectedTab == TAB_STATUS && isResumed) {
            startAutoRefresh()
        }
    }

    private fun fetchStatusSnapshot(): EasyTierUiSnapshot {
        val mainActivity = activity as? MainActivity
        val service = mainActivity?.connection?.service
        val serviceConnected = DataStore.serviceState.connected && service != null
        val jsonText = if (service != null) {
            runCatching { service.easyTierStatusJson }.getOrNull()
        } else {
            null
        }
        return parseStatusSnapshot(jsonText, serviceConnected)
    }

    private fun copyIp(ip: String) {
        val ctx = context ?: return
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("EasyTier IP", ip))
        snackbar(getString(R.string.easytier_copied_ip, ip)).show()
    }

    private fun renderSnapshot(s: EasyTierUiSnapshot) {
        binding.networkName.text = s.networkName.ifBlank { getString(R.string.easytier) }

        val (badgeText, badgeColor) = when {
            !s.configured -> getString(R.string.easytier_status_not_configured) to Color.parseColor("#757575")
            !s.errorMessage.isNullOrBlank() -> getString(R.string.easytier_status_error) to Color.parseColor("#C62828")
            s.running -> getString(R.string.easytier_status_running) to Color.parseColor("#2E7D32")
            else -> getString(R.string.easytier_status_stopped) to Color.parseColor("#757575")
        }
        binding.statusBadge.text = badgeText
        binding.statusBadge.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f
            setColor(badgeColor)
        }

        currentLocalIpPlain = s.localIpCidr.substringBefore('/')
        binding.localIp.text = s.localIpCidr.ifBlank { "--" }

        val hostParts = buildList {
            if (s.localHostname.isNotBlank()) add(s.localHostname)
            if (s.localVersion.isNotBlank()) add("v${s.localVersion.removePrefix("v")}")
        }
        binding.localHostname.text = hostParts.joinToString(" · ")
        binding.localHostname.isVisible = hostParts.isNotEmpty()

        binding.natType.text = s.natType.ifBlank { "--" }
        binding.socksInfo.text = when {
            s.portalPort > 0 -> "WG 127.0.0.1:${s.portalPort}"
            s.socksPort > 0 -> "127.0.0.1:${s.socksPort}"
            else -> "--"
        }

        binding.scopeInfo.text = if (s.bypassPerApp) {
            getString(R.string.easytier_scope_global)
        } else {
            getString(R.string.easytier_scope_per_app)
        }

        val routesText = if (s.routes.isNotEmpty()) {
            "${getString(R.string.easytier_active_routes)}: ${s.routes.joinToString(", ")}"
        } else {
            "${getString(R.string.easytier_active_routes)}: --"
        }
        binding.routesInfo.text = routesText

        binding.errorBanner.isVisible = !s.errorMessage.isNullOrBlank()
        binding.errorBanner.text = s.errorMessage.orEmpty()

        val hint = when {
            !s.configured -> getString(R.string.connection_mode_easytier_need_setup)
            !s.serviceConnected -> getString(R.string.easytier_not_connected_hint)
            else -> null
        }
        binding.statusHint.isVisible = !hint.isNullOrBlank()
        binding.statusHint.text = hint.orEmpty()

        binding.peersHeader.text = getString(R.string.easytier_peers_title, s.peers.size)
        peerAdapter?.submitList(s.peers)
        binding.peersEmpty.isVisible = s.peers.isEmpty()
    }

    private data class EasyTierUiSnapshot(
        val configured: Boolean,
        val serviceConnected: Boolean,
        val running: Boolean,
        val networkName: String,
        val localIpCidr: String,
        val localHostname: String,
        val localVersion: String,
        val natType: String,
        val socksPort: Int,
        val portalPort: Int,
        val bypassPerApp: Boolean,
        val routes: List<String>,
        val errorMessage: String?,
        val peers: List<PeerItem>,
    )

    private data class PeerItem(
        val peerId: Long,
        val hostname: String,
        val ipv4: String,
        val connType: ConnType,
        val tunnelType: String,
        val latencyMs: Double?,
        val lossRate: Double,
        val natType: String,
        val version: String,
        val proxyCidrs: List<String>,
    )

    private enum class ConnType { P2P, RELAY, SERVER }

    private fun parseStatusSnapshot(rawJson: String?, serviceConnected: Boolean): EasyTierUiSnapshot {
        val fallbackConfigured = DataStore.isEasyTierConfigured()
        val fallbackNetwork = EasyTierManager.configuredNetworkName()
        val fallbackRoutes = EasyTierManager.routeCidrs()
        val fallbackBypassPerApp = DataStore.easytierBypassPerApp

        if (rawJson.isNullOrBlank()) {
            return EasyTierUiSnapshot(
                configured = fallbackConfigured,
                serviceConnected = serviceConnected,
                running = false,
                networkName = fallbackNetwork,
                localIpCidr = "",
                localHostname = "",
                localVersion = "",
                natType = "",
                socksPort = 0,
                portalPort = 0,
                bypassPerApp = fallbackBypassPerApp,
                routes = fallbackRoutes,
                errorMessage = null,
                peers = emptyList(),
            )
        }

        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return EasyTierUiSnapshot(
            configured = fallbackConfigured,
            serviceConnected = serviceConnected,
            running = false,
            networkName = fallbackNetwork,
            localIpCidr = "",
            localHostname = "",
            localVersion = "",
            natType = "",
            socksPort = 0,
            portalPort = 0,
            bypassPerApp = fallbackBypassPerApp,
            routes = fallbackRoutes,
            errorMessage = null,
            peers = emptyList(),
        )

        val configured = root.optBoolean("configured", fallbackConfigured)
        val running = root.optBoolean("running", false)
        val instanceName = root.optString("instanceName", EasyTierManager.INSTANCE_NAME)
        val networkName = root.optString("networkName", fallbackNetwork)
        val socksPort = root.optInt("socksPort", 0)
        val portalPort = root.optInt("portalPort", 0)
        val portalVirtualIp = root.optString("portalVirtualIp", "")
        val portalVirtualIpHost = portalVirtualIp.substringBefore('/')
        val bypassPerApp = root.optBoolean("bypassPerApp", fallbackBypassPerApp)
        val routes = jsonArrayToStrings(root.optJSONArray("routes")).ifEmpty { fallbackRoutes }
        var errorMessage = root.optString("lastError").takeIf { it.isNotBlank() }

        val rawInfos = root.optJSONObject("rawInfos")
        val mapObj = rawInfos?.optJSONObject("map")
        val instObj = mapObj?.optJSONObject(instanceName) ?: mapObj?.let { map ->
            val keys = map.keys()
            if (keys.hasNext()) map.optJSONObject(keys.next()) else null
        }

        var localIpCidr = ""
        var localHostname = ""
        var localVersion = ""
        var natType = ""
        var myPeerId = -1L
        val peers = mutableListOf<PeerItem>()

        if (instObj != null) {
            val instErr = instObj.optString("error_msg").takeIf { it.isNotBlank() && it != "null" }
            if (errorMessage == null && instErr != null) {
                errorMessage = instErr
            }

            val myNode = instObj.optJSONObject("my_node_info")
            if (myNode != null) {
                localIpCidr = formatIpv4Inet(myNode.opt("virtual_ipv4")).ifBlank { portalVirtualIp }
                localHostname = myNode.optString("hostname", "")
                localVersion = myNode.optString("version", "")
                myPeerId = myNode.optLong("peer_id", -1L)
                natType = formatNatType(myNode.optJSONObject("stun_info")?.opt("udp_nat_type"))
            } else if (portalVirtualIp.isNotBlank()) {
                localIpCidr = portalVirtualIp
            }

            val pairsArr = instObj.optJSONArray("peer_route_pairs")
            if (pairsArr != null && pairsArr.length() > 0) {
                for (i in 0 until pairsArr.length()) {
                    val pair = pairsArr.optJSONObject(i) ?: continue
                    val route = pair.optJSONObject("route")
                    val peer = pair.optJSONObject("peer")
                    parsePeerItem(route, peer, myPeerId, portalVirtualIpHost)?.let { peers.add(it) }
                }
            } else {
                val routesArr = instObj.optJSONArray("routes")
                val peersArr = instObj.optJSONArray("peers")
                val peerById = HashMap<Long, JSONObject>()
                if (peersArr != null) {
                    for (i in 0 until peersArr.length()) {
                        val p = peersArr.optJSONObject(i) ?: continue
                        peerById[p.optLong("peer_id", -1L)] = p
                    }
                }
                if (routesArr != null) {
                    for (i in 0 until routesArr.length()) {
                        val r = routesArr.optJSONObject(i) ?: continue
                        val pid = r.optLong("peer_id", -1L)
                        parsePeerItem(r, peerById[pid], myPeerId, portalVirtualIpHost)?.let { peers.add(it) }
                    }
                }
            }
        }

        // Sort: normal devices first (by IP/hostname), public relay servers last.
        peers.sortWith(
            compareBy<PeerItem> { it.connType == ConnType.SERVER }
                .thenBy { it.ipv4.isBlank() }
                .thenBy { it.hostname.lowercase(Locale.US) }
        )

        return EasyTierUiSnapshot(
            configured = configured,
            serviceConnected = serviceConnected,
            running = running,
            networkName = networkName,
            localIpCidr = localIpCidr,
            localHostname = localHostname,
            localVersion = localVersion,
            natType = natType,
            socksPort = socksPort,
            portalPort = portalPort,
            bypassPerApp = bypassPerApp,
            routes = routes,
            errorMessage = errorMessage,
            peers = peers,
        )
    }

    private fun parsePeerItem(
        route: JSONObject?,
        peer: JSONObject?,
        myPeerId: Long,
        localPortalIp: String = "",
    ): PeerItem? {
        val peerId = route?.optLong("peer_id", -1L)?.takeIf { it >= 0L }
            ?: peer?.optLong("peer_id", -1L)?.takeIf { it >= 0L }
            ?: return null
        if (myPeerId >= 0L && peerId == myPeerId) return null

        val hostname = route?.optString("hostname", "")?.takeIf { it.isNotBlank() }
            ?: "peer-$peerId"
        val ipv4Full = formatIpv4Inet(route?.opt("ipv4_addr"))
        val ipv4 = ipv4Full.substringBefore('/')
        val cost = route?.optInt("cost", 0) ?: 0
        val isPublicServer = route?.optJSONObject("feature_flag")?.optBoolean("is_public_server", false) == true
        val proxyCidrs = jsonArrayToStrings(route?.optJSONArray("proxy_cidrs"))
        val version = route?.optString("version", "") ?: ""
        val natType = formatNatType(route?.optJSONObject("stun_info")?.opt("udp_nat_type"))

        var tunnelType = ""
        var latencyMs: Double? = null
        var lossRate = 0.0

        val conns = peer?.optJSONArray("conns")
        if (conns != null && conns.length() > 0) {
            var bestLatencyUs = Long.MAX_VALUE
            for (i in 0 until conns.length()) {
                val conn = conns.optJSONObject(i) ?: continue
                if (conn.optBoolean("is_closed", false)) continue
                val stats = conn.optJSONObject("stats")
                val latUs = stats?.optLong("latency_us", 0L) ?: 0L
                val tType = conn.optJSONObject("tunnel")?.optString("tunnel_type", "") ?: ""
                val loss = conn.optDouble("loss_rate", 0.0)
                if (latUs in 1 until bestLatencyUs) {
                    bestLatencyUs = latUs
                    latencyMs = latUs / 1000.0
                    tunnelType = tType
                    lossRate = loss
                } else if (tunnelType.isEmpty() && tType.isNotEmpty()) {
                    tunnelType = tType
                    lossRate = loss
                }
            }
        }
        if (latencyMs == null) {
            val pathLat = route?.optInt("path_latency", 0) ?: 0
            if (pathLat > 0) latencyMs = pathLat.toDouble()
        }

        if (localPortalIp.isNotBlank() && ipv4 == localPortalIp && tunnelType == "ring") {
            return null
        }

        val connType = when {
            isPublicServer -> ConnType.SERVER
            cost == 1 -> ConnType.P2P
            else -> ConnType.RELAY
        }

        return PeerItem(
            peerId = peerId,
            hostname = hostname,
            ipv4 = ipv4,
            connType = connType,
            tunnelType = tunnelType,
            latencyMs = latencyMs,
            lossRate = lossRate,
            natType = natType,
            version = version,
            proxyCidrs = proxyCidrs,
        )
    }

    private fun formatIpv4Inet(value: Any?): String {
        if (value == null || value === JSONObject.NULL) return ""
        if (value is String) return value
        if (value is JSONObject) {
            val addrObj = value.optJSONObject("address")
            val addrNum = addrObj?.optLong("addr", 0L) ?: value.optLong("addr", 0L)
            if (addrNum == 0L) return ""
            val ip = "${(addrNum ushr 24) and 0xFF}.${(addrNum ushr 16) and 0xFF}.${(addrNum ushr 8) and 0xFF}.${addrNum and 0xFF}"
            val prefix = value.optInt("network_length", 0)
            return if (prefix in 1..32) "$ip/$prefix" else ip
        }
        return ""
    }

    private fun formatNatType(value: Any?): String {
        if (value == null || value === JSONObject.NULL) return ""
        if (value is String) return value
        val code = (value as? Number)?.toInt() ?: return ""
        return when (code) {
            0 -> "Unknown"
            1 -> "OpenInternet"
            2 -> "NoPAT"
            3 -> "FullCone"
            4 -> "Restricted"
            5 -> "PortRestricted"
            6 -> "Symmetric"
            7 -> "SymUdpFirewall"
            8 -> "SymmetricEasyInc"
            9 -> "SymmetricEasyDec"
            else -> "NAT($code)"
        }
    }

    private fun jsonArrayToStrings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private inner class PeerAdapter(
        private val onIpClick: (String) -> Unit,
    ) : RecyclerView.Adapter<PeerAdapter.Holder>() {

        private var items: List<PeerItem> = emptyList()

        fun submitList(newItems: List<PeerItem>) {
            if (items == newItems) return
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = LayoutEasytierPeerItemBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return Holder(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        inner class Holder(
            private val b: LayoutEasytierPeerItemBinding,
        ) : RecyclerView.ViewHolder(b.root) {

            fun bind(item: PeerItem) {
                b.peerHostname.text = item.hostname
                b.peerIp.text = item.ipv4.ifBlank { "—" }

                val (badgeLabel, badgeColor) = when (item.connType) {
                    ConnType.P2P -> getString(R.string.easytier_conn_p2p) to Color.parseColor("#2E7D32")
                    ConnType.RELAY -> getString(R.string.easytier_conn_relay) to Color.parseColor("#EF6C00")
                    ConnType.SERVER -> getString(R.string.easytier_conn_server) to Color.parseColor("#546E7A")
                }
                b.peerConnBadge.text = badgeLabel
                b.peerConnBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 20f
                    setColor(badgeColor)
                }

                val latParts = buildList {
                    if (item.tunnelType.isNotBlank()) add(item.tunnelType.uppercase(Locale.US))
                    item.latencyMs?.let { add(String.format(Locale.US, "%.1f ms", it)) }
                    if (item.lossRate > 0.001) {
                        add(String.format(Locale.US, "%.0f%% loss", item.lossRate * 100.0))
                    }
                }
                b.peerLatency.text = latParts.joinToString(" · ")
                b.peerLatency.isVisible = latParts.isNotEmpty()

                val metaParts = buildList {
                    if (item.natType.isNotBlank() && item.natType != "Unknown") add("NAT: ${item.natType}")
                    if (item.version.isNotBlank()) add("v${item.version.removePrefix("v")}")
                }
                b.peerMeta.text = metaParts.joinToString(" · ")
                b.peerMeta.isVisible = metaParts.isNotEmpty()

                if (item.proxyCidrs.isNotEmpty()) {
                    b.peerProxyCidrs.isVisible = true
                    b.peerProxyCidrs.text = getString(
                        R.string.easytier_proxy_cidrs_label,
                        item.proxyCidrs.joinToString(", ")
                    )
                } else {
                    b.peerProxyCidrs.isVisible = false
                }

                b.root.setOnClickListener {
                    if (item.ipv4.isNotBlank()) {
                        onIpClick(item.ipv4)
                    }
                }
            }
        }
    }

    companion object {
        const val TAB_STATUS = 0
        const val TAB_SETTINGS = 1
        private const val ARG_INITIAL_TAB = "initial_tab"
        private const val KEY_SELECTED_TAB = "selected_tab"

        fun newInstance(initialTab: Int = TAB_STATUS) = EasyTierFragment().apply {
            arguments = Bundle().apply {
                putInt(ARG_INITIAL_TAB, initialTab)
            }
        }
    }
}
