package io.nekohasekai.sagernet.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.WifiTrustedAction
import io.nekohasekai.sagernet.bg.TrustedWifiWatchService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs

/**
 * Trusted Wi-Fi "stop VPN" mode. The VPN process dies when the service is
 * stopped, so a separate watcher service keeps the SSID callback alive and
 * restarts the VPN after leaving a trusted network.
 */
object TrustedWifiCoordinator {

    fun isStopVpnMode(): Boolean {
        // Tailscale-only mode must keep the VPN up so the tailnet stays reachable.
        return DataStore.wifiDirectEnabled &&
            DataStore.wifiTrustedAction == WifiTrustedAction.STOP_VPN &&
            !DataStore.isTailscaleOnly()
    }

    fun syncWatcher(context: Context = SagerNet.application) {
        val intent = Intent(context, TrustedWifiWatchService::class.java)
        if (isStopVpnMode()) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                Logs.w(e)
            }
        } else {
            try {
                context.stopService(intent)
            } catch (e: Exception) {
                Logs.w(e)
            }
            if (!DataStore.wifiDirectEnabled) {
                DataStore.trustedWifiHaltedVpn = false
            }
        }
    }

    fun apply() {
        if (!isStopVpnMode()) return
        when (WifiDirectHelper.evaluate()) {
            WifiDirectHelper.DirectDecision.UNKNOWN -> {
                Logs.d("Trusted Wi-Fi SSID not ready")
            }
            WifiDirectHelper.DirectDecision.DIRECT -> {
                haltIfRunning()
            }
            WifiDirectHelper.DirectDecision.PROXY -> {
                resumeIfHalted()
            }
        }
    }

    fun shouldSuppressStart(): Boolean {
        return isStopVpnMode() && WifiDirectHelper.shouldUseDirect()
    }

    private fun haltIfRunning() {
        val running = DataStore.serviceState.started
        if (running) {
            Logs.d("Trusted Wi-Fi: stopping VPN (ssid=${WifiDirectHelper.currentSsid()})")
            DataStore.trustedWifiHaltedVpn = true
            DataStore.wifiDirectActive = false
            SagerNet.stopService()
        } else if (DataStore.persistAcrossReboot && DataStore.selectedProxy > 0L) {
            // Persist the intent to auto-start once the user leaves home.
            DataStore.trustedWifiHaltedVpn = true
        }
    }

    private fun resumeIfHalted() {
        if (!DataStore.trustedWifiHaltedVpn) return
        if (DataStore.selectedProxy <= 0L && !DataStore.isTailscaleOnly()) {
            DataStore.trustedWifiHaltedVpn = false
            return
        }
        if (DataStore.serviceState.started) {
            DataStore.trustedWifiHaltedVpn = false
            return
        }
        Logs.d("Trusted Wi-Fi: restarting VPN after leaving ${WifiDirectHelper.currentSsid()}")
        DataStore.trustedWifiHaltedVpn = false
        SagerNet.startService()
    }
}
