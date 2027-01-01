package de.kumpelfunk.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Kostet das Netz kein Datenvolumen, kostet es welches, oder ist keines da? */
enum class Net { FREE, COSTS, NONE }

/** Ob das Netz gerade kein Datenvolumen kostet. Ohne Netz gilt es als kostend, so hält es auch Android. */
object FreeNetwork {
    fun isFree(context: Context): Boolean = !context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Meldet den Stand und jede Änderung. */
    fun watch(context: Context): Flow<Boolean> = changes(context).map { it == Net.FREE }

    /** Ebenso, sagt aber auch ohne Netz gleich Bescheid. */
    fun watchNet(context: Context): Flow<Net> = changes(context).onStart {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        if (manager.activeNetwork == null) emit(Net.NONE)
    }.distinctUntilChanged()

    private fun changes(context: Context): Flow<Net> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) Net.FREE else Net.COSTS)
            }

            override fun onLost(network: Network) {
                trySend(Net.NONE)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }
}
