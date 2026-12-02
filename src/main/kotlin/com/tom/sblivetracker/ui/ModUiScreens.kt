package com.tom.sblivetracker.ui

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.Util
import java.nio.file.Files
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ModUiMeta(
    val modId: String,
    val title: String,
    val accentColor: Int,
    val repoUrl: String,
    val configTarget: String,
    val tips: List<String>,
    val statusProvider: () -> String,
    val onCheckUpdate: (((String) -> Unit) -> Unit)
)

data class ConfigCategory(
    val id: String,
    val name: String,
    val options: List<ConfigOption>
)

sealed interface ConfigOption {
    val title: String
    val description: String

    data class Toggle(
        override val title: String,
        override val description: String,
        val getter: () -> Boolean,
        val setter: (Boolean) -> Unit
    ) : ConfigOption

    data class FloatSlider(
        override val title: String,
        override val description: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val defaultValue: Float,
        val getter: () -> Float,
        val setter: (Float) -> Unit
    ) : ConfigOption

    data class IntSlider(
        override val title: String,
        override val description: String,
        val min: Int,
        val max: Int,
        val defaultValue: Int,
        val getter: () -> Int,
        val setter: (Int) -> Unit
    ) : ConfigOption

    data class Action(
        override val title: String,
        override val description: String,
        val buttonLabel: () -> String,
        val onPress: () -> Unit
    ) : ConfigOption

    data class Info(
        override val title: String,
        override val description: String,
        val badgeProvider: () -> String
    ) : ConfigOption
}

private fun resolveModVersion(modId: String): String =
    FabricLoader.getInstance().getModContainer(modId).orElse(null)?.metadata?.version?.friendlyString ?: "dev"

// Ecran d'accueil general (style Skyblocker Main Screen)
class ModMainScreen(
    private val parent: Screen?,
    private val meta: ModUiMeta,
    private val openConfigScreen: (Screen) -> Screen
) : Screen(Component.literal("${meta.title} ${resolveModVersion(meta.modId)}")) {

    private var tipIndex = 0
    private var statusMessage: String? = null

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val gridW = 248
        val colW = 122
        val gapX = 4
        val gapY = 24
        val leftX = width / 2 - gridW / 2
        val rightX = leftX + colW + gapX
        val startY = max(62, height / 2 - 86)

        // Bouton principal d'acces a la configuration par categories
        addRenderableWidget(
            Button.builder(Component.literal("Configuration...")) {
                minecraft.gui.setScreen(openConfigScreen(this))
            }.bounds(leftX, startY, gridW, 20).build()
        )

        val rowsY = startY + 26
        addRenderableWidget(
            Button.builder(Component.literal("Ouvrir Config")) {
                val cfgRoot = FabricLoader.getInstance().configDir
                val target = cfgRoot.resolve(meta.configTarget)
                val toOpen = if (Files.isDirectory(target)) target else cfgRoot
                Util.getPlatform().openPath(toOpen)
            }.bounds(leftX, rowsY, colW, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Ouvrir Logs")) {
                Util.getPlatform().openPath(FabricLoader.getInstance().gameDir.resolve("logs"))
            }.bounds(rightX, rowsY, colW, 20).build()
        )

        addRenderableWidget(
            Button.builder(Component.literal("Code Source")) {
                Util.getPlatform().openUri(meta.repoUrl)
            }.bounds(leftX, rowsY + gapY, colW, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Releases")) {
                Util.getPlatform().openUri("${meta.repoUrl}/releases")
            }.bounds(rightX, rowsY + gapY, colW, 20).build()
        )

        addRenderableWidget(
            Button.builder(Component.literal("Signaler un bug")) {
                Util.getPlatform().openUri("${meta.repoUrl}/issues")
            }.bounds(leftX, rowsY + gapY * 2, colW, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Verifier MAJ")) {
                statusMessage = "Verification des mises a jour sur GitHub..."
                meta.onCheckUpdate { msg ->
                    minecraft.execute { statusMessage = msg }
                }
            }.bounds(rightX, rowsY + gapY * 2, colW, 20).build()
        )

        // Barre d'astuces en bas (avec navigation gauche/droite)
        val tipY = height - 62
        addRenderableWidget(
            Button.builder(Component.literal("Astuce <")) {
                statusMessage = null
                if (meta.tips.isNotEmpty()) {
                    tipIndex = (tipIndex - 1 + meta.tips.size) % meta.tips.size
                }
            }.bounds(max(16, width / 2 - 220), tipY, 76, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Astuce >")) {
                statusMessage = null
                if (meta.tips.isNotEmpty()) {
                    tipIndex = (tipIndex + 1) % meta.tips.size
                }
            }.bounds(min(width - 92, width / 2 + 144), tipY, 76, 20).build()
        )

        addRenderableWidget(
            Button.builder(Component.literal("Done")) { onClose() }
                .bounds(width / 2 - 75, height - 28, 150, 20)
                .build()
        )
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        val version = resolveModVersion(meta.modId)
        val headerY = max(20, height / 2 - 122)
        graphics.centeredText(font, Component.literal("§l${meta.title} §7v$version"), width / 2, headerY, meta.accentColor)
        graphics.centeredText(font, Component.literal(meta.statusProvider()), width / 2, headerY + 14, 0xFFCCCCD8.toInt())

        // Bandeau d'astuce ou de statut MAJ entre les deux boutons du bas
        val bottomText = statusMessage?.let { "§aMAJ: §f$it" }
            ?: meta.tips.getOrNull(tipIndex)?.let { "§eAstuce: §f$it" }
            ?: ""
        if (bottomText.isNotEmpty()) {
            val textMaxW = max(140, min(260, width - 210))
            val lines = font.split(Component.literal(bottomText), textMaxW)
            val baseY = height - 60 + if (lines.size <= 1) 5 else 0
            for (i in 0 until min(2, lines.size)) {
                graphics.centeredText(font, lines[i], width / 2, baseY + i * 10, 0xFFFFFFFF.toInt())
            }
        }
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}

// Menu de configuration par categories et cartes (style Skyblocker Config)
class ModConfigScreen(
    private val parent: Screen?,
    private val meta: ModUiMeta,
    private val categories: List<ConfigCategory>,
    private val onSave: () -> Unit,
    initialCategoryId: String? = null
) : Screen(Component.literal("${meta.title} ${resolveModVersion(meta.modId)}")) {

    private data class CardHitbox(
        val option: ConfigOption,
        val ctrlX: Int,
        val ctrlY: Int,
        val ctrlW: Int,
        val ctrlH: Int
    )

    private var selectedCategoryIndex = categories.indexOfFirst { it.id == initialCategoryId }.coerceAtLeast(0)
    private var scrollOffset = 0
    private var maxScroll = 0
    private var searchQuery = ""
    private var searchBox: EditBox? = null
    private var headerStatus: String? = null
    private var headerStatusUntilMs = 0L

    private var draggingSlider: ConfigOption? = null
    private var draggingTrackX = 0
    private var draggingTrackW = 1

    private val cardHitboxes = ArrayList<CardHitbox>()
    private val categoryHitboxes = ArrayList<Pair<Int, Int>>()

    // Geométrie du panneau principal recalculee a chaque init/render
    private val panelW get() = min(width - 28, 560)
    private val panelH get() = min(height - 46, 330)
    private val panelX get() = (width - panelW) / 2
    private val panelY get() = max(10, (height - panelH) / 2 - 12)
    private val headerH = 26
    private val sidebarW = 128
    private val subHeaderH = 26
    private val contentX get() = panelX + sidebarW + 1
    private val contentW get() = panelW - sidebarW - 1
    private val listY get() = panelY + headerH + subHeaderH
    private val listH get() = panelH - headerH - subHeaderH - 6

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        // Boutons rapides en haut a droite du cadre
        addRenderableWidget(
            Button.builder(Component.literal("GitHub")) {
                Util.getPlatform().openUri(meta.repoUrl)
            }.bounds(panelX + panelW - 92, panelY + 5, 48, 16).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("MAJ")) {
                setHeaderStatus("Verification...")
                meta.onCheckUpdate { msg ->
                    minecraft.execute { setHeaderStatus(msg) }
                }
            }.bounds(panelX + panelW - 40, panelY + 5, 34, 16).build()
        )

        // Barre de recherche en haut a droite du contenu
        val boxW = min(140, max(90, contentW - 140))
        val box = EditBox(font, contentX + contentW - boxW - 10, panelY + headerH + 5, boxW, 16, Component.literal("Rechercher"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Rechercher..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            scrollOffset = 0
        }
        searchBox = box
        addRenderableWidget(box)

        // Bouton Fermer en bas sous le cadre
        addRenderableWidget(
            Button.builder(Component.literal("Done")) { onClose() }
                .bounds(width / 2 - 75, panelY + panelH + 6, 150, 20)
                .build()
        )
    }

    private fun setHeaderStatus(msg: String) {
        headerStatus = msg
        headerStatusUntilMs = System.currentTimeMillis() + 5000L
    }

    private fun activeOptions(): List<ConfigOption> {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) {
            return categories.getOrNull(selectedCategoryIndex)?.options ?: emptyList()
        }
        return categories.flatMap { it.options }.filter {
            it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        // Fond sombre principal + bordure fine
        graphics.fill(px, py, px + pw, py + ph, 0xEA121216.toInt())
        graphics.outline(px, py, pw, ph, 0xFF4A4A56.toInt())

        // Barre de titre
        val version = resolveModVersion(meta.modId)
        graphics.centeredText(font, "${meta.title} $version", px + pw / 2, py + 9, 0xFFE6E6F2.toInt())
        if (headerStatus != null && System.currentTimeMillis() < headerStatusUntilMs) {
            graphics.text(font, headerStatus!!, px + 8, py + 9, 0xFF66EE88.toInt())
        }
        graphics.fill(px + 1, py + headerH, px + pw - 1, py + headerH + 1, 0xFF3A3A46.toInt())

        // Barre laterale Categories
        val sbTop = py + headerH + 1
        graphics.fill(px + 1, sbTop, px + sidebarW, py + ph - 1, 0xFF15151B.toInt())
        graphics.fill(px + sidebarW, sbTop, px + sidebarW + 1, py + ph - 1, 0xFF3A3A46.toInt())
        graphics.centeredText(font, "Categories", px + sidebarW / 2, sbTop + 7, 0xFFB066FF.toInt())
        graphics.fill(px + 10, sbTop + 20, px + sidebarW - 10, sbTop + 21, 0xFF343440.toInt())

        categoryHitboxes.clear()
        var catY = sbTop + 26
        for ((idx, cat) in categories.withIndex()) {
            val rowH = 19
            val selected = idx == selectedCategoryIndex && searchQuery.isBlank()
            val hovered = mouseX in (px + 4) until (px + sidebarW - 4) && mouseY in catY until (catY + rowH)
            if (selected) {
                graphics.fill(px + 4, catY, px + sidebarW - 4, catY + rowH, 0xFF222634.toInt())
                graphics.fill(px + 4, catY, px + 6, catY + rowH, 0xFF55FFFF.toInt())
            } else if (hovered) {
                graphics.fill(px + 4, catY, px + sidebarW - 4, catY + rowH, 0xFF1C1D26.toInt())
            }
            val color = when {
                selected -> 0xFF55FFFF.toInt()
                hovered -> 0xFFFFFFFF.toInt()
                else -> 0xFFCCCCD6.toInt()
            }
            graphics.centeredText(font, cat.name, px + sidebarW / 2, catY + 5, color)
            categoryHitboxes.add(catY to (catY + rowH))
            catY += rowH + 2
        }

        // Sous-titre de la zone droite (categorie active ou recherche)
        val sectionTitle = if (searchQuery.isBlank()) {
            categories.getOrNull(selectedCategoryIndex)?.name ?: ""
        } else {
            "Resultats (${activeOptions().size})"
        }
        graphics.text(font, sectionTitle, contentX + 10, py + headerH + 9, 0xFFDDDDED.toInt())

        // Widgets standard (boutons haut-droite, barre de recherche, bouton Done)
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        // Zone scrollable des cartes d'options
        val vx = contentX + 4
        val vy = listY
        val vw = contentW - 8
        val vh = listH
        val cardW = vw - 14
        val cardX = vx + 4

        val options = activeOptions()
        cardHitboxes.clear()
        graphics.enableScissor(vx, vy, vx + vw, vy + vh)

        var totalH = 0
        var curY = vy - scrollOffset

        for (opt in options) {
            val descW = max(120, cardW - 134)
            val descLines = font.split(Component.literal(opt.description), descW)
            val cardH = max(48, 22 + descLines.size * 10 + 8)

            if (curY + cardH >= vy && curY <= vy + vh) {
                val cardHovered = mouseX in cardX until (cardX + cardW) &&
                    mouseY in max(vy, curY) until min(vy + vh, curY + cardH)
                val borderColor = if (cardHovered) 0xFF586580.toInt() else 0xFF33333E.toInt()

                graphics.fill(cardX, curY, cardX + cardW, curY + cardH, 0xFF1A1A22.toInt())
                graphics.outline(cardX, curY, cardW, cardH, borderColor)

                // Titre centre en haut de la carte
                graphics.centeredText(font, opt.title, cardX + cardW / 2, curY + 6, 0xFFFFFFFF.toInt())

                // Controle interactif a gauche
                val ctrlAreaX = cardX + 8
                val ctrlAreaW = 108
                val bodyTop = curY + 20
                val bodyH = cardH - 24
                val ctrlY = bodyTop + (bodyH - 16) / 2

                renderOptionControl(graphics, opt, ctrlAreaX, ctrlY, ctrlAreaW, 16, mouseX, mouseY)
                cardHitboxes.add(CardHitbox(opt, ctrlAreaX, ctrlY, ctrlAreaW, 16))

                // Description enveloppee a droite
                val descX = cardX + 124
                val textStartY = bodyTop + max(0, (bodyH - descLines.size * 10) / 2)
                for ((lineIdx, line) in descLines.withIndex()) {
                    graphics.text(font, line, descX, textStartY + lineIdx * 10, 0xFFBBBBCA.toInt())
                }
            }

            curY += cardH + 6
            totalH += cardH + 6
        }

        if (options.isEmpty()) {
            graphics.centeredText(font, "Aucune option trouvee.", vx + vw / 2, vy + vh / 2 - 4, 0xFF888899.toInt())
        }

        graphics.disableScissor()

        // Calcul et rendu de la barre de defilement
        maxScroll = max(0, totalH - 6 - vh)
        if (scrollOffset > maxScroll) scrollOffset = maxScroll
        if (maxScroll > 0) {
            val barX = vx + vw - 5
            graphics.fill(barX, vy + 2, barX + 3, vy + vh - 2, 0xFF262630.toInt())
            val thumbH = max(20, (vh.toFloat() * vh / max(1, totalH)).roundToInt())
            val thumbY = vy + 2 + ((vh - 4 - thumbH) * (scrollOffset.toFloat() / maxScroll)).roundToInt()
            graphics.fill(barX, thumbY, barX + 3, thumbY + thumbH, 0xFF6A7088.toInt())
        }
    }

    private fun renderOptionControl(
        graphics: GuiGraphicsExtractor,
        opt: ConfigOption,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int
    ) {
        when (opt) {
            is ConfigOption.Toggle -> {
                val active = opt.getter()
                val pillW = 54
                val pillH = 14
                val pillX = x + (w - pillW) / 2
                val pillY = y + (h - pillH) / 2
                graphics.fill(pillX, pillY, pillX + pillW, pillY + pillH, 0xFF23232C.toInt())
                graphics.outline(pillX, pillY, pillW, pillH, 0xFF4A4A58.toInt())
                if (active) {
                    graphics.fill(pillX + 2, pillY + 2, pillX + pillW - 12, pillY + pillH - 2, 0xFF39C94A.toInt())
                    graphics.fill(pillX + pillW - 12, pillY + 1, pillX + pillW - 2, pillY + pillH - 1, 0xFFEAEAF2.toInt())
                } else {
                    graphics.fill(pillX + 2, pillY + 1, pillX + 12, pillY + pillH - 1, 0xFF888896.toInt())
                }
            }

            is ConfigOption.FloatSlider -> {
                val ratio = ((opt.getter() - opt.min) / (opt.max - opt.min)).coerceIn(0f, 1f)
                val formatted = if (opt.step >= 1f) opt.getter().roundToInt().toString()
                else String.format(java.util.Locale.US, "%.2f", opt.getter())
                renderSliderBar(graphics, x, y, w, h, ratio, formatted)
            }

            is ConfigOption.IntSlider -> {
                val ratio = ((opt.getter() - opt.min).toFloat() / max(1, opt.max - opt.min)).coerceIn(0f, 1f)
                renderSliderBar(graphics, x, y, w, h, ratio, opt.getter().toString())
            }

            is ConfigOption.Action -> {
                val hovered = mouseX in x until (x + w) && mouseY in y until (y + h)
                graphics.fill(x + 4, y, x + w - 4, y + h, if (hovered) 0xFF343848.toInt() else 0xFF262632.toInt())
                graphics.outline(x + 4, y, w - 8, h, if (hovered) 0xFF7080A0.toInt() else 0xFF4C4C5C.toInt())
                graphics.centeredText(font, opt.buttonLabel(), x + w / 2, y + 4, 0xFFFFFFFF.toInt())
            }

            is ConfigOption.Info -> {
                graphics.fill(x + 4, y, x + w - 4, y + h, 0xFF20222C.toInt())
                graphics.outline(x + 4, y, w - 8, h, 0xFF3A3E4E.toInt())
                graphics.centeredText(font, opt.badgeProvider(), x + w / 2, y + 4, 0xFF66EE99.toInt())
            }
        }
    }

    private fun renderSliderBar(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        ratio: Float,
        label: String
    ) {
        graphics.fill(x, y, x + w, y + h, 0xFF22222C.toInt())
        graphics.outline(x, y, w, h, 0xFF4C4C5C.toInt())
        val fillW = ((w - 4) * ratio).roundToInt().coerceIn(0, w - 4)
        if (fillW > 0) {
            graphics.fill(x + 2, y + 2, x + 2 + fillW, y + h - 2, 0xFF3498DB.toInt())
        }
        val thumbX = (x + 2 + fillW).coerceIn(x + 2, x + w - 4)
        graphics.fill(thumbX, y + 1, thumbX + 2, y + h - 1, 0xFFFFFFFF.toInt())
        graphics.centeredText(font, label, x + w / 2, y + 4, 0xFFFFFFFF.toInt())
    }

    private fun updateSliderFromMouse(opt: ConfigOption, trackX: Int, trackW: Int, mouseX: Double) {
        val ratio = ((mouseX - trackX) / max(1, trackW)).toFloat().coerceIn(0f, 1f)
        when (opt) {
            is ConfigOption.FloatSlider -> {
                val raw = opt.min + ratio * (opt.max - opt.min)
                val snapped = ((raw / opt.step).roundToInt() * opt.step).coerceIn(opt.min, opt.max)
                opt.setter(snapped)
                onSave()
            }

            is ConfigOption.IntSlider -> {
                val snapped = (opt.min + ratio * (opt.max - opt.min)).roundToInt().coerceIn(opt.min, opt.max)
                opt.setter(snapped)
                onSave()
            }

            else -> Unit
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) {
            return true
        }

        val mx = event.x()
        val my = event.y()

        // Clic hors barre de recherche -> retire le focus de saisie
        searchBox?.let { box ->
            if (mx < box.x || mx > box.x + box.width || my < box.y || my > box.y + box.height) {
                box.isFocused = false
            }
        }

        // Clic sur une categorie de la barre laterale
        if (mx >= panelX + 4 && mx <= panelX + sidebarW - 4) {
            for ((idx, bounds) in categoryHitboxes.withIndex()) {
                if (my >= bounds.first && my < bounds.second) {
                    selectedCategoryIndex = idx
                    searchQuery = ""
                    searchBox?.value = ""
                    scrollOffset = 0
                    AbstractWidget.playButtonClickSound(minecraft.soundManager)
                    return true
                }
            }
        }

        // Clic dans la zone scrollable des cartes
        if (mx in (contentX + 4).toDouble()..(contentX + contentW - 4).toDouble() &&
            my in listY.toDouble()..(listY + listH).toDouble()
        ) {
            for (hit in cardHitboxes) {
                if (mx >= hit.ctrlX && mx < hit.ctrlX + hit.ctrlW && my >= hit.ctrlY && my < hit.ctrlY + hit.ctrlH) {
                    when (val opt = hit.option) {
                        is ConfigOption.Toggle -> {
                            opt.setter(!opt.getter())
                            onSave()
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.Action -> {
                            opt.onPress()
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.FloatSlider -> {
                            if (event.button() == 1) {
                                opt.setter(opt.defaultValue)
                                onSave()
                            } else {
                                draggingSlider = opt
                                draggingTrackX = hit.ctrlX + 2
                                draggingTrackW = hit.ctrlW - 4
                                updateSliderFromMouse(opt, draggingTrackX, draggingTrackW, mx)
                            }
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.IntSlider -> {
                            if (event.button() == 1) {
                                opt.setter(opt.defaultValue)
                                onSave()
                            } else {
                                draggingSlider = opt
                                draggingTrackX = hit.ctrlX + 2
                                draggingTrackW = hit.ctrlW - 4
                                updateSliderFromMouse(opt, draggingTrackX, draggingTrackW, mx)
                            }
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.Info -> Unit
                    }
                }
            }
        }

        return false
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        draggingSlider?.let { slider ->
            updateSliderFromMouse(slider, draggingTrackX, draggingTrackW, event.x())
            return true
        }
        return super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (draggingSlider != null) {
            draggingSlider = null
            onSave()
            return true
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (mouseX in contentX.toDouble()..(contentX + contentW).toDouble() &&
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
            searchBox?.isFocused = false
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        onSave()
        minecraft.gui.setScreen(parent)
    }
}
