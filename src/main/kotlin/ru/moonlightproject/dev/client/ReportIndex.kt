package ru.moonlightproject.dev.client

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.level.ChunkPos
import ru.moonlightproject.dev.server.ProfilingData
import java.util.Locale

/** Numeric data shared by the results screen, world overlay and optional tooltip providers. */
internal class ReportIndex(val data: ProfilingData) {
    class Row(val dimension: Identifier, val entry: ProfilingData.Entry, val totalNanos: Double, val ordinal: Int) {
        val searchText: String = entry.type.lowercase(Locale.ROOT)
        fun rate(ticks: Int, normalized: Boolean): Double =
            if (normalized) totalNanos / ticks else entry.rate
    }

    class Dimension(rows: List<Row>) {
        val rows: List<Row> = rows.sortedByDescending { it.totalNanos }
        val byMean: List<Row> by lazy(LazyThreadSafetyMode.NONE) { this.rows.sortedByDescending { it.entry.rate } }
        private val entities = Int2ObjectOpenHashMap<Row>()
        private val blocks = Long2ObjectOpenHashMap<Row>()
        private val otherBlockTypes = Long2ObjectOpenHashMap<MutableList<Row>>()
        private val ambiguousEntities = HashSet<Int>()
        val blocksByChunk = Long2ObjectOpenHashMap<MutableList<Row>>()

        init {
            for (row in this.rows) {
                val id = row.entry.entityId
                if (id != null) {
                    if (entities.putIfAbsent(id, row) != null) ambiguousEntities.add(id)
                } else {
                    val pos = row.entry.position.asLong()
                    if (blocks.putIfAbsent(pos, row) != null) {
                        otherBlockTypes.computeIfAbsent(pos) { _: Long -> ArrayList(1) }.add(row)
                    }
                    blocksByChunk.computeIfAbsent(ChunkPos.pack(row.entry.position)) { _: Long -> ArrayList() }.add(row)
                }
            }
            ambiguousEntities.forEach(entities::remove)
        }

        val entitiesByTotal: List<Row> by lazy(LazyThreadSafetyMode.NONE) {
            this.rows.filter { it.entry.entityId?.let(entities::get) === it }
        }
        val entitiesByMean: List<Row> by lazy(LazyThreadSafetyMode.NONE) {
            entitiesByTotal.sortedByDescending { it.entry.rate }
        }

        fun entity(id: Int, type: String): Row? = entities[id]?.takeIf { it.entry.type == type }
        fun block(pos: BlockPos, type: String): Row? {
            val key = pos.asLong()
            val first = blocks[key] ?: return null
            var match = first.takeIf { it.entry.position == pos && it.entry.type == type }
            val others = otherBlockTypes[key] ?: return match
            for (row in others) {
                if (row.entry.position != pos || row.entry.type != type) continue
                if (match != null) return null
                match = row
            }
            return match
        }
    }

    val dimensions: Map<Identifier, Dimension>
    val isEmpty: Boolean get() = dimensions.isEmpty()

    init {
        val grouped = LinkedHashMap<Identifier, MutableList<Row>>()
        var ordinal = 0
        fun add(source: Map<Identifier, List<ProfilingData.Entry>>, entities: Boolean) {
            for ((dimension, records) in source) {
                for (entry in records) {
                    if ((entry.entityId != null) != entities || (entry.entityId ?: 0) < 0) continue
                    if (entry.ticks <= 0 || !entry.rate.isFinite() || entry.rate < 0) continue
                    val total = entry.rate * entry.ticks
                    if (!total.isFinite()) continue
                    grouped.getOrPut(dimension, ::ArrayList).add(Row(dimension, entry, total, ordinal++))
                }
            }
        }
        if (data.ticks > 0) {
            add(data.entities, true)
            add(data.blocks, false)
        }
        dimensions = grouped.entries.sortedBy { it.key.toString() }.associate { it.key to Dimension(it.value) }
    }

    fun filtered(query: String, minimum: Int, normalized: Boolean): Map<Identifier, List<Row>> {
        val needle = query.trim().lowercase(Locale.ROOT)
        return dimensions.mapValues { (id, dimension) ->
            val dimensionMatches = id.toString().contains(needle)
            val ordered = if (normalized) dimension.rows else dimension.byMean
            if (dimensionMatches && minimum == 0) ordered else ordered.filter {
                it.rate(data.ticks, normalized) >= minimum && (dimensionMatches || it.searchText.contains(needle))
            }
        }.filterValues { it.isNotEmpty() }
    }

    data class Totals(val nanos: Double, val calls: Long, val objects: Int) {
        fun mean(): Double = if (calls == 0L) 0.0 else nanos / calls
        fun perTick(ticks: Int): Double = nanos / ticks
    }

    companion object {
        fun totals(rows: Iterable<Row>): Totals {
            var nanos = 0.0
            var calls = 0L
            var objects = 0
            for (row in rows) {
                nanos += row.totalNanos
                calls += row.entry.ticks
                objects++
            }
            return Totals(nanos, calls, objects)
        }
    }
}
