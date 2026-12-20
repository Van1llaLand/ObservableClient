package ru.moonlightproject.dev.net

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import org.slf4j.LoggerFactory
import ru.moonlightproject.dev.client.ReportIndex
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object BetterChannel {
    private val logger = LoggerFactory.getLogger("Observable")
    private const val MAX_QUEUED_BYTES = 24 * 1024 * 1024

    private class Session(val connection: ClientPacketListener) {
        val wire = Wire()
        val queuedBytes = AtomicInteger()
        @Volatile var failed = false
    }

    private var session: Session? = null
    private val decoder = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1024), { task ->
        Thread(task, "Observable report reader").apply { isDaemon = true }
    }).apply { allowCoreThreadTimeOut(true) }

    private val serverbound = CustomPacketPayload.Type<Payload>(Identifier.fromNamespaceAndPath("observable", "channel-c2s"))
    private val clientbound = CustomPacketPayload.Type<Payload>(Identifier.fromNamespaceAndPath("observable", "channel-s2c"))

    private data class Payload(val id: CustomPacketPayload.Type<Payload>, val bytes: ByteArray) : CustomPacketPayload {
        override fun type() = id
    }

    internal data class DecodedReport(val packet: S2CPacket.ProfilingResult, val index: ReportIndex)
    internal data object InvalidReport

    private fun codec(type: CustomPacketPayload.Type<Payload>) =
        object : StreamCodec<RegistryFriendlyByteBuf, Payload> {
            override fun decode(buf: RegistryFriendlyByteBuf) = Payload(type, buf.readByteArray(Wire.MAX_FRAME))
            override fun encode(buf: RegistryFriendlyByteBuf, payload: Payload) {
                buf.writeByteArray(payload.bytes)
            }
        }

    fun register(consumer: (Any, Long) -> Unit) {
        PayloadTypeRegistry.serverboundPlay().register(serverbound, codec(serverbound))
        PayloadTypeRegistry.clientboundPlay().register(clientbound, codec(clientbound))
        ClientPlayConnectionEvents.INIT.register { connection, _ ->
            session?.failed = true
            decoder.queue.clear()
            session = Session(connection)
        }
        ClientPlayConnectionEvents.DISCONNECT.register { connection, _ ->
            val owner = session ?: return@register
            if (owner.connection !== connection) return@register
            owner.failed = true
            session = null
            decoder.queue.clear()
        }
        ClientPlayNetworking.registerGlobalReceiver(clientbound) { payload, context ->
            val owner = session ?: return@registerGlobalReceiver
            if (owner.connection !== context.player().connection || owner.failed) return@registerGlobalReceiver
            val time = System.nanoTime()
            val client = context.client()
            val size = payload.bytes.size
            fun reject() {
                owner.failed = true
                decoder.queue.clear()
                logger.warn("Observable report queue limit exceeded")
                client.execute { if (session === owner) consumer(InvalidReport, time) }
            }
            if (owner.queuedBytes.addAndGet(size) > MAX_QUEUED_BYTES) {
                reject()
                return@registerGlobalReceiver
            }
            try {
                decoder.execute {
                    owner.queuedBytes.addAndGet(-size)
                    if (owner.failed) return@execute
                    val message = decode(owner.wire, payload.bytes) ?: return@execute
                    client.execute { if (session === owner && !owner.failed) consumer(message, time) }
                }
            } catch (_: RejectedExecutionException) {
                reject()
            }
        }
    }

    private fun decode(wire: Wire, bytes: ByteArray): Any? {
        return try {
            val packet = wire.receive(bytes)
            if (packet is S2CPacket.ProfilingResult) DecodedReport(packet, ReportIndex(packet.data)) else packet
        } catch (error: Exception) {
            wire.reset()
            logger.warn("Could not read the Observable server response", error)
            InvalidReport
        } catch (_: StackOverflowError) {
            wire.reset()
            logger.warn("Observable report trace exceeds the decoding depth")
            InvalidReport
        }
    }

    fun sendToServer(packet: Any): Boolean {
        if (Minecraft.getInstance().connection == null || !ClientPlayNetworking.canSend(serverbound)) return false
        return try {
            ClientPlayNetworking.send(Payload(serverbound, Wire.request(packet)))
            true
        } catch (error: RuntimeException) {
            logger.warn("Could not send Observable request", error)
            false
        }
    }
}
