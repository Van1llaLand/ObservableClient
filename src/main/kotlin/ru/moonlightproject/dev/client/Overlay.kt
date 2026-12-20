package ru.moonlightproject.dev.client

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.shapes.Shapes
import org.joml.Matrix4f
import ru.moonlightproject.dev.Observable
import kotlin.math.abs
import kotlin.math.roundToInt

object Overlay {
    private data class Label(val text: FormattedCharSequence, val halfWidth: Float, val color: Int)

    var enabled = true
    private var world: ClientLevel? = null
    private var report: ReportIndex? = null
    private var normalized = true
    private var cachedCenter = 0L
    private var cachedRadius = -1
    private var nearbyBlocks = emptyList<List<ReportIndex.Row>>()
    private val rotation = Matrix4f()
    private val labels = object : LinkedHashMap<ReportIndex.Row, Label>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ReportIndex.Row, Label>?): Boolean = size > 4096
    }

    fun load(level: ClientLevel? = Minecraft.getInstance().level) {
        world = level
        report = if (level != null) Observable.report else null
        cachedRadius = -1
        nearbyBlocks = emptyList()
        labels.clear()
    }

    private fun blockChunks(dimension: ReportIndex.Dimension, center: ChunkPos, radius: Int): List<List<ReportIndex.Row>> {
        val packedCenter = ChunkPos.pack(center.x, center.z)
        if (cachedCenter == packedCenter && cachedRadius == radius) return nearbyBlocks

        val buckets = dimension.blocksByChunk
        val chunks = ArrayList<Long>()
        val side = 2L * radius + 1
        if (buckets.size <= side * side) {
            val keys = buckets.keys.iterator()
            while (keys.hasNext()) {
                val key = keys.nextLong()
                if (abs(ChunkPos.getX(key) - center.x) <= radius && abs(ChunkPos.getZ(key) - center.z) <= radius) {
                    chunks.add(key)
                }
            }
        } else {
            for (x in center.x - radius..center.x + radius) {
                for (z in center.z - radius..center.z + radius) {
                    val key = ChunkPos.pack(x, z)
                    if (buckets.containsKey(key)) chunks.add(key)
                }
            }
        }
        // Rank by chunk coordinates so moving within a chunk cannot reorder the candidates.
        chunks.sortWith(compareBy<Long> { key ->
            val dx = ChunkPos.getX(key) - center.x
            val dz = ChunkPos.getZ(key) - center.z
            dx * dx + dz * dz
        }.thenBy(ChunkPos::getX).thenBy(ChunkPos::getZ))
        nearbyBlocks = chunks.mapNotNull { buckets[it] }
        cachedCenter = packedCenter
        cachedRadius = radius
        return nearbyBlocks
    }

    fun render(stack: PoseStack, collector: SubmitNodeCollector, camera: CameraRenderState) {
        if (!enabled || !camera.initialized) return
        val current = report ?: return
        val client = Minecraft.getInstance()
        val level = world ?: return
        if (client.level !== level) return
        val dimension = current.dimensions[level.dimension().identifier()] ?: return
        if (normalized != ClientSettings.normalized) {
            normalized = ClientSettings.normalized
            labels.clear()
        }
        val minimum = ClientSettings.minRate
        val cameraX = camera.pos.x
        val cameraY = camera.pos.y
        val cameraZ = camera.pos.z
        rotation.rotation(camera.orientation)

        fun distanceSquared(x: Double, y: Double, z: Double): Double {
            val dx = x - cameraX
            val dy = y - cameraY
            val dz = z - cameraZ
            return dx * dx + dy * dy + dz * dz
        }

        fun label(row: ReportIndex.Row, rate: Double, x: Double, y: Double, z: Double, block: Boolean): Int {
            val info = labels.getOrPut(row) {
                val text = Component.literal(RateFormatting.format(rate))
                val red = (rate / 100_000 * 255).coerceIn(0.0, 255.0).roundToInt()
                Label(text.visualOrderText, client.font.width(text) / 2f, (0xff shl 24) or (red shl 16) or ((255 - red) shl 8))
            }
            stack.pushPose()
            stack.translate(x - cameraX, y - cameraY, z - cameraZ)
            stack.mulPose(rotation)
            stack.scale(0.025f, -0.025f, 0.025f)
            collector.submitText(stack, -info.halfWidth, 0f, info.text, false, Font.DisplayMode.SEE_THROUGH,
                0xf000f0, if (block) -1 else info.color, 0, 0)
            stack.popPose()
            return info.color
        }

        val center = ChunkPos.containing(camera.blockPos)
        val blockDistance = ClientSettings.maxBlockDist
        val blockDistanceSquared = if (blockDistance == 0) Double.POSITIVE_INFINITY else blockDistance.toDouble() * blockDistance
        val chunkRadius = if (blockDistance == 0) client.options.effectiveRenderDistance else (blockDistance + 15) / 16
        val chunkLimit = ClientSettings.maxBlockChunks
        val outline = RenderTypes.linesTranslucent()
        var chunksDrawn = 0
        for (rows in blockChunks(dimension, center, chunkRadius)) {
            if (chunkLimit > 0 && chunksDrawn >= chunkLimit) break
            var drawn = false
            for (row in rows) {
                val rate = row.rate(current.data.ticks, normalized)
                if (rate < minimum) continue
                val pos = row.entry.position
                val x = pos.x + 0.5
                val y = pos.y + 0.5
                val z = pos.z + 0.5
                if (distanceSquared(x, y, z) > blockDistanceSquared) continue

                val color = label(row, rate, x, y, z, block = true)
                stack.pushPose()
                stack.translate(pos.x - cameraX, pos.y - cameraY, pos.z - cameraZ)
                collector.submitShapeOutline(stack, Shapes.block(), outline, color, 1f, true)
                stack.popPose()
                drawn = true
            }
            if (drawn) chunksDrawn++
        }

        val entityLimit = ClientSettings.maxEntityCount
        val entityDistance = ClientSettings.maxEntityDist.toDouble()
        val entityDistanceSquared = if (entityDistance == 0.0) Double.POSITIVE_INFINITY else entityDistance * entityDistance
        val delta = client.deltaTracker.getGameTimeDeltaPartialTick(true)
        val entities = if (normalized) dimension.entitiesByTotal else dimension.entitiesByMean
        var entitiesDrawn = 0
        for (row in entities) {
            if (entityLimit > 0 && entitiesDrawn >= entityLimit) break
            val rate = row.rate(current.data.ticks, normalized)
            if (rate < minimum) break
            val id = row.entry.entityId ?: continue
            val entity = level.getEntity(id) ?: continue
            if (entity.isRemoved) continue
            val pos = entity.getPosition(delta)
            if (distanceSquared(pos.x, pos.y, pos.z) > entityDistanceSquared) continue
            if (BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString() != row.entry.type) continue
            label(row, rate, pos.x, pos.y + entity.bbHeight + 0.33, pos.z, block = false)
            entitiesDrawn++
        }
    }
}
