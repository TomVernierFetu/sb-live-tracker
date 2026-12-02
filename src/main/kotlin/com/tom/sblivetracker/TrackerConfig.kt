package com.tom.sblivetracker

import com.google.gson.GsonBuilder
import net.fabricmc.loader.api.FabricLoader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

data class TrackerConfigData(
    var schemaVersion: Int = 1,
    var enabled: Boolean = true,
    var pollIntervalSeconds: Int = 2,
    var trackInventory: Boolean = true,
    var trackMenus: Boolean = true,
    var trackChatEvents: Boolean = true,
    var trackIslandChests: Boolean = true,
    var trackStorages: Boolean = true,
    var highlightFoundChests: Boolean = true,
    var showRecipeHud: Boolean = true,
    var updateChannel: String = "stable"
)

object TrackerConfig {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val configPath: Path by lazy { FabricLoader.getInstance().configDir.resolve("sb-live-tracker/config.json") }

    @Volatile
    var data = TrackerConfigData()
        private set

    fun load() {
        data = loadFromPath(configPath)
    }

    internal fun loadFromPath(path: Path): TrackerConfigData {
        if (!Files.exists(path)) {
            saveToPath(path, TrackerConfigData())
            return TrackerConfigData()
        }
        val parsed = runCatching {
            val raw = Files.readString(path, StandardCharsets.UTF_8)
            parse(raw)
        }.getOrNull()
        if (parsed != null) return parsed

        runCatching {
            Files.copy(path, path.resolveSibling("${path.fileName}.corrupt.bak"), StandardCopyOption.REPLACE_EXISTING)
        }
        return TrackerConfigData()
    }

    internal fun parse(raw: String): TrackerConfigData? = runCatching {
        val loaded = gson.fromJson(raw, TrackerConfigData::class.java) ?: return null
        sanitize(loaded)
    }.getOrNull()

    private fun sanitize(loaded: TrackerConfigData): TrackerConfigData {
        val channel: String? = loaded.updateChannel
        return TrackerConfigData(
            schemaVersion = 1,
            enabled = loaded.enabled,
            pollIntervalSeconds = loaded.pollIntervalSeconds.coerceIn(1, 10),
            trackInventory = loaded.trackInventory,
            trackMenus = loaded.trackMenus,
            trackChatEvents = loaded.trackChatEvents,
            trackIslandChests = loaded.trackIslandChests,
            trackStorages = loaded.trackStorages,
            highlightFoundChests = loaded.highlightFoundChests,
            showRecipeHud = loaded.showRecipeHud,
            updateChannel = if (channel.isNullOrBlank()) "stable" else channel
        )
    }

    fun save() {
        saveToPath(configPath, data)
    }

    internal fun saveToPath(path: Path, cfg: TrackerConfigData) {
        runCatching {
            Files.createDirectories(path.parent)
            Files.writeString(path, gson.toJson(cfg), StandardCharsets.UTF_8)
        }
    }

    fun isBetaChannel(): Boolean = data.updateChannel.equals("beta", ignoreCase = true)

    fun toggleUpdateChannel(): String {
        data.updateChannel = if (isBetaChannel()) "stable" else "beta"
        save()
        return data.updateChannel
    }

    fun resetToDefaults() {
        val currentChannel = data.updateChannel
        data = TrackerConfigData(updateChannel = currentChannel)
        save()
    }
}
