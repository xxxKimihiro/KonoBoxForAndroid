package io.nekohasekai.sagernet.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.TrustedWifiCoordinator
import moe.matsuri.nb4a.ui.*

class SettingsPreferenceFragment : PreferenceFragmentCompat() {

    private lateinit var isProxyApps: SwitchPreference

    private lateinit var globalCustomConfig: EditConfigPreference


    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        listView.layoutManager = FixedLinearLayoutManager(listView)
    }

    private val reloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        needReload()
        true
    }

    private val forceReloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        if (DataStore.serviceState.started) {
            snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
                SagerNet.forceReloadService()
            }.show()
        }
        true
    }

    private fun ensureWifiSsidPermission() {
        val activity = activity ?: return
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    activity, Manifest.permission.NEARBY_WIFI_DEVICES
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        }
        if (ContextCompat.checkSelfPermission(
                activity, Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (needed.isNotEmpty()) {
            snackbar(getString(R.string.wifi_direct_need_permission)).show()
            ActivityCompat.requestPermissions(activity, needed.toTypedArray(), 1001)
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        DataStore.initGlobal()
        addPreferencesFromResource(R.xml.global_preferences)

        val appTheme = findPreference<ColorPickerPreference>(Key.APP_THEME)!!
        appTheme.setOnPreferenceChangeListener { _, newTheme ->
            if (DataStore.serviceState.started) {
                SagerNet.reloadService()
            }
            val theme = Theme.getTheme(newTheme as Int)
            app.setTheme(theme)
            requireActivity().apply {
                setTheme(theme)
                ActivityCompat.recreate(this)
            }
            true
        }

        val nightTheme = findPreference<SimpleMenuPreference>(Key.NIGHT_THEME)!!
        nightTheme.setOnPreferenceChangeListener { _, newTheme ->
            Theme.currentNightMode = (newTheme as String).toInt()
            Theme.applyNightTheme()
            true
        }
        val mixedPort = findPreference<EditTextPreference>(Key.MIXED_PORT)!!
        val serviceMode = findPreference<Preference>(Key.SERVICE_MODE)!!
        val allowAccess = findPreference<Preference>(Key.ALLOW_ACCESS)!!
        val appendHttpProxy = findPreference<SwitchPreference>(Key.APPEND_HTTP_PROXY)!!

        val showDirectSpeed = findPreference<SwitchPreference>(Key.SHOW_DIRECT_SPEED)!!
        val ipv6Mode = findPreference<Preference>(Key.IPV6_MODE)!!
        val trafficSniffing = findPreference<Preference>(Key.TRAFFIC_SNIFFING)!!

        val bypassLan = findPreference<SwitchPreference>(Key.BYPASS_LAN)!!
        val bypassLanInCore = findPreference<SwitchPreference>(Key.BYPASS_LAN_IN_CORE)!!

        val remoteDns = findPreference<EditTextPreference>(Key.REMOTE_DNS)!!
        val directDns = findPreference<EditTextPreference>(Key.DIRECT_DNS)!!
        val enableDnsRouting = findPreference<SwitchPreference>(Key.ENABLE_DNS_ROUTING)!!
        val enableFakeDns = findPreference<SwitchPreference>(Key.ENABLE_FAKEDNS)!!

        val logLevel = findPreference<LongClickListPreference>(Key.LOG_LEVEL)!!
        val mtu = findPreference<MTUPreference>(Key.MTU)!!
        globalCustomConfig = findPreference(Key.GLOBAL_CUSTOM_CONFIG)!!
        globalCustomConfig.useConfigStore(Key.GLOBAL_CUSTOM_CONFIG)

        logLevel.dialogLayoutResource = R.layout.layout_loglevel_help
        logLevel.setOnPreferenceChangeListener { _, _ ->
            needRestart()
            true
        }
        logLevel.setOnLongClickListener {
            if (context == null) return@setOnLongClickListener true

            val view = EditText(context).apply {
                inputType = EditorInfo.TYPE_CLASS_NUMBER
                var size = DataStore.logBufSize
                if (size == 0) size = 50
                setText(size.toString())
            }

            MaterialAlertDialogBuilder(requireContext()).setTitle("Log buffer size (kb)")
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    DataStore.logBufSize = view.text.toString().toInt()
                    if (DataStore.logBufSize <= 0) DataStore.logBufSize = 50
                    needRestart()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        mixedPort.setOnBindEditTextListener(EditTextPreferenceModifiers.Port)

        val metedNetwork = findPreference<Preference>(Key.METERED_NETWORK)!!
        if (Build.VERSION.SDK_INT < 28) {
            metedNetwork.remove()
        }
        isProxyApps = findPreference(Key.PROXY_APPS)!!
        isProxyApps.setOnPreferenceChangeListener { _, newValue ->
            startActivity(Intent(activity, AppManagerActivity::class.java))
            if (newValue as Boolean) DataStore.dirty = true
            newValue
        }

        val profileTrafficStatistics =
            findPreference<SwitchPreference>(Key.PROFILE_TRAFFIC_STATISTICS)!!
        val speedInterval = findPreference<SimpleMenuPreference>(Key.SPEED_INTERVAL)!!
        profileTrafficStatistics.isEnabled = speedInterval.value.toString() != "0"
        speedInterval.setOnPreferenceChangeListener { _, newValue ->
            profileTrafficStatistics.isEnabled = newValue.toString() != "0"
            needReload()
            true
        }

        serviceMode.setOnPreferenceChangeListener { _, _ ->
            if (DataStore.serviceState.started) SagerNet.stopService()
            true
        }

        val tunImplementation = findPreference<SimpleMenuPreference>(Key.TUN_IMPLEMENTATION)!!
        val resolveDestination = findPreference<SwitchPreference>(Key.RESOLVE_DESTINATION)!!
        val acquireWakeLock = findPreference<SwitchPreference>(Key.ACQUIRE_WAKE_LOCK)!!
        val enableClashAPI = findPreference<SwitchPreference>(Key.ENABLE_CLASH_API)!!
        enableClashAPI.setOnPreferenceChangeListener { _, newValue ->
            (activity as MainActivity?)?.refreshNavMenu(newValue as Boolean)
            needReload()
            true
        }

        mixedPort.onPreferenceChangeListener = reloadListener
        appendHttpProxy.onPreferenceChangeListener = reloadListener
        showDirectSpeed.onPreferenceChangeListener = reloadListener
        trafficSniffing.onPreferenceChangeListener = reloadListener
        bypassLan.onPreferenceChangeListener = reloadListener
        bypassLanInCore.onPreferenceChangeListener = reloadListener
        mtu.onPreferenceChangeListener = reloadListener

        enableFakeDns.onPreferenceChangeListener = reloadListener
        remoteDns.onPreferenceChangeListener = reloadListener
        directDns.onPreferenceChangeListener = reloadListener
        enableDnsRouting.onPreferenceChangeListener = reloadListener

        ipv6Mode.onPreferenceChangeListener = reloadListener
        allowAccess.onPreferenceChangeListener = reloadListener

        resolveDestination.onPreferenceChangeListener = reloadListener
        tunImplementation.onPreferenceChangeListener = reloadListener
        acquireWakeLock.onPreferenceChangeListener = reloadListener
        globalCustomConfig.onPreferenceChangeListener = reloadListener

        val wifiDirectEnabled = findPreference<SwitchPreference>(Key.WIFI_DIRECT_ENABLED)!!
        val wifiDirectSsids = findPreference<EditTextPreference>(Key.WIFI_DIRECT_SSIDS)!!
        val wifiTrustedAction = findPreference<SimpleMenuPreference>(Key.WIFI_TRUSTED_ACTION)!!
        wifiDirectSsids.setOnBindEditTextListener(EditTextPreferenceModifiers.Hosts)
        wifiDirectSsids.isEnabled = wifiDirectEnabled.isChecked
        wifiTrustedAction.isEnabled = wifiDirectEnabled.isChecked
        val syncWifiPrefs = Preference.OnPreferenceChangeListener { preference, newValue ->
            if (preference === wifiDirectEnabled) {
                val enabled = newValue as Boolean
                wifiDirectSsids.isEnabled = enabled
                wifiTrustedAction.isEnabled = enabled
                if (enabled) ensureWifiSsidPermission()
            }
            listView.post { TrustedWifiCoordinator.syncWatcher(requireContext()) }
            forceReloadListener.onPreferenceChange(preference, newValue)
        }
        wifiDirectEnabled.onPreferenceChangeListener = syncWifiPrefs
        wifiTrustedAction.onPreferenceChangeListener = syncWifiPrefs
        wifiDirectSsids.onPreferenceChangeListener = syncWifiPrefs

        findPreference<EditTextPreference>(Key.SUBSCRIPTION_UPDATE_TIMEOUT_SEC)!!
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Number)

        findPreference<SimpleMenuPreference>(Key.AUTO_OUTBOUND_MODE)!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<SwitchPreference>(Key.AUTO_SWITCH_ON_FAIL)!!.onPreferenceChangeListener =
            forceReloadListener

        // Tailscale endpoint is baked into the running config; any change needs a full reload.
        findPreference<SwitchPreference>("tailscaleEnabled")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("tailscaleAuthKey")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("tailscaleControlUrl")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("tailscaleHostname")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("tailscaleExitNode")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<SwitchPreference>("tailscaleAcceptRoutes")!!.onPreferenceChangeListener =
            forceReloadListener

        // EasyTier runs in-process alongside sing-box; any change needs a full reload.
        findPreference<SwitchPreference>("easytierEnabled")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<SwitchPreference>(Key.EASYTIER_BYPASS_PER_APP)!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("easytierNetworkName")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("easytierNetworkSecret")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("easytierPeers")!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Hosts)
            onPreferenceChangeListener = forceReloadListener
        }
        findPreference<EditTextPreference>("easytierIpv4")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("easytierHostname")!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<EditTextPreference>("easytierRouteCidrs")!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Hosts)
            onPreferenceChangeListener = forceReloadListener
        }
        findPreference<EditTextPreference>("easytierCustomToml")!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.MultilineMonospace)
            onPreferenceChangeListener = forceReloadListener
        }
    }

    override fun onResume() {
        super.onResume()

        if (::isProxyApps.isInitialized) {
            isProxyApps.isChecked = DataStore.proxyApps
        }
        if (::globalCustomConfig.isInitialized) {
            globalCustomConfig.notifyChanged()
        }
    }

}