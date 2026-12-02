package com.tom.sblivetracker

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.gizmos.GizmoStyle
import net.minecraft.gizmos.Gizmos
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.BarrelBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.TrappedChestBlock
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.phys.AABB

data class IslandChestEntry(
    val key: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val x2: Int? = null,
    val y2: Int? = null,
    val z2: Int? = null,
    val chestType: String,
    val title: String,
    val scannedAtMs: Long,
    val items: List<ItemSummary>
)

data class IslandItemChestRef(
    val key: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val count: Int
)

data class IslandItemTotal(
    val groupKey: String = "",
    val skyblockId: String,
    val name: String,
    val totalCount: Int,
    val chests: List<IslandItemChestRef>,
    val sampleLore: List<String> = emptyList(),
    val mcItemId: String = ""
)

data class GroupedChestItem(
    val groupKey: String,
    val skyblockId: String,
    val name: String,
    val totalCount: Int,
    val stackCount: Int,
    val sampleLore: List<String> = emptyList(),
    val mcItemId: String = ""
)

data class IslandChestsSnapshot(
    val updatedAtMs: Long = 0L,
    val playerName: String = "",
    val chestCount: Int = 0,
    val totalItems: Int = 0,
    val uniqueItemTypes: Int = 0,
    val chests: Map<String, IslandChestEntry> = emptyMap(),
    val totalsByItem: List<IslandItemTotal> = emptyList()
)

class IslandChestTracker(
    private val writer: AsyncStateWriter,
    private val collector: StateCollector
) {
    private data class ResolvedChest(
        val key: String,
        val primary: BlockPos,
        val secondary: BlockPos?,
        val chestType: String
    ) {
        fun boundingBox(): AABB {
            if (secondary == null) {
                return AABB(primary).inflate(0.004)
            }
            val minX = minOf(primary.x, secondary.x).toDouble()
            val minY = minOf(primary.y, secondary.y).toDouble()
            val minZ = minOf(primary.z, secondary.z).toDouble()
            val maxX = (maxOf(primary.x, secondary.x) + 1).toDouble()
            val maxY = (maxOf(primary.y, secondary.y) + 1).toDouble()
            val maxZ = (maxOf(primary.z, secondary.z) + 1).toDouble()
            return AABB(minX, minY, minZ, maxX, maxY, maxZ).inflate(0.004)
        }
    }

    private data class PendingTarget(
        val chest: ResolvedChest,
        val clickedAtMs: Long
    )

    private data class ActiveChestSession(
        val screen: AbstractContainerScreen<*>,
        val chest: ResolvedChest,
        val title: String,
        var ticksOpen: Int = 0,
        var lastItemsHash: Int = 0,
        var capturedOnce: Boolean = false
    )

    private val excludedTitles = listOf(
        "skyblock menu",
        "ender chest",
        "backpack",
        "storage",
        "personal vault",
        "minion",
        "bazaar",
        "auction",
        "sacks",
        "wardrobe",
        "collection",
        "skills",
        "heart of the mountain",
        "the forge",
        "accessory bag",
        "thaumaturgist",
        "calendar",
        "craft",
        "anvil",
        "enchantment",
        "pets",
        "trades",
        "bank",
        "booster cookie",
        "visit ",
        "jerry",
        "quiver",
        "fishing bag",
        "potion bag",
        "personal compactor",
        "personal deletor"
    )

    private val chests = LinkedHashMap<String, IslandChestEntry>()
    private val liveIcons = LinkedHashMap<String, ItemStack>()
    private var latestSnapshot = IslandChestsSnapshot()
    private var pendingTarget: PendingTarget? = null
    private var activeSession: ActiveChestSession? = null

    @Volatile
    var scanModeEnabled: Boolean = false
        private set

    private var loadedIslandChests: List<ResolvedChest> = emptyList()
    private var chunkScanCooldown = 0
    private var pruneCooldown = 0

    private var highlightedFindKeys: Set<String> = emptySet()
    private var highlightExpireMs: Long = 0L

    fun loadExisting() {
        val loaded = writer.loadIslandChests() ?: return
        chests.clear()
        chests.putAll(loaded.chests)
        latestSnapshot = buildSnapshot(loaded.playerName)
        if (latestSnapshot.totalsByItem.size != loaded.totalsByItem.size ||
            loaded.totalsByItem.firstOrNull()?.groupKey.isNullOrEmpty()
        ) {
            writer.submitIslandChests(latestSnapshot, force = true)
        }
    }

    fun registerEvents() {
        UseBlockCallback.EVENT.register { player, level, _, hitResult ->
            val mc = Minecraft.getInstance()
            if (player === mc.player &&
                TrackerConfig.data.enabled &&
                TrackerConfig.data.trackIslandChests &&
                collector.isOnPrivateIsland(mc)
            ) {
                resolveChestTarget(level, hitResult.blockPos)?.let { resolved ->
                    pendingTarget = PendingTarget(resolved, System.currentTimeMillis())
                }
            }
            InteractionResult.PASS
        }

        LevelRenderEvents.START_MAIN.register { _ ->
            renderHighlights(Minecraft.getInstance())
        }

        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("sb-live-tracker", "island_chest_scan"),
            ::renderScanHud
        )
    }

    // Appele des l'ouverture d'un container pour associer le menu au coffre clique
    fun onContainerScreenOpen(mc: Minecraft, screen: AbstractContainerScreen<*>) {
        if (!TrackerConfig.data.enabled || !TrackerConfig.data.trackIslandChests) return
        if (!collector.isOnPrivateIsland(mc)) return

        val pending = pendingTarget ?: return
        if (System.currentTimeMillis() - pending.clickedAtMs > 3000L) {
            pendingTarget = null
            return
        }

        val cleanTitle = TextUtils.clean(screen.title.string)
        if (!isLikelyPhysicalChest(screen, cleanTitle)) return

        pendingTarget = null
        val session = ActiveChestSession(screen = screen, chest = pending.chest, title = cleanTitle)
        activeSession = session

        ScreenEvents.remove(screen).register {
            if (activeSession?.screen === screen) {
                captureSession(mc, session, allowEmpty = true)
                activeSession = null
            }
        }
    }

    fun onTick(mc: Minecraft) {
        if (!TrackerConfig.data.enabled || !TrackerConfig.data.trackIslandChests) {
            activeSession = null
            return
        }

        val session = activeSession
        if (session != null) {
            if (mc.gui.screen() !== session.screen) {
                captureSession(mc, session, allowEmpty = true)
                activeSession = null
            } else {
                session.ticksOpen++
                if (session.ticksOpen >= 4 && session.ticksOpen % 4 == 0) {
                    captureSession(mc, session, allowEmpty = session.ticksOpen >= 8)
                }
            }
        }

        val onIsland = collector.isOnPrivateIsland(mc)
        if (!onIsland) {
            loadedIslandChests = emptyList()
            return
        }

        if (scanModeEnabled || hasActiveFindHighlights()) {
            if (chunkScanCooldown <= 0) {
                chunkScanCooldown = 10
                refreshLoadedIslandChests(mc)
            } else {
                chunkScanCooldown--
            }
        } else {
            loadedIslandChests = emptyList()
        }

        if (pruneCooldown <= 0) {
            pruneCooldown = 40
            pruneMissingLoadedChests(mc)
        } else {
            pruneCooldown--
        }
    }

    fun toggleScanMode(): Boolean {
        scanModeEnabled = !scanModeEnabled
        chunkScanCooldown = 0
        return scanModeEnabled
    }

    fun findItems(query: String): List<IslandItemTotal> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val matches = latestSnapshot.totalsByItem.filter { total ->
            total.name.lowercase().contains(q) || total.skyblockId.lowercase().contains(q)
        }
        val keys = LinkedHashSet<String>()
        for (item in matches) {
            for (ref in item.chests) {
                keys.add(ref.key)
            }
        }
        highlightChests(keys)
        return matches
    }

    fun highlightChests(keys: Collection<String>) {
        highlightedFindKeys = keys.toSet()
        highlightExpireMs = if (highlightedFindKeys.isEmpty()) 0L else System.currentTimeMillis() + 30_000L
        chunkScanCooldown = 0
    }

    fun clearFindHighlights() {
        highlightedFindKeys = emptySet()
        highlightExpireMs = 0L
    }

    fun clearCache() {
        chests.clear()
        val playerName = Minecraft.getInstance().player?.gameProfile?.name ?: ""
        latestSnapshot = IslandChestsSnapshot(updatedAtMs = System.currentTimeMillis(), playerName = playerName)
        writer.submitIslandChests(latestSnapshot, force = true)
        clearFindHighlights()
    }

    fun summary(): IslandChestsSnapshot = latestSnapshot

    private fun isLikelyPhysicalChest(screen: AbstractContainerScreen<*>, cleanTitle: String): Boolean {
        val containerSlots = screen.menu.slots.size - 36
        if (containerSlots !in 9..54) return false
        val lower = cleanTitle.lowercase()
        if (excludedTitles.any { lower.contains(it) }) return false
        return true
    }

    private fun captureSession(mc: Minecraft, session: ActiveChestSession, allowEmpty: Boolean) {
        val slots = session.screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        if (containerSlots == 0) return

        val items = ArrayList<ItemSummary>()
        for (i in 0 until containerSlots) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val name = TextUtils.clean(stack.hoverName.string)
            if (name.isEmpty() || name == " ") continue
            val id = TextUtils.skyblockId(stack)
            val lore = TextUtils.loreLines(stack, maxLines = 10)
            val mcId = BuiltInRegistries.ITEM.getKey(stack.item).toString()
            val summary = ItemSummary(slot = i, name = name, skyblockId = id, count = stack.count, lore = lore, mcItemId = mcId)
            val (groupKey, _) = classifyItemGroup(summary)
            liveIcons[groupKey] = stack.copyWithCount(1)
            items.add(summary)
        }

        if (items.isEmpty() && !allowEmpty) return

        val itemsHash = items.hashCode()
        if (session.capturedOnce && itemsHash == session.lastItemsHash) return
        session.lastItemsHash = itemsHash
        session.capturedOnce = true

        val resolved = session.chest
        val entry = IslandChestEntry(
            key = resolved.key,
            x = resolved.primary.x,
            y = resolved.primary.y,
            z = resolved.primary.z,
            x2 = resolved.secondary?.x,
            y2 = resolved.secondary?.y,
            z2 = resolved.secondary?.z,
            chestType = resolved.chestType,
            title = session.title.ifEmpty { "Chest" },
            scannedAtMs = System.currentTimeMillis(),
            items = items
        )

        // Si un simple coffre a ete fusionne en double coffre, supprime son ancienne entree
        resolved.secondary?.let { sec ->
            chests.remove("${sec.x},${sec.y},${sec.z}")
        }
        chests[resolved.key] = entry
        rebuildAndSave(mc.player?.gameProfile?.name ?: "")
    }

    private fun pruneMissingLoadedChests(mc: Minecraft) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        if (chests.isEmpty()) return

        var changed = false
        val iterator = chests.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            val pos = BlockPos(entry.x, entry.y, entry.z)
            if (kotlin.math.abs(pos.x - player.blockX) > 48 || kotlin.math.abs(pos.z - player.blockZ) > 48) {
                continue
            }
            if (!level.isLoaded(pos)) continue

            val current = resolveChestTarget(level, pos)
            if (current == null || current.key != key) {
                iterator.remove()
                changed = true
            }
        }
        if (changed) {
            rebuildAndSave(player.gameProfile.name)
        }
    }

    private fun refreshLoadedIslandChests(mc: Minecraft) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val pcx = player.blockX shr 4
        val pcz = player.blockZ shr 4

        val found = LinkedHashMap<String, ResolvedChest>()
        for (cx in (pcx - 4)..(pcx + 4)) {
            for (cz in (pcz - 4)..(pcz + 4)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                for (be in chunk.blockEntities.values) {
                    if (be is ChestBlockEntity || be is BarrelBlockEntity) {
                        resolveChestTarget(level, be.blockPos)?.let { resolved ->
                            found.putIfAbsent(resolved.key, resolved)
                        }
                    }
                }
            }
        }
        loadedIslandChests = found.values.toList()
    }

    private fun resolveChestTarget(level: Level, pos: BlockPos): ResolvedChest? {
        val state = level.getBlockState(pos)
        val block = state.block
        if (block is ChestBlock) {
            val baseType = if (block is TrappedChestBlock) "trapped_chest" else "chest"
            val chestType = state.getValue(ChestBlock.TYPE)
            if (chestType != ChestType.SINGLE) {
                val other = ChestBlock.getConnectedBlockPos(pos, state)
                val first = if (pos.x < other.x || (pos.x == other.x && pos.z <= other.z)) pos else other
                val second = if (first == pos) other else pos
                return ResolvedChest(
                    key = "${first.x},${first.y},${first.z}",
                    primary = first,
                    secondary = second,
                    chestType = "double_$baseType"
                )
            }
            return ResolvedChest(
                key = "${pos.x},${pos.y},${pos.z}",
                primary = pos,
                secondary = null,
                chestType = baseType
            )
        }
        if (block is BarrelBlock) {
            return ResolvedChest(
                key = "${pos.x},${pos.y},${pos.z}",
                primary = pos,
                secondary = null,
                chestType = "barrel"
            )
        }
        return null
    }

    fun groupItemsInChest(chest: IslandChestEntry): List<GroupedChestItem> {
        val grouped = LinkedHashMap<String, MutableList<ItemSummary>>()
        val names = LinkedHashMap<String, String>()
        for (item in chest.items) {
            val (key, dispName) = classifyItemGroup(item)
            names.putIfAbsent(key, dispName)
            grouped.getOrPut(key) { ArrayList() }.add(item)
        }
        return grouped.map { (key, list) ->
            val first = list.first()
            GroupedChestItem(
                groupKey = key,
                skyblockId = first.skyblockId,
                name = names[key] ?: first.name,
                totalCount = list.sumOf { it.count },
                stackCount = list.size,
                sampleLore = first.lore,
                mcItemId = first.mcItemId
            )
        }.sortedWith(compareByDescending<GroupedChestItem> { it.totalCount }.thenBy { it.name.lowercase() })
    }

    // Fournit une icone Minecraft fidele (live si le coffre a ete ouvert, sinon par mcItemId / skyblockId)
    fun iconStackFor(groupKey: String, skyblockId: String, name: String, mcItemId: String): ItemStack {
        liveIcons[groupKey]?.let { if (!it.isEmpty) return it }
        if (mcItemId.isNotEmpty()) {
            Identifier.tryParse(mcItemId)?.let { id ->
                val item = BuiltInRegistries.ITEM.getValue(id)
                if (item != Items.AIR) return ItemStack(item)
            }
        }
        return ItemStack(fallbackItemFor(skyblockId, name))
    }

    private fun fallbackItemFor(skyblockId: String, name: String): Item {
        val id = skyblockId.uppercase()
        val n = name.lowercase()
        return when {
            id == "ENCHANTED_BOOK" -> Items.ENCHANTED_BOOK
            id == "POTION" || n.contains("potion") -> Items.POTION
            id == "RUNE" || n.contains("rune") -> Items.AMETHYST_SHARD
            id == "PET" -> Items.BONE
            id == "SLUDGE_JUICE" -> Items.SLIME_BALL
            id.contains("GOLD") -> Items.GOLD_INGOT
            id.contains("IRON_TRAPDOOR") -> Items.IRON_TRAPDOOR
            id.contains("IRON") -> Items.IRON_INGOT
            id.contains("DIAMOND") -> Items.DIAMOND
            id.contains("MITHRIL") -> Items.PRISMARINE_CRYSTALS
            id.contains("COAL") -> Items.COAL
            id.contains("REDSTONE") -> Items.REDSTONE
            id.contains("WOOD") || n.contains("planks") -> Items.OAK_PLANKS
            id.contains("LOG") -> Items.OAK_LOG
            id.contains("STEP") || n.contains("slab") -> Items.OAK_SLAB
            id.contains("STAIRS") -> Items.STONE_BRICK_STAIRS
            id.contains("TRAP_DOOR") || n.contains("trapdoor") -> Items.OAK_TRAPDOOR
            id == "STICK" -> Items.STICK
            id == "DIRT" -> Items.DIRT
            id == "COBBLESTONE" -> Items.COBBLESTONE
            id == "WHEAT" -> Items.WHEAT
            id.contains("POTATO") -> Items.POTATO
            id.contains("GLASS_PANE") -> Items.GLASS_PANE
            id.contains("GLASS") -> Items.GLASS
            id.contains("CLAY") || n.contains("terracotta") -> Items.TERRACOTTA
            id.contains("EXP_BOTTLE") -> Items.EXPERIENCE_BOTTLE
            id.contains("COMPASS") -> Items.COMPASS
            id.contains("BAIT") -> Items.PRISMARINE_SHARD
            id.contains("BOOTS") -> Items.NETHERITE_BOOTS
            id.contains("TROUSERS") || id.contains("LEGGINGS") -> Items.DIAMOND_LEGGINGS
            id.contains("CHESTPLATE") -> Items.DIAMOND_CHESTPLATE
            id.contains("HELMET") -> Items.DIAMOND_HELMET
            id.contains("_THE_FISH") -> Items.COD
            id.contains("ORB") -> Items.ENDER_EYE
            id.contains("TORCH") -> Items.TORCH
            else -> Items.CHEST
        }
    }

    private fun classifyItemGroup(item: ItemSummary): Pair<String, String> {
        val sbId = item.skyblockId
        if (sbId == "ENCHANTED_BOOK") {
            val enchant = item.lore.firstOrNull { line ->
                line.isNotBlank() && !line.equals("Combinable in Anvil", ignoreCase = true)
            }
            val dispName = if (enchant != null) "Enchanted Book ($enchant)" else item.name
            return "ENCHANTED_BOOK|${dispName.lowercase()}" to dispName
        }
        if (sbId.isEmpty() || sbId in variantSplitIds) {
            return "$sbId|${item.name.lowercase()}" to item.name
        }
        return sbId to item.name
    }

    private fun buildSnapshot(playerName: String): IslandChestsSnapshot {
        val byItemKey = LinkedHashMap<String, MutableList<IslandItemChestRef>>()
        val itemMeta = LinkedHashMap<String, ItemSummary>()
        val itemNames = LinkedHashMap<String, String>()
        var totalCount = 0

        for (chest in chests.values) {
            val perChestCounts = LinkedHashMap<String, Int>()
            for (item in chest.items) {
                totalCount += item.count
                val (itemKey, dispName) = classifyItemGroup(item)
                itemMeta.putIfAbsent(itemKey, item)
                itemNames.putIfAbsent(itemKey, dispName)
                perChestCounts[itemKey] = (perChestCounts[itemKey] ?: 0) + item.count
            }
            for ((itemKey, count) in perChestCounts) {
                byItemKey.getOrPut(itemKey) { ArrayList() }.add(
                    IslandItemChestRef(
                        key = chest.key,
                        x = chest.x,
                        y = chest.y,
                        z = chest.z,
                        count = count
                    )
                )
            }
        }

        val totals = byItemKey.map { (itemKey, refs) ->
            val sample = itemMeta[itemKey]
            val sortedRefs = refs.sortedByDescending { it.count }
            IslandItemTotal(
                groupKey = itemKey,
                skyblockId = sample?.skyblockId ?: "",
                name = itemNames[itemKey] ?: sample?.name ?: itemKey,
                totalCount = sortedRefs.sumOf { it.count },
                chests = sortedRefs,
                sampleLore = sample?.lore ?: emptyList(),
                mcItemId = sample?.mcItemId ?: ""
            )
        }.sortedWith(compareByDescending<IslandItemTotal> { it.totalCount }.thenBy { it.name.lowercase() })

        return IslandChestsSnapshot(
            updatedAtMs = System.currentTimeMillis(),
            playerName = playerName,
            chestCount = chests.size,
            totalItems = totalCount,
            uniqueItemTypes = totals.size,
            chests = LinkedHashMap(chests),
            totalsByItem = totals
        )
    }

    private fun rebuildAndSave(playerName: String) {
        latestSnapshot = buildSnapshot(playerName)
        writer.submitIslandChests(latestSnapshot)
    }

    private companion object {
        val variantSplitIds = setOf("POTION", "RUNE", "PET", "NEW_YEAR_CAKE", "ATTRIBUTE_SHARD", "ABICASE")
    }

    private fun hasActiveFindHighlights(): Boolean =
        TrackerConfig.data.highlightFoundChests &&
            highlightedFindKeys.isNotEmpty() &&
            System.currentTimeMillis() < highlightExpireMs

    private fun renderHighlights(mc: Minecraft) {
        if (!TrackerConfig.data.enabled || !TrackerConfig.data.trackIslandChests) return
        if (!collector.isOnPrivateIsland(mc)) return
        val showFind = hasActiveFindHighlights()
        if (!scanModeEnabled && !showFind) return
        if (loadedIslandChests.isEmpty()) return

        mc.levelRenderer.collectPerFrameRenderThreadGizmos().use {
            for (chest in loadedIslandChests) {
                if (showFind && chest.key in highlightedFindKeys) {
                    val style = GizmoStyle.strokeAndFill(0xFF00E5FF.toInt(), 3.0f, 0x4500E5FF)
                    Gizmos.cuboid(chest.boundingBox(), style).setAlwaysOnTop()
                    continue
                }
                if (scanModeEnabled) {
                    val scanned = chests.containsKey(chest.key)
                    if (scanned) {
                        val style = GizmoStyle.strokeAndFill(0xFF43A047.toInt(), 2.0f, 0x2643A047)
                        Gizmos.cuboid(chest.boundingBox(), style)
                    } else {
                        val style = GizmoStyle.strokeAndFill(0xFFE53935.toInt(), 2.5f, 0x35E53935)
                        Gizmos.cuboid(chest.boundingBox(), style).setAlwaysOnTop()
                    }
                }
            }
        }
    }

    private fun renderScanHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: net.minecraft.client.DeltaTracker) {
        if (!scanModeEnabled) return
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null || !collector.isOnPrivateIsland(mc)) return
        if (loadedIslandChests.isEmpty()) return

        val totalVisible = loadedIslandChests.size
        val scannedVisible = loadedIslandChests.count { chests.containsKey(it.key) }
        val remaining = totalVisible - scannedVisible
        val label = if (remaining == 0) {
            "§aScan Ile : $scannedVisible / $totalVisible coffres (100%)"
        } else {
            "§eScan Ile : §a$scannedVisible§7 / §f$totalVisible §7(§c$remaining restants§7)"
        }

        val font = mc.font
        val textW = font.width(label)
        val x = (mc.window.guiScaledWidth - textW) / 2
        val y = 12
        gui.fill(x - 6, y - 3, x + textW + 6, y + font.lineHeight + 3, 0xAA101418.toInt())
        gui.text(font, label, x, y, 0xFFFFFFFF.toInt(), true)
    }
}
