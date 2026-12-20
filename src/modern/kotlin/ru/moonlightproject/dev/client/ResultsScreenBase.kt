package ru.moonlightproject.dev.client

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

abstract class ResultsScreenBase(title: Component) : Screen(title) {
    final override fun extractBackground(graphics: GuiGraphicsExtractor) = Unit

    final override fun extractRenderState(graphics: GuiGraphicsExtractor) {
        drawWindows(graphics, graphics.mouseX(), graphics.mouseY())
        super.extractRenderState(graphics)
    }

    protected fun drawWidget(widget: AbstractWidget, graphics: GuiGraphicsExtractor, x: Int, y: Int) {
        if (x != Int.MIN_VALUE && y != Int.MIN_VALUE) widget.extractRenderState(graphics)
        else graphics.extractWithoutMouse { widget.extractRenderState(graphics) }
    }

    protected fun isPrimary(event: MouseButtonEvent): Boolean = event.isLeftMouse

    protected fun widgetVisible(widget: AbstractWidget) = widget.isVisible

    protected fun setWidgetVisible(widget: AbstractWidget, visible: Boolean) {
        widget.setVisible(visible)
    }

    protected abstract fun drawWindows(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int)
}
