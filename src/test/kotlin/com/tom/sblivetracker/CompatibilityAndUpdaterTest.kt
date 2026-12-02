package com.tom.sblivetracker

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompatibilityAndUpdaterTest {

    @Test
    fun `legacy island_chests json without mcItemId or lore deserializes cleanly without NPE`() {
        val dir = Files.createTempDirectory("sb-tracker-test-chests")
        val legacyJson = """
            {
              "updatedAtMs": 1700000000000,
              "playerName": "TestPlayer",
              "chestCount": 1,
              "totalItems": 64,
              "uniqueItemTypes": 1,
              "chests": {
                "10,65,-20": {
                  "key": "10,65,-20",
                  "x": 10, "y": 65, "z": -20,
                  "chestType": "double_chest",
                  "title": "Large Chest",
                  "scannedAtMs": 1700000000000,
                  "items": [
                    { "slot": 0, "name": "Sludge Juice", "skyblockId": "SLUDGE_JUICE", "count": 64 },
                    { "slot": 1, "name": null, "skyblockId": null, "count": 1, "lore": null, "mcItemId": null }
                  ]
                }
              },
              "totalsByItem": [
                { "skyblockId": "SLUDGE_JUICE", "name": "Sludge Juice", "totalCount": 64, "chests": [] }
              ]
            }
        """.trimIndent()
        Files.writeString(dir.resolve("island_chests.json"), legacyJson)

        val writer = AsyncStateWriter(dir)
        val loaded = writer.loadIslandChests()
        assertNotNull(loaded)
        assertEquals(1, loaded.schemaVersion)
        assertEquals(1, loaded.chests.size)
        val firstChest = loaded.chests["10,65,-20"]!!
        // Doit supporter hashCode() et toString() sans NullPointerException sur mcItemId/lore
        assertTrue(firstChest.items.hashCode() != 0 || firstChest.items.hashCode() == 0)
        assertEquals("", firstChest.items[0].mcItemId)
        assertEquals("", firstChest.items[1].name)
        assertEquals(0, firstChest.items[1].lore.size)
        writer.submitIslandChests(loaded, force = true)
        writer.shutdown()
    }

    @Test
    fun `corrupt island_chests json backs up file and never crashes startup`() {
        val dir = Files.createTempDirectory("sb-tracker-corrupt")
        Files.writeString(dir.resolve("island_chests.json"), "{ invalid json !!!")
        val writer = AsyncStateWriter(dir)
        val loaded = writer.loadIslandChests()
        assertNull(loaded)
        assertTrue(Files.exists(dir.resolve("island_chests.json.corrupt.bak")))
        writer.shutdown()
    }

    @Test
    fun `legacy storages json with missing fields deserializes safely`() {
        val dir = Files.createTempDirectory("sb-tracker-storages")
        val raw = """
            {
              "playerName": null,
              "storages": {
                "ec_1": {
                  "key": "ec_1",
                  "category": "ENDER_CHEST",
                  "label": "EC 1",
                  "title": "Ender Chest (1/4)",
                  "updatedAtMs": 123,
                  "items": [ { "slot": 9, "name": "Terminator", "skyblockId": "TERMINATOR", "count": 1 } ]
                }
              }
            }
        """.trimIndent()
        Files.writeString(dir.resolve("storages.json"), raw)
        val writer = AsyncStateWriter(dir)
        val loaded = writer.loadStorages()
        assertNotNull(loaded)
        assertEquals(1, loaded.schemaVersion)
        assertEquals("", loaded.playerName)
        assertEquals("", loaded.storages["ec_1"]!!.items[0].mcItemId)
        writer.shutdown()
    }

    @Test
    fun `config handles legacy empty json, out of bounds values, and corrupt backups`() {
        val dir = Files.createTempDirectory("sb-tracker-cfg")
        val cfgPath = dir.resolve("config.json")
        Files.writeString(cfgPath, """{"enabled": false, "pollIntervalSeconds": 99, "updateChannel": null}""")
        val cfg = TrackerConfig.loadFromPath(cfgPath)
        assertFalse(cfg.enabled)
        assertEquals(10, cfg.pollIntervalSeconds)
        assertEquals("stable", cfg.updateChannel)
        assertEquals(1, cfg.schemaVersion)

        Files.writeString(cfgPath, "{ broken")
        val fallback = TrackerConfig.loadFromPath(cfgPath)
        assertTrue(fallback.enabled)
        assertEquals("stable", fallback.updateChannel)
        assertTrue(Files.exists(dir.resolve("config.json.corrupt.bak")))
    }

    @Test
    fun `item classifier splits enchanted books and potions cleanly`() {
        val (k1, n1) = TextUtils.classifyItemGroup(
            "ENCHANTED_BOOK",
            "Enchanted Book",
            listOf("Combinable in Anvil", "Flowstate I")
        )
        val (k2, n2) = TextUtils.classifyItemGroup(
            "ENCHANTED_BOOK",
            "Enchanted Book",
            listOf("Wisdom I")
        )
        assertTrue(k1 != k2)
        assertEquals("Enchanted Book (Flowstate I)", n1)
        assertEquals("Enchanted Book (Wisdom I)", n2)

        val (p1, _) = TextUtils.classifyItemGroup("POTION", "Dungeon VII Potion", emptyList())
        val (p2, _) = TextUtils.classifyItemGroup("POTION", "Fishing XP Boost II Potion", emptyList())
        assertTrue(p1 != p2)
    }

    @Test
    fun `semver comparison and cleanupOldJars respect beta, stable and newer jars`() {
        assertTrue(AutoUpdater.compareSemver("v1.6.0-beta.2", "1.6.0-beta.1+26.2") > 0)
        assertTrue(AutoUpdater.compareSemver("v1.6.0", "1.6.0-beta.9+26.2") > 0)
        assertEquals(0, AutoUpdater.compareSemver("v1.6.0+26.2", "1.6.0"))

        val tags = """[{"name":"v1.6.0-beta.2"},{"name":"v1.5.0"},{"name":"v1.4.0"}]"""
        assertEquals("v1.5.0", AutoUpdater.selectBestTag(tags, includeBeta = false))
        assertEquals("v1.6.0-beta.2", AutoUpdater.selectBestTag(tags, includeBeta = true))

        val modsDir = Files.createTempDirectory("sb-tracker-mods")
        val oldJar = Files.createFile(modsDir.resolve("sb-live-tracker-1.5.0+26.2.jar"))
        val curJar = Files.createFile(modsDir.resolve("sb-live-tracker-1.6.0-beta.2+26.2.jar"))
        val newerJar = Files.createFile(modsDir.resolve("sb-live-tracker-1.6.0+26.2.jar"))
        val partFile = Files.createFile(modsDir.resolve("sb-live-tracker-1.6.0.jar.part"))

        AutoUpdater.cleanupOldJars(modsDir, curJar)
        assertFalse(Files.exists(oldJar))
        assertFalse(Files.exists(partFile))
        assertTrue(Files.exists(curJar))
        assertTrue(Files.exists(newerJar))
    }
}
