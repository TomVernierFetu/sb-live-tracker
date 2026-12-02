package com.tom.sblivetracker

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemLore

object TextUtils {
    private val colorCodeRegex = Regex("§.")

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
}
