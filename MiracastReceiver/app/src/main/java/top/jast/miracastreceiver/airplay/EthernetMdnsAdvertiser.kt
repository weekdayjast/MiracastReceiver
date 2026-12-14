package top.jast.miracastreceiver.airplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.*
import timber.log.Timber
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Older Android mdnsd builds lose Ethernet announcements when Wi-Fi is enabled (#52).
 * NSD still owns collision handling; this responder repeats its registered records on
 * connected Ethernet links, without advertising on P2P, VPN or disconnected Wi-Fi.
 */
internal class EthernetMdnsAdvertiser(
    context: Context,
    private val services: List<AirPlayMdnsPacket.Service>,
    private val hostId: String
) {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var scope: CoroutineScope? = null
    private val group = InetSocketAddress("224.0.0.251", 5353)

    @Synchronized fun start() {
        if (scope != null) return
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { active ->
            active.launch {
                val workers = mutableMapOf<Inet4Address, Job>()
                try {
                    while (isActive) {
                        val addresses = ethernetAddresses()
                        workers.keys.toList().forEach { ip ->
                            if (ip !in addresses || workers[ip]?.isActive != true) {
                                workers.remove(ip)?.cancelAndJoin()
                            }
                        }
                        addresses.forEach { ip ->
                            if (ip !in workers) workers[ip] = launch { serve(ip) }
                        }
                        delay(5_000)
                    }
                } finally {
                    workers.values.forEach { it.cancel() }
                }
            }
        }
    }

    @Synchronized fun stop() {
        scope?.cancel()
        scope = null
    }

    private fun ethernetAddresses(): Set<Inet4Address> = runCatching {
        connectivity.allNetworks.flatMap { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) != true) emptyList()
            else connectivity.getLinkProperties(network)?.linkAddresses.orEmpty()
                .mapNotNull { it.address as? Inet4Address }.filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        }.toSet()
    }.getOrElse {
        Timber.w(it, "AirPlay: cannot enumerate Ethernet links")
        emptySet()
    }

    private suspend fun serve(ip: Inet4Address) {
        try {
            coroutineScope {
                val network = requireNotNull(NetworkInterface.getByInetAddress(ip))
                val records = AirPlayMdnsPacket(services, ip.hostAddress!!, hostId)
                MulticastSocket(null).use { bound ->
                    // Binding the concrete IP also receives unicast queries that mdnsd
                    // would otherwise consume on its wildcard :5353 socket.
                    configure(bound, InetSocketAddress(ip, 5353), network)
                    MulticastSocket(null).use { multicast ->
                        configure(multicast, InetSocketAddress(5353), network)
                        multicast.joinGroup(group, network)
                        val systemSeen = ConcurrentHashMap<String, Long>()
                        fun now() = android.os.SystemClock.elapsedRealtime()
                        val readyAt = now() + 1_000
                        fun systemHealthy() = services.all { now() - (systemSeen[it.type] ?: Long.MIN_VALUE / 2) < 15_000 }
                        val advertised = AtomicBoolean(false)
                        fun announce(ttl: Int = 120) {
                            val data = records.response(ttl)
                            bound.send(DatagramPacket(data, data.size, group))
                        }
                        suspend fun receive(socket: MulticastSocket) {
                            val buffer = ByteArray(9000)
                            while (isActive) {
                                val request = DatagramPacket(buffer, buffer.size)
                                try { socket.receive(request) } catch (_: SocketTimeoutException) { continue }
                                val packet = buffer.copyOf(request.length)
                                if (request.address == ip) {
                                    records.systemServices(packet).forEach { systemSeen[it] = now() }
                                }
                                val query = records.query(packet, request.port) ?: continue
                                if (now() < readyAt || systemHealthy()) continue
                                val data = records.response(query = query)
                                bound.send(DatagramPacket(data, data.size,
                                    if (query.unicast) request.socketAddress else group))
                            }
                        }
                        try {
                            launch {
                                var lastAnnouncement = 0L
                                while (isActive) {
                                    val probe = records.discoveryQuery()
                                    bound.send(DatagramPacket(probe, probe.size, group))
                                    delay(1_000)
                                    if (systemHealthy()) {
                                        advertised.set(false)
                                    } else if (!advertised.get() || now() - lastAnnouncement >= 30_000) {
                                        announce()
                                        if (!advertised.get()) Timber.i("AirPlay supplemental mDNS on %s (%s)", ip.hostAddress, network.name)
                                        advertised.set(true)
                                        lastAnnouncement = now()
                                    }
                                    delay(4_000)
                                }
                            }
                            launch { receive(multicast) }
                            receive(bound)
                        } finally {
                            if (advertised.get() && !systemHealthy()) runCatching { announce(0) }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The supervisor retries failed/new links; system NSD remains registered.
            Timber.w(e, "AirPlay Ethernet mDNS failed on %s", ip.hostAddress)
        }
    }

    private fun configure(socket: MulticastSocket, address: InetSocketAddress, network: NetworkInterface) {
        socket.reuseAddress = true
        socket.bind(address)
        socket.networkInterface = network
        socket.timeToLive = 255
        socket.soTimeout = 1_000
    }
}
