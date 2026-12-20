package ru.moonlightproject.dev.client

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier

internal object TeleportCommand {
    fun build(dimension: Identifier, entityId: Int?, position: BlockPos): String? {
        if (entityId != null) {
            return if (entityId >= 0) "observable tp $dimension entity $entityId" else null
        }
        if (position.x !in -29_999_984..29_999_984 || position.z !in -29_999_984..29_999_984) return null
        val y = position.y.toLong() + 1
        if (y !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) return null
        return "observable tp $dimension position ${position.x + 0.5} $y ${position.z + 0.5}"
    }
}
