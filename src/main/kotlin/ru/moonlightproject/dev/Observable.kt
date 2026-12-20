package ru.moonlightproject.dev

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.api.ClientModInitializer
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
import ru.moonlightproject.dev.client.Overlay
import ru.moonlightproject.dev.client.ProfileExporter
import ru.moonlightproject.dev.client.ProfileScreen
import ru.moonlightproject.dev.net.BetterChannel
import ru.moonlightproject.dev.net.S2CPacket
import ru.moonlightproject.dev.server.ProfilingData
import ru.moonlightproject.dev.util.MOD_URL_COMPONENT
import java.net.URI

class Observable : ClientModInitializer {
    companion object {
        val CHANNEL = BetterChannel
        var RESULTS: ProfilingData? = null
            private set
    }

    private val screen by lazy { ProfileScreen() }
    private var lastLevel: ClientLevel? = null

    override fun onInitializeClient() {
        val category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("observable", "keybinds"))
        val profileKey = KeyMappingHelper.registerKeyMapping(
            KeyMapping("key.observable.profile", InputConstants.UNKNOWN.value, category)
        )
        val resultsKey = KeyMappingHelper.registerKeyMapping(
            KeyMapping("key.observable.results", InputConstants.KEY_O, category)
        )
        CHANNEL.register(::receive)

        ClientTickEvents.END_CLIENT_TICK.register { client ->
            if (client.level !== lastLevel) {
                lastLevel = client.level
                Overlay.load(lastLevel)
            }
            if (profileKey.consumeClick() && client.player != null) client.gui.setScreen(screen)
            if (resultsKey.consumeClick() && client.player != null) {
                val current = client.gui.screen()
                client.gui.setScreen(ru.moonlightproject.dev.client.ResultsWindowsScreen(current))
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            CHANNEL.reset()
            RESULTS = null
            lastLevel = null
            updateStatus(ProfileScreen.Action.UNAVAILABLE)
        }
        LevelRenderEvents.COLLECT_SUBMITS.register { context ->
            Overlay.render(context.poseStack(), context.submitNodeCollector(), context.levelState().cameraRenderState)
        }
    }

    private fun updateStatus(action: ProfileScreen.Action) {
        screen.action = action
        screen.startBtn?.active = action is ProfileScreen.Action.NewProfile
    }

    private fun receive(packet: Any) {
        when (packet) {
            S2CPacket.Availability.Available -> {
                if (screen.action is ProfileScreen.Action.ObservableStatus) updateStatus(ProfileScreen.Action.DEFAULT)
            }
            S2CPacket.Availability.NoPermissions -> updateStatus(ProfileScreen.Action.NO_PERMISSIONS)
            is S2CPacket.ProfilingStarted -> updateStatus(ProfileScreen.Action.TPSProfilerRunning(packet.endMillis))
            S2CPacket.ProfilingCompleted -> updateStatus(ProfileScreen.Action.TPSProfilerCompleted)
            S2CPacket.ProfilerInactive -> updateStatus(ProfileScreen.Action.DEFAULT)
            is S2CPacket.ProfilingResult -> {
                RESULTS = packet.data
                updateStatus(ProfileScreen.Action.DEFAULT)
                Overlay.load()
                val chat = Minecraft.getInstance().gui.hud.chat
                val uri = packet.link?.let { runCatching { URI(it) }.getOrNull() }
                if (uri != null && uri.scheme in listOf("https", "http") && uri.host != null) {
                    val linkText = Component.literal(uri.toString()).withStyle(ChatFormatting.UNDERLINE).withStyle {
                        it.withClickEvent(ClickEvent.OpenUrl(uri))
                    }
                    chat.addClientSystemMessage(Component.translatable("text.observable.profile_uploaded", linkText))
                } else {
                    chat.addClientSystemMessage(Component.translatable("text.observable.upload_failed"))
                    chat.addClientSystemMessage(
                        Component.translatable("text.observable.profile_saved", ProfileExporter.export(packet.data))
                    )
                    chat.addClientSystemMessage(Component.translatable("text.observable.after_save", MOD_URL_COMPONENT))
                }
            }
        }
    }
}
