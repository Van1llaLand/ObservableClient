package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Checkbox
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.level.ChunkPos
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import ru.moonlightproject.dev.Observable
import ru.moonlightproject.dev.server.ProfilingData
import java.util.Locale
import kotlin.math.roundToInt

/** A transparent, draggable four-window results dashboard modeled on stock Observable. */
class ResultsWindowsScreen(private val parent: Screen? = null, private var settingsFirst: Boolean = false) :
    ResultsScreenBase(Component.translatable("screen.observable.results")) {

    private enum class PaneKind { INDIVIDUAL, CHUNKS, AGGREGATED, SETTINGS }
    private enum class RowKind { DIMENSION, CHUNK_DIMENSION, ENTRY, TRACE, CHUNK, AGGREGATE, SETTING, EMPTY }

    private data class Row(
        val label: String,
        val value: String = "",
        val kind: RowKind,
        val rateNanos: Double? = null,
        val key: String = "",
        val dimension: Identifier? = null,
        val result: ReportIndex.Row? = null,
        val trace: ProfilingData.SerializedTraceMap? = null,
        val traceDepth: Int = 0,
        val visitEntityId: Int? = null,
        val visitPosition: BlockPos? = null,
        val count: Long? = null
    ) {
        private var formatted: String? = null
        fun displayValue(): String {
            if (rateNanos == null) return value
            formatted?.let { return it }
            val prefix = if (kind == RowKind.CHUNK) "Σ " else ""
            val timing = prefix + RateFormatting.format(rateNanos)
            return (if (count == null) timing else "$timing · $count").also { formatted = it }
        }
    }

    private data class Pane(
        var title: String,
        val kind: PaneKind,
        var rows: List<Row> = emptyList(),
        var x: Int = 0,
        var y: Int = 0,
        var width: Int = 0,
        var height: Int = 0,
        var scroll: Int = 0,
        var visible: Boolean = true
    )

    private val panes = mutableListOf<Pane>()
    private val expandedDimensions = mutableSetOf<String>()
    private val expandedChunkDimensions = mutableSetOf<String>()
    private val expandedEntries = linkedSetOf<String>()
    private val expandedTraces = linkedSetOf<String>()
    private var dragging: Pane? = null
    private var resizing: Pane? = null
    private var dragOffsetX = 0
    private var dragOffsetY = 0
    private var filterBox: EditBox? = null
    private val settingsBoxes = mutableListOf<EditBox>()
    private val settingsToggles = mutableListOf<Checkbox>()
    private var filterText = ""
    private var preparedReport: ReportIndex? = null
    private var preparedNormalized = true
    private var preparedMinRate = -1
    private var preparedFilterText: String? = null
    private var filteredByDimension = emptyMap<Identifier, List<ReportIndex.Row>>()
    private var chunkRowsByDimension = emptyMap<Identifier, List<Row>>()
    private var aggregateRows: List<Row>? = null
    private var dimensionRowsReady = false
    private val defaultPaneOrder = PaneKind.entries
    private val toolbarButtons = mutableListOf<net.minecraft.client.gui.components.Button>()
    private var toolbarBottom = 28
    private var scrollRemainder = 0.0
    private var scrollPane: Pane? = null

    override fun init() {
        super.init()
        panes.clear()
        preparedFilterText = null
        panes += Pane(individualTitle(Observable.report), PaneKind.INDIVIDUAL)
        panes += Pane(Component.translatable("screen.observable.window_chunks").string, PaneKind.CHUNKS)
        panes += Pane(Component.translatable("screen.observable.window_aggregated").string, PaneKind.AGGREGATED)
        panes += Pane(Component.translatable("screen.observable.window_settings").string, PaneKind.SETTINGS)

        filterBox = EditBox(font, 0, 0, 120, 18, Component.translatable("text.observable.results_filter")).also { box ->
            box.setHint(Component.translatable("text.observable.results_filter"))
            box.setResponder { filterText = it; pane(PaneKind.INDIVIDUAL).scroll = 0 }
            box.value = filterText
            addWidget(box)
        }
        settingsBoxes.clear()
        listOf(
            ClientSettings::minRate,
            ClientSettings::maxBlockDist,
            ClientSettings::maxEntityDist,
            ClientSettings::maxEntityCount
        ).forEach { property ->
            val field = EditBox(font, 0, 0, 80, 18, Component.empty())
            field.value = property.get().toString()
            val maximum = if (property.name == "minRate") 1_000_000 else 4096
            field.setResponder { value -> value.toIntOrNull()?.takeIf { it in 0..maximum }?.let(property::set) }
            settingsBoxes += addWidget(field)
        }
        settingsToggles.clear()
        settingsToggles += addWidget(BetterCheckbox(0, 0, 20, 18, Component.empty(), ClientSettings.normalized) {
            ClientSettings.normalized = it
        })
        settingsToggles += addWidget(BetterCheckbox(0, 0, 20, 18, Component.empty(), ClientSettings.jade) {
            ClientSettings.jade = it
        })
        layoutPanes()
        loadWindowLayout()
        createToolbar()
        if (settingsFirst) {
            val settings = pane(PaneKind.SETTINGS)
            settings.visible = true
            panes.remove(settings)
            panes.add(settings)
            settingsFirst = false
            syncToolbarLabels()
        }
        rebuildRows()
    }

    private fun individualTitle(report: ReportIndex?): String {
        val title = Component.translatable("screen.observable.window_individual").string
        if (report == null) return title
        val ticks = Component.translatable("screen.observable.window_ticks").string
        return "$title (${report.data.ticks} $ticks)"
    }

    private fun pane(kind: PaneKind) = panes.first { it.kind == kind }

    private fun emptyRow(): Row = Row(Component.translatable(
        if (preparedReport == null) "text.observable.results_empty" else "text.observable.results_no_matches"
    ).string, kind = RowKind.EMPTY)

    private fun ensureFilteredRows() {
        val report = Observable.report
        if (preparedReport !== report) {
            preparedReport = report
            pane(PaneKind.INDIVIDUAL).title = individualTitle(report)
            expandedEntries.clear()
            expandedTraces.clear()
            expandedDimensions.clear()
            expandedChunkDimensions.clear()
            report?.dimensions?.keys?.forEach {
                expandedDimensions.add(it.toString())
                expandedChunkDimensions.add(it.toString())
            }
            preparedFilterText = null
            panes.forEach { it.scroll = 0 }
        }
        if (preparedFilterText == filterText && preparedNormalized == ClientSettings.normalized &&
            preparedMinRate == ClientSettings.minRate
        ) return

        preparedFilterText = filterText
        preparedNormalized = ClientSettings.normalized
        preparedMinRate = ClientSettings.minRate
        filteredByDimension = report?.filtered(filterText, preparedMinRate, preparedNormalized).orEmpty()
        chunkRowsByDimension = emptyMap()
        dimensionRowsReady = false
        aggregateRows = null
    }

    private fun chunks(report: ReportIndex): Map<Identifier, List<Row>> = filteredByDimension.mapValues { (id, refs) ->
        val chunks = refs.groupBy { ChunkPos.containing(it.entry.position) }.map { (chunk, members) ->
            val total = ReportIndex.totals(members)
            val rate = total.perTick(report.data.ticks)
            val position = members.firstOrNull { it.entry.entityId == null }?.entry?.position
                ?: members.first().entry.position
            Row("${chunk.x}, ${chunk.z}", kind = RowKind.CHUNK, rateNanos = rate, dimension = id,
                visitPosition = position, count = total.objects.toLong())
        }.sortedByDescending { it.rateNanos }
        listOf(Row(id.toString(), chunks.size.toString(), RowKind.CHUNK_DIMENSION, key = id.toString())) + chunks
    }

    private fun aggregates(report: ReportIndex): List<Row> = filteredByDimension.flatMap { (dimension, rows) ->
        val groups = rows.groupBy { (it.entry.entityId != null) to it.entry.type }
        listOf(Row(dimension.toString(), groups.size.toString(), RowKind.AGGREGATE)) + groups.map { (_, entries) ->
            val total = ReportIndex.totals(entries)
            val rate = if (preparedNormalized) total.perTick(report.data.ticks) else total.mean()
            Row(entries.first().entry.type, kind = RowKind.AGGREGATE, rateNanos = rate, count = total.calls)
        }.sortedByDescending { it.rateNanos }
    }

    private fun rebuildRows() {
        ensureFilteredRows()
        val report = preparedReport
        val individual = pane(PaneKind.INDIVIDUAL)
        if (individual.visible) {
            individual.rows = if (report == null) listOf(emptyRow()) else buildList {
                filteredByDimension.forEach { (dimension, refs) ->
                    val id = dimension.toString()
                    add(Row(id, refs.size.toString(), RowKind.DIMENSION, key = id))
                    if (id !in expandedDimensions) return@forEach
                    refs.forEach { ref ->
                        val entry = ref.entry
                        val rate = ref.rate(report.data.ticks, preparedNormalized)
                        val key = ref.ordinal.toString()
                        add(Row(entry.type, kind = RowKind.ENTRY, rateNanos = rate, key = key, dimension = dimension,
                            result = ref, visitEntityId = entry.entityId, visitPosition = entry.position, count = entry.ticks.toLong()))
                        if (entry.traces.count > 0 && key in expandedEntries) {
                            entry.traces.children.forEachIndexed { child, trace ->
                                appendTraceRows(this, ref, trace, "$key/$child", 1, entry.traces.count)
                            }
                        }
                    }
                }
            }.ifEmpty { listOf(emptyRow()) }
        }
        val chunks = pane(PaneKind.CHUNKS)
        if (chunks.visible) {
            if (!dimensionRowsReady && report != null) {
                chunkRowsByDimension = chunks(report)
                dimensionRowsReady = true
            }
            chunks.rows = buildList {
                chunkRowsByDimension.forEach { (id, entries) ->
                    add(entries.first())
                    if (id.toString() in expandedChunkDimensions) addAll(entries.subList(1, entries.size))
                }
            }.ifEmpty { listOf(emptyRow()) }
        }
        val aggregated = pane(PaneKind.AGGREGATED)
        if (aggregated.visible) {
            if (aggregateRows == null && report != null) aggregateRows = aggregates(report)
            aggregated.rows = aggregateRows.orEmpty().ifEmpty { listOf(emptyRow()) }
        }
        pane(PaneKind.SETTINGS).rows = listOf("minRate", "maxBlockDist", "maxEntityDist", "maxEntityCount",
            "normalize", "jade").map { Row(Component.translatable("text.observable.$it").string, kind = RowKind.SETTING) }
        panes.forEach { it.scroll = it.scroll.coerceIn(0, maxScroll(it)) }
        syncWindowWidgets()
    }

    override fun tick() {
        if (Observable.report !== preparedReport || ClientSettings.minRate != preparedMinRate ||
            ClientSettings.normalized != preparedNormalized || filterText != preparedFilterText
        ) rebuildRows()
    }

    private fun appendTraceRows(
        target: MutableList<Row>,
        result: ReportIndex.Row,
        trace: ProfilingData.SerializedTraceMap,
        key: String,
        depth: Int,
        rootCount: Int
    ) {
        val name = listOf(trace.className, trace.methodName).filter(String::isNotBlank).joinToString(".").ifBlank { "<trace>" }
        val percent = if (rootCount > 0) trace.count * 100.0 / rootCount else 0.0
        target += Row(
            name,
            "${"%.1f".format(Locale.ROOT, percent)}% (${trace.count})",
            RowKind.TRACE,
            key = key,
            dimension = result.dimension,
            result = result,
            trace = trace,
            traceDepth = depth
        )
        if (key in expandedTraces) {
            trace.children.forEachIndexed { index, child ->
                appendTraceRows(target, result, child, "$key/$index", depth + 1, rootCount)
            }
        }
    }

    private fun layoutPanes() {
        val margin = 8
        val toolbarRows = when { width >= 510 -> 1; width < 235 -> 3; else -> 2 }
        val toolbarHeight = 8 + toolbarRows * 23
        val gap = 6
        val usableTop = toolbarHeight + margin
        val usableHeight = (height - usableTop - margin).coerceAtLeast(100)
        val paneWidth = ((width - margin * 2 - gap) / 2).coerceAtLeast(120)
        val paneHeight = ((usableHeight - gap) / 2).coerceAtLeast(80)
        panes.forEach { pane ->
            if (pane.kind == PaneKind.SETTINGS) {
                pane.width = minOf(280, paneWidth).coerceAtLeast(120)
                pane.height = minOf(168, paneHeight).coerceAtLeast(80)
                pane.x = width - margin - pane.width
                pane.y = usableTop + paneHeight + gap + (paneHeight - pane.height)
            } else {
                val index = when (pane.kind) {
                    PaneKind.INDIVIDUAL -> 0
                    PaneKind.CHUNKS -> 1
                    PaneKind.AGGREGATED -> 2
                    PaneKind.SETTINGS -> 3
                }
                pane.width = paneWidth
                pane.height = paneHeight
                pane.x = margin + (index % 2) * (paneWidth + gap)
                pane.y = usableTop + (index / 2) * (paneHeight + gap)
            }
        }
        clampAllPanes()
        syncFilterBox()
    }

    private fun clampAllPanes() {
        panes.forEach { p ->
            val minW = minOf(150, width.coerceAtLeast(1))
            val availableHeight = (height - toolbarBottom).coerceAtLeast(1)
            val minH = minOf(72, availableHeight)
            p.width = p.width.coerceIn(minW, width.coerceAtLeast(minW))
            p.height = p.height.coerceIn(minH, availableHeight)
            p.x = p.x.coerceIn(0, (width - p.width).coerceAtLeast(0))
            p.y = p.y.coerceIn(toolbarBottom, (height - p.height).coerceAtLeast(toolbarBottom))
            p.scroll = p.scroll.coerceIn(0, maxScroll(p))
        }
        syncFilterBox()
        syncWindowWidgets()
    }

    private fun createToolbar() {
        toolbarButtons.clear()
        val allButton = net.minecraft.client.gui.components.Button.builder(Component.empty()) {
            val show = panes.any { !it.visible }
            panes.forEach { it.visible = show }
            it.message = allVisibilityLabel()
            clearFocus()
            syncWindowWidgets()
            rebuildRows()
            syncToolbarLabels()
            saveWindowLayout()
        }.size(92, 20).build()
        toolbarButtons += addRenderableWidget(allButton)
        panes.sortedBy { defaultPaneOrder.indexOf(it.kind) }.forEach { target ->
            val shortName = Component.translatable("screen.observable.window_short_${target.kind.name.lowercase(Locale.ROOT)}")
            toolbarButtons += addRenderableWidget(
                net.minecraft.client.gui.components.Button.builder(shortName) {
                    target.visible = !target.visible
                    if (!target.visible) clearFocus()
                    syncWindowWidgets()
                    rebuildRows()
                    syncToolbarLabels()
                    saveWindowLayout()
                }.size(78, 20).build()
            )
        }
        toolbarButtons += addRenderableWidget(
            net.minecraft.client.gui.components.Button.builder(Component.translatable("screen.observable.window_reset")) {
                resetLayout()
            }.size(82, 20).build()
        )
        layoutToolbar()
        syncToolbarLabels()
    }

    private fun allVisibilityLabel(): Component {
        val allVisible = panes.all { it.visible }
        return Component.translatable(if (allVisible) "screen.observable.window_hide_all" else "screen.observable.window_show_all")
    }

    private fun syncToolbarLabels() {
        if (toolbarButtons.isEmpty()) return
        toolbarButtons[0].message = allVisibilityLabel()
        panes.sortedBy { defaultPaneOrder.indexOf(it.kind) }.forEachIndexed { i, target ->
            toolbarButtons[i + 1].message = Component.translatable(
                if (target.visible) "screen.observable.window_hide_short" else "screen.observable.window_show_short",
                Component.translatable("screen.observable.window_short_${target.kind.name.lowercase(Locale.ROOT)}")
            )
        }
    }

    private fun layoutToolbar() {
        val count = toolbarButtons.size
        if (count == 0) return
        val gap = 3
        val widths = toolbarButtons.map { it.width }
        val total = widths.sum() + gap * (count - 1)
        if (total <= width - 8) {
            var x = (width - total) / 2
            toolbarButtons.forEachIndexed { i, button ->
                button.setPosition(x, 5)
                x += widths[i] + gap
            }
        } else {
            val columns = if (width < 235) 2 else 3
            val rows = (count + columns - 1) / columns
            val cell = ((width - 8 - gap * (columns - 1)) / columns).coerceAtLeast(52)
            toolbarButtons.forEachIndexed { i, button ->
                val col = i % columns
                val row = i / columns
                button.setWidth(minOf(widths[i], cell))
                button.setPosition(4 + col * (cell + gap), 5 + row * 23)
            }
            toolbarBottom = 5 + rows * 23
        }
        if (total <= width - 8) toolbarBottom = 28
        clampAllPanes()
    }

    private fun resetLayout() {
        panes.sortBy { defaultPaneOrder.indexOf(it.kind) }
        panes.forEach { it.visible = true; it.scroll = 0 }
        layoutPanes()
        rebuildRows()
        saveWindowLayout()
        syncToolbarLabels()
    }

    private fun listTop(pane: Pane): Int =
        pane.y + 16 + (if (pane.kind == PaneKind.INDIVIDUAL) 21 else 0) + font.lineHeight + 10

    private fun rowHeight(pane: Pane): Int =
        if (pane.kind == PaneKind.SETTINGS) maxOf(20, font.lineHeight + 3) else font.lineHeight + 3

    private fun visibleRows(pane: Pane): Int =
        ((pane.y + pane.height - listTop(pane) - 6 - if (pane.kind == PaneKind.SETTINGS) 0 else font.lineHeight) /
            rowHeight(pane)).coerceAtLeast(0)

    private fun maxScroll(pane: Pane): Int = (pane.rows.size - visibleRows(pane)).coerceAtLeast(0)

    private fun syncFilterBox() {
        val box = filterBox ?: return
        val pane = panes.firstOrNull { it.kind == PaneKind.INDIVIDUAL } ?: return
        box.x = pane.x + 6
        box.y = pane.y + 18
        box.setWidth((pane.width - 12).coerceAtLeast(1))
        setWidgetVisible(box, pane.visible && pane.height >= 38)
    }

    private fun syncWindowWidgets() {
        syncFilterBox()
        val settings = panes.firstOrNull { it.kind == PaneKind.SETTINGS } ?: return
        val fieldWidth = (settings.width / 3).coerceIn(28, 84)
        val fieldX = settings.x + settings.width - fieldWidth - 8
        settingsBoxes.forEachIndexed { index, box ->
            val row = index - settings.scroll
            box.x = fieldX
            box.y = listTop(settings) + row * rowHeight(settings)
            box.setWidth(fieldWidth)
            setWidgetVisible(box, settings.visible && row in 0 until visibleRows(settings))
        }
        settingsToggles.forEachIndexed { index, box ->
            val row = index + settingsBoxes.size - settings.scroll
            box.x = fieldX
            box.y = listTop(settings) + row * rowHeight(settings)
            setWidgetVisible(box, settings.visible && row in 0 until visibleRows(settings))
        }
        val focused = focused
        if (focused is AbstractWidget && !widgetVisible(focused)) clearFocus()
    }

    private fun paneAt(x: Int, y: Int): Pane? =
        panes.lastOrNull { it.visible && x in it.x until it.x + it.width && y in it.y until it.y + it.height }

    private fun windowLayoutFile(): Path =
        Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("observable-windows.properties")

    private fun loadWindowLayout() {
        try {
            val file = windowLayoutFile()
            if (!Files.exists(file)) return
            val properties = Properties()
            Files.newInputStream(file).use { properties.load(it) }
            val byName = panes.associateBy { it.kind.name }
            val order = properties.getProperty("order", "").split(',').mapNotNull(byName::get).distinct()
            val reordered = order + panes.filterNot(order::contains)
            panes.clear()
            panes.addAll(reordered)
            panes.forEach { pane ->
                val prefix = pane.kind.name.lowercase(Locale.ROOT)
                fun fraction(name: String, fallback: Double) = properties.getProperty("$prefix.$name")?.toDoubleOrNull()?.takeIf(Double::isFinite) ?: fallback
                pane.width = (fraction("w", pane.width.toDouble() / width.coerceAtLeast(1)) * width).roundToInt().coerceIn(150, width.coerceAtLeast(150))
                pane.height = (fraction("h", pane.height.toDouble() / height.coerceAtLeast(1)) * height).roundToInt()
                pane.visible = properties.getProperty("$prefix.visible")?.toBooleanStrictOrNull() ?: true
                pane.x = (fraction("x", pane.x.toDouble() / width.coerceAtLeast(1)) * width).roundToInt()
                pane.y = (fraction("y", pane.y.toDouble() / height.coerceAtLeast(1)) * height).roundToInt()
            }
            clampAllPanes()
        } catch (_: Exception) {
            // A missing, unreadable or outdated file leaves the default layout in place.
        }
    }

    private fun saveWindowLayout() {
        try {
            val file = windowLayoutFile()
            Files.createDirectories(file.parent)
            val properties = Properties()
            properties.setProperty("order", panes.joinToString(",") { it.kind.name })
            panes.forEach { pane ->
                val prefix = pane.kind.name.lowercase(Locale.ROOT)
                properties.setProperty("$prefix.x", (pane.x.toDouble() / width.coerceAtLeast(1)).toString())
                properties.setProperty("$prefix.y", (pane.y.toDouble() / height.coerceAtLeast(1)).toString())
                properties.setProperty("$prefix.w", (pane.width.toDouble() / width.coerceAtLeast(1)).toString())
                properties.setProperty("$prefix.h", (pane.height.toDouble() / height.coerceAtLeast(1)).toString())
                properties.setProperty("$prefix.visible", pane.visible.toString())
            }
            ClientSettings.writeProperties(file, properties)
        } catch (_: Exception) {
            // Keep the UI responsive when the game config directory is read-only.
        }
    }

    override fun resize(width: Int, height: Int) {
        super.resize(width, height)
        clampAllPanes()
        layoutToolbar()
    }

    override fun isPauseScreen() = false

    override fun drawWindows(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val top = paneAt(mouseX, mouseY)
        for (pane in panes) {
            if (!pane.visible) continue
            val x = if (pane === top) mouseX else Int.MIN_VALUE
            val y = if (pane === top) mouseY else Int.MIN_VALUE
            drawPane(graphics, pane, x, y)
            if (pane.kind == PaneKind.INDIVIDUAL) filterBox?.let { drawWidget(it, graphics, x, y) }
            if (pane.kind == PaneKind.SETTINGS) {
                settingsBoxes.forEach { drawWidget(it, graphics, x, y) }
                settingsToggles.forEach { drawWidget(it, graphics, x, y) }
            }
        }
    }

    private fun drawPane(graphics: GuiGraphicsExtractor, pane: Pane, mouseX: Int, mouseY: Int) {
        val titleHeight = 16
        graphics.fill(pane.x, pane.y, pane.x + pane.width, pane.y + pane.height, 0xF5101118.toInt())
        graphics.fill(pane.x, pane.y, pane.x + pane.width, pane.y + titleHeight, 0xFF51547D.toInt())
        graphics.fill(pane.x, pane.y, pane.x + 1, pane.y + pane.height, 0x884C4F72.toInt())
        graphics.fill(pane.x + pane.width - 1, pane.y, pane.x + pane.width, pane.y + pane.height, 0x884C4F72.toInt())
        graphics.fill(pane.x, pane.y + pane.height - 1, pane.x + pane.width, pane.y + pane.height, 0x884C4F72.toInt())
        graphics.text(font, font.plainSubstrByWidth(pane.title, (pane.width - 20).coerceAtLeast(0)), pane.x + 6, pane.y + 4, 0xFFFFFFFF.toInt(), false)
        graphics.fill(pane.x + pane.width - 8, pane.y + pane.height - 8, pane.x + pane.width - 2, pane.y + pane.height - 7, 0xFF9CA3AF.toInt())
        graphics.fill(pane.x + pane.width - 8, pane.y + pane.height - 7, pane.x + pane.width - 7, pane.y + pane.height - 2, 0xFF9CA3AF.toInt())

        val filterHeight = if (pane.kind == PaneKind.INDIVIDUAL) 21 else 0
        val headY = pane.y + titleHeight + filterHeight + 4
        val leftTitle = when (pane.kind) {
            PaneKind.SETTINGS -> Component.translatable("screen.observable.window_settings").string
            PaneKind.CHUNKS -> Component.translatable("screen.observable.window_chunk_sum_header").string
            else -> Component.translatable("screen.observable.window_entry").string
        }
        val valueHeading = Component.translatable(when {
            pane.kind == PaneKind.SETTINGS -> "screen.observable.window_value"
            pane.kind == PaneKind.CHUNKS || preparedNormalized -> "text.observable.per_tick"
            else -> "text.observable.per_call"
        }).string
        val valueTitle = font.plainSubstrByWidth(valueHeading, (pane.width / 2 - 8).coerceAtLeast(0))
        val leftTitleWidth = (pane.width - font.width(valueTitle) - 20).coerceAtLeast(0)
        graphics.text(font, font.plainSubstrByWidth(leftTitle, leftTitleWidth), pane.x + 6, headY, 0xFFBFC4D2.toInt(), false)
        graphics.text(font, valueTitle, pane.x + pane.width - font.width(valueTitle) - 6, headY, 0xFFBFC4D2.toInt(), false)
        graphics.fill(pane.x + 5, headY + font.lineHeight + 2, pane.x + pane.width - 5, headY + font.lineHeight + 3, 0x667B8197)

        val listTop = listTop(pane)
        val rows = pane.rows
        val rowHeight = rowHeight(pane)
        val visible = visibleRows(pane)
        if (visible == 0) return
        val maxScroll = maxScroll(pane)
        val visitLabel = visitLabel()
        val visitWidthValue = font.width(visitLabel) + 10
        graphics.enableScissor(pane.x + 3, listTop, pane.x + pane.width - 3, pane.y + pane.height - 4)
        val rowEnd = (pane.scroll + visible).coerceAtMost(rows.size)
        for (rowIndex in pane.scroll until rowEnd) {
            val row = rows[rowIndex]
            val y = listTop + (rowIndex - pane.scroll) * rowHeight
            val isExpandable = row.kind == RowKind.DIMENSION || row.kind == RowKind.CHUNK_DIMENSION || row.kind == RowKind.ENTRY || row.kind == RowKind.TRACE
            val indent = if (row.kind == RowKind.TRACE) row.traceDepth * 8 else 0
            val marker = when (row.kind) {
                RowKind.DIMENSION -> if (row.key in expandedDimensions) "▾ " else "▸ "
                RowKind.CHUNK_DIMENSION -> if (row.key in expandedChunkDimensions) "▾ " else "▸ "
                RowKind.ENTRY -> if (row.result?.entry?.traces?.children.isNullOrEmpty()) "" else if (row.key in expandedEntries) "▾ " else "▸ "
                RowKind.TRACE -> if (row.key in expandedTraces) "▾ " else if (row.trace?.children?.isNotEmpty() == true) "▸ " else "· "
                else -> ""
            }
            val labelX = pane.x + 6 + indent
            val visitWidth = if (row.visitPosition != null) visitWidthValue else 0
            val settingsFieldWidth = if (pane.kind == PaneKind.SETTINGS) (pane.width / 3).coerceIn(28, 84) else 0
            val maxValueWidth = (pane.width - visitWidth - settingsFieldWidth - 20).coerceAtLeast(0)
            val displayValue = font.plainSubstrByWidth(row.displayValue(), maxValueWidth)
            val valueWidth = font.width(displayValue)
            val maxLabelWidth = (pane.width - valueWidth - visitWidth - settingsFieldWidth - 26 - indent).coerceAtLeast(16)
            val label = font.plainSubstrByWidth(marker + row.label, maxLabelWidth)
            val color = when (row.kind) {
                RowKind.DIMENSION, RowKind.CHUNK_DIMENSION -> 0xFFDFE6FF.toInt()
                RowKind.TRACE -> 0xFFB9C5D9.toInt()
                RowKind.EMPTY -> 0xFFBFC4D2.toInt()
                else -> 0xFFE5E7EB.toInt()
            }
            if (isExpandable && mouseX in pane.x..(pane.x + pane.width) && mouseY >= y && mouseY < y + rowHeight) {
                graphics.fill(pane.x + 3, y - 1, pane.x + pane.width - 3, y + rowHeight - 1, 0x226EA6D8)
            }
            val textY = y + if (pane.kind == PaneKind.SETTINGS) (rowHeight - font.lineHeight) / 2 else 0
            graphics.text(font, label, labelX, textY, color, false)
            if (displayValue.isNotEmpty()) {
                val valueX = pane.x + pane.width - valueWidth - visitWidth - 10
                graphics.text(font, displayValue, valueX, y, 0xFFDFE6FF.toInt(), false)
            }
            if (visitWidth > 0) {
                val visitX = pane.x + pane.width - visitWidth - 5
                graphics.text(font, visitLabel, visitX, y, 0xFF83D0FF.toInt(), false)
            }
        }
        graphics.disableScissor()
        if (maxScroll > 0 && pane.kind != PaneKind.SETTINGS) {
            val scrollText = "${pane.scroll + 1}-${(pane.scroll + visible).coerceAtMost(rows.size)} / ${rows.size}"
            graphics.text(font, scrollText, pane.x + pane.width - font.width(scrollText) - 6, pane.y + pane.height - font.lineHeight - 3, 0xFF9CA3AF.toInt(), false)
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val mouseX = event.x().toInt()
        val mouseY = event.y().toInt()
        val pane = paneAt(mouseX, mouseY) ?: return super.mouseClicked(event, doubleClick)
        if (!isPrimary(event)) return false
        clearFocus()
        if (panes.lastOrNull() !== pane) {
            panes.remove(pane)
            panes.add(pane)
            saveWindowLayout()
            syncWindowWidgets()
        }

        if (mouseY < pane.y + 16) {
            dragging = pane
            dragOffsetX = mouseX - pane.x
            dragOffsetY = mouseY - pane.y
            setDragging(true)
            return true
        }
        if (mouseX >= pane.x + pane.width - 12 && mouseY >= pane.y + pane.height - 12) {
            resizing = pane
            dragOffsetX = pane.x + pane.width - mouseX
            dragOffsetY = pane.y + pane.height - mouseY
            setDragging(true)
            return true
        }

        val widgets = when (pane.kind) {
            PaneKind.INDIVIDUAL -> listOfNotNull(filterBox)
            PaneKind.SETTINGS -> settingsBoxes + settingsToggles
            else -> emptyList()
        }
        val widget = widgets.firstOrNull { widgetVisible(it) && it.mouseClicked(event, doubleClick) }
        if (widget != null) {
            setFocused(widget)
            setDragging(true)
            return true
        }
        val row = rowAt(pane, mouseY) ?: return true
        if (row.visitPosition != null && mouseX >= pane.x + pane.width - font.width(visitLabel()) - 15) {
            requestTeleport(row)
            return true
        }
        when (row.kind) {
            RowKind.DIMENSION -> if (!expandedDimensions.add(row.key)) expandedDimensions.remove(row.key)
            RowKind.CHUNK_DIMENSION -> if (!expandedChunkDimensions.add(row.key)) expandedChunkDimensions.remove(row.key)
            RowKind.ENTRY -> if (!row.result?.entry?.traces?.children.isNullOrEmpty()) {
                if (!expandedEntries.add(row.key)) expandedEntries.remove(row.key)
            }
            RowKind.TRACE -> if (row.trace?.children?.isNotEmpty() == true && !expandedTraces.add(row.key)) expandedTraces.remove(row.key)
            else -> return false
        }
        rebuildRows()
        syncWindowWidgets()
        return true
    }

    private fun rowAt(pane: Pane, mouseY: Int): Row? {
        val relative = mouseY - listTop(pane)
        if (relative < 0) return null
        val row = relative / rowHeight(pane)
        return if (row < visibleRows(pane)) pane.rows.getOrNull(pane.scroll + row) else null
    }

    private fun visitLabel(): String = Component.translatable("screen.observable.window_visit").string

    private fun requestTeleport(row: Row) {
        val client = Minecraft.getInstance()
        val dimension = row.dimension
        val position = row.visitPosition
        val command = if (dimension != null && position != null) TeleportCommand.build(dimension, row.visitEntityId, position) else null
        val connection = client.connection
        if (command == null || connection == null || client.player == null) {
            client.gui.hud.chat.addClientSystemMessage(Component.translatable("text.observable.teleport_unavailable"))
            return
        }
        val level = client.level
        if (level != null && level.dimension().identifier() == dimension && row.visitEntityId != null) {
            val entity = level.getEntity(row.visitEntityId)
            if (entity != null && ReportObjects.entity(level, entity)?.entry !== row.result?.entry) {
                client.gui.hud.chat.addClientSystemMessage(Component.translatable("text.observable.teleport_stale"))
                return
            }
        }
        // Expose the command feedback in normal chat. The server applies its usual permission checks.
        client.gui.hud.chat.addClientSystemMessage(Component.translatable("text.observable.teleport_command_sent"))
        connection.sendCommand(command)
        ClientSettings.save()
        saveWindowLayout()
        client.gui.setScreen(null)
    }

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        if (!isPrimary(event)) return super.mouseDragged(event, dragX, dragY)
        val moving = dragging
        if (moving != null) {
            moving.x = (event.x().toInt() - dragOffsetX).coerceIn(0, (width - moving.width).coerceAtLeast(0))
            moving.y = (event.y().toInt() - dragOffsetY).coerceIn(toolbarBottom, (height - moving.height).coerceAtLeast(toolbarBottom))
            syncWindowWidgets()
            return true
        }
        val sizing = resizing ?: return super.mouseDragged(event, dragX, dragY)
        sizing.width = (event.x().toInt() - sizing.x + dragOffsetX).coerceIn(minOf(150, width), (width - sizing.x).coerceAtLeast(minOf(150, width)))
        sizing.height = (event.y().toInt() - sizing.y + dragOffsetY).coerceIn(minOf(72, (height - sizing.y).coerceAtLeast(1)), (height - sizing.y).coerceAtLeast(1))
        sizing.scroll = sizing.scroll.coerceIn(0, maxScroll(sizing))
        syncWindowWidgets()
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (isPrimary(event) && (dragging != null || resizing != null)) {
            dragging = null
            resizing = null
            setDragging(false)
            saveWindowLayout()
            syncWindowWidgets()
            return true
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontalAmount: Double, verticalAmount: Double): Boolean {
        val pane = paneAt(mouseX.toInt(), mouseY.toInt()) ?: return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
        if (scrollPane !== pane) {
            scrollPane = pane
            scrollRemainder = 0.0
        }
        scrollRemainder += verticalAmount * 3
        val steps = scrollRemainder.toInt()
        scrollRemainder -= steps
        pane.scroll = (pane.scroll - steps).coerceIn(0, maxScroll(pane))
        syncWindowWidgets()
        return true
    }

    override fun onClose() {
        saveWindowLayout()
        ClientSettings.save()
        Minecraft.getInstance().gui.setScreen(parent)
    }
}
