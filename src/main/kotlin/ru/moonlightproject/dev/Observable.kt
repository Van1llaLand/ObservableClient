package ru.moonlightproject.dev

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import ru.moonlightproject.dev.client.ClientSettings
import ru.moonlightproject.dev.client.Overlay
import ru.moonlightproject.dev.client.ProfileExporter
import ru.moonlightproject.dev.client.ProfileScreen
import ru.moonlightproject.dev.client.ReportIndex
import ru.moonlightproject.dev.client.ReportLifecycle
import ru.moonlightproject.dev.client.ReportObjects
import ru.moonlightproject.dev.client.ResultsWindowsScreen
import ru.moonlightproject.dev.net.BetterChannel
import ru.moonlightproject.dev.net.S2CPacket
import ru.moonlightproject.dev.util.MOD_URL_COMPONENT
import java.net.URI
import java.util.concurrent.CompletableFuture

class Observable : ClientModInitializer {
    companion object {
        val CHANNEL = BetterChannel
        internal var report: ReportIndex? = null
            private set
    }

    private val screen by lazy { ProfileScreen() }
    private var lastLevel: ClientLevel? = null
    private val lifecycle = ReportLifecycle()

    override fun onInitializeClient() {
        ClientSettings.load()
        val category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("observable", "keybinds"))
        val profileKey = KeyMappingHelper.registerKeyMapping(
            KeyMapping("key.observable.profile", InputConstants.UNKNOWN.value, category)
        )
        val resultsKey = KeyMappingHelper.registerKeyMapping(
            KeyMapping("key.observable.results", InputConstants.KEY_O, category)
        )
        CHANNEL.register(::receive)
        ClientEntityEvents.ENTITY_LOAD.register(ReportObjects::entityLoaded)
        ClientEntityEvents.ENTITY_UNLOAD.register(ReportObjects::entityUnloaded)

        ClientTickEvents.END_CLIENT_TICK.register { client ->
            val level = client.level
            if (level !== lastLevel) {
                val previous = lastLevel
                if (level == null || previous != null && previous.dimension() == level.dimension()) clearReport()
                lastLevel = level
                ReportObjects.worldChanged(level)
                Overlay.load(level)
            }
            val profilePressed = profileKey.consumeClick()
            val resultsPressed = resultsKey.consumeClick()
            if (client.player == null) return@register

            var current = client.gui.screen()
            if (profilePressed && current == null) {
                client.gui.setScreen(screen)
                current = screen
            }
            val canOpen = current == null || current === screen
            val automatic = lifecycle.shouldOpen(report, canOpen, ClientSettings.autoOpen)
            if (automatic || resultsPressed && canOpen && report != null) {
                client.gui.setScreen(ResultsWindowsScreen(current))
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            clearReport()
            lastLevel = null
            updateStatus(ProfileScreen.Action.UNAVAILABLE)
        }
        LevelRenderEvents.COLLECT_SUBMITS.register { context ->
            Overlay.render(context.poseStack(), context.submitNodeCollector(), context.levelState().cameraRenderState)
        }
    }

    private fun clearReport() {
        report = null
        lifecycle.clear()
        ReportObjects.reset()
        Overlay.load(null)
    }

    private fun updateStatus(action: ProfileScreen.Action) {
        screen.action = action
        screen.startBtn?.active = action is ProfileScreen.Action.NewProfile
    }

    private fun receive(packet: Any, time: Long) {
        when (packet) {
            S2CPacket.Availability.Available -> {
                if (screen.action is ProfileScreen.Action.ObservableStatus) updateStatus(ProfileScreen.Action.DEFAULT)
            }
            S2CPacket.Availability.NoPermissions -> updateStatus(ProfileScreen.Action.NO_PERMISSIONS)
            is S2CPacket.ProfilingStarted -> {
                lifecycle.clear()
                ReportObjects.started()
                updateStatus(ProfileScreen.Action.TPSProfilerRunning(packet.endMillis))
            }
            S2CPacket.ProfilingCompleted -> {
                ReportObjects.completed(time)
                updateStatus(ProfileScreen.Action.TPSProfilerCompleted)
            }
            S2CPacket.ProfilerInactive -> updateStatus(ProfileScreen.Action.DEFAULT)
            BetterChannel.InvalidReport -> {
                lifecycle.clear()
                updateStatus(ProfileScreen.Action.DEFAULT)
                showMessage("text.observable.invalid_report")
            }
            is BetterChannel.DecodedReport -> {
                updateStatus(ProfileScreen.Action.DEFAULT)
                if (packet.index.isEmpty) {
                    clearReport()
                    showMessage("text.observable.results_empty")
                    return
                }
                report = packet.index
                ReportObjects.worldChanged(Minecraft.getInstance().level)
                ReportObjects.install(time)
                Overlay.load()
                lifecycle.arrived(packet.index, ClientSettings.autoOpen)
                announceReport(packet)
            }
        }
    }

    private fun showMessage(key: String) {
        Minecraft.getInstance().gui.hud.chat.addClientSystemMessage(Component.translatable(key))
    }

    private fun announceReport(decoded: BetterChannel.DecodedReport) {
        val client = Minecraft.getInstance()
        val chat = client.gui.hud.chat
        val uri = decoded.packet.link?.let { runCatching { URI(it) }.getOrNull() }
        if (uri != null && (uri.scheme == "https" || uri.scheme == "http") && uri.host != null) {
            val link = Component.literal(uri.toString()).withStyle(ChatFormatting.UNDERLINE).withStyle {
                it.withClickEvent(ClickEvent.OpenUrl(uri))
            }
            chat.addClientSystemMessage(Component.translatable("text.observable.profile_uploaded", link))
            return
        }
        showMessage("text.observable.upload_failed")
        CompletableFuture.supplyAsync { ProfileExporter.export(decoded.packet.data) }.whenComplete { file, error ->
            client.execute {
                if (report !== decoded.index) return@execute
                if (error == null) {
                    chat.addClientSystemMessage(Component.translatable("text.observable.profile_saved", file))
                    chat.addClientSystemMessage(Component.translatable("text.observable.after_save", MOD_URL_COMPONENT))
                } else {
                    showMessage("text.observable.save_failed")
                }
            }
        }
    }
}
