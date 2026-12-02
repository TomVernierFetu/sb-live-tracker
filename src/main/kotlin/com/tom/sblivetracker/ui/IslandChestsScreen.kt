package com.tom.sblivetracker.ui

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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Interface en jeu pour parcourir, filtrer et localiser tous les items des coffres de l'ile
class IslandChestsScreen(
    private val parent: Screen?,
    private val tracker: IslandChestTracker
) : Screen(Component.literal("Coffres de l'ile (/is)")) {

    private enum class ViewMode { BY_ITEM, BY_CHEST }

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

    private var mode = ViewMode.BY_ITEM
    private var searchQuery = ""
    private var scrollOffset = 0
    private var maxScroll = 0

    private var searchBox: EditBox? = null
    private var itemTabBtn: Button? = null
    private var chestTabBtn: Button? = null
    private var scanToggleBtn: Button? = null

    private val expandedChests = HashSet<String>()
    private val highlightHitboxes = ArrayList<HighlightHitbox>()
    private val chestToggleHitboxes = ArrayList<ChestToggleHitbox>()

    private val panelW get() = min(width - 40, 520).coerceAtLeast(min(width - 16, 360))
    private val panelH get() = min(height - 52, 340)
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
            refreshTabLabels()
        }.bounds(px + pad, py + 22, 84, 16).build()
        addRenderableWidget(itemTabBtn!!)

        chestTabBtn = Button.builder(tabLabel(ViewMode.BY_CHEST)) {
            mode = ViewMode.BY_CHEST
            scrollOffset = 0
            refreshTabLabels()
        }.bounds(px + pad + 88, py + 22, 92, 16).build()
        addRenderableWidget(chestTabBtn!!)

        val boxX = px + pad + 186
        val boxW = max(90, pw - pad * 2 - 186)
        val box = EditBox(font, boxX, py + 22, boxW, 16, Component.literal("Rechercher"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Rechercher un item ou [x, y, z]..."))
        box.value = searchQuery
        box.isFocused = true
        box.setResponder { value ->
            searchQuery = value
            scrollOffset = 0
        }
        searchBox = box
        addRenderableWidget(box)
        setInitialFocus(box)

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

    private fun refreshTabLabels() {
        itemTabBtn?.message = tabLabel(ViewMode.BY_ITEM)
        chestTabBtn?.message = tabLabel(ViewMode.BY_CHEST)
    }

    private fun scanButtonText(): String =
        if (tracker.scanModeEnabled) "Scan 3D : §aACTIF" else "Scan 3D : §cINACTIF"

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

        val statsText = "${summary.chestCount} coffres | ${summary.totalItems} items | ${summary.uniqueItemTypes} types"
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

        val innerX = vx + 4
        val innerY = vy + 4
        val innerW = vw - 14
        val innerH = vh - 8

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
            val items = filteredItems(summary.totalsByItem, q)
            if (items.isEmpty()) {
                graphics.centeredText(font, "Aucun item ne correspond a \"$searchQuery\".", vx + vw / 2, vy + vh / 2 - 4, 0xFFA4AAB8.toInt())
            } else {
                for (item in items) {
                    val cardH = 34
                    if (curY + cardH >= vy && curY <= vy + vh) {
                        drawItemCard(graphics, item, innerX, curY, innerW, cardH, mouseX, mouseY, vy, vy + vh)
                    }
                    curY += cardH + 4
                    totalH += cardH + 4
                }
            }
        } else {
            val chests = filteredChests(summary.chests.values, q)
            if (chests.isEmpty()) {
                graphics.centeredText(font, "Aucun coffre ne correspond a \"$searchQuery\".", vx + vw / 2, vy + vh / 2 - 4, 0xFFA4AAB8.toInt())
            } else {
                for (chest in chests) {
                    val matchingItems = if (q.isEmpty()) chest.items else chest.items.filter {
                        it.name.lowercase().contains(q) || it.skyblockId.lowercase().contains(q)
                    }
                    val autoExpand = q.isNotEmpty() && matchingItems.isNotEmpty()
                    val expanded = expandedChests.contains(chest.key) || autoExpand
                    val headerCardH = 26
                    if (curY + headerCardH >= vy && curY <= vy + vh) {
                        drawChestHeaderCard(graphics, chest, expanded, innerX, curY, innerW, headerCardH, mouseX, mouseY, vy, vy + vh)
                    }
                    curY += headerCardH + 3
                    totalH += headerCardH + 3

                    if (expanded) {
                        val shown = if (matchingItems.isEmpty()) chest.items else matchingItems
                        for (it in shown) {
                            val rowH = 14
                            if (curY + rowH >= vy && curY <= vy + vh) {
                                graphics.fill(innerX + 8, curY, innerX + innerW - 4, curY + rowH, 0xFF1E212B.toInt())
                                val rowText = "§ex${it.count} §f${it.name}"
                                graphics.text(font, rowText, innerX + 14, curY + 3, 0xFFE6E6EC.toInt())
                                if (it.skyblockId.isNotEmpty()) {
                                    val idW = font.width(it.skyblockId)
                                    graphics.text(font, it.skyblockId, innerX + innerW - idW - 10, curY + 3, 0xFF7B8296.toInt())
                                }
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
        clipBottom: Int
    ) {
        val hovered = mouseX in x until (x + w) && mouseY in max(clipTop, y) until min(clipBottom, y + h)
        drawBevelBox(
            graphics, x, y, w, h,
            if (hovered) 0xFF222530.toInt() else 0xFF1C1E26.toInt(),
            if (hovered) 0xFF556078.toInt() else 0xFF333644.toInt()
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
        highlightHitboxes.add(HighlightHitbox(item.chests.map { it.key }, btnX, btnY, btnW, btnH))

        val titleLine = "§ex${item.totalCount} §f${item.name}"
        graphics.text(font, titleLine, x + 8, y + 6, 0xFFFFFFFF.toInt())

        if (item.skyblockId.isNotEmpty()) {
            val idW = font.width(item.skyblockId)
            val idX = btnX - idW - 8
            if (idX > x + font.width(titleLine) + 14) {
                graphics.text(font, item.skyblockId, idX, y + 6, 0xFF7D8599.toInt())
            }
        }

        val chestList = item.chests.take(3).joinToString(", ") { "[${it.x}, ${it.y}, ${it.z} x${it.count}]" }
        val extra = if (item.chests.size > 3) " (+${item.chests.size - 3})" else ""
        val subLine = "${item.chests.size} coffre(s) : $chestList$extra"
        graphics.text(font, subLine, x + 8, y + 19, 0xFFA2ABC0.toInt())
    }

    private fun drawChestHeaderCard(
        graphics: GuiGraphicsExtractor,
        chest: IslandChestEntry,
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
        val totalCnt = chest.items.sumOf { it.count }
        val label = "$arrow §b[${chest.x}, ${chest.y}, ${chest.z}] §f${chest.title} §7(${chest.items.size} stacks | $totalCnt items)"
        graphics.text(font, label, x + 8, y + 9, 0xFFE6E8F0.toInt())
        chestToggleHitboxes.add(ChestToggleHitbox(chest.key, x, y, btnX - x - 4, h))
    }

    private fun filteredItems(items: List<IslandItemTotal>, query: String): List<IslandItemTotal> {
        if (query.isEmpty()) return items
        return items.filter { it.name.lowercase().contains(query) || it.skyblockId.lowercase().contains(query) }
    }

    private fun filteredChests(chests: Collection<IslandChestEntry>, query: String): List<IslandChestEntry> {
        val sorted = chests.sortedByDescending { c -> c.items.sumOf { it.count } }
        if (query.isEmpty()) return sorted
        return sorted.filter { chest ->
            chest.key.contains(query) ||
                chest.title.lowercase().contains(query) ||
                chest.items.any { it.name.lowercase().contains(query) || it.skyblockId.lowercase().contains(query) }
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
                my in toggle.y.toDouble()..(toggle.y + toggle.h).toDouble()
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
            scrollOffset = 0
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}
