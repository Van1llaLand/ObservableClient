package ru.moonlightproject.dev.integration

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.block.Block
import ru.moonlightproject.dev.Observable
import ru.moonlightproject.dev.client.ClientSettings
import ru.moonlightproject.dev.client.RateFormatting
import ru.moonlightproject.dev.client.ReportIndex
import ru.moonlightproject.dev.client.ReportObjects
import snownee.jade.api.BlockAccessor
import snownee.jade.api.EntityAccessor
import snownee.jade.api.IBlockComponentProvider
import snownee.jade.api.IEntityComponentProvider
import snownee.jade.api.ITooltip
import snownee.jade.api.IWailaClientRegistration
import snownee.jade.api.IWailaPlugin
import snownee.jade.api.WailaPlugin
import snownee.jade.api.config.IPluginConfig

/** This class is instantiated only by Jade through its Fabric entrypoint. */
@WailaPlugin
class ObservableJade : IWailaPlugin {
    override fun registerClient(registration: IWailaClientRegistration) {
        registration.registerBlockComponent(BlockTimings, Block::class.java)
        registration.registerEntityComponent(EntityTimings, Entity::class.java)
    }

    private object BlockTimings : IBlockComponentProvider {
        override fun getUid() = ID

        override fun appendTooltip(tooltip: ITooltip, accessor: BlockAccessor, config: IPluginConfig) {
            if (!ClientSettings.jade || Observable.report == null) return
            val level = accessor.level as? ClientLevel ?: return
            val record = ReportObjects.block(level, accessor.position, accessor.blockState, accessor.blockEntity) ?: return
            appendTimings(tooltip, record)
        }
    }

    private object EntityTimings : IEntityComponentProvider {
        override fun getUid() = ID

        override fun appendTooltip(tooltip: ITooltip, accessor: EntityAccessor, config: IPluginConfig) {
            if (!ClientSettings.jade || Observable.report == null) return
            val level = accessor.level as? ClientLevel ?: return
            val record = ReportObjects.entity(level, accessor.rawEntity) ?: return
            appendTimings(tooltip, record)
        }
    }

    companion object {
        private val ID = Identifier.fromNamespaceAndPath("observable", "profile_timing")

        private fun appendTimings(tooltip: ITooltip, row: ReportIndex.Row) {
            val report = Observable.report ?: return
            val seconds = ((System.nanoTime() - ReportObjects.completedNanos) / 1_000_000_000).coerceAtLeast(0)
            tooltip.add(Component.translatable("text.observable.jade_mean", RateFormatting.format(row.entry.rate)))
            tooltip.add(Component.translatable("text.observable.jade_tick", RateFormatting.format(row.rate(report.data.ticks, true))))
            tooltip.add(Component.translatable("text.observable.jade_calls_age", row.entry.ticks, seconds))
        }
    }
}
