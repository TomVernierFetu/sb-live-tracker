package com.tom.sblivetracker

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.PlayerTeam
import java.util.Objects

data class ItemSummary(
    val slot: Int,
    val name: String,
    val skyblockId: String,
    val count: Int,
    val lore: List<String> = emptyList()
)

data class MenuSnapshot(
    val title: String,
    val updatedAtMs: Long,
    val items: List<ItemSummary>
)

data class TrackerSnapshot(
    val updatedAtMs: Long,
    val playerName: String,
    val inSkyblock: Boolean,
    val area: String,
    val zone: String,
    val purse: String,
    val bits: String,
    val motes: String,
    val copper: String,
    val heldItem: ItemSummary?,
    val armor: List<ItemSummary>,
    val inventory: List<ItemSummary>,
    val scoreboard: List<String>,
    val tabRelevant: Map<String, List<String>>,
    val actionBar: ActionBarSnapshot,
    val sessionStats: SessionStatsSnapshot
) {
    // Exclut les timestamps changeants pour n'ecrire que si l'etat du jeu a vraiment bouge
    fun contentHash(): Int = Objects.hash(
        playerName,
        inSkyblock,
        area,
        zone,
        purse,
        bits,
        motes,
        copper,
        heldItem,
        armor,
        inventory,
        scoreboard,
        tabRelevant,
        actionBar.health,
        actionBar.defense,
        actionBar.mana,
        actionBar.drillFuel,
        sessionStats.chestsOpened,
        sessionStats.gemstonePowderGained,
        sessionStats.mithrilPowderGained
    )
}

class StateCollector(
    private val writer: AsyncStateWriter,
    private val chatTracker: ChatTracker
) {
    private val trackedMenuKeywords = listOf(
        "heart of the mountain",
        "the forge",
        "accessory bag",
        "thaumaturgist",
        "sacks",
        "wardrobe",
        "pets",
        "ender chest",
        "backpack",
        "bazaar",
        "auction",
        "rift guide",
        "commissions",
        "skills",
        "collections"
    )

    private val cachedMenus = LinkedHashMap<String, MenuSnapshot>()
    private var tickCounter = 0
    private var pendingMenuTicks = -1
    private var pendingMenuTitle = ""

    // Planifie une lecture differee de 5 ticks apres ouverture de menu pour attendre les paquets serveur
    fun onContainerOpen(title: String) {
        val cleanTitle = TextUtils.clean(title)
        val lower = cleanTitle.lowercase()
        if (trackedMenuKeywords.any { lower.contains(it) }) {
            pendingMenuTitle = cleanTitle
            pendingMenuTicks = 5
        }
    }

    fun onWorldJoin() {
        tickCounter = 35
    }

    fun onTick(mc: Minecraft, force: Boolean = false) {
        val player = mc.player ?: return
        val level = mc.level ?: return

        if (pendingMenuTicks > 0) {
            pendingMenuTicks--
        } else if (pendingMenuTicks == 0) {
            pendingMenuTicks = -1
            captureOpenMenu(mc, pendingMenuTitle)
        }

        tickCounter++
        if (!force && tickCounter < POLL_INTERVAL_TICKS) return
        tickCounter = 0

        val scoreboardObj = level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
        val objectiveName = scoreboardObj?.name ?: ""
        val inSkyblock = objectiveName == "SBScoreboard"

        val sbLines = if (scoreboardObj != null) {
            level.scoreboard.listPlayerScores(scoreboardObj)
                .filter { !it.isHidden }
                .sortedByDescending { it.value }
                .map { entry ->
                    val team = level.scoreboard.getPlayersTeam(entry.owner)
                    TextUtils.clean(PlayerTeam.formatNameForTeam(team, entry.ownerName()).string)
                }
                .filter { it.isNotEmpty() }
        } else {
            emptyList()
        }

        if (!inSkyblock) {
            val minimal = TrackerSnapshot(
                updatedAtMs = System.currentTimeMillis(),
                playerName = player.gameProfile.name,
                inSkyblock = false,
                area = "",
                zone = "",
                purse = "",
                bits = "",
                motes = "",
                copper = "",
                heldItem = null,
                armor = emptyList(),
                inventory = emptyList(),
                scoreboard = sbLines,
                tabRelevant = emptyMap(),
                actionBar = chatTracker.latestActionBar,
                sessionStats = chatTracker.sessionSnapshot()
            )
            writer.submitState(minimal, force)
            return
        }

        val tabLines = readTabLines(mc)
        val tabSections = groupTabSections(tabLines)

        val areaLine = tabLines.firstOrNull { it.startsWith("Area: ") || it.startsWith("Dungeon: ") } ?: ""
        val area = areaLine.substringAfter(": ", "")
        val zone = sbLines.firstOrNull { it.startsWith("⏣ ") || it.startsWith("ф ") }?.drop(2)?.trim() ?: ""

        val purse = extractScoreboardValue(sbLines, "Purse:")
            ?: extractScoreboardValue(sbLines, "Piggy:") ?: ""
        val bits = extractScoreboardValue(sbLines, "Bits:") ?: ""
        val motes = extractScoreboardValue(sbLines, "Motes:") ?: ""
        val copper = extractScoreboardValue(sbLines, "Copper:") ?: ""

        val held = summarizeItem(player.inventory.selectedSlot, player.inventory.getSelectedItem())
        val armor = listOf(
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
        ).mapIndexedNotNull { idx, slot -> summarizeItem(idx, player.getItemBySlot(slot)) }

        val invItems = ArrayList<ItemSummary>()
        val invSize = minOf(player.inventory.containerSize, 36)
        for (slot in 0 until invSize) {
            val stack = player.inventory.getItem(slot)
            if (!stack.isEmpty) {
                summarizeItem(slot, stack)?.let { invItems.add(it) }
            }
        }

        val snapshot = TrackerSnapshot(
            updatedAtMs = System.currentTimeMillis(),
            playerName = player.gameProfile.name,
            inSkyblock = true,
            area = area,
            zone = zone,
            purse = purse,
            bits = bits,
            motes = motes,
            copper = copper,
            heldItem = held,
            armor = armor,
            inventory = invItems,
            scoreboard = sbLines,
            tabRelevant = tabSections,
            actionBar = chatTracker.latestActionBar,
            sessionStats = chatTracker.sessionSnapshot()
        )
        writer.submitState(snapshot, force)
    }

    private fun captureOpenMenu(mc: Minecraft, expectedTitle: String) {
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        val title = TextUtils.clean(screen.title.string)
        if (title.isEmpty()) return

        val slots = screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        val items = ArrayList<ItemSummary>()
        for (i in 0 until containerSlots) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val name = TextUtils.clean(stack.hoverName.string)
            if (name.isEmpty() || name == " ") continue
            val id = TextUtils.skyblockId(stack)
            val lore = TextUtils.loreLines(stack, maxLines = 12)
            items.add(ItemSummary(i, name, id, stack.count, lore))
        }

        val key = expectedTitle.ifEmpty { title }.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        cachedMenus[key] = MenuSnapshot(title = title, updatedAtMs = System.currentTimeMillis(), items = items)
        writer.submitMenus(cachedMenus)
    }

    private fun readTabLines(mc: Minecraft): List<String> {
        val conn = mc.connection ?: return emptyList()
        return conn.listedOnlinePlayers
            .sortedBy { it.tabListOrder }
            .mapNotNull { info ->
                val raw = info.tabListDisplayName?.string ?: return@mapNotNull null
                val clean = TextUtils.clean(raw)
                clean.takeIf { it.isNotEmpty() }
            }
    }

    // Regroupe uniquement les colonnes utiles du Tablist (Powders, Commissions, Forge, Pet, Skills, Dungeon)
    private fun groupTabSections(tabLines: List<String>): Map<String, List<String>> {
        val interestingPrefixes = listOf(
            "Powders:", "Commissions:", "Forges:", "Crystal Hollows:",
            "Pet:", "Skills:", "Profile:", "Active Effects:",
            "Dungeon Stats:", "Discoveries:", "Puzzles:", "Secrets",
            "Server:", "Area:", "Dungeon:", "Garden:", "Jacob", "Election:"
        )
        val sections = linkedMapOf<String, MutableList<String>>()
        var currentHeader = "info"
        for (line in tabLines) {
            val matched = interestingPrefixes.firstOrNull { line.startsWith(it, ignoreCase = true) }
            if (matched != null) {
                currentHeader = matched.removeSuffix(":").lowercase().replace(" ", "_")
                sections.getOrPut(currentHeader) { ArrayList() }.add(line)
            } else if (currentHeader != "info" && sections[currentHeader] != null && sections[currentHeader]!!.size < 10) {
                // Evite d'aspirer les pseudos de joueurs si la section est finie
                if (!line.startsWith("[") && !line.contains("❤") && line.length <= 45) {
                    sections[currentHeader]!!.add(line)
                } else {
                    currentHeader = "info"
                }
            }
        }
        return sections
    }

    private fun extractScoreboardValue(lines: List<String>, prefix: String): String? =
        lines.firstOrNull { it.startsWith(prefix) }?.substringAfter(prefix)?.trim()

    private fun summarizeItem(slot: Int, stack: ItemStack): ItemSummary? {
        if (stack.isEmpty) return null
        val name = TextUtils.clean(stack.hoverName.string)
        if (name.isEmpty()) return null
        return ItemSummary(slot = slot, name = name, skyblockId = TextUtils.skyblockId(stack), count = stack.count)
    }

    private companion object {
        const val POLL_INTERVAL_TICKS = 40
    }
}
