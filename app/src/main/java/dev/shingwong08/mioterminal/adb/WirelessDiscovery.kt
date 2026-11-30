package dev.shingwong08.mioterminal.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
import java.net.NetworkInterface

/** Android 14: NsdServiceInfo.getHostAddresses() lists every address of the service. */
private const val SDK_HOST_ADDRESSES = 34

/**
 * Finds this device's own Wireless debugging services over mDNS (NsdManager): the connect port
 * (advertised while Wireless debugging is on) and the pairing port (advertised while the
 * "Pair device with pairing code" dialog is open). Services of other devices on the same Wi-Fi
 * are ignored by checking that the resolved address belongs to one of our interfaces.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): Gives the NsdManager.
 */
class WirelessDiscovery(context: Context) {
    data class Endpoint(val name: String, val port: Int)

    private val nsd = context.getSystemService(NsdManager::class.java)

    private val connectWatch = Watch(CONNECT_TYPE)
    private val pairingWatch = Watch(PAIRING_TYPE)

    /** The connect port of this device, or null while none is known. */
    val connect: StateFlow<Endpoint?> = connectWatch.found.asStateFlow()

    /** The pairing port of this device, or null while the pairing dialog is not open. */
    val pairing: StateFlow<Endpoint?> = pairingWatch.found.asStateFlow()

    /** Starts looking for the connect port; every call needs a matching [stopConnect]. */
    fun startConnect() = connectWatch.start()

    /** Stops looking for the connect port, once every caller of [startConnect] has stopped. */
    fun stopConnect() = connectWatch.stop()

    /** Starts looking for the pairing port; every call needs a matching [stopPairing]. */
    fun startPairing() = pairingWatch.start()

    /** Stops looking for the pairing port, once every caller of [startPairing] has stopped. */
    fun stopPairing() = pairingWatch.stop()

    /**
     * Discovery of one service type, shared by everyone who needs it.
     *
     * Parameters:
     *     Mandatory:
     *         - type (String): The mDNS service type, e.g. "_adb-tls-connect._tcp".
     */
    private inner class Watch(private val type: String) {
        val found = MutableStateFlow<Endpoint?>(null)
        private var listener: NsdManager.DiscoveryListener? = null
        private val pending = ArrayDeque<NsdServiceInfo>()
        private var resolving = false

        /** Several components may watch at once; discovery runs while any of them does. */
        private var users = 0

        /** Adds a user and starts discovery if it is not running yet. */
        @Synchronized
        fun start() {
            users++
            if (listener != null || nsd == null) return
            // A listener cannot be reused after stopServiceDiscovery(), so each start gets a new one.
            val newListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    synchronized(this@Watch) { if (listener === this) listener = null }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onServiceFound(info: NsdServiceInfo) = enqueue(info)
                override fun onServiceLost(info: NsdServiceInfo) {
                    if (found.value?.name == info.serviceName) found.value = null
                }
            }
            listener = newListener
            try {
                nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, newListener)
            } catch (_: RuntimeException) {
                listener = null
            }
        }

        /** Removes a user and stops discovery when nobody needs it any more. */
        @Synchronized
        fun stop() {
            if (users == 0) return
            users--
            if (users > 0) return
            val runningListener = listener ?: return
            listener = null
            pending.clear()
            try {
                nsd?.stopServiceDiscovery(runningListener)
            } catch (_: RuntimeException) {
                // Already stopped by the system.
            }
        }

        /**
         * Queues a found service for resolving (to learn its address and port).
         *
         * Parameters:
         *     Mandatory:
         *         - info (NsdServiceInfo): The service NsdManager found.
         */
        @Synchronized
        private fun enqueue(info: NsdServiceInfo) {
            pending.addLast(info)
            resolveNext()
        }

        /**
         * Resolves the next queued service. Before Android 14 NsdManager resolves one service
         * at a time, so resolves are queued and run one after another.
         */
        @Synchronized
        private fun resolveNext() {
            if (resolving || listener == null) return
            val next = pending.removeFirstOrNull() ?: return
            resolving = true
            @Suppress("DEPRECATION")
            nsd?.resolveService(next, object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (isLocal(info)) found.value = Endpoint(info.serviceName, info.port)
                    resolveFinished()
                }

                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = resolveFinished()
            })
        }

        /** A resolve ended (either way): start the next one. */
        @Synchronized
        private fun resolveFinished() {
            resolving = false
            resolveNext()
        }
    }

    /**
     * Tells whether a resolved service runs on this device rather than on another one on the
     * same Wi-Fi.
     *
     * Parameters:
     *     Mandatory:
     *         - info (NsdServiceInfo): A resolved service.
     * Returns:
     *     Boolean: true when one of its addresses belongs to one of our network interfaces.
     */
    private fun isLocal(info: NsdServiceInfo): Boolean {
        val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= SDK_HOST_ADDRESSES) {
            info.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }
        if (addresses.isEmpty()) return false
        val localAddresses = localAddresses()
        return addresses.any { eachAddress -> normalize(eachAddress) in localAddresses }
    }

    /**
     * Lists the addresses of this device's network interfaces.
     *
     * Returns:
     *     Set<String>: Normalized addresses (see [normalize]); empty when they cannot be read.
     */
    private fun localAddresses(): Set<String> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { eachInterface -> eachInterface.inetAddresses.toList() }
            .map(::normalize)
            .toSet()
    } catch (_: Exception) {
        emptySet()
    }

    /**
     * Writes an address as text without the IPv6 zone, so the same address always compares equal.
     * Example: "fe80::1%wlan0" -> "fe80::1"
     *
     * Parameters:
     *     Mandatory:
     *         - address (InetAddress): The address.
     * Returns:
     *     String: The address without "%zone"; empty when it has no text form.
     */
    private fun normalize(address: InetAddress): String = address.hostAddress.orEmpty().substringBefore('%')

    companion object {
        const val CONNECT_TYPE = "_adb-tls-connect._tcp"
        const val PAIRING_TYPE = "_adb-tls-pairing._tcp"
    }
}
