package app.omnibridge.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.ext.SdkExtensions
import java.net.Inet4Address
import java.util.concurrent.Executor

/** Finds candidate addresses for the already QR-paired certificate. It does not authenticate. */
internal class MdnsDiscovery(
    context: Context,
    private val pairing: Pairing,
    private val worker: Handler,
    private val addressesChanged: () -> Unit,
) {
    companion object {
        private const val TYPE = "_omnibridge._tcp."
        private const val PORT = 8765
    }

    private val manager = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val serviceCallbacks = HashMap<String, NsdManager.ServiceInfoCallback>()
    private val executor = Executor { command -> worker.post(command) }
    private var resolvedName: String? = null
    private var epoch = 0

    fun start() = restart()

    /** Re-browse after Android reports a Wi-Fi network change. */
    fun restart() {
        worker.post {
            epoch++
            listener?.let { runCatching { manager.stopServiceDiscovery(it) } }
            listener = null
            unregisterServiceCallbacks()
            resolvedName = null
            releaseMulticastLock()
            if (pairing.updateDiscovered(emptyList())) addressesChanged()
            begin(epoch)
        }
    }

    fun stop() {
        worker.post {
            epoch++
            listener?.let { runCatching { manager.stopServiceDiscovery(it) } }
            listener = null
            unregisterServiceCallbacks()
            resolvedName = null
            if (pairing.updateDiscovered(emptyList())) addressesChanged()
            releaseMulticastLock()
        }
    }

    private fun begin(generation: Int) {
        if (requiresMulticastLock()) {
            multicastLock = wifi.createMulticastLock("OmniBridge discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        val next = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                worker.post {
                    if (generation != epoch || !service.serviceName.startsWith(pairing.servicePrefix)) return@post
                    resolve(service, generation)
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                worker.post {
                    if (generation == epoch && resolvedName == service.serviceName) {
                        resolvedName = null
                        if (pairing.updateDiscovered(emptyList())) addressesChanged()
                    }
                }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                worker.post {
                    if (generation == epoch) {
                        runCatching { manager.stopServiceDiscovery(this) }
                        if (listener === this) listener = null
                        releaseMulticastLock()
                    }
                }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
        }
        listener = next
        try {
            @Suppress("DEPRECATION")
            manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, next)
        } catch (_: SecurityException) {
            listener = null
            releaseMulticastLock()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(service: NsdServiceInfo, generation: Int) {
        if (serviceCallbacks.containsKey(service.serviceName) || resolvedName == service.serviceName) return
        if (supportsServiceInfoCallbacks()) {
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    worker.post { acceptResolved(serviceInfo, service.serviceName, generation) }
                }

                override fun onServiceLost() {
                    worker.post {
                        if (generation == epoch && resolvedName == service.serviceName) {
                            resolvedName = null
                            if (pairing.updateDiscovered(emptyList())) addressesChanged()
                        }
                    }
                }

                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    worker.post {
                        serviceCallbacks.remove(service.serviceName)
                        if (generation == epoch) resolveLegacy(service, generation)
                    }
                }

                override fun onServiceInfoCallbackUnregistered() {
                    worker.post {
                        if (serviceCallbacks[service.serviceName] === this) {
                            serviceCallbacks.remove(service.serviceName)
                        }
                    }
                }
            }
            serviceCallbacks[service.serviceName] = callback
            try {
                manager.registerServiceInfoCallback(service, executor, callback)
            } catch (_: Exception) {
                serviceCallbacks.remove(service.serviceName)
                resolveLegacy(service, generation)
            }
        } else {
            resolveLegacy(service, generation)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveLegacy(service: NsdServiceInfo, generation: Int) {
        try {
            manager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onServiceResolved(info: NsdServiceInfo) {
                    worker.post { acceptResolved(info, service.serviceName, generation) }
                }

                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            })
        } catch (_: IllegalArgumentException) {
            // Another resolution may still be in flight. A later discovery event retries.
        } catch (_: SecurityException) {
            releaseMulticastLock()
        }
    }

    @Suppress("DEPRECATION")
    private fun acceptResolved(info: NsdServiceInfo, expectedName: String, generation: Int) {
        if (generation != epoch || info.serviceName != expectedName || info.port != PORT) return
        if (info.attributes["fp"]?.decodeToString() != pairing.fingerprint) return

        val addresses = if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses
        } else {
            listOfNotNull(info.host)
        }.filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
        resolvedName = info.serviceName
        if (pairing.updateDiscovered(addresses)) addressesChanged()
    }

    private fun unregisterServiceCallbacks() {
        if (supportsServiceInfoCallbacks()) {
            serviceCallbacks.values.forEach { callback ->
                runCatching { manager.unregisterServiceInfoCallback(callback) }
            }
        }
        serviceCallbacks.clear()
    }

    private fun supportsServiceInfoCallbacks(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7

    private fun requiresMulticastLock(): Boolean = Build.VERSION.SDK_INT < 33 ||
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) < 7

    private fun releaseMulticastLock() {
        multicastLock?.let { lock ->
            if (lock.isHeld) lock.release()
        }
        multicastLock = null
    }
}
