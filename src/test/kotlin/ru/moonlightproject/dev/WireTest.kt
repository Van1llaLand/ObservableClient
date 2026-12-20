package ru.moonlightproject.dev

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assumptions.assumeTrue
import ru.moonlightproject.dev.client.ReportIndex
import ru.moonlightproject.dev.net.C2SPacket
import ru.moonlightproject.dev.net.S2CPacket
import ru.moonlightproject.dev.net.Wire
import ru.moonlightproject.dev.server.ProfilingData
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
internal class WireTest {
    @Test
    fun `fragments yield a result only when the complete report arrives`() {
        val wire = Wire()
        val result = S2CPacket.ProfilingResult(ProfilingData(emptyMap(), emptyMap(), null, 2), null)
        val payload = envelope("ProfilingResult", ProtoBuf.encodeToByteArray(S2CPacket.ProfilingResult.serializer(), result))
        assertNull(wire.receive(byteArrayOf(0, 0, 0, 0, 3) + payload.copyOfRange(0, 8)))
        assertNull(wire.receive(byteArrayOf(1) + payload.copyOfRange(8, 24)))
        assertEquals(result, wire.receive(byteArrayOf(2) + payload.copyOfRange(24, payload.size)))
        assertThrows(IOException::class.java) { wire.receive(byteArrayOf(2, 0)) }
        assertEquals(result, wire.receive(byteArrayOf(3) + payload))
    }

    @Test
    fun `bad frame sequences cannot complete a previous report`() {
        val wire = Wire()
        assertThrows(IOException::class.java) { wire.receive(byteArrayOf(8)) }
        assertThrows(IOException::class.java) { wire.receive(byteArrayOf(3, 0x7f)) }
        assertThrows(IOException::class.java) { wire.receive(byteArrayOf(0, 0, 0, 0, 1)) }
        assertNull(wire.receive(byteArrayOf(0, 0, 0, 0, 3, 10)))
        assertThrows(IOException::class.java) { wire.receive(byteArrayOf(2, 0)) }
        assertThrows(IOException::class.java) { wire.receive(byteArrayOf(1, 0)) }
        val signal = byteArrayOf(3) + envelope("ProfilingCompleted", byteArrayOf())
        assertSame(S2CPacket.ProfilingCompleted, wire.receive(signal))
        assertThrows(IOException::class.java) { wire.receive(signal + byteArrayOf(0)) }
    }

    @Test
    fun `consume real Bridge fixtures and write client requests for cross-decoding`() {
        val configured = System.getProperty("observableWireFixture")
        assumeTrue(configured != null, "Bridge fixture directory not provided")
        val directory = Path.of(configured!!)
        val wire = Wire()
        val packets = mutableListOf<Any?>()
        DataInputStream(Files.newInputStream(directory.resolve("frames.bin"))).use { input ->
            while (input.available() != 0) {
                val outer = input.readNBytes(input.readInt())
                val payload = DataInputStream(outer.inputStream())
                var length = 0
                for (shift in 0..28 step 7) {
                    val part = payload.readUnsignedByte()
                    length = length or ((part and 0x7f) shl shift)
                    if (part < 128) break
                }
                assertEquals(length, payload.available())
                packets.add(wire.receive(payload.readNBytes(length)))
            }
        }
        assertEquals(S2CPacket.Availability.Available, packets[0])
        assertEquals(S2CPacket.Availability.NoPermissions, packets[1])
        assertEquals(S2CPacket.ProfilingStarted(142_857), packets[2])
        assertSame(S2CPacket.ProfilingCompleted, packets[3])
        assertSame(S2CPacket.ProfilerInactive, packets[4])
        assertTrue(ReportIndex((packets[5] as S2CPacket.ProfilingResult).data).isEmpty)
        assertTrue(packets.subList(6, packets.lastIndex).size >= 2)
        assertTrue(packets.subList(6, packets.lastIndex).all { it == null })
        val result = packets.last() as S2CPacket.ProfilingResult
        val report = ReportIndex(result.data)
        assertEquals(10_001, report.dimensions.values.sumOf { it.rows.size })
        assertEquals(60, result.data.ticks)
        assertEquals("https://observable.tas.sh/profile/fixture", result.link)
        assertEquals("Tick", result.data.traces?.children?.single()?.className)
        assertEquals(450.0, report.dimensions.values.flatMap { it.rows }.single { it.entry.entityId == 7 }.entry.rate)
        Files.write(directory.resolve("availability.req"), Wire.request(C2SPacket.RequestAvailability))
        Files.write(directory.resolve("init.req"), Wire.request(C2SPacket.InitTPSProfile(3, true)))
    }

    private fun envelope(type: String, body: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        val name = "observable.net.S2CPacket\$$type".toByteArray()
        val gzip = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(body) } }.toByteArray()
        require(gzip.size < 128)
        write(name.size)
        write(name)
        write(gzip.size)
        write(gzip)
    }.toByteArray()
}
