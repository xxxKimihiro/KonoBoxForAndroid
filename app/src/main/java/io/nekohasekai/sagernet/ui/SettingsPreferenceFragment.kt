package io.nekohasekai.sagernet.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.annotation.StringRes
import androidx.annotation.XmlRes
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.needReload
import io.nekohasekai.sagernet.ktx.needRestart
import io.nekohasekai.sagernet.ktx.remove
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.TrustedWifiCoordinator
import moe.matsuri.nb4a.ui.ColorPickerPreference
import moe.matsuri.nb4a.ui.EditConfigPreference
import moe.matsuri.nb4a.ui.LongClickListPreference
import moe.matsuri.nb4a.ui.MTUPreference
import moe.matsuri.nb4a.ui.SimpleMenuPreference

internal fun Fragment.createForceReloadListener() = Preference.OnPreferenceChangeListener { _, _ ->
    if (DataStore.serviceState.started) {
        snackbar(getString(R.string.need_reload)).setAction(R.string.apply) {
            SagerNet.forceReloadService()
        }.show()
    }
    true
}

class SettingsPreferenceFragment : PreferenceFragmentCompat() {

    private var isProxyApps: SwitchPreference? = null
    private var globalCustomConfig: EditConfigPreference? = null

    private val xmlResId: Int
        get() = arguments?.getInt(ARG_XML_RES_ID, R.xml.global_preferences)
            ?: R.xml.global_preferences

    val titleResId: Int
        get() = arguments?.getInt(ARG_TITLE_RES_ID, R.string.settings)
            ?: R.string.settings

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        listView.layoutManager = FixedLinearLayoutManager(listView)
    }

    private val reloadListener = Preference.OnPreferenceChangeListener { _, _ ->
        needReload()
        true
    }

    private val forceReloadListener by lazy { createForceReloadListener() }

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
        addPreferencesFromResource(xmlResId)

        when (xmlResId) {
            R.xml.global_preferences -> bindHomePreferences()
            R.xml.general_preferences -> bindGeneralPreferences()
            R.xml.route_inbound_preferences -> bindRouteInboundPreferences()
            R.xml.dns_preferences -> bindDnsPreferences()
            R.xml.strategy_preferences -> bindStrategyPreferences()
            R.xml.tailscale_preferences -> bindTailscalePreferences()
            R.xml.misc_preferences -> bindMiscPreferences()
        }
    }

    private fun bindHomePreferences() {
        findPreference<ColorPickerPreference>(Key.APP_THEME)!!.setOnPreferenceChangeListener { _, newTheme ->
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

        findPreference<SimpleMenuPreference>(Key.NIGHT_THEME)!!.setOnPreferenceChangeListener { _, newTheme ->
            Theme.currentNightMode = (newTheme as String).toInt()
            Theme.applyNightTheme()
            true
        }

        findPreference<Preference>(Key.SERVICE_MODE)!!.setOnPreferenceChangeListener { _, _ ->
            if (DataStore.serviceState.started) SagerNet.stopService()
            true
        }

        isProxyApps = findPreference<SwitchPreference>(Key.PROXY_APPS)!!.apply {
            setOnPreferenceChangeListener { _, newValue ->
                val act = activity ?: return@setOnPreferenceChangeListener false
                startActivity(Intent(act, AppManagerActivity::class.java))
                if (newValue as Boolean) DataStore.dirty = true
                newValue
            }
        }

        findPreference<SwitchPreference>(Key.BYPASS_LAN)!!.onPreferenceChangeListener = reloadListener
        findPreference<Preference>(Key.IPV6_MODE)!!.onPreferenceChangeListener = reloadListener

        bindNavEntry("settings_cat_general", R.xml.general_preferences, R.string.general_settings)
        bindNavEntry(
            "settings_cat_route_inbound",
            R.xml.route_inbound_preferences,
            R.string.settings_route_and_inbound,
        )
        bindNavEntry("settings_cat_dns", R.xml.dns_preferences, R.string.cag_dns)
        bindNavEntry(
            "settings_cat_strategy",
            R.xml.strategy_preferences,
            R.string.settings_connection_strategy,
        )
        bindNavEntry("settings_cat_tailscale", R.xml.tailscale_preferences, R.string.tailscale)
        findPreference<Preference>("settings_cat_easytier")!!.setOnPreferenceClickListener {
            (activity as? MainActivity)?.openEasyTierSettings()
            true
        }
        bindNavEntry("settings_cat_misc", R.xml.misc_preferences, R.string.cag_misc)

        refreshNavigationSummaries()
    }

    private fun bindNavEntry(key: String, @XmlRes xmlResId: Int, @StringRes titleResId: Int) {
        findPreference<Preference>(key)!!.setOnPreferenceClickListener {
            (parentFragment as? SettingsFragment)?.openSubPage(xmlResId, titleResId)
            true
        }
    }

    private fun refreshNavigationSummaries() {
        val tunEntries = resources.getStringArray(R.array.tun_implementation)
        val tunLabel =
            tunEntries.getOrElse(DataStore.tunImplementation) { tunEntries.firstOrNull().orEmpty() }
        findPreference<Preference>("settings_cat_general")?.summary =
            "TUN: $tunLabel · MTU ${DataStore.mtu}"

        findPreference<Preference>("settings_cat_route_inbound")?.summary =
            "${getString(R.string.port_proxy)}: ${DataStore.mixedPort}"

        val remoteDns = DataStore.remoteDns.ifBlank { "--" }
        val fakeDnsState = getString(if (DataStore.enableFakeDns) R.string.on else R.string.off)
        findPreference<Preference>("settings_cat_dns")?.summary =
            "$remoteDns · FakeDNS $fakeDnsState"

        val wifiState = getString(if (DataStore.wifiDirectEnabled) R.string.on else R.string.off)
        findPreference<Preference>("settings_cat_strategy")?.summary =
            getString(R.string.settings_summary_strategy, wifiState)

        findPreference<Preference>("settings_cat_tailscale")?.summary =
            if (DataStore.tailscaleEnabled) {
                val detail = DataStore.tailscaleExitNode.trim().takeIf { it.isNotEmpty() }
                    ?: DataStore.tailscaleHostname.trim().takeIf { it.isNotEmpty() }
                if (detail != null) {
                    "${getString(R.string.settings_state_enabled)} · $detail"
                } else {
                    getString(R.string.settings_state_enabled)
                }
            } else {
                getString(R.string.settings_state_disabled)
            }

        findPreference<Preference>("settings_cat_easytier")?.summary =
            if (DataStore.easytierEnabled) {
                val detail = when {
                    DataStore.easytierCustomToml.isNotBlank() ->
                        getString(R.string.easytier_custom_toml_label)
                    DataStore.easytierNetworkName.isNotBlank() ->
                        DataStore.easytierNetworkName.trim()
                    else -> null
                }
                if (detail != null) {
                    "${getString(R.string.settings_state_enabled)} · $detail"
                } else {
                    getString(R.string.settings_state_enabled)
                }
            } else {
                getString(R.string.settings_state_disabled)
            }

        findPreference<Preference>("settings_cat_misc")?.summary =
            if (DataStore.enableClashAPI) {
                getString(R.string.settings_summary_misc_clash_on)
            } else {
                null
            }
    }

    private fun bindGeneralPreferences() {
        findPreference<SimpleMenuPreference>(Key.TUN_IMPLEMENTATION)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<MTUPreference>(Key.MTU)!!.onPreferenceChangeListener = reloadListener

        val profileTrafficStatistics =
            findPreference<SwitchPreference>(Key.PROFILE_TRAFFIC_STATISTICS)!!
        val speedInterval = findPreference<SimpleMenuPreference>(Key.SPEED_INTERVAL)!!
        profileTrafficStatistics.isEnabled = speedInterval.value.toString() != "0"
        speedInterval.setOnPreferenceChangeListener { _, newValue ->
            profileTrafficStatistics.isEnabled = newValue.toString() != "0"
            needReload()
            true
        }

        findPreference<SwitchPreference>(Key.SHOW_DIRECT_SPEED)!!.onPreferenceChangeListener =
            reloadListener

        val meteredNetwork = findPreference<Preference>(Key.METERED_NETWORK)!!
        if (Build.VERSION.SDK_INT < 28) {
            meteredNetwork.remove()
        }

        findPreference<SwitchPreference>(Key.ACQUIRE_WAKE_LOCK)!!.onPreferenceChangeListener =
            reloadListener

        val logLevel = findPreference<LongClickListPreference>(Key.LOG_LEVEL)!!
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

        globalCustomConfig = findPreference<EditConfigPreference>(Key.GLOBAL_CUSTOM_CONFIG)!!.apply {
            useConfigStore(Key.GLOBAL_CUSTOM_CONFIG)
            onPreferenceChangeListener = reloadListener
        }
    }

    private fun bindRouteInboundPreferences() {
        findPreference<SwitchPreference>(Key.BYPASS_LAN_IN_CORE)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<Preference>(Key.TRAFFIC_SNIFFING)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<SwitchPreference>(Key.RESOLVE_DESTINATION)!!.onPreferenceChangeListener =
            reloadListener

        findPreference<EditTextPreference>(Key.MIXED_PORT)!!.apply {
            setOnBindEditTextListener(EditTextPreferenceModifiers.Port)
            onPreferenceChangeListener = reloadListener
        }
        findPreference<SwitchPreference>(Key.APPEND_HTTP_PROXY)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<Preference>(Key.ALLOW_ACCESS)!!.onPreferenceChangeListener = reloadListener
    }

    private fun bindDnsPreferences() {
        findPreference<EditTextPreference>(Key.REMOTE_DNS)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<EditTextPreference>(Key.DIRECT_DNS)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<SwitchPreference>(Key.ENABLE_DNS_ROUTING)!!.onPreferenceChangeListener =
            reloadListener
        findPreference<SwitchPreference>(Key.ENABLE_FAKEDNS)!!.onPreferenceChangeListener =
            reloadListener
    }

    private fun bindStrategyPreferences() {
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
            listView.post {
                context?.let { TrustedWifiCoordinator.syncWatcher(it) }
            }
            forceReloadListener.onPreferenceChange(preference, newValue)
        }
        wifiDirectEnabled.onPreferenceChangeListener = syncWifiPrefs
        wifiTrustedAction.onPreferenceChangeListener = syncWifiPrefs
        wifiDirectSsids.onPreferenceChangeListener = syncWifiPrefs

        findPreference<SimpleMenuPreference>(Key.AUTO_OUTBOUND_MODE)!!.onPreferenceChangeListener =
            forceReloadListener
        findPreference<SwitchPreference>(Key.AUTO_SWITCH_ON_FAIL)!!.onPreferenceChangeListener =
            forceReloadListener
    }

    private fun bindTailscalePreferences() {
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
    }

    private fun bindMiscPreferences() {
        findPreference<EditTextPreference>(Key.SUBSCRIPTION_UPDATE_TIMEOUT_SEC)!!
            .setOnBindEditTextListener(EditTextPreferenceModifiers.Number)

        findPreference<SwitchPreference>(Key.ENABLE_CLASH_API)!!.setOnPreferenceChangeListener { _, newValue ->
            (activity as? MainActivity)?.refreshNavMenu(newValue as Boolean)
            needReload()
            true
        }
    }

    override fun onResume() {
        super.onResume()

        isProxyApps?.isChecked = DataStore.proxyApps
        globalCustomConfig?.notifyChanged()
        if (xmlResId == R.xml.global_preferences) {
            refreshNavigationSummaries()
        }
    }

    companion object {
        private const val ARG_XML_RES_ID = "xml_res_id"
        private const val ARG_TITLE_RES_ID = "title_res_id"

        fun newInstance(
            @XmlRes xmlResId: Int = R.xml.global_preferences,
            @StringRes titleResId: Int = R.string.settings,
        ) = SettingsPreferenceFragment().apply {
            arguments = Bundle().apply {
                putInt(ARG_XML_RES_ID, xmlResId)
                putInt(ARG_TITLE_RES_ID, titleResId)
            }
        }
    }

}
