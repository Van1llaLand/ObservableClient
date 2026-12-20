package ru.moonlightproject.dev.client

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.renderer.rendertype.RenderTypes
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
    private val rotation = Matrix4f()
    // Bounded cache, populated only for rows actually drawn.
    private val labels = object : LinkedHashMap<ReportIndex.Row, Label>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ReportIndex.Row, Label>?): Boolean = size > 4096
    }

    fun load(level: ClientLevel? = Minecraft.getInstance().level) {
        world = level
        report = if (level != null) Observable.report else null
        labels.clear()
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
        val frustum = camera.cullFrustum.takeIf { camera.isFrustumCaptured }
        rotation.rotation(camera.orientation)

        fun visible(x: Double, y: Double, z: Double, distanceSquared: Double): Boolean {
            val dx = x - cameraX
            val dy = y - cameraY
            val dz = z - cameraZ
            return dx * dx + dy * dy + dz * dz <= distanceSquared &&
                (frustum == null || frustum.pointInFrustum(x, y, z))
        }

        fun label(row: ReportIndex.Row, rate: Double, x: Double, y: Double, z: Double): Int {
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
                0xf000f0, info.color, 0, 0)
            stack.popPose()
            return info.color
        }

        val center = ChunkPos.containing(camera.blockPos)
        val blockDistance = minOf(ClientSettings.maxBlockDist, (client.options.effectiveRenderDistance + 2) * 16)
        val blockDistanceSquared = blockDistance.toDouble() * blockDistance
        val chunks = (blockDistance + 15) / 16
        val buckets = dimension.blocksByChunk
        var blocksDrawn = 0
        fun drawBlocks(entries: List<ReportIndex.Row>?) {
            if (entries == null) return
            for (row in entries) {
                // A fixed rendering budget bounds submission cost. It does not truncate the report or Jade.
                if (blocksDrawn >= 256) return
                val rate = row.rate(current.data.ticks, normalized)
                if (rate < minimum) continue
                val pos = row.entry.position
                val x = pos.x + 0.5
                val y = pos.y + 0.5
                val z = pos.z + 0.5
                if (!visible(x, y, z, blockDistanceSquared) || !level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) continue
                if (ReportObjects.block(level, pos, level.getBlockState(pos), level.getBlockEntity(pos)) !== row) continue
                val color = label(row, rate, x, y, z)
                stack.pushPose()
                stack.translate(pos.x - cameraX, pos.y - cameraY, pos.z - cameraZ)
                collector.submitShapeOutline(stack, Shapes.block(), RenderTypes.linesTranslucent(), color, 1f, true)
                stack.popPose()
                blocksDrawn++
            }
        }

        val side = 2L * chunks + 1
        if (buckets.size <= side * side) {
            val entries = buckets.long2ObjectEntrySet().fastIterator()
            while (entries.hasNext() && blocksDrawn < 256) {
                val bucket = entries.next()
                val chunk = bucket.longKey
                if (abs(ChunkPos.getX(chunk) - center.x) <= chunks && abs(ChunkPos.getZ(chunk) - center.z) <= chunks) {
                    drawBlocks(bucket.value)
                }
            }
        } else {
            // Search nearby buckets first, without walking every profiled chunk.
            for (radius in 0..chunks) {
                if (blocksDrawn >= 256) break
                for (offset in -radius..radius) {
                    drawBlocks(buckets[ChunkPos.pack(center.x + offset, center.z - radius)])
                    if (radius > 0) drawBlocks(buckets[ChunkPos.pack(center.x + offset, center.z + radius)])
                }
                for (offset in 1 - radius until radius) {
                    drawBlocks(buckets[ChunkPos.pack(center.x - radius, center.z + offset)])
                    drawBlocks(buckets[ChunkPos.pack(center.x + radius, center.z + offset)])
                }
            }
        }

        if (!dimension.hasEntities || ClientSettings.maxEntityCount == 0) return
        val entityDistance = ClientSettings.maxEntityDist.toDouble()
        val entityDistanceSquared = entityDistance * entityDistance
        val delta = client.deltaTracker.getGameTimeDeltaPartialTick(true)
        var entitiesDrawn = 0
        for (entity in level.entitiesForRendering()) {
            if (entitiesDrawn >= ClientSettings.maxEntityCount) break
            if (!visible(entity.x, entity.y + entity.bbHeight + 0.33, entity.z, entityDistanceSquared)) continue
            val row = ReportObjects.entity(level, entity) ?: continue
            val rate = row.rate(current.data.ticks, normalized)
            if (rate < minimum) continue
            val pos = entity.getPosition(delta)
            label(row, rate, pos.x, pos.y + entity.bbHeight + 0.33, pos.z)
            entitiesDrawn++
        }
    }
}
