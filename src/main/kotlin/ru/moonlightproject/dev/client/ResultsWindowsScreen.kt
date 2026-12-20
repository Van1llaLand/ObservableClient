package ru.moonlightproject.dev.client

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Checkbox
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ChunkPos
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import ru.moonlightproject.dev.Observable
import ru.moonlightproject.dev.net.C2SPacket
import ru.moonlightproject.dev.server.ProfilingData
import java.util.Locale
import kotlin.math.roundToInt

/** A transparent, draggable four-window results dashboard modeled on stock Observable. */
class ResultsWindowsScreen(private val parent: Screen? = null) :
    Screen(Component.translatable("screen.observable.results")) {

    private enum class PaneKind { INDIVIDUAL, CHUNKS, AGGREGATED, SETTINGS }
    private enum class RowKind { DIMENSION, CHUNK_DIMENSION, ENTRY, TRACE, CHUNK, AGGREGATE, SETTING, EMPTY }

    private data class ResultRef(
        val dimension: String,
        val entry: ProfilingData.Entry,
        val rate: Double,
        val ticks: Int
    ) {
        val key: String get() = "$dimension:${entry.type}:${entry.entityId ?: "${entry.position.x},${entry.position.y},${entry.position.z}"}"
    }

    private data class Row(
        val label: String,
        val value: String = "",
        val kind: RowKind,
        val rateNanos: Double? = null,
        val key: String = "",
        val dimension: String? = null,
        val result: ResultRef? = null,
        val trace: ProfilingData.SerializedTraceMap? = null,
        val traceDepth: Int = 0,
        val visitEntityId: Int? = null,
        val visitPosition: BlockPos? = null
    )

    private data class Pane(
        val title: String,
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
    private val expandedEntries = ResultWindowReportState.expandedEntries
    private val expandedTraces = ResultWindowReportState.expandedTraces
    private var dragging: Pane? = null
    private var resizing: Pane? = null
    private var dragOffsetX = 0
    private var dragOffsetY = 0
    private var filterBox: EditBox? = null
    private val settingsBoxes = mutableListOf<EditBox>()
    private var normalizeBox: Checkbox? = null
    private var filterText = ""
    private val primaryMouseButton = 1 // Minecraft 26.3 MouseButtonEvent.button() is 1-based.
    private var allResults: List<ResultRef> = emptyList()
    private var previousFilter = ""
    private var preparedReport: ProfilingData? = null
    private var preparedNormalized: Boolean? = null
    private var preparedMinRate = Int.MIN_VALUE
    private var chunkRowsByDimension: Map<String, List<Row>> = emptyMap()
    private var filteredByDimension: Map<String, List<ResultRef>> = emptyMap()
    private var preparedFilterText: String? = null
    private var chunkCacheFilter: String? = null
    private var aggregateCacheFilter: String? = null
    private var preparedChunkRows: List<Row> = emptyList()
    private var preparedAggregateRows: List<Row> = emptyList()
    private val defaultPaneOrder = listOf(PaneKind.INDIVIDUAL, PaneKind.CHUNKS, PaneKind.AGGREGATED, PaneKind.SETTINGS)
    private val toolbarButtons = mutableListOf<net.minecraft.client.gui.components.Button>()

    private fun loadResults(): List<ResultRef> {
        val data = Observable.RESULTS ?: return emptyList()
        return buildList {
            data.entities.forEach { (dimension, records) ->
                records.forEach { add(ResultRef(dimension.toString(), it, normalizedRate(it, data), it.ticks)) }
            }
            data.blocks.forEach { (dimension, records) ->
                records.forEach { add(ResultRef(dimension.toString(), it, normalizedRate(it, data), it.ticks)) }
            }
        }.sortedByDescending { it.rate }
    }

    override fun init() {
        super.init()
        panes.clear()
        val data = Observable.RESULTS
        allResults = loadResults()
        preparedReport = data
        preparedNormalized = ClientSettings.normalized
        preparedMinRate = ClientSettings.minRate
        val ticks = data?.ticks ?: 0
        ResultWindowReportState.bind(data)
        panes += Pane(
            "${Component.translatable("screen.observable.window_individual").string} ($ticks ${Component.translatable("screen.observable.window_ticks").string})",
            PaneKind.INDIVIDUAL
        )
        panes += Pane(Component.translatable("screen.observable.window_chunks").string, PaneKind.CHUNKS)
        panes += Pane(Component.translatable("screen.observable.window_aggregated").string, PaneKind.AGGREGATED)
        panes += Pane(Component.translatable("screen.observable.window_settings").string, PaneKind.SETTINGS)

        allResults.map { it.dimension }.distinct().forEach {
            expandedDimensions += it
            expandedChunkDimensions += it
        }
        filterBox = EditBox(font, 0, 0, 120, 18, Component.translatable("text.observable.results_filter")).also { box ->
            box.setHint(Component.translatable("text.observable.results_filter"))
            box.setResponder { filterText = it; pane(PaneKind.INDIVIDUAL).scroll = 0 }
            addRenderableWidget(box)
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
            field.setResponder { value -> value.toIntOrNull()?.takeIf { it >= 0 }?.let(property::set) }
            settingsBoxes += addRenderableWidget(field)
        }
        normalizeBox = addRenderableWidget(
            BetterCheckbox(0, 0, 20, 18, Component.empty(), ClientSettings.normalized) {
                ClientSettings.normalized = it
                refreshPreparedRows()
            }
        )
        layoutPanes()
        loadWindowLayout()
        createToolbar()
        refreshPreparedRows()
        syncWindowWidgets()
    }

    private fun pane(kind: PaneKind) = panes.first { it.kind == kind }

    private fun normalizedRate(entry: ProfilingData.Entry, data: ProfilingData): Double =
        if (ClientSettings.normalized && data.ticks > 0) entry.rate * entry.ticks / data.ticks else entry.rate

    private fun refreshPreparedRows() {
        val data = Observable.RESULTS
        if (preparedReport !== data || preparedNormalized != ClientSettings.normalized || preparedMinRate != ClientSettings.minRate) {
            preparedReport = data
            preparedNormalized = ClientSettings.normalized
            preparedMinRate = ClientSettings.minRate
            allResults = loadResults()
            preparedFilterText = null
        }
        rebuildRows()
        syncWindowWidgets()
        previousFilter = filterText
    }

    private fun ensureFilteredRows() {
        if (preparedFilterText != filterText) {
            val needle = filterText.trim().lowercase(Locale.ROOT)
            val filtered = if (needle.isEmpty()) allResults.filter { it.rate >= ClientSettings.minRate }
                else allResults.filter { it.rate >= ClientSettings.minRate && it.entry.type.lowercase(Locale.ROOT).contains(needle) }
            filteredByDimension = filtered.groupBy { it.dimension }.toSortedMap()
            preparedFilterText = filterText
            chunkCacheFilter = null
            aggregateCacheFilter = null
        }

        if (pane(PaneKind.CHUNKS).visible && chunkCacheFilter != filterText) {
            val chunksByDimension = LinkedHashMap<String, List<Row>>()
            filteredByDimension.forEach { (dimension, refs) ->
                val chunks = refs.groupBy { ChunkPos.containing(it.entry.position) }
                val dimensionRows = chunks.map { (chunk, members) ->
                    val totalRate = members.sumOf { it.rate }
                    val blockTarget = members.firstOrNull { it.entry.entityId == null }
                    val target = blockTarget ?: members.maxByOrNull { it.rate }!!
                    Row(
                        "${chunk.x}, ${chunk.z}",
                        "Σ ${RateFormatting.format(totalRate)} (${members.size})",
                        RowKind.CHUNK,
                        rateNanos = totalRate,
                        key = "$dimension:${chunk.x},${chunk.z}",
                        dimension = dimension,
                        visitEntityId = target.entry.entityId,
                        visitPosition = target.entry.position
                    )
                }.sortedByDescending { it.rateNanos ?: Double.NEGATIVE_INFINITY }
                val totalRate = dimensionRows.sumOf { it.rateNanos ?: 0.0 }
                val header = Row(
                    dimension,
                    "${RateFormatting.format(totalRate)} · ${dimensionRows.size}",
                    RowKind.CHUNK_DIMENSION,
                    rateNanos = totalRate,
                    key = dimension,
                    dimension = dimension
                )
                chunksByDimension[dimension] = listOf(header) + dimensionRows
            }
            chunkRowsByDimension = chunksByDimension
            chunkCacheFilter = filterText
            rebuildChunkRows()
        }

        if (pane(PaneKind.AGGREGATED).visible && aggregateCacheFilter != filterText) {
            preparedAggregateRows = filteredByDimension.values.asSequence().flatten()
                .groupBy { it.entry.type }
                .map { (type, refs) ->
                    val total = refs.sumOf { it.rate }
                    Row(
                        type,
                        "${RateFormatting.format(total)} (${refs.sumOf { it.ticks }} ${Component.translatable("screen.observable.window_calls").string})",
                        RowKind.AGGREGATE,
                        rateNanos = total
                    )
                }
                .sortedByDescending { it.rateNanos ?: Double.NEGATIVE_INFINITY }
                .ifEmpty { listOf(Row(Component.translatable("text.observable.results_empty").string, kind = RowKind.EMPTY)) }
            aggregateCacheFilter = filterText
        }
    }

    private fun rebuildRows() {
        ensureFilteredRows()
        val data = Observable.RESULTS
        if (data == null) {
            panes.forEach { it.rows = listOf(Row(Component.translatable("text.observable.results_empty").string, kind = RowKind.EMPTY)) }
            return
        }
        val individualPane = pane(PaneKind.INDIVIDUAL)
        if (individualPane.visible) {
            val individual = mutableListOf<Row>()
            filteredByDimension.forEach { (dimension, filtered) ->
            if (filtered.isEmpty()) return@forEach
            val sum = filtered.sumOf { it.rate }
            individual += Row(
                dimension,
                "${RateFormatting.format(sum)} · ${filtered.size}",
                RowKind.DIMENSION,
                rateNanos = sum,
                key = dimension,
                dimension = dimension
            )
            if (dimension !in expandedDimensions) return@forEach
            filtered.forEach { ref ->
                val traceRoot = ref.entry.traces
                val hasTrace = traceRoot.count > 0 && traceRoot.children.isNotEmpty()
                individual += Row(
                    ref.entry.type,
                    "${RateFormatting.format(ref.rate)} (${ref.ticks} ${Component.translatable("screen.observable.window_calls").string})",
                    RowKind.ENTRY,
                    rateNanos = ref.rate,
                    key = ref.key,
                    dimension = dimension,
                    result = ref,
                    visitEntityId = ref.entry.entityId,
                    visitPosition = ref.entry.position
                )
                if (hasTrace && ref.key in expandedEntries) {
                    traceRoot.children.forEachIndexed { index, child ->
                        appendTraceRows(individual, ref, child, "${ref.key}/$index", 1, traceRoot.count)
                    }
                }
            }
        }
            individualPane.rows = individual.ifEmpty {
                listOf(Row(Component.translatable(if (allResults.isEmpty()) "text.observable.results_empty" else "text.observable.results_no_matches").string, kind = RowKind.EMPTY))
            }
        }
        if (pane(PaneKind.CHUNKS).visible && chunkCacheFilter == filterText) rebuildChunkRows()
        if (pane(PaneKind.AGGREGATED).visible && aggregateCacheFilter == filterText) pane(PaneKind.AGGREGATED).rows = preparedAggregateRows
        pane(PaneKind.SETTINGS).rows = listOf(
            Row(Component.translatable("text.observable.minRate").string, kind = RowKind.SETTING),
            Row(Component.translatable("text.observable.maxBlockDist").string, kind = RowKind.SETTING),
            Row(Component.translatable("text.observable.maxEntityDist").string, kind = RowKind.SETTING),
            Row(Component.translatable("text.observable.maxEntityCount").string, kind = RowKind.SETTING),
            Row(Component.translatable("text.observable.normalize").string, kind = RowKind.SETTING)
        )
    }

    private fun rebuildChunkRows() {
        val rows = ArrayList<Row>()
        chunkRowsByDimension.forEach { (dimension, dimensionRows) ->
            val header = dimensionRows.firstOrNull() ?: return@forEach
            rows += header
            if (dimension in expandedChunkDimensions) rows.addAll(dimensionRows.drop(1))
        }
        preparedChunkRows = rows.ifEmpty {
            listOf(Row(Component.translatable("text.observable.results_empty").string, kind = RowKind.EMPTY))
        }
        panes.firstOrNull { it.kind == PaneKind.CHUNKS }?.rows = preparedChunkRows
    }

    private fun appendTraceRows(
        target: MutableList<Row>,
        result: ResultRef,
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
            val minH = minOf(96, height.coerceAtLeast(1))
            p.width = p.width.coerceIn(minW, width.coerceAtLeast(minW))
            p.height = p.height.coerceIn(minH, height.coerceAtLeast(minH))
            p.x = p.x.coerceIn(0, (width - p.width).coerceAtLeast(0))
            p.y = p.y.coerceIn(0, (height - p.height).coerceAtLeast(0))
        }
        syncFilterBox()
        syncWindowWidgets()
    }

    private fun createToolbar() {
        toolbarButtons.clear()
        clearWidgetsForToolbar()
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

    private fun clearWidgetsForToolbar() {
        // Widgets are rebuilt by Screen.init; this method is intentionally empty to preserve filter/settings widgets.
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
            val barBottom = 5 + rows * 23
            panes.forEach { if (it.y < barBottom) it.y = barBottom.coerceAtMost((height - it.height).coerceAtLeast(0)) }
        }
    }

    private fun resetLayout() {
        panes.sortBy { defaultPaneOrder.indexOf(it.kind) }
        panes.forEach { it.visible = true; it.scroll = 0 }
        layoutPanes()
        refreshPreparedRows()
        saveWindowLayout()
        syncToolbarLabels()
    }

    private fun syncFilterBox() {
        val box = filterBox ?: return
        val paneIndex = panes.indexOfFirst { it.kind == PaneKind.INDIVIDUAL }
        if (paneIndex < 0) return
        val pane = panes[paneIndex]
        box.x = pane.x + 6
        box.y = pane.y + 21
        box.setWidth((pane.width - 12).coerceAtLeast(60))
        box.visible = pane.visible && !isObscured(paneIndex, box.x, box.y, box.width, box.height)
    }

    private fun isObscured(paneIndex: Int, x: Int, y: Int, w: Int, h: Int): Boolean =
        panes.indices.any { i ->
            if (i <= paneIndex || !panes[i].visible) false
            else {
                val above = panes[i]
                x < above.x + above.width && x + w > above.x && y < above.y + above.height && y + h > above.y
            }
        }

    private fun syncWindowWidgets() {
        syncFilterBox()
        val settingsIndex = panes.indexOfFirst { it.kind == PaneKind.SETTINGS }
        if (settingsIndex < 0) return
        val settings = panes[settingsIndex]
        val listTop = settings.y + 16 + 4 + font.lineHeight + 6
        val rowHeight = (font.lineHeight + 3).coerceAtLeast(22)
        val visibleRows = ((settings.y + settings.height - listTop - 6) / rowHeight).coerceAtLeast(0)
        val fieldX = settings.x + settings.width - 92
        val fieldWidth = (settings.width - 100).coerceIn(52, 86)
        settingsBoxes.forEachIndexed { index, box ->
            val row = index - settings.scroll
            val rowVisible = row in 0 until visibleRows
            box.x = fieldX
            box.y = if (rowVisible) listTop + row * rowHeight + (rowHeight - 18) / 2 else settings.y + settings.height + 10
            box.setWidth(fieldWidth)
            box.visible = settings.visible && rowVisible && !isObscured(settingsIndex, box.x, box.y, box.width, box.height)
        }
        val normalizeIndex = 4 - settings.scroll
        val normalizeVisible = normalizeIndex in 0 until visibleRows
        normalizeBox?.x = fieldX
        normalizeBox?.y = if (normalizeVisible) listTop + normalizeIndex * rowHeight + (rowHeight - 18) / 2 else settings.y + settings.height + 10
        normalizeBox?.width = fieldWidth
        normalizeBox?.visible = settings.visible && normalizeVisible && !isObscured(settingsIndex,
            normalizeBox?.x ?: fieldX, normalizeBox?.y ?: listTop, normalizeBox?.width ?: fieldWidth, 18)
    }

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
                fun fraction(name: String, fallback: Double) = properties.getProperty("$prefix.$name")?.toDoubleOrNull() ?: fallback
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
            Files.newOutputStream(file).use { properties.store(it, "Observable result window layout") }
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

    override fun extractBackground(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        // Classic Observable keeps the game world visible behind its result windows.
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        if (Observable.RESULTS !== preparedReport || ClientSettings.minRate != preparedMinRate || ClientSettings.normalized != preparedNormalized) {
            ResultWindowReportState.bind(Observable.RESULTS)
            refreshPreparedRows()
        } else if (filterText != previousFilter) {
            rebuildRows()
            previousFilter = filterText
        }
        syncWindowWidgets()
        panes.forEach { if (it.visible) drawPane(graphics, it, mouseX, mouseY) }
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    private fun drawPane(graphics: GuiGraphicsExtractor, pane: Pane, mouseX: Int, mouseY: Int) {
        val titleHeight = 16
        graphics.fill(pane.x, pane.y, pane.x + pane.width, pane.y + pane.height, 0xB9101118.toInt())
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
        val valueTitle = Component.translatable("screen.observable.window_value").string
        val leftTitleWidth = (pane.width - font.width(valueTitle) - 20).coerceAtLeast(12)
        graphics.text(font, font.plainSubstrByWidth(leftTitle, leftTitleWidth), pane.x + 6, headY, 0xFFBFC4D2.toInt(), false)
        graphics.text(font, font.plainSubstrByWidth(valueTitle, (pane.width - 12).coerceAtLeast(0)), pane.x + pane.width - font.width(valueTitle) - 6, headY, 0xFFBFC4D2.toInt(), false)
        graphics.fill(pane.x + 5, headY + font.lineHeight + 2, pane.x + pane.width - 5, headY + font.lineHeight + 3, 0x667B8197)

        val listTop = headY + font.lineHeight + 6
        val rows = pane.rows
        val rowHeight = if (pane.kind == PaneKind.SETTINGS) (font.lineHeight + 3).coerceAtLeast(22) else font.lineHeight + 3
        val visible = ((pane.y + pane.height - listTop - 6) / rowHeight).coerceAtLeast(0)
        val maxScroll = (rows.size - visible).coerceAtLeast(0)
        pane.scroll = pane.scroll.coerceIn(0, maxScroll)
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
                RowKind.ENTRY -> if (row.key in expandedEntries) "▾ " else "▸ "
                RowKind.TRACE -> if (row.key in expandedTraces) "▾ " else if (row.trace?.children?.isNotEmpty() == true) "▸ " else "· "
                else -> ""
            }
            val labelX = pane.x + 6 + indent
            val visitLabel = Component.translatable("screen.observable.window_visit").string
            val visitWidth = if (row.kind == RowKind.ENTRY || row.kind == RowKind.CHUNK) font.width(visitLabel) + 10 else 0
            val settingsFieldWidth = if (pane.kind == PaneKind.SETTINGS) 94 else 0
            val maxValueWidth = (pane.width - visitWidth - settingsFieldWidth - 20).coerceAtLeast(0)
            val displayValue = font.plainSubstrByWidth(row.value, maxValueWidth)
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
            if (row.value.isNotEmpty()) {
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
        // Let actual Minecraft widgets (filter and inline Settings fields) receive input first.
        if (super.mouseClicked(event, doubleClick)) return true
        if (event.button() != primaryMouseButton) return false
        clearFocus()

        val mouseX = event.x().toInt()
        val mouseY = event.y().toInt()
        val pane = panes.lastOrNull {
            it.visible && mouseX >= it.x && mouseX < it.x + it.width && mouseY >= it.y && mouseY < it.y + it.height
        } ?: return false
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

        val row = rowAt(pane, mouseY) ?: return false
        when (row.kind) {
            RowKind.DIMENSION -> if (!expandedDimensions.add(row.key)) expandedDimensions.remove(row.key)
            RowKind.CHUNK_DIMENSION -> if (!expandedChunkDimensions.add(row.key)) expandedChunkDimensions.remove(row.key)
            RowKind.ENTRY -> {
                val visitLeft = pane.x + pane.width - font.width(Component.translatable("screen.observable.window_visit").string) - 15
                if (mouseX >= visitLeft && mouseX < pane.x + pane.width - 4) requestTeleport(row)
                else if (!expandedEntries.add(row.key)) expandedEntries.remove(row.key)
            }
            RowKind.TRACE -> if (row.trace?.children?.isNotEmpty() == true && !expandedTraces.add(row.key)) expandedTraces.remove(row.key)
            RowKind.CHUNK -> {
                val visitLeft = pane.x + pane.width - font.width(Component.translatable("screen.observable.window_visit").string) - 15
                if (mouseX < visitLeft) return false
                requestTeleport(row)
            }
            else -> return false
        }
        rebuildRows()
        syncWindowWidgets()
        saveReportExpansion()
        return true
    }

    private fun rowAt(pane: Pane, mouseY: Int): Row? {
        val filterHeight = if (pane.kind == PaneKind.INDIVIDUAL) 21 else 0
        val headY = pane.y + 16 + filterHeight + 4
        val listTop = headY + font.lineHeight + 6
        val rowHeight = if (pane.kind == PaneKind.SETTINGS) (font.lineHeight + 3).coerceAtLeast(22) else font.lineHeight + 3
        val index = (mouseY - listTop) / rowHeight + pane.scroll
        val bottom = pane.y + pane.height - 5
        return pane.rows.getOrNull(index.coerceAtLeast(0))?.takeIf { mouseY >= listTop && mouseY < bottom }
    }

    private fun requestTeleport(row: Row) {
        val dimension = row.dimension
        val position = row.visitPosition
        if (dimension == null || position == null) {
            feedback("text.observable.teleport_unavailable")
            return
        }
        val sent = Observable.CHANNEL.sendToServer(
            C2SPacket.RequestTeleport(dimension, row.visitEntityId != null, row.visitEntityId ?: 0,
                position.x, position.y, position.z)
        )
        feedback(if (sent) "text.observable.teleport_requested" else "text.observable.teleport_not_connected")
    }

    private fun feedback(key: String) {
        Minecraft.getInstance().gui.hud.getChat().addClientSystemMessage(Component.translatable(key))
    }

    private fun saveReportExpansion() {
        ResultWindowReportState.save(expandedEntries, expandedTraces)
    }

    override fun mouseDragged(event: MouseButtonEvent, dragX: Double, dragY: Double): Boolean {
        if (event.button() != primaryMouseButton) return super.mouseDragged(event, dragX, dragY)
        val moving = dragging
        if (moving != null) {
            moving.x = (event.x().toInt() - dragOffsetX).coerceIn(0, (width - moving.width).coerceAtLeast(0))
            moving.y = (event.y().toInt() - dragOffsetY).coerceIn(0, (height - 16).coerceAtLeast(0))
            syncWindowWidgets()
            return true
        }
        val sizing = resizing ?: return super.mouseDragged(event, dragX, dragY)
        sizing.width = (event.x().toInt() - sizing.x + dragOffsetX).coerceIn(minOf(150, width), (width - sizing.x).coerceAtLeast(minOf(150, width)))
        sizing.height = (event.y().toInt() - sizing.y + dragOffsetY).coerceIn(minOf(96, height), (height - sizing.y).coerceAtLeast(minOf(96, height)))
        syncWindowWidgets()
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (event.button() == primaryMouseButton && (dragging != null || resizing != null)) {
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
        val pane = panes.lastOrNull {
            it.visible && mouseX >= it.x && mouseX < it.x + it.width && mouseY >= it.y && mouseY < it.y + it.height
        } ?: return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)
        val filterHeight = if (pane.kind == PaneKind.INDIVIDUAL) 21 else 0
        val listTop = pane.y + 16 + filterHeight + 4 + font.lineHeight + 6
        val rowHeight = if (pane.kind == PaneKind.SETTINGS) (font.lineHeight + 3).coerceAtLeast(22) else font.lineHeight + 3
        val visible = ((pane.y + pane.height - listTop - 6) / rowHeight).coerceAtLeast(1)
        pane.scroll = (pane.scroll - verticalAmount.roundToInt() * 3).coerceIn(0, (pane.rows.size - visible).coerceAtLeast(0))
        syncWindowWidgets()
        return true
    }

    override fun onClose() {
        saveWindowLayout()
        saveReportExpansion()
        Minecraft.getInstance().gui.setScreen(parent)
    }
}

private object ResultWindowReportState {
    private var report: ProfilingData? = null
    val expandedEntries = linkedSetOf<String>()
    val expandedTraces = linkedSetOf<String>()

    fun bind(current: ProfilingData?) {
        if (report !== current) {
            report = current
            expandedEntries.clear()
            expandedTraces.clear()
        }
    }

    fun save(entries: Set<String>, traces: Set<String>) {
        expandedEntries.clear()
        expandedEntries.addAll(entries)
        expandedTraces.clear()
        expandedTraces.addAll(traces)
    }
}
