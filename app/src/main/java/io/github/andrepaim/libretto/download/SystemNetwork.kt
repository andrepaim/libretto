// The default-network callback is copied from DistillPod's
// app/src/main/java/dev/distillpod/android/work/DownloadNetwork.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only), with Libretto's NetworkAccess; the
// one-off reading of the current network is new.
package io.github.andrepaim.libretto.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Android's view of the phone's network, as [NetworkAccess] (null: no network). */
object SystemNetwork {
    /**
     * The default network now. Whether Android blocks this app's network is reported only through
     * the callback, so here it is taken as not blocked; a background download waits through
     * WorkManager's network constraint anyway.
     */
    fun current(context: Context): NetworkAccess? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        return NetworkAccess(blocked = false, metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }

    /**
     * The default network as it changes, for a screen that shows "waiting for Wi-Fi". Since API 29
     * the callback also reports a network that Android blocks for this app, with
     * onBlockedStatusChanged after onAvailable and onCapabilitiesChanged. Nothing is emitted until
     * the blocked status of the current network is known.
     */
    fun changes(context: Context): Flow<NetworkAccess?> = callbackFlow {
        val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            private var blocked: Boolean? = null
            private var metered = true
            private var wifi = false
            override fun onAvailable(network: Network) {
                if (network != current) {
                    current = network
                    blocked = null
                    metered = true
                    wifi = false
                }
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network != current) return
                wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                publish()
            }
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (network != current) return
                this.blocked = blocked
                publish()
            }
            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                blocked = null
                trySend(null)
            }
            private fun publish() {
                blocked?.let { trySend(NetworkAccess(it, metered, wifi)) }
            }
        }
        // Too many registered callbacks throws; the view then stays unknown, which never counts as blocked.
        val registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
        awaitClose { if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }.conflate()
}
