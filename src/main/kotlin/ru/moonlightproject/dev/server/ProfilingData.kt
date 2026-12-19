@file:UseSerializers(BlockPosSerializer::class, ResourceLocationSerializer::class)

package ru.moonlightproject.dev.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import ru.moonlightproject.dev.net.BlockPosSerializer
import ru.moonlightproject.dev.net.ResourceLocationSerializer

@Serializable
data class ProfilingData(
    val entities: Map<Identifier, List<Entry>>,
    val blocks: Map<Identifier, List<Entry>>,
    val traces: SerializedTraceMap?,
    val ticks: Int
) {
    @Serializable
    data class Entry(
        val entityId: Int? = null,
        val position: BlockPos,
        val type: String,
        val rate: Double,
        val ticks: Int,
        val traces: SerializedTraceMap
    )

    @Serializable
    data class SerializedTraceMap(
        val className: String,
        val methodName: String,
        val children: List<SerializedTraceMap>,
        val count: Int
    )
}
