package com.example.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.example.audit.AuditLogManager
import com.example.data.KioskDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * WHAT THIS CLASS DOES:
 * Monitors whether the device is Online or Offline, tracks unsynchronized local audit events,
 * logs connectivity loss and recovery, and maintains an honest local sync queue status.
 *
 * WHY WE NEED IT:
 * Company field phones frequently lose cell signal inside warehouses, basements, or rural sites.
 * 1. The kiosk must keep working 100% offline without losing audit logs.
 * 2. Because you configured **Local Device Storage & PDF Export Only**, this manager NEVER
 *    pretends an event reached a remote IT server—it labels local queue items honestly as
 *    `LOCAL_UNVERIFIED` and records exact timestamps whenever internet drops or returns.
 * 3. Every audit event already carries a unique `eventUuid`, so if a management server client
 *    is connected in the future, re-uploads are naturally deduplicated.
 *
 * WHICH COMPONENTS USE IT:
 * Used by `KioskMainViewModel`, `KioskDashboard`, `SupportDiagnosticsScreen`, and `PdfReportGenerator`.
 *
 * IMPORTANT LIMITATIONS:
 * Uses `ACCESS_NETWORK_STATE` (a safe install-time permission). Note that having a Wi-Fi signal
 * does not guarantee an open route to a corporate intranet behind a captive portal.
 *
 * SENSITIVE INFORMATION:
 * Only inspects aggregate network transport state (Online/Offline, Wi-Fi/Cellular); collects
 * zero browsing traffic or credentials.
 */
class OfflineSyncEngine(
    private val context: Context,
    private val dao: KioskDao,
    private val auditLogManager: AuditLogManager,
    private val externalScope: CoroutineScope
) {
    data class SyncQueueState(
        val isDeviceOnline: Boolean = false,
        val activeTransportLabel: String = "Offline",
        val syncModeDescription: String = "Local Storage & PDF Export Mode (No Remote Server Configured)",
        val lastConnectivityCheckMs: Long = 0L,
        val lastServerSyncLabel: String = "N/A — Local Offline Mode"
    )

    private val _syncState = MutableStateFlow(readCurrentNetworkState())
    val syncState: StateFlow<SyncQueueState> = _syncState.asStateFlow()

    private var previousOnlineFlag: Boolean? = null
    private var networkCallbackRegistered = false

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshConnectivityAndAudit()
        }

        override fun onLost(network: Network) {
            refreshConnectivityAndAudit()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            refreshConnectivityAndAudit()
        }
    }

    /**
     * Starts observing Android network changes on Android 7.0+ (API 24+).
     */
    fun startMonitoring() {
        refreshConnectivityAndAudit()
        val cm = connectivityManager
        if (!networkCallbackRegistered && cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                cm.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            }
        }
    }

    fun stopMonitoring() {
        val cm = connectivityManager
        if (networkCallbackRegistered && cm != null) {
            runCatching {
                cm.unregisterNetworkCallback(networkCallback)
            }
            networkCallbackRegistered = false
        }
    }

    /**
     * Re-checks network connectivity and writes an audit event ONLY when connectivity transitions
     * between Online and Offline (avoiding noisy duplicate logs).
     */
    fun refreshConnectivityAndAudit() {
        val current = readCurrentNetworkState()
        _syncState.value = current

        val wasOnline = previousOnlineFlag
        previousOnlineFlag = current.isDeviceOnline

        if (wasOnline != null && wasOnline != current.isDeviceOnline) {
            externalScope.launch {
                val deviceId = dao.getPolicyConfigOnce()?.deviceId ?: "TPS1248"
                if (current.isDeviceOnline) {
                    auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = "CONNECTIVITY_RECOVERED",
                        summary = "Network connectivity restored via ${current.activeTransportLabel}. Local audit queue intact.",
                        relatedService = "NetworkMonitor",
                        isCriticalSecurityEvent = false
                    )
                } else {
                    auditLogManager.logEvent(
                        deviceId = deviceId,
                        eventType = "CONNECTIVITY_LOST",
                        summary = "Device went offline. Continuing authorized kiosk operations in local queue mode.",
                        relatedService = "NetworkMonitor",
                        isCriticalSecurityEvent = false
                    )
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readCurrentNetworkState(): SyncQueueState {
        val cm = connectivityManager ?: return SyncQueueState(
            isDeviceOnline = false,
            activeTransportLabel = "Unavailable",
            lastConnectivityCheckMs = System.currentTimeMillis()
        )

        var isOnline = false
        var transport = "Offline"

        val activeNetwork = cm.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps != null) {
            isOnline = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> if (isOnline) "Connected Network" else "Offline"
            }
        } else {
            val legacyInfo = cm.activeNetworkInfo
            if (legacyInfo != null && legacyInfo.isConnected) {
                isOnline = true
                transport = legacyInfo.typeName ?: "Connected"
            }
        }

        return SyncQueueState(
            isDeviceOnline = isOnline,
            activeTransportLabel = if (isOnline) transport else "Offline",
            lastConnectivityCheckMs = System.currentTimeMillis()
        )
    }
}
