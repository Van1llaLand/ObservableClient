package ru.moonlightproject.dev.client

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import org.joml.Matrix4f
import ru.moonlightproject.dev.Observable
import kotlin.math.roundToInt

object Overlay {
    private data class EntityEntry(val id: Int, val rate: Double)
    private data class BlockEntry(val position: BlockPos, val rate: Double)

    var enabled = true
    private var entities = emptyList<EntityEntry>()
    private var blocks = emptyMap<ChunkPos, List<BlockEntry>>()

    fun load(level: ClientLevel? = Minecraft.getInstance().level) {
        entities = emptyList()
        blocks = emptyMap()
        val data = Observable.RESULTS ?: return
        val dimension = level?.dimension()?.identifier() ?: return
        if (data.ticks <= 0) return

        fun rate(nanos: Double, ticks: Int): Double =
            if (ClientSettings.normalized) nanos * ticks / data.ticks else nanos

        entities = data.entities[dimension].orEmpty()
            .mapNotNull { row -> row.entityId?.let { EntityEntry(it, rate(row.rate, row.ticks)) } }
            .filter { it.rate >= ClientSettings.minRate }
            .sortedByDescending { it.rate }

        blocks = data.blocks[dimension].orEmpty()
            .map { BlockEntry(it.position, rate(it.rate, it.ticks)) }
            .filter { it.rate >= ClientSettings.minRate }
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

        fun label(pos: Vec3, rate: Double, color: Int) {
            val text = Component.literal("${(rate / 1000).roundToInt()} μs/t")
            stack.pushPose()
            stack.translate(pos.x - camera.pos.x, pos.y - camera.pos.y, pos.z - camera.pos.z)
            stack.mulPose(rotation)
            stack.scale(0.025f, -0.025f, 0.025f)
            collector.submitText(
                stack, -client.font.width(text) / 2f, 0f, text.visualOrderText,
                false, Font.DisplayMode.SEE_THROUGH, 0xf000f0, color, 0, 0
            )
            stack.popPose()
        }

        val center = ChunkPos.containing(camera.blockPos)
        val distance = ClientSettings.maxBlockDist
        val chunks = (distance + 15) / 16
        for (x in center.x - chunks..center.x + chunks) {
            for (z in center.z - chunks..center.z + chunks) {
                for (entry in blocks[ChunkPos(x, z)].orEmpty()) {
                    val pos = Vec3.atCenterOf(entry.position)
                    if (camera.pos.distanceToSqr(pos) > distance.toDouble() * distance) continue
                    label(pos, entry.rate, -1)

                    stack.pushPose()
                    stack.translate(entry.position.x - camera.pos.x, entry.position.y - camera.pos.y, entry.position.z - camera.pos.z)
                    collector.submitShapeOutline(stack, Shapes.block(), RenderTypes.linesTranslucent(), color(entry.rate), 1f, true)
                    stack.popPose()
                }
            }
        }

        val maxDistance = ClientSettings.maxEntityDist.toDouble()
        var drawn = 0
        for (entry in entities) {
            if (drawn >= ClientSettings.maxEntityCount) break
            val entity = level.getEntity(entry.id) ?: continue
            if (entity.isRemoved) continue
            val pos = entity.getPosition(delta)
            if (camera.pos.distanceToSqr(pos) > maxDistance * maxDistance) continue
            label(pos.add(0.0, entity.bbHeight + 0.33, 0.0), entry.rate, color(entry.rate))
            drawn++
        }
    }
}
