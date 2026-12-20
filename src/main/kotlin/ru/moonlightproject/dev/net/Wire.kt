package ru.moonlightproject.dev.net

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
internal class Wire {
    companion object {
        const val MAX_FRAME = 1_048_576
        private const val MAX_COMPRESSED = 16 * 1024 * 1024
        private const val MAX_INFLATED = 64 * 1024 * 1024
        private const val SERVER_PREFIX = "observable.net.S2CPacket$"

        fun request(packet: Any): ByteArray {
            val (type, body) = when (packet) {
                is C2SPacket.InitTPSProfile -> "InitTPSProfile" to
                    ProtoBuf.encodeToByteArray(C2SPacket.InitTPSProfile.serializer(), packet)
                C2SPacket.RequestAvailability -> "RequestAvailability" to byteArrayOf()
                is C2SPacket.RequestTeleport -> "RequestTeleport" to
                    ProtoBuf.encodeToByteArray(C2SPacket.RequestTeleport.serializer(), packet)
                else -> error("Unsupported Observable request")
            }
            val compressed = ByteArrayOutputStream()
            GZIPOutputStream(compressed).use { it.write(body) }
            return ByteArrayOutputStream().apply {
                writeField("observable.net.C2SPacket\$$type".toByteArray(Charsets.UTF_8))
                writeField(compressed.toByteArray())
            }.toByteArray()
        }

        private fun ByteArrayOutputStream.writeField(bytes: ByteArray) {
            var length = bytes.size
            while (length >= 128) {
                write((length and 127) or 128)
                length = length ushr 7
            }
            write(length)
            write(bytes)
        }

        private fun DataInputStream.readField(limit: Int): ByteArray {
            var length = 0L
            for (shift in 0..28 step 7) {
                val part = readUnsignedByte()
                length = length or ((part and 127).toLong() shl shift)
                if (part < 128) {
                    if (length > limit || length > available()) throw IOException("Invalid Observable field length")
                    return readNBytes(length.toInt())
                }
            }
            throw IOException("Invalid Observable length prefix")
        }
    }

    private var fragments: ByteArrayOutputStream? = null
    private var pending = 0

    fun reset() {
        fragments = null
        pending = 0
    }

    fun receive(frame: ByteArray): Any? {
        val input = DataInputStream(ByteArrayInputStream(frame))
        val flag = input.readUnsignedByte()
        val envelope = when (flag) {
            0 -> {
                reset()
                val count = input.readInt()
                if (count !in 2..4096) throw IOException("Invalid Observable fragment count")
                pending = count - 1
                fragments = ByteArrayOutputStream().also { it.write(input.readAllBytes()) }
                return null
            }
            1, 2 -> {
                val data = fragments ?: throw IOException("Missing first Observable fragment")
                if ((pending == 1) != (flag == 2) || data.size() + input.available() > MAX_COMPRESSED) {
                    reset()
                    throw IOException("Invalid Observable fragment sequence")
                }
                data.write(input.readAllBytes())
                pending--
                if (pending > 0) return null
                reset()
                data.toByteArray()
            }
            3 -> {
                reset()
                input.readAllBytes()
            }
            else -> throw IOException("Unknown Observable frame type")
        }
        val fields = DataInputStream(ByteArrayInputStream(envelope))
        val name = fields.readField(100).toString(Charsets.UTF_8)
        val compressed = fields.readField(MAX_COMPRESSED)
        if (fields.available() != 0) throw IOException("Trailing Observable frame data")
        val body = GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readNBytes(MAX_INFLATED + 1) }
        if (body.size > MAX_INFLATED) throw IOException("Observable report exceeds the decompression limit")
        return when (name) {
            SERVER_PREFIX + "Availability" -> ProtoBuf.decodeFromByteArray(S2CPacket.Availability.serializer(), body)
            SERVER_PREFIX + "ProfilingStarted" -> ProtoBuf.decodeFromByteArray(S2CPacket.ProfilingStarted.serializer(), body)
            SERVER_PREFIX + "ProfilingCompleted" -> S2CPacket.ProfilingCompleted
            SERVER_PREFIX + "ProfilerInactive" -> S2CPacket.ProfilerInactive
            SERVER_PREFIX + "ProfilingResult" -> ProtoBuf.decodeFromByteArray(S2CPacket.ProfilingResult.serializer(), body)
            else -> null
        }
    }
}
