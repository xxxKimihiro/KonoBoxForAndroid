package io.nekohasekai.sagernet.group

import android.net.Network
import android.net.NetworkCapabilities
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.USER_AGENT
import io.nekohasekai.sagernet.ktx.readableMessage
import libcore.Libcore
import moe.matsuri.nb4a.utils.Util
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Fetch subscription HTTP content. When the VPN is up and the selected node is dead,
 * a plain Libcore request via SOCKS still goes through that node and can hang the update.
 * With [DataStore.subscriptionUpdateDirectFallback] (default on), failures retry on a
 * NOT_VPN network so the fetch bypasses the tunnel.
 *
 * [preferUnderlyingNetwork] is set for app-start updates when the user enabled
 * "update on the underlying network at start".
 */
object SubscriptionHttp {

    @Volatile
    var preferUnderlyingNetwork: Boolean = false

    private val executor = Executors.newCachedThreadPool()

    data class Result(
        val content: String,
        val userinfo: String?,
        val contentDisposition: String?,
    )

    fun fetch(link: String, userAgent: String?): Result {
        val ua = userAgent?.takeIf { it.isNotBlank() } ?: USER_AGENT
        val timeoutMs = DataStore.subscriptionUpdateTimeoutSec.coerceIn(2, 120) * 1000
        val fallback = DataStore.subscriptionUpdateDirectFallback

        if (preferUnderlyingNetwork) {
            try {
                fetchViaNotVpn(link, ua, timeoutMs)?.let { return it }
            } catch (e: Exception) {
                Logs.w("Subscription via underlying network failed: ${e.readableMessage}")
            }
        }

        return try {
            fetchViaLibcore(link, ua, useSocks = true, timeoutMs = timeoutMs)
        } catch (e: Exception) {
            if (!fallback) throw e
            Logs.w("Subscription via proxy failed, retry direct: ${e.readableMessage}")
            try {
                fetchViaNotVpn(link, ua, timeoutMs)?.let { return it }
            } catch (e2: Exception) {
                Logs.w("Subscription via underlying network failed: ${e2.readableMessage}")
            }
            fetchViaLibcore(link, ua, useSocks = false, timeoutMs = timeoutMs)
        }
    }

    fun notVpnNetwork(): Network? {
        val cm = SagerNet.connectivity
        val current = SagerNet.underlyingNetwork
        if (current != null && isNotVpnInternet(current)) return current
        return try {
            cm.allNetworks.firstOrNull { isNotVpnInternet(it) }
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
    }

    private fun isNotVpnInternet(network: Network): Boolean {
        val caps = SagerNet.connectivity.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun fetchViaNotVpn(link: String, userAgent: String, timeoutMs: Int): Result? {
        val network = notVpnNetwork() ?: return null
        return fetchViaUnderlyingNetwork(network, link, userAgent, timeoutMs)
    }

    private fun fetchViaLibcore(
        link: String,
        userAgent: String,
        useSocks: Boolean,
        timeoutMs: Int,
    ): Result {
        val future = executor.submit<Result> {
            val response = Libcore.newHttpClient().apply {
                if (useSocks) trySocks5(DataStore.mixedPort)
                tryH3Direct()
                when (DataStore.appTLSVersion) {
                    "1.3" -> restrictedTLS()
                }
            }.newRequest().apply {
                if (DataStore.allowInsecureOnRequest) {
                    allowInsecure()
                }
                setURL(link)
                setUserAgent(userAgent)
            }.execute()

            val content = Util.getStringBox(response.contentString)
            Result(
                content = content,
                userinfo = Util.getStringBox(response.getHeader("Subscription-Userinfo"))
                    .takeIf { it.isNotBlank() },
                contentDisposition = Util.getStringBox(response.getHeader("content-disposition"))
                    .takeIf { it.isNotBlank() },
            )
        }
        return try {
            future.get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            error("subscription fetch timed out after ${timeoutMs}ms")
        } catch (e: Exception) {
            future.cancel(true)
            throw (e.cause ?: e)
        }
    }

    private fun fetchViaUnderlyingNetwork(
        network: Network,
        link: String,
        userAgent: String,
        timeoutMs: Int,
    ): Result {
        val conn = network.openConnection(URL(link)) as HttpURLConnection
        try {
            conn.instanceFollowRedirects = true
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", userAgent)
            conn.requestMethod = "GET"
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code")
            }
            val content = conn.inputStream.bufferedReader().use { it.readText() }
            return Result(
                content = content,
                userinfo = conn.getHeaderField("Subscription-Userinfo"),
                contentDisposition = conn.getHeaderField("content-disposition"),
            )
        } finally {
            conn.disconnect()
        }
    }
}
