package com.nhs.callcapture.bootstrap

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

data class AdbServiceEndpoint(
    val host: String,
    val port: Int,
    val serviceName: String
)

object MdnsDiscovery {

    const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."
    const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."

    suspend fun discoverConnect(context: Context, timeoutMs: Long = 4500L): AdbServiceEndpoint? =
        discoverFirst(context, SERVICE_TYPE_CONNECT, timeoutMs)

    suspend fun discoverPairing(context: Context, timeoutMs: Long = 5000L): AdbServiceEndpoint? =
        discoverFirst(context, SERVICE_TYPE_PAIRING, timeoutMs)

    private suspend fun discoverFirst(
        context: Context,
        serviceType: String,
        timeoutMs: Long
    ): AdbServiceEndpoint? {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var stopped = false
                lateinit var discoveryListener: NsdManager.DiscoveryListener

                fun stopSafely() {
                    if (!stopped) {
                        stopped = true
                        runCatching { nsd.stopServiceDiscovery(discoveryListener) }
                    }
                }

                discoveryListener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}

                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        if (!cont.isActive) return
                        @Suppress("DEPRECATION")
                        nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}

                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val host = resolved.host
                                val port = resolved.port
                                if (port > 0 && cont.isActive) {
                                    val hostIp = if (host is Inet4Address) {
                                        host.hostAddress ?: "127.0.0.1"
                                    } else {
                                        host?.hostAddress ?: "127.0.0.1"
                                    }
                                    stopSafely()
                                    cont.resume(AdbServiceEndpoint(hostIp, port, resolved.serviceName))
                                }
                            }
                        })
                    }

                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                    override fun onDiscoveryStopped(serviceType: String) {}

                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        stopSafely()
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                        stopped = true
                    }
                }

                cont.invokeOnCancellation { stopSafely() }
                runCatching {
                    nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
}
