package com.tom.sblivetracker

import com.google.gson.JsonElement
import com.mojang.serialization.JsonOps
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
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

    private val staticRegOps by lazy {
        RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)
            .createSerializationContext(JsonOps.INSTANCE)
    }

    // Serialise l'icone d'un ItemStack (sans lore verbeux) pour preserver les textures custom/skulls
    fun serializeIconStack(stack: ItemStack): JsonElement? = runCatching {
        if (stack.isEmpty) return null
        val copy = stack.copyWithCount(1)
        copy.remove(DataComponents.LORE)
        ItemStack.CODEC.encodeStart(staticRegOps, copy).result().orElse(null)
    }.getOrNull()

    // Reconstruit un ItemStack complet depuis JSON (icons.json ou skyblockapi/player_storage.json)
    fun deserializeIconStack(el: JsonElement?): ItemStack? = runCatching {
        if (el == null || el.isJsonNull) return null
        if (el.isJsonObject) {
            val copy = el.asJsonObject.deepCopy()
            copy.addProperty("count", 1)
            copy.getAsJsonObject("components")?.remove("minecraft:lore")
            return ItemStack.CODEC.parse(staticRegOps, copy).result().orElse(null)
        }
        ItemStack.CODEC.parse(staticRegOps, el).result().orElse(null)
    }.getOrNull()

    // Retourne l'icone live si connue, sinon reconstruit avec CustomData (id SkyBlock) pour activer les packs custom
    fun resolveIconStack(
        groupKey: String,
        skyblockId: String,
        name: String,
        mcItemId: String,
        liveIcons: Map<String, ItemStack>
    ): ItemStack {
        liveIcons[groupKey]?.let { if (!it.isEmpty) return it }
        val baseItem = if (mcItemId.isNotEmpty()) {
            Identifier.tryParse(mcItemId)?.let { id ->
                val resolved = BuiltInRegistries.ITEM.getValue(id)
                if (resolved != Items.AIR) resolved else null
            }
        } else {
            null
        } ?: fallbackItemFor(skyblockId, name)

        val stack = ItemStack(baseItem)
        if (skyblockId.isNotEmpty()) {
            val tag = CompoundTag()
            tag.putString("id", skyblockId)
            CustomData.set(DataComponents.CUSTOM_DATA, stack, tag)
        }
        if (name.isNotEmpty()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(name))
        }
        return stack
    }

    // Cache partage et persistant (icons.json) des vraies textures d'items SkyBlock
    object IconCache {
        private val liveStacks = java.util.concurrent.ConcurrentHashMap<String, ItemStack>()
        private val rawJson = java.util.concurrent.ConcurrentHashMap<String, JsonElement>()

        fun load(writer: AsyncStateWriter) {
            val loaded = writer.loadIconsJson()
            rawJson.putAll(loaded)
            for ((key, el) in loaded) {
                deserializeIconStack(el)?.let { stack ->
                    if (!stack.isEmpty) liveStacks[key] = stack
                }
            }
        }

        fun record(groupKey: String, stack: ItemStack, writer: AsyncStateWriter) {
            if (groupKey.isEmpty() || stack.isEmpty) return
            liveStacks[groupKey] = stack.copyWithCount(1)
            if (!rawJson.containsKey(groupKey)) {
                serializeIconStack(stack)?.let { encoded ->
                    rawJson[groupKey] = encoded
                    writer.submitIconsJson(rawJson)
                }
            }
        }

        fun recordFromJson(groupKey: String, el: JsonElement, writer: AsyncStateWriter) {
            if (groupKey.isEmpty() || rawJson.containsKey(groupKey)) return
            deserializeIconStack(el)?.let { stack ->
                if (!stack.isEmpty) {
                    liveStacks[groupKey] = stack
                    serializeIconStack(stack)?.let { cleanJson ->
                        rawJson[groupKey] = cleanJson
                        writer.submitIconsJson(rawJson)
                    }
                }
            }
        }

        fun resolve(groupKey: String, skyblockId: String, name: String, mcItemId: String): ItemStack =
            resolveIconStack(groupKey, skyblockId, name, mcItemId, liveStacks)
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
