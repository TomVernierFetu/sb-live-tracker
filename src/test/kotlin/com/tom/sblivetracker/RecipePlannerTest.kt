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
    fun `standalone NEU repo meta cooldown, zip sync, and hot reload work cleanly`() {
        val tempRoot = Files.createTempDirectory("neu-sync-test")
        val itemsDir = tempRoot.resolve("items")
        val metaFile = tempRoot.resolve(".repo_meta.json")
        Files.createDirectories(itemsDir)
        Files.writeString(itemsDir.resolve("OLD_REMOVED_ITEM.json"), """{"internalname":"OLD_REMOVED_ITEM"}""")

        val ioDir = Files.createTempDirectory("neu-sync-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)

        // Creation d'une archive zip en memoire contenant 1 nouvel item
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("NotEnoughUpdates-REPO-master/items/NEW_ITEM.json"))
            zos.write("""{"internalname":"NEW_ITEM","displayname":"§aNew Item","recipe":{"A1":"COBBLESTONE:8"}}""".toByteArray())
            zos.closeEntry()
        }

        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(baos.toByteArray())).use { zis ->
            val extracted = tracker.extractNeuItemsFromZip(zis, itemsDir)
            assertEquals(1, extracted)
        }
        assertTrue(Files.exists(itemsDir.resolve("NEW_ITEM.json")))
        assertFalse(Files.exists(itemsDir.resolve("OLD_REMOVED_ITEM.json")))

        val genBefore = tracker.repoGeneration
        assertEquals(1, tracker.loadFromDirectory(itemsDir))
        assertTrue(tracker.repoGeneration > genBefore)

        val now = 1_750_000_000_000L
        val meta = NeuRepoMeta(commitSha = "abc1234", lastCheckEpochMs = now, recipeCount = 1)
        tracker.writeRepoMeta(metaFile, meta)
        assertEquals(meta, tracker.readRepoMeta(metaFile))

        assertFalse(tracker.shouldCheckRemoteUpdate(meta, now + 60_000L, force = false))
        assertTrue(tracker.shouldCheckRemoteUpdate(meta, now + 60_000L, force = true))
        assertTrue(tracker.shouldCheckRemoteUpdate(meta, now + RecipeTracker.AUTO_UPDATE_INTERVAL_MS, force = false))
        assertTrue(tracker.shouldCheckRemoteUpdate(NeuRepoMeta(), now, force = false))
        writer.shutdown()
    }
}
