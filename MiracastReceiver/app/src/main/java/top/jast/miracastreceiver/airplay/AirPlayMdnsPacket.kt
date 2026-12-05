package top.jast.miracastreceiver.airplay

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress

/** Supplemental Ethernet records using the names already claimed by Android NSD. */
internal class AirPlayMdnsPacket(
    private val services: List<Service>, ip: String, hostId: String
) {
    data class Service(val name: String, val type: String, val port: Int, val txt: Map<String, ByteArray>)
    data class Question(val labels: List<String>, val type: Int, val clazz: Int)
    data class Query(val id: Int, val questions: List<Question>, val unicast: Boolean)
    private val host = listOf("airplay-$hostId", "local")
    private val address = InetAddress.getByName(ip).address.also { require(it.size == 4) }
    private fun type(service: Service) = service.type.trim('.').split('.') + "local"
    // A display name containing dots is a single DNS label, not a domain name.
    private fun instance(service: Service) = listOf(service.name) + type(service)

    fun discoveryQuery(): ByteArray = bytes {
        writeShort(0); writeShort(0); writeShort(services.size); writeInt(0); writeShort(0)
        services.forEach { write(name(type(it))); writeShort(12); writeShort(1) }
    }

    /** Recognize mdnsd on a working link before enabling the supplemental responder.
     * Its SRV target differs from our private host. Never compete with a live NSD
     * responder by publishing a second SRV target for the same service instance.
     */
    fun systemServices(data: ByteArray): Set<String> = runCatching {
        require(data.size >= 12 && word(data, 2) and 0x8000 != 0)
        var at = 12
        repeat(word(data, 4)) { at = readName(data, at).second + 4; require(at <= data.size) }
        val found = mutableSetOf<String>()
        val count = word(data, 6) + word(data, 8) + word(data, 10)
        require(count <= 256)
        repeat(count) {
            val (owner, end) = readName(data, at)
            require(end + 10 <= data.size)
            val length = word(data, end + 8)
            val dataStart = end + 10
            at = dataStart + length
            require(at <= data.size)
            if (word(data, end) == 33 && length >= 7 &&
                data.copyOfRange(end + 4, end + 8).any { it.toInt() != 0 }) {
                val target = readName(data, dataStart + 6).first
                services.filter {
                    instance(it).map(String::lowercase) == owner.map(String::lowercase) &&
                        it.port == word(data, dataStart + 4) && target != host
                }.forEach { found += it.type }
            }
        }
        found
    }.getOrDefault(emptySet())

    fun query(data: ByteArray, sourcePort: Int): Query? = runCatching {
        require(data.size >= 12)
        if (word(data, 2) and 0x8000 != 0) return null
        val count = word(data, 4)
        require(count in 1..32)
        var at = 12
        val questions = List(count) {
            val (labels, end) = readName(data, at)
            require(end + 4 <= data.size)
            at = end + 4
            Question(labels, word(data, end), word(data, end + 2))
        }
        val names = services.flatMap { listOf(type(it), instance(it)) } + listOf(host, ENUMERATION)
        val relevant = questions.filter { q ->
            q.clazz and 0x7fff == 1 && q.type in listOf(1, 12, 16, 33, 255) &&
                names.any { it.map(String::lowercase) == q.labels.map(String::lowercase) }
        }
        if (relevant.isEmpty()) return null
        val legacy = sourcePort != 5353
        Query(if (legacy) word(data, 0) else 0, if (legacy) questions else emptyList(),
            legacy || relevant.any { it.clazz and 0x8000 != 0 })
    }.getOrNull()

    fun response(ttl: Int = 120, query: Query? = null): ByteArray = bytes {
        writeShort(query?.id ?: 0); writeShort(0x8400)
        val questions = query?.questions.orEmpty()
        writeShort(questions.size); writeShort(services.size * 4 + 1); writeInt(0)
        questions.forEach { write(name(it.labels)); writeShort(it.type); writeShort(it.clazz and 0x7fff) }
        fun record(owner: List<String>, kind: Int, unique: Boolean, data: ByteArray) {
            write(name(owner)); writeShort(kind)
            writeShort(if (unique && questions.isEmpty()) 0x8001 else 1)
            writeInt(if (questions.isEmpty()) ttl else minOf(ttl, 10))
            writeShort(data.size); write(data)
        }
        services.forEach { service ->
            record(ENUMERATION, 12, false, name(type(service)))
            record(type(service), 12, false, name(instance(service)))
            record(instance(service), 33, true, bytes {
                writeShort(0); writeShort(0); writeShort(service.port); write(name(host))
            })
            record(instance(service), 16, true, bytes {
                service.txt.forEach { (key, value) ->
                    val item = "$key=".toByteArray(Charsets.UTF_8) + value
                    require(item.size <= 255); writeByte(item.size); write(item)
                }
                if (service.txt.isEmpty()) writeByte(0)
            })
        }
        record(host, 1, true, address)
    }

    private fun name(labels: List<String>): ByteArray = bytes {
        labels.forEach {
            val value = it.toByteArray(Charsets.UTF_8)
            require(value.size in 1..63)
            writeByte(value.size); write(value)
        }
        writeByte(0)
    }

    private fun readName(data: ByteArray, start: Int): Pair<List<String>, Int> {
        var at = start
        var end = -1
        val labels = mutableListOf<String>()
        val visited = mutableSetOf<Int>()
        repeat(128) {
            require(at in data.indices && visited.add(at))
            val size = data[at].toInt() and 255
            if (size == 0) return labels to if (end < 0) at + 1 else end
            if (size and 0xc0 == 0xc0) {
                require(at + 1 < data.size)
                if (end < 0) end = at + 2
                at = ((size and 63) shl 8) or (data[at + 1].toInt() and 255)
            } else {
                require(size in 1..63 && at + size < data.size)
                labels += data.copyOfRange(at + 1, at + size + 1).toString(Charsets.UTF_8)
                at += size + 1
            }
        }
        error("Invalid DNS name")
    }

    private fun word(data: ByteArray, at: Int) =
        ((data[at].toInt() and 255) shl 8) or (data[at + 1].toInt() and 255)

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply { DataOutputStream(this).block() }.toByteArray()

    companion object { private val ENUMERATION = listOf("_services", "_dns-sd", "_udp", "local") }
}
