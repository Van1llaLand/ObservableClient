package ru.moonlightproject.dev.client

import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import ru.moonlightproject.dev.Observable

/** Connects immutable report rows to the current Minecraft connection's objects. */
internal object ReportObjects {
    private var world: ClientLevel? = null
    private val arrival = Int2LongOpenHashMap().apply { defaultReturnValue(Long.MIN_VALUE) }
    var completedNanos = 0L
        private set
    private var pendingCompleted = 0L

    fun worldChanged(level: ClientLevel?) {
        if (world !== level) {
            world = level
            arrival.clear()
        }
    }

    fun entityLoaded(entity: Entity, level: ClientLevel) {
        worldChanged(level)
        arrival.put(entity.id, System.nanoTime())
    }

    fun entityUnloaded(entity: Entity, level: ClientLevel) {
        if (world === level) arrival.remove(entity.id)
    }

    fun started() {
        pendingCompleted = 0L
    }

    fun completed(time: Long) {
        pendingCompleted = time
    }

    fun install(time: Long) {
        completedNanos = pendingCompleted.takeIf { it != 0L } ?: time
        pendingCompleted = 0L
    }

    fun reset() {
        completedNanos = 0L
        pendingCompleted = 0L
        worldChanged(null)
    }

    fun entity(level: ClientLevel, target: Entity): ReportIndex.Row? {
        if (world !== level || target.isRemoved || level.getEntity(target.id) !== target) return null
        val row = Observable.report?.dimensions?.get(level.dimension().identifier())
            ?.entity(target.id, BuiltInRegistries.ENTITY_TYPE.getKey(target.type).toString()) ?: return null
        if (arrival.get(target.id) > completedNanos) return null
        return row
    }

    fun block(level: ClientLevel, position: BlockPos, state: BlockState, blockEntity: BlockEntity?): ReportIndex.Row? {
        if (world !== level) return null
        val dimension = Observable.report?.dimensions?.get(level.dimension().identifier()) ?: return null
        if (blockEntity != null && !blockEntity.isRemoved) {
            val type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.type)?.toString()
            if (type != null) dimension.block(position, type)?.let { return it }
        }
        val blockType = BuiltInRegistries.BLOCK.getKey(state.block).toString()
        dimension.block(position, blockType)?.let { return it }
        val fluid = state.fluidState
        if (fluid.isEmpty) return null
        return dimension.block(position, BuiltInRegistries.FLUID.getKey(fluid.type).toString())
    }
}
