package de.kumpelfunk.app.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.awaitCancellation

/** Ob das Handy gerade über Mobilfunk im Netz ist. Mit VPN zählt das Netz darunter. */
object CallNetwork {
    private fun NetworkCapabilities.mobile() =
        hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !hasTransport(NetworkCapabilities.TRANSPORT_WIFI)

    fun isMobile(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java)
        .let { it.getNetworkCapabilities(it.activeNetwork) }?.mobile() == true

    /** Meldet jede Änderung, bis die Coroutine endet. */
    suspend fun watch(context: Context, onChange: (Boolean) -> Unit) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = onChange(capabilities.mobile())
        }
        onChange(isMobile(context))
        manager.registerDefaultNetworkCallback(callback)
        try {
            awaitCancellation()
        } finally {
            manager.unregisterNetworkCallback(callback)
        }
    }
}
