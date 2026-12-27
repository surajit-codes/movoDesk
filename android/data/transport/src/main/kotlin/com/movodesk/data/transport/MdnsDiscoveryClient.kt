package com.movodesk.data.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.movodesk.domain.DiscoveredHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Discovers MovoDesk Windows hosts advertising _movodesk._tcp. via Android NsdManager (mDNS).
 */
class MdnsDiscoveryClient(context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()

    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (discoveryListener != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val addr = serviceInfo.host?.hostAddress ?: return
                        val hostId = serviceInfo.attributes["host"]?.decodeToString()
                        val discovered = DiscoveredHost(
                            serviceName = serviceInfo.serviceName,
                            hostAddress = addr,
                            port = serviceInfo.port,
                            hostId = hostId
                        )
                        _hosts.value = (_hosts.value.filterNot {
                            it.hostAddress == addr && it.port == serviceInfo.port
                        } + discovered)
                    }
                })
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                _hosts.value = _hosts.value.filterNot { it.serviceName == service.serviceName }
            }

            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryListener = null
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: IllegalArgumentException) {
            discoveryListener = null
        }
    }

    fun stop() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        try {
            nsdManager.stopServiceDiscovery(listener)
        } catch (_: IllegalArgumentException) {
        }
    }

    private companion object {
        const val SERVICE_TYPE = "_movodesk._tcp."
    }
}
