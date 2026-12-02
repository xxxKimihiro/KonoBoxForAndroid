package io.nekohasekai.sagernet.bg

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ui.MainActivity
import io.nekohasekai.sagernet.utils.TrustedWifiCoordinator
import io.nekohasekai.sagernet.utils.WifiDirectHelper
import kotlinx.coroutines.delay

class TrustedWifiWatchService : Service() {

    companion object {
        const val CHANNEL_ID = "trusted-wifi"
        const val NOTIFICATION_ID = 23
    }

    private val wifiWatchListener: () -> Unit = {
        runOnMainDispatcher {
            delay(150L)
            TrustedWifiCoordinator.apply()
            if (!TrustedWifiCoordinator.isStopVpnMode()) {
                stopSelf()
            } else {
                val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification())
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        WifiDirectHelper.startWatch(wifiWatchListener)
        runOnMainDispatcher {
            delay(150L)
            TrustedWifiCoordinator.apply()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!TrustedWifiCoordinator.isStopVpnMode()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        return START_STICKY
    }

    override fun onDestroy() {
        WifiDirectHelper.removeWatch(wifiWatchListener)
        super.onDestroy()
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setWhen(0)
        .setSmallIcon(R.drawable.ic_service_idle)
        .setContentTitle(getString(R.string.wifi_trusted_watch_title))
        .setContentText(
            if (DataStoreHaltedOrHome()) getString(R.string.wifi_trusted_watch_paused)
            else getString(R.string.wifi_trusted_watch_idle)
        )
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        )
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .build()

    private fun DataStoreHaltedOrHome(): Boolean {
        return DataStore.trustedWifiHaltedVpn ||
            WifiDirectHelper.shouldUseDirect()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing != null) return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.wifi_trusted_watch_title),
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        } catch (e: Exception) {
            Logs.w(e)
        }
    }
}
