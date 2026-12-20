@file:UseSerializers(BlockPosSerializer::class, ResourceLocationSerializer::class)

package ru.moonlightproject.dev.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

class C2SPacket {
    @Serializable data class InitTPSProfile(val duration: Int, val sample: Boolean)

    @Serializable object RequestAvailability

    @Serializable
    data class RequestTeleport(
        val dimension: String,
        val isEntity: Boolean,
        val entityId: Int,
        val x: Int,
        val y: Int,
        val z: Int
    )
}
