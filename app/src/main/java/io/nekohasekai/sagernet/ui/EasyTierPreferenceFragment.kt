package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.core.view.ViewCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreference
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.widget.ListListener

class EasyTierPreferenceFragment : PreferenceFragmentCompat() {

    private var customTomlHint: Preference? = null
    private val forceReloadListener by lazy { createForceReloadListener() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)
        listView.layoutManager = FixedLinearLayoutManager(listView)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        DataStore.initGlobal()
        addPreferencesFromResource(R.xml.easytier_preferences)

        customTomlHint = findPreference("easytierCustomTomlHint")
        updateCustomTomlHint(DataStore.easytierCustomToml)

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
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { preference, newValue ->
                updateCustomTomlHint(newValue as? String)
                forceReloadListener.onPreferenceChange(preference, newValue)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateCustomTomlHint(DataStore.easytierCustomToml)
    }

    private fun updateCustomTomlHint(toml: String?) {
        customTomlHint?.isVisible = !toml.isNullOrBlank()
    }

}
