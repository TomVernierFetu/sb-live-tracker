package com.tom.sblivetracker

import com.google.gson.GsonBuilder
import net.fabricmc.loader.api.FabricLoader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

data class TrackerConfigData(
    var enabled: Boolean = true,
    var pollIntervalSeconds: Int = 2,
    var trackInventory: Boolean = true,
    var trackMenus: Boolean = true,
    var trackChatEvents: Boolean = true,
    var trackIslandChests: Boolean = true,
    var trackStorages: Boolean = true,
    var highlightFoundChests: Boolean = true,
    var updateChannel: String = "stable"
)

object TrackerConfig {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val configPath: Path = FabricLoader.getInstance().configDir.resolve("sb-live-tracker/config.json")

    @Volatile
    var data = TrackerConfigData()
        private set

    fun load() {
        if (!Files.exists(configPath)) {
            save()
            return
        }
        runCatching {
            val raw = Files.readString(configPath, StandardCharsets.UTF_8)
            gson.fromJson(raw, TrackerConfigData::class.java)?.let {
                it.pollIntervalSeconds = it.pollIntervalSeconds.coerceIn(1, 10)
                val channel: String? = it.updateChannel
                it.updateChannel = channel ?: "stable"
                data = it
            }
        }
    }

    fun save() {
        runCatching {
            Files.createDirectories(configPath.parent)
            Files.writeString(configPath, gson.toJson(data), StandardCharsets.UTF_8)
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
