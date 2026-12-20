package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.StringWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import kotlin.reflect.KMutableProperty0

object ClientSettings {
    var minRate: Int = 0
        set(v) {
            field = v.coerceAtLeast(0)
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

class ClientSettingsGui(private val parent: Screen? = null) : Screen(Component.translatable("screen.observable.client_settings")) {
    private var panelLeft = 0
    private var panelWidth = 0
    private var labelWidth = 0
    private var controlX = 0
    private var panelTop = 24
    private var panelBottom = 220

    private fun entry(y: Int, prop: KMutableProperty0<Int>, maxValue: Int = 4096) {
        val box = EditBox(
            Minecraft.getInstance().font,
            controlX,
            y,
            82,
            20,
            Component.literal("")
        )
        box.value = prop.get().toString()
        box.setResponder { value -> value.toIntOrNull()?.takeIf { it in 0..maxValue }?.let(prop::set) }
        addRenderableWidget(box)
    }

    private fun label(y: Int, key: String) {
        addRenderableWidget(
            StringWidget(
                panelLeft,
                y + 5,
                labelWidth,
                font.lineHeight,
                Component.translatable("text.observable.$key"),
                font
            ).setMaxWidth(labelWidth)
        )
    }

    override fun init() {
        super.init()
        panelWidth = minOf(500, (width - 24).coerceAtLeast(260))
        val outerLeft = (width - panelWidth) / 2
        panelLeft = outerLeft + 16
        controlX = outerLeft + panelWidth - 16 - 82
        labelWidth = (controlX - panelLeft - 12).coerceAtLeast(72)

        panelTop = 24
        val rowGap = ((height - 48) / 6).coerceIn(22, 28)
        val firstRow = panelTop + 10
        val rows = IntArray(4) { firstRow + it * rowGap }
        val normalizeY = firstRow + 4 * rowGap + 4
        val doneY = (normalizeY + 30).coerceAtMost(height - 28)
        panelBottom = (doneY + 25).coerceAtMost(height - 4)

        label(rows[0], "minRate")
        label(rows[1], "maxBlockDist")
        label(rows[2], "maxEntityDist")
        label(rows[3], "maxEntityCount")
        label(normalizeY, "normalize")
        entry(rows[0], ClientSettings::minRate, 1_000_000)
        entry(rows[1], ClientSettings::maxBlockDist)
        entry(rows[2], ClientSettings::maxEntityDist)
        entry(rows[3], ClientSettings::maxEntityCount)
        addRenderableWidget(
            BetterCheckbox(
                controlX,
                normalizeY,
                20,
                20,
                Component.literal(""),
                ClientSettings.normalized
            ) {
                ClientSettings.normalized = it
            }
        )
        addRenderableWidget(
            Button.builder(Component.translatable("gui.done")) { onClose() }
                .pos(width / 2 - 50, doneY)
                .size(100, 20)
                .build()
        )
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val left = panelLeft - 16
        val right = left + panelWidth
        graphics.fill(left, panelTop, right, panelBottom, 0xC9101118.toInt())
        graphics.fill(left, panelTop, right, panelTop + 1, 0xFF51547D.toInt())
        graphics.fill(left, panelTop, left + 1, panelBottom, 0xFF51547D.toInt())
        graphics.fill(right - 1, panelTop, right, panelBottom, 0xFF51547D.toInt())
        graphics.fill(left, panelBottom - 1, right, panelBottom, 0xFF51547D.toInt())
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    override fun onClose() {
        Minecraft.getInstance().gui.setScreen(parent)
    }
}
