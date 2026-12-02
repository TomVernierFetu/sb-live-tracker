package com.tom.sblivetracker

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipePlannerTest {

    @Test
    fun `loads NEU crafting and forge recipes and plans recursive requirements without double counting`() {
        val rootDir = Files.createTempDirectory("neu-repo-test")
        val itemsDir = rootDir.resolve("items")
        Files.createDirectories(itemsDir)

        Files.writeString(
            itemsDir.resolve("TITANIUM_DRILL_4.json"),
            """{"internalname":"TITANIUM_DRILL_4","displayname":"§6Titanium Drill DR-X655","itemid":"minecraft:diamond_pickaxe","recipes":[{"type":"forge","inputs":["MITHRIL_PLATE:2","REFINED_TITANIUM:3","CORLEONITE:5"],"count":1,"duration":30}]}"""
        )
        Files.writeString(
            itemsDir.resolve("MITHRIL_PLATE.json"),
            """{"internalname":"MITHRIL_PLATE","displayname":"§9Mithril Plate","itemid":"minecraft:paper","recipes":[{"type":"forge","inputs":["REFINED_TITANIUM:1","REFINED_MITHRIL:5"],"count":1,"duration":64800}]}"""
        )
        Files.writeString(
            itemsDir.resolve("REFINED_MITHRIL.json"),
            """{"internalname":"REFINED_MITHRIL","displayname":"§5Refined Mithril","itemid":"minecraft:paper","recipes":[{"type":"forge","inputs":["ENCHANTED_MITHRIL:160"],"count":1,"duration":21600}]}"""
        )

        val ioDir = Files.createTempDirectory("recipe-io-test")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)

        val count = tracker.loadFromDirectory(itemsDir)
        assertEquals(3, count)

        val drill = tracker.recipeFor("TITANIUM_DRILL_4")
        assertNotNull(drill)
        assertEquals("Titanium Drill DR-X655", drill.displayName)
        assertEquals(RecipeKind.FORGE, drill.kind)

        // Stock partage: 4 Refined Titanium pour un besoin total de 3 (drill) + 2 (2x Mithril Plate) = 5 -> doit manquer exactement 1!
        val catalog = listOf(
            UnifiedStorageItem("REFINED_TITANIUM", "REFINED_TITANIUM", "Refined Titanium", "", 4, emptyList(), emptyList(), emptyList()),
            UnifiedStorageItem("ENCHANTED_MITHRIL", "ENCHANTED_MITHRIL", "Enchanted Mithril", "", 1600, emptyList(), emptyList(), emptyList()),
            UnifiedStorageItem("CORLEONITE", "CORLEONITE", "Corleonite", "", 5, emptyList(), emptyList(), emptyList())
        )

        val plan = tracker.buildCraftPlan(drill, 1, catalog)
        assertFalse(plan.allReady)

        val rawTitanium = plan.rawMaterials.first { it.skyblockId == "REFINED_TITANIUM" }
        assertEquals(5L, rawTitanium.totalNeeded)
        assertEquals(4L, rawTitanium.directStock)
        assertEquals(1L, rawTitanium.missing)

        val rawMithril = plan.rawMaterials.first { it.skyblockId == "ENCHANTED_MITHRIL" }
        assertEquals(1600L, rawMithril.totalNeeded)
        assertEquals(0L, rawMithril.missing)

        val rawCorleonite = plan.rawMaterials.first { it.skyblockId == "CORLEONITE" }
        assertEquals(0L, rawCorleonite.missing)
        writer.shutdown()
    }

    @Test
    fun `cyclic NEU recipes never cause infinite recursion`() {
        val rootDir = Files.createTempDirectory("neu-cycle-test")
        val itemsDir = rootDir.resolve("items")
        Files.createDirectories(itemsDir)

        Files.writeString(
            itemsDir.resolve("LOOP_A.json"),
            """{"internalname":"LOOP_A","displayname":"Loop A","recipe":{"A1":"LOOP_B:1"}}"""
        )
        Files.writeString(
            itemsDir.resolve("LOOP_B.json"),
            """{"internalname":"LOOP_B","displayname":"Loop B","recipe":{"A1":"LOOP_A:1"}}"""
        )

        val ioDir = Files.createTempDirectory("recipe-cycle-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)

        tracker.loadFromDirectory(itemsDir)
        val plan = tracker.buildCraftPlan(tracker.recipeFor("LOOP_A")!!, 1, emptyList())
        assertTrue(plan.nodes.isNotEmpty())
        assertFalse(plan.allReady)
        writer.shutdown()
    }

    @Test
    fun `tracked recipes handles legacy null and corrupt files cleanly`() {
        val dir = Files.createTempDirectory("tracked-recipes-test")
        Files.writeString(dir.resolve("tracked_recipes.json"), """{"pinned":[{"skyblockId":null,"amount":5},{"skyblockId":"TITANIUM_DRILL_4","amount":0}]}""")
        val writer = AsyncStateWriter(dir)
        val loaded = writer.loadTrackedRecipes()
        assertEquals(1, loaded.pinned.size)
        assertEquals("TITANIUM_DRILL_4", loaded.pinned[0].skyblockId)
        assertEquals(1, loaded.pinned[0].amount)

        Files.writeString(dir.resolve("tracked_recipes.json"), "{ invalid")
        assertNull(writer.parseTrackedRecipes("{ invalid"))
        val fallback = writer.loadTrackedRecipes()
        assertTrue(fallback.pinned.isEmpty())
        assertTrue(Files.exists(dir.resolve("tracked_recipes.json.corrupt.bak")))
        writer.shutdown()
    }

    @Test
    fun `sb-core NeuRepoClient zip sync and hot reload integrate with RecipeTracker`() {
        val tempRoot = Files.createTempDirectory("neu-sync-test")
        val itemsDir = tempRoot.resolve("items")
        Files.createDirectories(itemsDir)
        Files.writeString(itemsDir.resolve("OLD_REMOVED_ITEM.json"), """{"internalname":"OLD_REMOVED_ITEM"}""")

        val ioDir = Files.createTempDirectory("neu-sync-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)

        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("items/NEW_ITEM.json"))
            zos.write("""{"internalname":"NEW_ITEM","displayname":"§aNew Item","recipe":{"A1":"COBBLESTONE:8"}}""".toByteArray())
            zos.closeEntry()
        }

        val seen = java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(baos.toByteArray())).use { zis ->
            com.tom.sbcore.data.NeuRepoClient.extractItemsZip(zis, itemsDir)
        }
        assertEquals(setOf("NEW_ITEM.json"), seen)
        assertTrue(Files.exists(itemsDir.resolve("NEW_ITEM.json")))
        assertFalse(Files.exists(itemsDir.resolve("OLD_REMOVED_ITEM.json")))

        val genBefore = tracker.repoGeneration
        assertEquals(1, tracker.loadFromDirectory(itemsDir))
        assertTrue(tracker.repoGeneration > genBefore)
        writer.shutdown()
    }

    @Test
    fun `NEU visual template parser extracts Hypixel ItemModel, SkullOwner profile, and dyed color`() {
        val rootDir = Files.createTempDirectory("neu-visuals-test")
        val itemsDir = rootDir.resolve("items")
        Files.createDirectories(itemsDir)

        Files.writeString(
            itemsDir.resolve("WITHER_CATALYST.json"),
            """{"internalname":"WITHER_CATALYST","displayname":"§9Wither Catalyst","itemid":"minecraft:paper","damage":0,"nbttag":"{ExtraAttributes:{id:\"WITHER_CATALYST\"},ItemModel:\"hypixel_skyblock:item/uncategorized/wither_catalyst\",ench:[]}"}"""
        )
        Files.writeString(
            itemsDir.resolve("BONZO_MASK.json"),
            """{"internalname":"BONZO_MASK","displayname":"§9Bonzo's Mask","itemid":"minecraft:skull","damage":3,"nbttag":"{ExtraAttributes:{id:\"BONZO_MASK\"},ItemModel:\"minecraft:player_head\",SkullOwner:{Id:\"b80a1b6b-0bcd-36eb-8d06-554c5e8e8a92\",Properties:{textures:[0:{Name:\"textures\",Value:\"e30=\"}]}}}"}"""
        )
        Files.writeString(
            itemsDir.resolve("RAMPART_CHESTPLATE.json"),
            """{"internalname":"RAMPART_CHESTPLATE","displayname":"§9Rampart Chestplate","itemid":"minecraft:leather_chestplate","damage":0,"nbttag":"{ExtraAttributes:{id:\"RAMPART_CHESTPLATE\"},ItemModel:\"minecraft:leather_chestplate\",display:{color:14626310}}"}"""
        )

        val ioDir = Files.createTempDirectory("neu-visuals-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)

        tracker.loadFromDirectory(itemsDir)

        val wither = TextUtils.IconCache.visualTemplateFor("WITHER_CATALYST")
        assertNotNull(wither)
        assertEquals("minecraft:paper", wither.mcItemId)
        assertEquals("hypixel_skyblock:item/uncategorized/wither_catalyst", wither.itemModel)
        assertTrue(wither.glint)

        val bonzo = TextUtils.IconCache.visualTemplateFor("BONZO_MASK")
        assertNotNull(bonzo)
        assertEquals("minecraft:player_head", bonzo.mcItemId)
        assertEquals("b80a1b6b-0bcd-36eb-8d06-554c5e8e8a92", bonzo.skullUuid)
        assertEquals("e30=", bonzo.skullTexture)

        val rampart = TextUtils.IconCache.visualTemplateFor("RAMPART_CHESTPLATE")
        assertNotNull(rampart)
        assertEquals(14626310, rampart.dyedColor)
        assertEquals("minecraft:lapis_lazuli", TextUtils.normalizeLegacyItemId("minecraft:dye", 4))
        writer.shutdown()
    }
}
