package ru.moonlightproject.dev.client

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.shapes.Shapes
import org.joml.Matrix4f
import ru.moonlightproject.dev.Observable
import kotlin.math.abs
import kotlin.math.roundToInt

object Overlay {
    private data class EntityEntry(
        val id: Int,
        val profilePosition: BlockPos,
        val rate: Double,
        val label: Component,
        val textWidth: Float,
        val color: Int
    )

    private data class BlockEntry(
        val position: BlockPos,
        val rate: Double,
        val label: Component,
        val textWidth: Float,
        val color: Int
    )

    var enabled = true
    private var entities: List<EntityEntry> = emptyList()
    private var blocks: Map<ChunkPos, List<BlockEntry>> = emptyMap()

    fun load(level: ClientLevel? = Minecraft.getInstance().level) {
        entities = emptyList()
        blocks = emptyMap()
        val data = Observable.RESULTS ?: return
        val dimension = level?.dimension()?.identifier() ?: return
        if (data.ticks <= 0) return
        val font = Minecraft.getInstance().font

        fun rate(nanos: Double, ticks: Int): Double =
            if (ClientSettings.normalized) nanos * ticks / data.ticks else nanos

        entities = data.entities[dimension].orEmpty()
            .mapNotNull { row ->
                val id = row.entityId ?: return@mapNotNull null
                val value = rate(row.rate, row.ticks)
                if (value < ClientSettings.minRate) return@mapNotNull null
                val label = Component.literal(RateFormatting.format(value))
                EntityEntry(id, row.position, value, label, font.width(label).toFloat(), color(value))
            }
            .sortedByDescending { it.rate }

        blocks = data.blocks[dimension].orEmpty()
            .mapNotNull { row ->
                val value = rate(row.rate, row.ticks)
                if (value < ClientSettings.minRate) return@mapNotNull null
                val label = Component.literal(RateFormatting.format(value))
                BlockEntry(row.position, value, label, font.width(label).toFloat(), color(value))
            }
            .groupBy { ChunkPos.containing(it.position) }
    }

    private fun color(rate: Double): Int {
        val red = (rate / 100_000 * 255).roundToInt().coerceIn(0, 255)
        return (0xff shl 24) or (red shl 16) or ((255 - red) shl 8)
    }

    fun render(stack: PoseStack, collector: SubmitNodeCollector, camera: CameraRenderState) {
        if (!enabled || Observable.RESULTS == null) return
        val client = Minecraft.getInstance()
        val level = client.level ?: return
        val rotation = Matrix4f().rotation(camera.orientation)
        val delta = client.deltaTracker.getGameTimeDeltaPartialTick(true)
        val frustum = camera.cullFrustum.takeIf { camera.isFrustumCaptured }

        fun label(x: Double, y: Double, z: Double, text: Component, textWidth: Float, tint: Int) {
            stack.pushPose()
            stack.translate(x - camera.pos.x, y - camera.pos.y, z - camera.pos.z)
            stack.mulPose(rotation)
            stack.scale(0.025f, -0.025f, 0.025f)
            collector.submitText(
                stack, -textWidth / 2f, 0f, text.visualOrderText,
                false, Font.DisplayMode.SEE_THROUGH, 0xf000f0, tint, 0, 0
            )
            stack.popPose()
        }

        val center = ChunkPos.containing(camera.blockPos)
        val distance = ClientSettings.maxBlockDist.toDouble().coerceAtLeast(0.0)
        val distanceSquared = distance * distance
        val chunkRadius = ((distance.toInt().coerceAtLeast(0) + 15) / 16)
        // Traverse only buckets that contain profiled blocks. Chunk bounds reject distant buckets
        // before allocating positions or submitting text/outline render nodes.
        for ((chunk, entries) in blocks) {
            if (abs(chunk.x - center.x) > chunkRadius || abs(chunk.z - center.z) > chunkRadius) continue
            for (entry in entries) {
                val block = entry.position
                val dx = block.x + 0.5 - camera.pos.x
                val dy = block.y + 0.5 - camera.pos.y
                val dz = block.z + 0.5 - camera.pos.z
                val labelX = block.x + 0.5
                val labelY = block.y + 0.5
                val labelZ = block.z + 0.5
                if (dx * dx + dy * dy + dz * dz > distanceSquared) continue
                if (frustum != null && !frustum.pointInFrustum(labelX, labelY, labelZ)) continue
                label(labelX, labelY, labelZ, entry.label, entry.textWidth, -1)

                stack.pushPose()
                stack.translate(block.x - camera.pos.x, block.y - camera.pos.y, block.z - camera.pos.z)
                collector.submitShapeOutline(stack, Shapes.block(), RenderTypes.linesTranslucent(), entry.color, 1f, true)
                stack.popPose()
            }
        }

        val maxDistance = ClientSettings.maxEntityDist.toDouble().coerceAtLeast(0.0)
        val maxDistanceSquared = maxDistance * maxDistance
        val broadphaseDistance = maxDistance + 64.0
        val broadphaseSquared = broadphaseDistance * broadphaseDistance
        var drawn = 0
        for (entry in entities) {
            if (drawn >= ClientSettings.maxEntityCount) break
            val sample = entry.profilePosition
            val sampleX = sample.x + 0.5 - camera.pos.x
            val sampleY = sample.y + 0.5 - camera.pos.y
            val sampleZ = sample.z + 0.5 - camera.pos.z
            if (sampleX * sampleX + sampleY * sampleY + sampleZ * sampleZ > broadphaseSquared) continue

            val entity = level.getEntity(entry.id) ?: continue
            if (entity.isRemoved) continue
            val pos = entity.getPosition(delta)
            val dx = pos.x - camera.pos.x
            val dy = pos.y - camera.pos.y
            val dz = pos.z - camera.pos.z
            if (dx * dx + dy * dy + dz * dz > maxDistanceSquared) continue
            val labelY = pos.y + entity.bbHeight + 0.33
            if (frustum != null && !frustum.pointInFrustum(pos.x, labelY, pos.z)) continue
            label(pos.x, labelY, pos.z, entry.label, entry.textWidth, entry.color)
            drawn++
        }
    }
}
