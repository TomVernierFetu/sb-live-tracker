package com.tom.sblivetracker

import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore

object TextUtils {
    private val colorCodeRegex = Regex("§.")

    private val variantSplitIds = setOf(
        "POTION", "RUNE", "PET", "NEW_YEAR_CAKE", "ATTRIBUTE_SHARD", "ABICASE"
    )

    private val guiButtonNames = setOf(
        "close", "go back", "back", "next page", "previous page", "empty",
        "search", "sort", "locked", "coming soon", "save loadout"
    )

    // Supprime les codes couleur Minecraft (§x) et les espaces superflus
    fun clean(text: String?): String =
        if (text.isNullOrEmpty()) "" else colorCodeRegex.replace(text, "").trim()

    // Lit l'identifiant SkyBlock (ExtraAttributes.id) d'un item s'il existe
    fun skyblockId(stack: ItemStack): String {
        if (stack.isEmpty) return ""
        val customData = stack.get(DataComponents.CUSTOM_DATA) ?: return ""
        return customData.copyTag().getString("id").orElse("")
    }

    // Retourne les lignes de lore nettoyees (limitees en nombre pour rester leger)
    fun loreLines(stack: ItemStack, maxLines: Int = 18): List<String> {
        if (stack.isEmpty) return emptyList()
        val lore = stack.get(DataComponents.LORE) ?: ItemLore.EMPTY
        val lines = lore.styledLines()
        if (lines.isEmpty()) return emptyList()
        val limit = minOf(lines.size, maxLines)
        val result = ArrayList<String>(limit)
        for (i in 0 until limit) {
            val cleaned = clean(lines[i].string)
            if (cleaned.isNotEmpty()) result.add(cleaned)
        }
        return result
    }

    // Resume un slot en ItemSummary leger
    fun summarizeStack(slot: Int, stack: ItemStack, maxLoreLines: Int = 10): ItemSummary? {
        if (stack.isEmpty) return null
        val name = clean(stack.hoverName.string)
        if (name.isEmpty()) return null
        return ItemSummary(
            slot = slot,
            name = name,
            skyblockId = skyblockId(stack),
            count = stack.count,
            lore = loreLines(stack, maxLines = maxLoreLines),
            mcItemId = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        )
    }

    // Filtre les vitres et boutons de navigation des menus SkyBlock (Ender Chest, Backpacks, Vault, etc.)
    fun isHypixelGuiFiller(slot: Int, stack: ItemStack, cleanName: String, skyblockId: String): Boolean {
        if (stack.isEmpty || cleanName.isBlank()) return true
        if (skyblockId.isNotEmpty()) return false
        val lower = cleanName.lowercase()
        val mcKey = BuiltInRegistries.ITEM.getKey(stack.item).path
        if (mcKey.contains("stained_glass_pane")) return true
        if (slot < 9 && (lower in guiButtonNames || lower.contains("page") || lower.startsWith("«") || lower.endsWith("»") || lower.endsWith("→") || lower.startsWith("←"))) {
            return true
        }
        if (lower in guiButtonNames || lower.startsWith("locked ") || lower.startsWith("empty ") || lower.startsWith("backpack slot #") || lower.startsWith("ender chest page ")) {
            return true
        }
        return false
    }

    // Regroupe proprement par ID tout en separant livres enchantes, potions, pets et runes
    fun classifyItemGroup(skyblockId: String, name: String, lore: List<String>): Pair<String, String> {
        if (skyblockId == "ENCHANTED_BOOK") {
            val enchant = lore.firstOrNull { line ->
                line.isNotBlank() && !line.equals("Combinable in Anvil", ignoreCase = true)
            }
            val dispName = if (enchant != null) "Enchanted Book ($enchant)" else name
            return "ENCHANTED_BOOK|${dispName.lowercase()}" to dispName
        }
        if (skyblockId.isEmpty() || skyblockId in variantSplitIds) {
            return "$skyblockId|${name.lowercase()}" to name
        }
        return skyblockId to name
    }

    // Formate joliment un SkyBlock ID brut (ex: ENCHANTED_FIG_LOG -> Enchanted Fig Log)
    fun prettifySkyblockId(id: String): String {
        if (id.isBlank()) return "Item"
        return id.split('_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { part ->
                part.lowercase().replaceFirstChar { it.uppercase() }
            }
    }

    // Retourne l'icone live si connue, sinon l'item Minecraft par mcItemId ou fallback intelligent par skyblockId
    fun resolveIconStack(
        groupKey: String,
        skyblockId: String,
        name: String,
        mcItemId: String,
        liveIcons: Map<String, ItemStack>
    ): ItemStack {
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
            id.contains("DRILL") || id.contains("PICKAXE") || id.contains("GAUNTLET") -> Items.PRISMARINE_SHARD
            id.contains("SWORD") || id.contains("CLAYMORE") || id.contains("DAGGER") || id.contains("CLOAK") -> Items.DIAMOND_SWORD
            id.contains("BOW") || id.contains("TERMINATOR") || id.contains("JUJU") -> Items.BOW
            id.contains("WAND") || id.contains("STAFF") || id.contains("SCEPTRE") -> Items.BLAZE_ROD
            id.contains("GOLD") -> Items.GOLD_INGOT
            id.contains("IRON_TRAPDOOR") -> Items.IRON_TRAPDOOR
            id.contains("IRON") -> Items.IRON_INGOT
            id.contains("DIAMOND") -> Items.DIAMOND
            id.contains("EMERALD") -> Items.EMERALD
            id.contains("MITHRIL") -> Items.PRISMARINE_CRYSTALS
            id.contains("TITANIUM") -> Items.QUARTZ
            id.contains("GEMSTONE") || id.contains("_GEM") -> Items.AMETHYST_CLUSTER
            id.contains("COAL") -> Items.COAL
            id.contains("REDSTONE") -> Items.REDSTONE
            id.contains("LAPIS") -> Items.LAPIS_LAZULI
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
            id.contains("BAIT") -> Items.COD
            id.contains("BOOTS") -> Items.NETHERITE_BOOTS
            id.contains("TROUSERS") || id.contains("LEGGINGS") -> Items.DIAMOND_LEGGINGS
            id.contains("CHESTPLATE") -> Items.DIAMOND_CHESTPLATE
            id.contains("HELMET") || id.contains("MASK") || id.contains("HEAD") -> Items.DIAMOND_HELMET
            id.contains("_THE_FISH") -> Items.COD
            id.contains("ORB") || id.contains("PEARL") -> Items.ENDER_EYE
            id.contains("TORCH") -> Items.TORCH
            id.contains("SOUL_SAND") -> Items.SOUL_SAND
            id.contains("BACKPACK") -> Items.SHULKER_BOX
            else -> Items.CHEST
        }
    }
}
