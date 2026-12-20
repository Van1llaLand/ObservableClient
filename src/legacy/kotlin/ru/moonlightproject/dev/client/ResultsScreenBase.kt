package ru.moonlightproject.dev.client

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

abstract class ResultsScreenBase(title: Component) : Screen(title) {
    final override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) = Unit

    final override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        drawWindows(graphics, mouseX, mouseY)
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    protected fun drawWidget(widget: AbstractWidget, graphics: GuiGraphicsExtractor, x: Int, y: Int) {
        widget.extractRenderState(graphics, x, y, 0f)
    }

    // The constant follows GLFW on 26.2 and SDL on 26.3.
    protected fun isPrimary(event: MouseButtonEvent): Boolean = event.button() == InputConstants.MOUSE_BUTTON_LEFT

    protected fun widgetVisible(widget: AbstractWidget) = widget.visible

    protected fun setWidgetVisible(widget: AbstractWidget, visible: Boolean) {
        widget.visible = visible
    }

    protected abstract fun drawWindows(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int)
}
