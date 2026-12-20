package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.StringWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import kotlin.reflect.KMutableProperty0

class ClientSettingsScreen(private val parent: Screen) : Screen(Component.translatable("screen.observable.client_settings")) {
    override fun init() {
        val rowWidth = minOf(width - 16, 360).coerceAtLeast(1)
        val left = (width - rowWidth) / 2
        val fieldWidth = 56
        val fieldX = left + rowWidth - fieldWidth
        val rowHeight = ((height - 50) / (ClientSettings.numberOptions.size + ClientSettings.toggleOptions.size)).coerceIn(18, 24)
        val top = ((height - rowHeight * (ClientSettings.numberOptions.size + ClientSettings.toggleOptions.size) - 48) / 2)
            .coerceAtLeast(2)
        val titleWidth = font.width(title).coerceAtMost(rowWidth)
        addRenderableWidget(StringWidget((width - titleWidth) / 2, top, titleWidth, 14, title, font)
            .setMaxWidth(titleWidth))
        var y = top + 17

        val labelWidth = (fieldX - left - 6).coerceAtLeast(1)
        fun label(key: String) {
            val text = Component.translatable("text.observable.$key")
            addRenderableWidget(StringWidget(left, y, labelWidth, 18, text, font).setMaxWidth(labelWidth))
        }
        ClientSettings.numberOptions.forEach { (property, maximum) ->
            label(property.name)
            addRenderableWidget(numberField(font, fieldX, y, fieldWidth, property, maximum))
            y += rowHeight
        }
        ClientSettings.toggleOptions.forEach { (key, property) ->
            label(key)
            addRenderableWidget(BetterCheckbox(fieldX, y, 20, 18, Component.empty(), property.get(), property::set))
            y += rowHeight
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done")) { onClose() }
            .pos(width / 2 - 50, y + 4).size(100, 20).build())
    }

    override fun isPauseScreen() = false

    override fun onClose() {
        ClientSettings.save()
        Minecraft.getInstance().gui.setScreen(parent)
    }

    companion object {
        internal fun numberField(font: Font, x: Int, y: Int, width: Int, property: KMutableProperty0<Int>, maximum: Int): EditBox {
            return EditBox(font, x, y, width, 18, Component.translatable("text.observable.${property.name}")).apply {
                value = property.get().toString()
                setResponder { input -> input.toIntOrNull()?.takeIf { it in 0..maximum }?.let(property::set) }
            }
        }
    }
}
