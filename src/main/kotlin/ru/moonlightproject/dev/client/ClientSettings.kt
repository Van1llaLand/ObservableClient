package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.StringWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import kotlin.reflect.KMutableProperty0

object ClientSettings {
    var minRate: Int = 0
        set(v) {
            field = v
            Overlay.load()
        }

    var maxBlockDist: Int = 128
        @Synchronized set

    var maxEntityDist: Int = 2048
        @Synchronized set

    var normalized = true
        set(v) {
            field = v
            Overlay.load()
        }

    var maxEntityCount: Int = 2000
}

class ClientSettingsGui : Screen(Component.translatable("screen.observable.client_settings")) {
    private fun entry(y: Int, prop: KMutableProperty0<Int>) {
        val box =
            EditBox(
                Minecraft.getInstance().font,
                width * 3 / 4,
                y,
                40,
                20,
                Component.literal("")
            )
        box.value = prop.get().toString()
        box.setResponder { newValue ->
            newValue.toIntOrNull()?.takeIf { it in 0..4096 }?.let { prop.set(it) }
        }
        addRenderableWidget(box)
    }

    private fun label(y: Int, key: String) {
        addRenderableWidget(StringWidget(width / 4, y, Component.translatable("text.observable.$key"), font))
    }

    override fun init() {
        super.init()

        label(20, "maxBlockDist")
        label(40, "maxEntityDist")
        label(60, "maxEntityCount")
        label(90, "normalize")
        entry(20, ClientSettings::maxBlockDist)
        entry(40, ClientSettings::maxEntityDist)
        entry(60, ClientSettings::maxEntityCount)
        addRenderableWidget(
            BetterCheckbox(
                width * 3 / 4,
                90,
                width / 2,
                20,
                Component.literal(""),
                ClientSettings.normalized
            ) {
                ClientSettings.normalized = it
            }
        )
    }

}
