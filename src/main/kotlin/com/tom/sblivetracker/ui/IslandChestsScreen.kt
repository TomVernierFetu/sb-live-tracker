package com.tom.sblivetracker.ui

import com.tom.sblivetracker.GroupedChestItem
import com.tom.sblivetracker.IslandChestEntry
import com.tom.sblivetracker.IslandChestTracker
import com.tom.sblivetracker.IslandItemTotal
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Interface en jeu pour parcourir, grouper, trier, filtrer et localiser les items des coffres de l'ile
class IslandChestsScreen(
    private val parent: Screen?,
    private val tracker: IslandChestTracker
) : Screen(Component.literal("Coffres de l'ile (/is)")) {

    private enum class ViewMode { BY_ITEM, BY_CHEST }

    private enum class SortMode(val label: String) {
        QUANTITY_DESC("Qte ▼"),
        NAME_ASC("Nom A-Z"),
        SPREAD_DESC("Repart. ▼")
    }

    private data class HighlightHitbox(
        val keys: List<String>,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class ChestToggleHitbox(
        val key: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class TooltipData(
        val title: String,
        val lines: List<String>
    )

    private val numFormat: NumberFormat = NumberFormat.getIntegerInstance(Locale.FRANCE)

    private var mode = ViewMode.BY_ITEM
    private var sortMode = SortMode.QUANTITY_DESC
    private var searchQuery = ""
    private var scrollOffset = 0
    private var maxScroll = 0

    private var searchBox: EditBox? = null
    private var itemTabBtn: Button? = null
    private var chestTabBtn: Button? = null
    private var sortBtn: Button? = null
    private var clearSearchBtn: Button? = null
    private var scanToggleBtn: Button? = null

    private val expandedChests = HashSet<String>()
    private val groupedCache = HashMap<String, Pair<Long, List<GroupedChestItem>>>()
    private val highlightHitboxes = ArrayList<HighlightHitbox>()
    private val chestToggleHitboxes = ArrayList<ChestToggleHitbox>()

    private val panelW get() = min(width - 36, 540).coerceAtLeast(min(width - 16, 360))
    private val panelH get() = min(height - 52, 345)
    private val panelX get() = (width - panelW) / 2
    private val panelY get() = max(10, (height - panelH) / 2 - 10)
    private val headerH = 44
    private val pad = 8
    private val listX get() = panelX + pad
    private val listY get() = panelY + headerH + 4
    private val listW get() = panelW - pad * 2
    private val listH get() = panelH - headerH - pad - 4

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val px = panelX
        val py = panelY
        val pw = panelW

        itemTabBtn = Button.builder(tabLabel(ViewMode.BY_ITEM)) {
            mode = ViewMode.BY_ITEM
            scrollOffset = 0
            refreshBarLabels()
        }.bounds(px + pad, py + 22, 74, 16).build()
        addRenderableWidget(itemTabBtn!!)

        chestTabBtn = Button.builder(tabLabel(ViewMode.BY_CHEST)) {
            mode = ViewMode.BY_CHEST
            scrollOffset = 0
            refreshBarLabels()
        }.bounds(px + pad + 77, py + 22, 82, 16).build()
        addRenderableWidget(chestTabBtn!!)

        sortBtn = Button.builder(Component.literal("Tri: ${sortMode.label}")) {
            val all = SortMode.entries
            sortMode = all[(sortMode.ordinal + 1) % all.size]
            scrollOffset = 0
            refreshBarLabels()
        }.bounds(px + pad + 162, py + 22, 84, 16).build()
        addRenderableWidget(sortBtn!!)

        val clearW = 18
        val boxX = px + pad + 250
        val boxW = max(60, pw - pad * 2 - 250 - clearW - 3)
        val box = EditBox(font, boxX, py + 22, boxW, 16, Component.literal("Rechercher"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Rechercher..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            scrollOffset = 0
            clearSearchBtn?.active = value.isNotEmpty()
        }
        searchBox = box
        addRenderableWidget(box)
        setInitialFocus(box)

        clearSearchBtn = Button.builder(Component.literal("✕")) {
            searchQuery = ""
            searchBox?.value = ""
            scrollOffset = 0
            clearSearchBtn?.active = false
        }.bounds(boxX + boxW + 3, py + 22, clearW, 16).build().also {
            it.active = searchQuery.isNotEmpty()
        }
        addRenderableWidget(clearSearchBtn!!)

        val scanBtn = Button.builder(Component.literal(scanButtonText())) {
            tracker.toggleScanMode()
            scanToggleBtn?.message = Component.literal(scanButtonText())
        }.bounds(width / 2 - 144, panelY + panelH + 6, 138, 20).build()
        scanToggleBtn = scanBtn
        addRenderableWidget(scanBtn)

        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 + 6, panelY + panelH + 6, 138, 20)
                .build()
        )
    }

    private fun tabLabel(tab: ViewMode): Component {
        val text = if (tab == ViewMode.BY_ITEM) "Par Item" else "Par Coffre"
        return if (mode == tab) Component.literal("§b▶ $text") else Component.literal("§7$text")
    }

    private fun refreshBarLabels() {
        itemTabBtn?.message = tabLabel(ViewMode.BY_ITEM)
        chestTabBtn?.message = tabLabel(ViewMode.BY_CHEST)
        sortBtn?.message = Component.literal("Tri: ${sortMode.label}")
    }

    private fun scanButtonText(): String =
        if (tracker.scanModeEnabled) "Scan 3D : §aACTIF" else "Scan 3D : §cINACTIF"

    private fun formatNum(n: Int): String = numFormat.format(n)

    private fun trimText(text: String, maxWidth: Int): String {
        if (maxWidth <= 8) return ""
        if (font.width(text) <= maxWidth) return text
        val ellipsis = "..."
        val target = max(4, maxWidth - font.width(ellipsis))
        return font.plainSubstrByWidth(text, target) + ellipsis
    }

    private fun groupedForChest(chest: IslandChestEntry): List<GroupedChestItem> {
        val cached = groupedCache[chest.key]
        if (cached != null && cached.first == chest.scannedAtMs) {
            return cached.second
        }
        val computed = tracker.groupItemsInChest(chest)
        groupedCache[chest.key] = chest.scannedAtMs to computed
        return computed
    }

    private fun drawBevelBox(graphics: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, bg: Int, border: Int) {
        graphics.fill(x, y, x + w, y + h, bg)
        graphics.outline(x, y, w, h, border)
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH
        val summary = tracker.summary()

        drawBevelBox(graphics, px, py, pw, ph, 0xE6141418.toInt(), 0xFF42424C.toInt())
        drawBevelBox(graphics, px + pad, py + 3, pw - pad * 2, 16, 0xFF1D1D23.toInt(), 0xFF363640.toInt())
        graphics.text(font, title, px + pad + 6, py + 7, 0xFFE6EEF8.toInt())

        val statsText = "${formatNum(summary.chestCount)} coffres | ${formatNum(summary.totalItems)} items | ${formatNum(summary.uniqueItemTypes)} types"
        val statsW = font.width(statsText)
        graphics.text(font, statsText, px + pw - pad - 6 - statsW, py + 7, 0xFF88E5AA.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        val vx = listX
        val vy = listY
        val vw = listW
        val vh = listH
        drawBevelBox(graphics, vx, vy, vw, vh, 0xFF18181E.toInt(), 0xFF32323C.toInt())

        highlightHitboxes.clear()
        chestToggleHitboxes.clear()
        var pendingTooltip: TooltipData? = null

        val innerX = vx + 4
        val innerY = vy + 4
        val innerW = vw - 14
        val innerH = vh - 8
        val inViewport = mouseX in vx until (vx + vw) && mouseY in vy until (vy + vh)

        graphics.enableScissor(vx + 1, vy + 1, vx + vw - 1, vy + vh - 1)

        val q = searchQuery.trim().lowercase()
        var totalH = 0
        var curY = innerY - scrollOffset

        if (summary.chestCount == 0) {
            val msg1 = "Aucun coffre indexe sur ton Private Island pour l'instant."
            val msg2 = "Ouvre tes coffres sur /is pour remplir l'inventaire automatiquement."
            graphics.centeredText(font, msg1, vx + vw / 2, vy + vh / 2 - 10, 0xFFE8C872.toInt())
            graphics.centeredText(font, msg2, vx + vw / 2, vy + vh / 2 + 4, 0xFFA4AAB8.toInt())
        } else if (mode == ViewMode.BY_ITEM) {
            val items = filteredAndSortedItems(summary.totalsByItem, q)
            if (items.isEmpty()) {
                graphics.centeredText(font, "Aucun item ne correspond a \"$searchQuery\".", vx + vw / 2, vy + vh / 2 - 4, 0xFFA4AAB8.toInt())
            } else {
                for (item in items) {
                    val cardH = 34
                    if (curY + cardH >= vy && curY <= vy + vh) {
                        val hoveredTip = drawItemCard(graphics, item, innerX, curY, innerW, cardH, mouseX, mouseY, vy, vy + vh, inViewport)
                        if (hoveredTip != null) pendingTooltip = hoveredTip
                    }
                    curY += cardH + 4
                    totalH += cardH + 4
                }
            }
        } else {
            val chests = filteredAndSortedChests(summary.chests.values, q)
            if (chests.isEmpty()) {
                graphics.centeredText(font, "Aucun coffre ne correspond a \"$searchQuery\".", vx + vw / 2, vy + vh / 2 - 4, 0xFFA4AAB8.toInt())
            } else {
                for (chest in chests) {
                    val grouped = groupedForChest(chest)
                    val matching = if (q.isEmpty()) {
                        grouped
                    } else {
                        grouped.filter { it.name.lowercase().contains(q) || it.skyblockId.lowercase().contains(q) }
                    }
                    val autoExpand = q.isNotEmpty() && matching.isNotEmpty()
                    val expanded = expandedChests.contains(chest.key) || autoExpand
                    val headerCardH = 34
                    if (curY + headerCardH >= vy && curY <= vy + vh) {
                        drawChestHeaderCard(graphics, chest, grouped, expanded, innerX, curY, innerW, headerCardH, mouseX, mouseY, vy, vy + vh)
                    }
                    curY += headerCardH + 3
                    totalH += headerCardH + 3

                    if (expanded) {
                        val shown = if (matching.isEmpty()) grouped else matching
                        for (it in shown) {
                            val rowH = 15
                            if (curY + rowH >= vy && curY <= vy + vh) {
                                val hoveredTip = drawGroupedChestRow(graphics, it, innerX + 8, curY, innerW - 12, rowH, mouseX, mouseY, vy, vy + vh, inViewport)
                                if (hoveredTip != null) pendingTooltip = hoveredTip
                            }
                            curY += rowH + 2
                            totalH += rowH + 2
                        }
                        curY += 3
                        totalH += 3
                    }
                }
            }
        }

        graphics.disableScissor()

        maxScroll = max(0, totalH - innerH)
        if (scrollOffset > maxScroll) scrollOffset = maxScroll

        if (maxScroll > 0) {
            val barX = vx + vw - 7
            val barH = max(18, (innerH.toFloat() / totalH.toFloat() * innerH).roundToInt())
            val barY = innerY + ((scrollOffset.toFloat() / maxScroll.toFloat()) * (innerH - barH)).roundToInt()
            graphics.fill(barX, innerY, barX + 3, innerY + innerH, 0xFF23242C.toInt())
            graphics.fill(barX, barY, barX + 3, barY + barH, 0xFF66EE99.toInt())
        }

        pendingTooltip?.let { drawHoverTooltip(graphics, it, mouseX, mouseY) }
    }

    private fun drawItemCard(
        graphics: GuiGraphicsExtractor,
        item: IslandItemTotal,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int,
        clipTop: Int,
        clipBottom: Int,
        inViewport: Boolean
    ): TooltipData? {
        val hovered = inViewport && mouseX in x until (x + w) && mouseY in max(clipTop, y) until min(clipBottom, y + h)
        drawBevelBox(
            graphics, x, y, w, h,
            if (hovered) 0xFF222530.toInt() else 0xFF1C1E26.toInt(),
            if (hovered) 0xFF556078.toInt() else 0xFF333644.toInt()
        )

        val btnW = 64
        val btnH = 16
        val btnX = x + w - btnW - 6
        val btnY = y + (h - btnH) / 2
        val btnHovered = inViewport && mouseX in btnX until (btnX + btnW) && mouseY in max(clipTop, btnY) until min(clipBottom, btnY + btnH)
        drawBevelBox(
            graphics, btnX, btnY, btnW, btnH,
            if (btnHovered) 0xFF234D59.toInt() else 0xFF1A3842.toInt(),
            0xFF00C8DF.toInt()
        )
        graphics.centeredText(font, "Surligner", btnX + btnW / 2, btnY + 4, 0xFFCCF8FF.toInt())
        highlightHitboxes.add(HighlightHitbox(item.chests.map { it.key }, btnX, btnY, btnW, btnH))

        val idText = item.skyblockId
        val idW = if (idText.isNotEmpty()) font.width(idText) + 8 else 0
        val titleMaxW = max(60, btnX - x - 14 - idW)
        val rawTitle = "§ex${formatNum(item.totalCount)} §f${item.name}"
        graphics.text(font, trimText(rawTitle, titleMaxW), x + 8, y + 6, 0xFFFFFFFF.toInt())

        if (idText.isNotEmpty() && btnX - idW - 4 > x + 80) {
            graphics.text(font, idText, btnX - font.width(idText) - 8, y + 6, 0xFF7D8599.toInt())
        }

        val chestList = item.chests.take(3).joinToString(", ") { "[${it.x}, ${it.y}, ${it.z}: x${formatNum(it.count)}]" }
        val extra = if (item.chests.size > 3) " (+${item.chests.size - 3})" else ""
        val subLine = "${item.chests.size} coffre(s) : $chestList$extra"
        graphics.text(font, trimText(subLine, btnX - x - 14), x + 8, y + 19, 0xFFA2ABC0.toInt())

        if (!hovered || btnHovered) return null
        val lines = ArrayList<String>()
        if (idText.isNotEmpty()) lines.add("§8ID : $idText")
        lines.add("§bRepartition (${item.chests.size} coffres) :")
        item.chests.take(5).forEach { ref ->
            lines.add("  §7[${ref.x}, ${ref.y}, ${ref.z}] -> §ex${formatNum(ref.count)}")
        }
        if (item.chests.size > 5) lines.add("  §8... et ${item.chests.size - 5} autre(s)")
        if (item.sampleLore.isNotEmpty()) {
            lines.add("§7---")
            item.sampleLore.take(4).forEach { lines.add("§7$it") }
        }
        return TooltipData("§ex${formatNum(item.totalCount)} §f${item.name}", lines)
    }

    private fun drawChestHeaderCard(
        graphics: GuiGraphicsExtractor,
        chest: IslandChestEntry,
        grouped: List<GroupedChestItem>,
        expanded: Boolean,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int,
        clipTop: Int,
        clipBottom: Int
    ) {
        val hovered = mouseX in x until (x + w) && mouseY in max(clipTop, y) until min(clipBottom, y + h)
        drawBevelBox(
            graphics, x, y, w, h,
            if (hovered) 0xFF232633.toInt() else 0xFF1D1F28.toInt(),
            if (hovered) 0xFF5A657D.toInt() else 0xFF373B4A.toInt()
        )

        val btnW = 64
        val btnH = 16
        val btnX = x + w - btnW - 6
        val btnY = y + (h - btnH) / 2
        val btnHovered = mouseX in btnX until (btnX + btnW) && mouseY in max(clipTop, btnY) until min(clipBottom, btnY + btnH)
        drawBevelBox(
            graphics, btnX, btnY, btnW, btnH,
            if (btnHovered) 0xFF234D59.toInt() else 0xFF1A3842.toInt(),
            0xFF00C8DF.toInt()
        )
        graphics.centeredText(font, "Surligner", btnX + btnW / 2, btnY + 4, 0xFFCCF8FF.toInt())
        highlightHitboxes.add(HighlightHitbox(listOf(chest.key), btnX, btnY, btnW, btnH))

        val arrow = if (expanded) "▼" else "▶"
        val totalCnt = grouped.sumOf { it.totalCount }
        val textMaxW = max(80, btnX - x - 14)
        val label = "$arrow §b[${chest.x}, ${chest.y}, ${chest.z}] §f${chest.title} §7(${grouped.size} types | ${formatNum(totalCnt)} items)"
        graphics.text(font, trimText(label, textMaxW), x + 8, y + 6, 0xFFE6E8F0.toInt())

        val preview = if (grouped.isEmpty()) {
            "Coffre vide"
        } else {
            grouped.take(3).joinToString(", ") { "${it.name} x${formatNum(it.totalCount)}" } +
                if (grouped.size > 3) " (+${grouped.size - 3})" else ""
        }
        graphics.text(font, trimText(preview, textMaxW), x + 18, y + 19, 0xFF939BAE.toInt())
        chestToggleHitboxes.add(ChestToggleHitbox(chest.key, x, y, btnX - x - 4, h))
    }

    private fun drawGroupedChestRow(
        graphics: GuiGraphicsExtractor,
        item: GroupedChestItem,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int,
        clipTop: Int,
        clipBottom: Int,
        inViewport: Boolean
    ): TooltipData? {
        val hovered = inViewport && mouseX in x until (x + w) && mouseY in max(clipTop, y) until min(clipBottom, y + h)
        graphics.fill(x, y, x + w, y + h, if (hovered) 0xFF252A38.toInt() else 0xFF1E212B.toInt())

        val stackTag = if (item.stackCount > 1) " §8(${item.stackCount} stacks)" else ""
        val idW = if (item.skyblockId.isNotEmpty()) font.width(item.skyblockId) + 12 else 0
        val leftMaxW = max(60, w - 16 - idW)
        val rowText = "§ex${formatNum(item.totalCount)} §f${item.name}$stackTag"
        graphics.text(font, trimText(rowText, leftMaxW), x + 6, y + 3, 0xFFE6E6EC.toInt())

        if (item.skyblockId.isNotEmpty() && w > idW + 90) {
            graphics.text(font, item.skyblockId, x + w - font.width(item.skyblockId) - 6, y + 3, 0xFF7B8296.toInt())
        }

        if (!hovered) return null
        val lines = ArrayList<String>()
        if (item.skyblockId.isNotEmpty()) lines.add("§8ID : ${item.skyblockId}")
        if (item.stackCount > 1) lines.add("§7Regroupe depuis ${item.stackCount} slots dans ce coffre")
        if (item.sampleLore.isNotEmpty()) {
            item.sampleLore.take(5).forEach { lines.add("§7$it") }
        }
        return TooltipData("§ex${formatNum(item.totalCount)} §f${item.name}", lines)
    }

    private fun drawHoverTooltip(graphics: GuiGraphicsExtractor, tip: TooltipData, mouseX: Int, mouseY: Int) {
        val allLines = listOf(tip.title) + tip.lines
        val maxW = allLines.maxOfOrNull { font.width(it) } ?: 80
        val boxW = min(width - 16, maxW + 14)
        val boxH = allLines.size * 11 + 10
        val tx = min(width - boxW - 6, mouseX + 10).coerceAtLeast(6)
        val ty = min(height - boxH - 6, mouseY + 10).coerceAtLeast(6)

        drawBevelBox(graphics, tx, ty, boxW, boxH, 0xF0101218.toInt(), 0xFF55C8E8.toInt())
        var curY = ty + 6
        for (line in allLines) {
            graphics.text(font, trimText(line, boxW - 12), tx + 7, curY, 0xFFFFFFFF.toInt())
            curY += 11
        }
    }

    private fun filteredAndSortedItems(items: List<IslandItemTotal>, query: String): List<IslandItemTotal> {
        val filtered = if (query.isEmpty()) {
            items
        } else {
            items.filter { it.name.lowercase().contains(query) || it.skyblockId.lowercase().contains(query) }
        }
        return when (sortMode) {
            SortMode.QUANTITY_DESC -> filtered.sortedWith(compareByDescending<IslandItemTotal> { it.totalCount }.thenBy { it.name.lowercase() })
            SortMode.NAME_ASC -> filtered.sortedBy { it.name.lowercase() }
            SortMode.SPREAD_DESC -> filtered.sortedWith(compareByDescending<IslandItemTotal> { it.chests.size }.thenByDescending { it.totalCount })
        }
    }

    private fun filteredAndSortedChests(chests: Collection<IslandChestEntry>, query: String): List<IslandChestEntry> {
        val filtered = if (query.isEmpty()) {
            chests.toList()
        } else {
            chests.filter { chest ->
                chest.key.contains(query) ||
                    chest.title.lowercase().contains(query) ||
                    groupedForChest(chest).any { it.name.lowercase().contains(query) || it.skyblockId.lowercase().contains(query) }
            }
        }
        return when (sortMode) {
            SortMode.QUANTITY_DESC -> filtered.sortedByDescending { c -> c.items.sumOf { it.count } }
            SortMode.NAME_ASC -> filtered.sortedWith(compareBy<IslandChestEntry>({ it.x }, { it.y }, { it.z }))
            SortMode.SPREAD_DESC -> filtered.sortedByDescending { c -> groupedForChest(c).size }
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x()
        val my = event.y()
        if (mx !in listX.toDouble()..(listX + listW).toDouble() || my !in listY.toDouble()..(listY + listH).toDouble()) {
            return false
        }

        for (box in highlightHitboxes) {
            if (mx in box.x.toDouble()..(box.x + box.w).toDouble() &&
                my in box.y.toDouble()..(box.y + box.h).toDouble()
            ) {
                tracker.highlightChests(box.keys)
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                minecraft.gui.setScreen(null)
                return true
            }
        }

        for (toggle in chestToggleHitboxes) {
            if (mx in toggle.x.toDouble()..(toggle.x + toggle.w).toDouble() &&
                my in boxTopToBottom(toggle.y, toggle.h)
            ) {
                if (!expandedChests.remove(toggle.key)) {
                    expandedChests.add(toggle.key)
                }
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
        }

        return false
    }

    private fun boxTopToBottom(y: Int, h: Int): ClosedFloatingPointRange<Double> =
        y.toDouble()..(y + h).toDouble()

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (mouseX in listX.toDouble()..(listX + listW).toDouble() &&
            mouseY in listY.toDouble()..(listY + listH).toDouble()
        ) {
            scrollOffset = (scrollOffset - (scrollY * 22).roundToInt()).coerceIn(0, maxScroll)
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.key() == 256 && searchQuery.isNotEmpty() && searchBox?.isFocused == true) {
            searchQuery = ""
            searchBox?.value = ""
            clearSearchBtn?.active = false
            scrollOffset = 0
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}
