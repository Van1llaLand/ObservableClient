package ru.moonlightproject.dev

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import ru.moonlightproject.dev.client.ReportIndex
import ru.moonlightproject.dev.client.ReportLifecycle
import ru.moonlightproject.dev.client.TeleportCommand
import ru.moonlightproject.dev.server.ProfilingData
import ru.moonlightproject.dev.server.ProfilingData.Entry

internal class ReportTest {
    private val overworld = Identifier.parse("minecraft:overworld")
    private val end = Identifier.parse("minecraft:the_end")
    private val trace = ProfilingData.SerializedTraceMap("Fixture", "tick", emptyList(), 1)
    private val position = BlockPos(-17, 64, 34)

    @Test
    fun `raw and normalized values preserve weighted aggregation and numeric ordering`() {
        val fastFrequent = entry("zombie", 900.0, 10, 4)
        val slowRare = entry("zombie", 1_200.0, 1, 5)
        val report = report(listOf(fastFrequent, slowRare), ticks = 20)
        val rows = report.dimensions.getValue(overworld).rows
        assertEquals(450.0, rows.first().rate(20, true))
        assertEquals(900.0, rows.first().rate(20, false))
        assertSame(fastFrequent, rows[0].entry)
        assertSame(slowRare, report.filtered("ZOMBIE", 1_000, false).getValue(overworld).single().entry)
        assertEquals(listOf(fastFrequent), report.filtered("overworld", 100, true).getValue(overworld).map { it.entry })
        assertTrue(report.filtered("the_end", 0, true).isEmpty())
        val totals = ReportIndex.totals(rows)
        assertEquals(10_200.0, totals.nanos)
        assertEquals(11L, totals.calls)
        assertEquals(510.0, totals.perTick(20))
        assertEquals(10_200.0 / 11, totals.mean())
        assertSame(trace, rows[0].entry.traces)
    }

    @Test
    fun `lookup rejects mismatched and ambiguous objects and isolates dimensions`() {
        val zombie = entry("zombie", 45.0, 2, 15)
        val pig = entry("pig", 90.0, 1, 15)
        val barrel = entry("barrel", 150.0, 1)
        val water = entry("water", 400.0, 1)
        val unique = report(listOf(zombie), listOf(barrel, water), endEntities = listOf(pig))
        assertSame(zombie, unique.dimensions.getValue(overworld).entity(15, "minecraft:zombie")?.entry)
        assertSame(pig, unique.dimensions.getValue(end).entity(15, "minecraft:pig")?.entry)
        assertNull(unique.dimensions.getValue(end).entity(15, "minecraft:zombie"))
        assertNull(unique.dimensions.getValue(overworld).entity(14, "minecraft:zombie"))
        val blocks = unique.dimensions.getValue(overworld)
        assertSame(barrel, blocks.block(position, "minecraft:barrel")?.entry)
        assertSame(water, blocks.block(position, "minecraft:water")?.entry)
        assertNull(blocks.block(position, "minecraft:stone"))
        assertNull(blocks.block(position.above(), "minecraft:barrel"))
        val duplicate = report(listOf(zombie, pig), listOf(barrel, barrel, barrel, water)).dimensions.getValue(overworld)
        assertNull(duplicate.entity(15, "minecraft:zombie"))
        assertNull(duplicate.block(position, "minecraft:barrel"))
        assertSame(water, duplicate.block(position, "minecraft:water")?.entry)
    }

    @Test
    fun `empty invalid and deferred reports never open a screen prematurely`() {
        val valid = report(listOf(entry("zombie", 10.0, 2, 4)))
        val empty = report(listOf(entry("zombie", Double.NaN, 1, 2), entry("pig", 1.0, 0, 3)))
        val lifecycle = ReportLifecycle()
        assertTrue(empty.isEmpty)
        assertTrue(report(listOf(entry("pig", 1.0, 1, 8)), ticks = 0).isEmpty)
        lifecycle.arrived(empty, true)
        assertFalse(lifecycle.shouldOpen(empty, true, true))
        lifecycle.arrived(valid, true)
        assertFalse(lifecycle.shouldOpen(valid, false, true))
        assertTrue(lifecycle.shouldOpen(valid, true, true))
        assertFalse(lifecycle.shouldOpen(valid, true, true))
        lifecycle.arrived(valid, false)
        assertFalse(lifecycle.shouldOpen(valid, true, true))
        lifecycle.arrived(valid, true)
        lifecycle.clear()
        assertFalse(lifecycle.shouldOpen(valid, true, true))
        lifecycle.arrived(valid, true)
        assertFalse(lifecycle.shouldOpen(empty, true, true))
    }

    @Test
    fun `teleport uses the existing dimension command for positions and entities`() {
        assertEquals("observable tp minecraft:overworld position -16.5 65 34.5", TeleportCommand.build(overworld, null, position))
        assertEquals("observable tp minecraft:the_end entity 4", TeleportCommand.build(end, 4, position))
        assertNull(TeleportCommand.build(overworld, -1, position))
        assertNull(TeleportCommand.build(overworld, null, BlockPos(30_000_000, 64, 0)))
        assertNull(TeleportCommand.build(overworld, null, BlockPos(0, Int.MAX_VALUE, 0)))
    }

    private fun entry(type: String, rate: Double, calls: Int, id: Int? = null) =
        Entry(id, position, "minecraft:$type", rate, calls, trace)

    private fun report(entities: List<Entry>, blocks: List<Entry> = emptyList(), ticks: Int = 20,
                       endEntities: List<Entry> = emptyList()): ReportIndex =
        ReportIndex(ProfilingData(mapOf(overworld to entities, end to endEntities), mapOf(overworld to blocks), null, ticks))
}
