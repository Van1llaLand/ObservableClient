package ru.moonlightproject.dev.net

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory

object BetterChannel {
    private val logger = LoggerFactory.getLogger("Observable")
    private val wire = Wire()
    private val serverbound = CustomPacketPayload.Type<Payload>(Identifier.fromNamespaceAndPath("observable", "channel-c2s"))
    private val clientbound = CustomPacketPayload.Type<Payload>(Identifier.fromNamespaceAndPath("observable", "channel-s2c"))

    private data class Payload(val id: CustomPacketPayload.Type<Payload>, val bytes: ByteArray) : CustomPacketPayload {
        override fun type() = id
    }

    private fun codec(type: CustomPacketPayload.Type<Payload>) =
        object : StreamCodec<RegistryFriendlyByteBuf, Payload> {
            override fun decode(buf: RegistryFriendlyByteBuf) = Payload(type, buf.readByteArray(Wire.MAX_FRAME))
            override fun encode(buf: RegistryFriendlyByteBuf, payload: Payload) {
                buf.writeByteArray(payload.bytes)
            }
        }

    fun register(consumer: (Any) -> Unit) {
        PayloadTypeRegistry.serverboundPlay().register(serverbound, codec(serverbound))
        PayloadTypeRegistry.clientboundPlay().register(clientbound, codec(clientbound))
        ClientPlayNetworking.registerGlobalReceiver(clientbound) { payload, _ ->
            val message = try {
                wire.receive(payload.bytes)
            } catch (error: Exception) {
                wire.reset()
                logger.warn("Could not read the Observable server response", error)
                null
            }
            if (message != null) consumer(message)
        }
    }

    fun reset() = wire.reset()

    fun sendToServer(packet: Any): Boolean {
        if (!ClientPlayNetworking.canSend(serverbound)) return false
        return try {
            ClientPlayNetworking.send(Payload(serverbound, Wire.request(packet)))
            true
        } catch (error: RuntimeException) {
            logger.warn("Could not send Observable request", error)
            false
        }
    }
}
