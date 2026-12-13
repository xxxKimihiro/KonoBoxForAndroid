package com.easytier.jni

fun interface SocketProtector {
    fun protect(fd: Int): Boolean
}

fun interface ConfigServerEventCallback {
    fun onEvent(eventJson: String)
}

/**
 * EasyTier JNI bindings for KonoBox.
 * Native library is loaded lazily/safely so non-EasyTier users are unaffected
 * if the native binary is absent in a local debug build.
 */
object EasyTierJNI {
    @Volatile
    private var loadError: Throwable? = null

    private val loaded: Boolean by lazy {
        try {
            System.loadLibrary("easytier_android_jni")
            true
        } catch (t: Throwable) {
            loadError = t
            false
        }
    }

    fun isAvailable(): Boolean = loaded

    fun getLoadError(): Throwable? = loadError

    @JvmStatic
    external fun setSocketProtector(callback: SocketProtector?): Int

    @JvmStatic
    external fun setTunFd(instanceName: String, fd: Int): Int

    @JvmStatic
    external fun parseConfig(config: String): Int

    @JvmStatic
    external fun runNetworkInstance(config: String): Int

    @JvmStatic
    external fun retainNetworkInstance(instanceNames: Array<String>?): Int

    @JvmStatic
    external fun deleteNetworkInstance(instanceName: String): Int

    @JvmStatic
    external fun collectNetworkInfos(maxLength: Int): String?

    @JvmStatic
    external fun listInstances(maxLength: Int): String?

    @JvmStatic
    external fun callJsonRpc(
        serviceName: String,
        methodName: String,
        domainName: String?,
        payloadJson: String,
    ): String?

    @JvmStatic
    fun callJsonRpc(serviceName: String, methodName: String, payloadJson: String): String? {
        return callJsonRpc(serviceName, methodName, null, payloadJson)
    }

    @JvmStatic
    external fun getLastError(): String?

    @JvmStatic
    external fun startConfigServerClient(
        url: String,
        hostname: String?,
        machineId: String,
        secureMode: Boolean,
        callback: ConfigServerEventCallback?,
    ): Int

    @JvmStatic
    external fun stopConfigServerClient(): Int

    @JvmStatic
    external fun isConfigServerClientConnected(): Boolean

    @JvmStatic
    fun stopAllInstances(): Int = retainNetworkInstance(null)
}
