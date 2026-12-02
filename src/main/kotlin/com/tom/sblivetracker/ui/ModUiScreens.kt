package com.tom.sblivetracker.ui

import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineTextWidget
import net.minecraft.client.gui.layouts.GridLayout
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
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

// Ecran principal organise exactement comme SkyblockerScreen (HeaderAndFooterLayout + GridLayout)
class ModMainScreen(
    private val parent: Screen?,
    private val meta: ModUiMeta,
    private val openConfigScreen: (Screen) -> Screen
) : Screen(Component.literal("${meta.title} ${resolveModVersion(meta.modId)}")) {

    private companion object {
        const val SPACING = 8
        const val BUTTON_WIDTH = 210
        const val HALF_BUTTON_WIDTH = 101
    }

    private var layout: HeaderAndFooterLayout? = null
    private var tipWidget: MultiLineTextWidget? = null
    private var tipIndex = 0
    private var statusMessage: String? = null

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val headerH = if (height < 320) 48 else 64
        val footerH = if (height < 320) 64 else 100
        val rootLayout = HeaderAndFooterLayout(this, headerH, footerH)
        layout = rootLayout

        // En-tete : titre + version comme Skyblocker
        rootLayout.addTitleHeader(title, font)

        // Corps : grille centree 2 colonnes (Configuration 210px, liens 101px x2, Done 210px)
        val grid = GridLayout().spacing(SPACING)
        if (height < 360) {
            grid.rowSpacing(4)
        }
        grid.defaultCellSetting().alignHorizontallyCenter()
        val rowHelper = grid.createRowHelper(2)

        rowHelper.addChild(
            Button.builder(Component.literal("Configuration...")) {
                minecraft.gui.setScreen(openConfigScreen(this))
            }.width(BUTTON_WIDTH).build(),
            2
        )

        rowHelper.addChild(
            Button.builder(Component.literal("Ouvrir Config")) {
                val cfgRoot = FabricLoader.getInstance().configDir
                val target = cfgRoot.resolve(meta.configTarget)
                val toOpen = if (Files.isDirectory(target)) target else cfgRoot
                Util.getPlatform().openPath(toOpen)
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rowHelper.addChild(
            Button.builder(Component.literal("Ouvrir Logs")) {
                Util.getPlatform().openPath(FabricLoader.getInstance().gameDir.resolve("logs"))
            }.width(HALF_BUTTON_WIDTH).build()
        )

        rowHelper.addChild(
            Button.builder(Component.literal("Code Source")) {
                Util.getPlatform().openUri(meta.repoUrl)
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rowHelper.addChild(
            Button.builder(Component.literal("Releases")) {
                Util.getPlatform().openUri("${meta.repoUrl}/releases")
            }.width(HALF_BUTTON_WIDTH).build()
        )

        rowHelper.addChild(
            Button.builder(Component.literal("Signaler un bug")) {
                Util.getPlatform().openUri("${meta.repoUrl}/issues")
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rowHelper.addChild(
            Button.builder(Component.literal("Verifier MAJ")) {
                statusMessage = "Verification des mises a jour..."
                refreshTipText()
                meta.onCheckUpdate { msg ->
                    minecraft.execute {
                        statusMessage = msg
                        refreshTipText()
                    }
                }
            }.width(HALF_BUTTON_WIDTH).build()
        )

        rowHelper.addChild(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .width(BUTTON_WIDTH)
                .build(),
            2
        )
        rootLayout.addToContents(grid)

        // Pied de page : astuce multi-lignes + boutons Precedent / Suivant
        val footerGrid = GridLayout().columnSpacing(SPACING).rowSpacing(4)
        footerGrid.defaultCellSetting().alignHorizontallyCenter()
        val footerHelper = footerGrid.createRowHelper(2)

        val tipText = MultiLineTextWidget(currentFooterComponent(), font)
            .setCentered(true)
            .setMaxWidth((width * 0.8).toInt())
        tipWidget = tipText
        footerHelper.addChild(tipText, 2)

        footerHelper.addChild(
            Button.builder(Component.literal("Astuce prec.")) {
                statusMessage = null
                if (meta.tips.isNotEmpty()) {
                    tipIndex = (tipIndex - 1 + meta.tips.size) % meta.tips.size
                }
                refreshTipText()
            }.width(HALF_BUTTON_WIDTH).build()
        )
        footerHelper.addChild(
            Button.builder(Component.literal("Astuce suiv.")) {
                statusMessage = null
                if (meta.tips.isNotEmpty()) {
                    tipIndex = (tipIndex + 1) % meta.tips.size
                }
                refreshTipText()
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rootLayout.addToFooter(footerGrid)

        rootLayout.arrangeElements()
        rootLayout.visitWidgets { addRenderableWidget(it) }
    }

    override fun repositionElements() {
        tipWidget?.setMaxWidth((width * 0.8).toInt())
        layout?.arrangeElements()
    }

    private fun currentFooterComponent(): Component {
        val text = statusMessage?.let { "§aMAJ : §f$it" }
            ?: meta.tips.getOrNull(tipIndex)?.let { "§eTip : §f$it" }
            ?: ""
        return Component.literal(text)
    }

    private fun refreshTipText() {
        tipWidget?.setMessage(currentFooterComponent())
        layout?.arrangeElements()
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}

// Ecran de configuration style Skyblocker / MoulConfig (cadre sombre, barre Categories, recherche, cartes)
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
    private var searchOpen = false
    private var searchQuery = ""
    private var searchBox: EditBox? = null
    private var searchToggleBtn: Button? = null
    private var headerStatus: String? = null
    private var headerStatusUntilMs = 0L

    private var draggingSlider: ConfigOption? = null
    private var draggingTrackX = 0
    private var draggingTrackW = 1

    private val cardHitboxes = ArrayList<CardHitbox>()
    private val categoryHitboxes = ArrayList<Pair<Int, Int>>()

    // Proportions MoulConfig / Skyblocker (fenetre centree laissant voir le jeu floute autour)
    private val panelW get() = min(width - 60, 500).coerceAtLeast(min(width - 20, 360))
    private val panelH get() = min(height - 46, 330)
    private val panelX get() = (width - panelW) / 2
    private val panelY get() = max(10, (height - panelH) / 2 - 8)
    private val headerH = 24
    private val pad = 6
    private val sidebarW = 128
    private val sidebarX get() = panelX + pad
    private val sidebarY get() = panelY + headerH + pad
    private val sidebarH get() = panelH - headerH - pad * 2
    private val contentX get() = sidebarX + sidebarW + pad
    private val contentW get() = panelW - sidebarW - pad * 3
    private val contentTop get() = panelY + headerH + pad
    private val subBarH = 22
    private val listY get() = contentTop + subBarH
    private val listH get() = panelH - headerH - pad * 2 - subBarH

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        // Liens rapides dans la barre du haut a droite
        addRenderableWidget(
            Button.builder(Component.literal("GitHub")) {
                Util.getPlatform().openUri(meta.repoUrl)
            }.bounds(panelX + panelW - 86, panelY + 4, 46, 16).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("MAJ")) {
                setHeaderStatus("Verification...")
                meta.onCheckUpdate { msg ->
                    minecraft.execute { setHeaderStatus(msg) }
                }
            }.bounds(panelX + panelW - 36, panelY + 4, 30, 16).build()
        )

        // Bouton recherche discret dans le coin haut-droit de la zone contenu
        val btnY = contentTop + 2
        searchToggleBtn = addRenderableWidget(
            Button.builder(Component.literal("Rech.")) {
                searchOpen = !searchOpen
                if (!searchOpen) {
                    searchQuery = ""
                    searchBox?.value = ""
                    searchBox?.isFocused = false
                }
                updateSearchVisibility()
                scrollOffset = 0
            }.bounds(contentX + contentW - 38, btnY, 36, 16).build()
        )

        val boxW = min(145, max(85, contentW - 50))
        val box = EditBox(font, contentX + contentW - 42 - boxW, btnY, boxW, 16, Component.literal("Rechercher"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Rechercher..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            scrollOffset = 0
        }
        searchBox = box
        addRenderableWidget(box)
        updateSearchVisibility()

        // Bouton Done sous le cadre
        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 - 75, panelY + panelH + 6, 150, 20)
                .build()
        )
    }

    private fun updateSearchVisibility() {
        searchBox?.visible = searchOpen
        searchBox?.active = searchOpen
        if (searchOpen) {
            searchBox?.isFocused = true
        }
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

    // Dessine une boite sombre avec double bordure style MoulConfig
    private fun drawBevelBox(graphics: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, bg: Int, border: Int) {
        graphics.fill(x, y, x + w, y + h, bg)
        graphics.outline(x, y, w, h, border)
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        // Cadre principal MoulConfig
        drawBevelBox(graphics, px, py, pw, ph, 0xE6141418.toInt(), 0xFF42424C.toInt())

        // Barre de titre en haut
        drawBevelBox(graphics, px + pad, py + 3, pw - pad * 2, headerH - 4, 0xFF1D1D23.toInt(), 0xFF363640.toInt())
        graphics.centeredText(font, title, px + pw / 2, py + 8, 0xFFE0E0E0.toInt())
        if (headerStatus != null && System.currentTimeMillis() < headerStatusUntilMs) {
            graphics.text(font, headerStatus!!, px + 10, py + 8, 0xFF66EE88.toInt())
        }

        // Panneau gauche : Categories (titre violet + selection cyan)
        drawBevelBox(graphics, sidebarX, sidebarY, sidebarW, sidebarH, 0xFF19191F.toInt(), 0xFF34343E.toInt())
        graphics.centeredText(font, "Categories", sidebarX + sidebarW / 2, sidebarY + 8, 0xFFAA55FF.toInt())

        categoryHitboxes.clear()
        var catY = sidebarY + 26
        for ((idx, cat) in categories.withIndex()) {
            val rowH = 16
            val selected = idx == selectedCategoryIndex && searchQuery.isBlank()
            val hovered = mouseX in (sidebarX + 4) until (sidebarX + sidebarW - 4) && mouseY in catY until (catY + rowH)
            if (selected) {
                graphics.fill(sidebarX + 4, catY, sidebarX + sidebarW - 4, catY + rowH, 0xFF232836.toInt())
            } else if (hovered) {
                graphics.fill(sidebarX + 4, catY, sidebarX + sidebarW - 4, catY + rowH, 0xFF202029.toInt())
            }
            val color = when {
                selected -> 0xFF55FFFF.toInt()
                hovered -> 0xFFFFFFFF.toInt()
                else -> 0xFFD0D0D8.toInt()
            }
            graphics.centeredText(font, cat.name, sidebarX + sidebarW / 2, catY + 4, color)
            categoryHitboxes.add(catY to (catY + rowH))
            catY += rowH + 2
        }

        // Panneau droit : fond global des options + entete de recherche
        drawBevelBox(graphics, contentX, contentTop, contentW, sidebarH, 0xFF19191F.toInt(), 0xFF34343E.toInt())
        val sectionLabel = if (searchQuery.isBlank()) {
            categories.getOrNull(selectedCategoryIndex)?.name ?: ""
        } else {
            "Resultats (${activeOptions().size})"
        }
        graphics.text(font, sectionLabel, contentX + 8, contentTop + 6, 0xFFE0E0E0.toInt())

        // Widgets standards (GitHub, MAJ, Rech., searchBox, Done)
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        // Liste scrollable des cartes d'options
        val vx = contentX + 5
        val vy = listY
        val vw = contentW - 10
        val vh = listH - 5
        val cardW = vw - 10
        val cardX = vx + 2

        val options = activeOptions()
        cardHitboxes.clear()
        graphics.enableScissor(vx, vy, vx + vw, vy + vh)

        var totalH = 0
        var curY = vy - scrollOffset

        for (opt in options) {
            val ctrlColW = (cardW * 0.33f).roundToInt().coerceIn(84, 116)
            val descX = cardX + ctrlColW + 8
            val descW = max(100, cardW - ctrlColW - 16)
            val descLines = font.split(Component.literal(opt.description), descW)
            val cardH = max(50, 22 + descLines.size * 10 + 8)

            if (curY + cardH >= vy && curY <= vy + vh) {
                val cardHovered = mouseX in cardX until (cardX + cardW) &&
                    mouseY in max(vy, curY) until min(vy + vh, curY + cardH)
                val borderColor = if (cardHovered) 0xFF555E70.toInt() else 0xFF32323C.toInt()
                drawBevelBox(graphics, cardX, curY, cardW, cardH, 0xFF1E1E25.toInt(), borderColor)

                // Titre de l'option centre en haut de la carte
                graphics.centeredText(font, opt.title, cardX + cardW / 2, curY + 6, 0xFFE0E0E0.toInt())

                // Controle centre dans la colonne de gauche (~1/3)
                val ctrlAreaX = cardX + 6
                val ctrlAreaW = ctrlColW - 4
                val bodyTop = curY + 20
                val bodyH = cardH - 24
                val ctrlY = bodyTop + (bodyH - 16) / 2

                renderOptionControl(graphics, opt, ctrlAreaX, ctrlY, ctrlAreaW, 16, mouseX, mouseY)
                cardHitboxes.add(CardHitbox(opt, ctrlAreaX, ctrlY, ctrlAreaW, 16))

                // Description a droite
                val textStartY = bodyTop + max(0, (bodyH - descLines.size * 10) / 2)
                for ((lineIdx, line) in descLines.withIndex()) {
                    graphics.text(font, line, descX, textStartY + lineIdx * 10, 0xFFC0C0C0.toInt())
                }
            }

            curY += cardH + 6
            totalH += cardH + 6
        }

        if (options.isEmpty()) {
            graphics.centeredText(font, "Aucune option trouvee.", vx + vw / 2, vy + vh / 2 - 4, 0xFF888899.toInt())
        }

        graphics.disableScissor()

        // Barre de defilement
        maxScroll = max(0, totalH - 6 - vh)
        if (scrollOffset > maxScroll) scrollOffset = maxScroll
        if (maxScroll > 0) {
            val barX = vx + vw - 4
            graphics.fill(barX, vy + 2, barX + 3, vy + vh - 2, 0xFF25252E.toInt())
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
            // Interrupteur a encoches style MoulConfig / Skyblocker
            is ConfigOption.Toggle -> {
                val active = opt.getter()
                val swW = 54
                val swH = 14
                val swX = x + (w - swW) / 2
                val swY = y + (h - swH) / 2
                graphics.fill(swX, swY, swX + swW, swY + swH, 0xFF26262E.toInt())
                graphics.outline(swX, swY, swW, swH, 0xFF454550.toInt())

                // Encoches verticales discretes sur le rail
                for (step in 1..3) {
                    val nx = swX + (swW * step) / 4
                    graphics.fill(nx, swY + 3, nx + 1, swY + swH - 3, 0xFF3A3A44.toInt())
                }

                if (active) {
                    graphics.fill(swX + 2, swY + 2, swX + swW - 9, swY + swH - 2, 0xFF2FB842.toInt())
                    graphics.fill(swX + swW - 10, swY + 1, swX + swW - 2, swY + swH - 1, 0xFFEAEAF2.toInt())
                } else {
                    graphics.fill(swX + 2, swY + 1, swX + 10, swY + swH - 1, 0xFF8A8A96.toInt())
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
                val btnW = min(76, w - 4)
                val btnX = x + (w - btnW) / 2
                val hovered = mouseX in btnX until (btnX + btnW) && mouseY in y until (y + h)
                val bg = if (hovered) 0xFF464A58.toInt() else 0xFF32343E.toInt()
                val border = if (hovered) 0xFF9AA4B8.toInt() else 0xFF606472.toInt()
                graphics.fill(btnX, y, btnX + btnW, y + h, bg)
                graphics.outline(btnX, y, btnW, h, border)
                graphics.centeredText(font, opt.buttonLabel(), btnX + btnW / 2, y + 4, 0xFFFFFFFF.toInt())
            }

            is ConfigOption.Info -> {
                val btnW = min(92, w - 4)
                val btnX = x + (w - btnW) / 2
                graphics.fill(btnX, y, btnX + btnW, y + h, 0xFF20222B.toInt())
                graphics.outline(btnX, y, btnW, h, 0xFF3A3E4E.toInt())
                graphics.centeredText(font, opt.badgeProvider(), btnX + btnW / 2, y + 4, 0xFF66EE99.toInt())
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
        graphics.fill(x, y, x + w, y + h, 0xFF23232C.toInt())
        graphics.outline(x, y, w, h, 0xFF4A4A58.toInt())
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

        searchBox?.let { box ->
            if (mx < box.x || mx > box.x + box.width || my < box.y || my > box.y + box.height) {
                box.isFocused = false
            }
        }

        if (mx >= sidebarX + 4 && mx <= sidebarX + sidebarW - 4) {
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

        if (mx in contentX.toDouble()..(contentX + contentW).toDouble() &&
            my in listY.toDouble()..(listY + listH - 5).toDouble()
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
        if (event.key() == 256 && searchOpen) {
            searchOpen = false
            searchQuery = ""
            searchBox?.value = ""
            searchBox?.isFocused = false
            updateSearchVisibility()
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        onSave()
        minecraft.gui.setScreen(parent)
    }
}
