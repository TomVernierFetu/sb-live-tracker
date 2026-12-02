package com.tom.sblivetracker

import com.tom.sblivetracker.ui.ConfigCategory
import com.tom.sblivetracker.ui.ConfigNode
import com.tom.sblivetracker.ui.ConfigOption
import com.tom.sblivetracker.ui.IslandChestsScreen
import com.tom.sblivetracker.ui.ModConfigScreen
import com.tom.sblivetracker.ui.ModMainScreen
import com.tom.sblivetracker.ui.ModUiMeta
import com.tom.sblivetracker.ui.RecipesScreen
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

object TrackerScreens {
    @Volatile
    private var chatTrackerRef: ChatTracker? = null

    @Volatile
    private var collectorRef: StateCollector? = null

    @Volatile
    private var islandChestsRef: IslandChestTracker? = null

    @Volatile
    private var storagesRef: StorageTracker? = null

    @Volatile
    private var recipesRef: RecipeTracker? = null

    fun bind(
        chatTracker: ChatTracker,
        collector: StateCollector,
        islandChests: IslandChestTracker,
        storages: StorageTracker,
        recipes: RecipeTracker
    ) {
        chatTrackerRef = chatTracker
        collectorRef = collector
        islandChestsRef = islandChests
        storagesRef = storages
        recipesRef = recipes
    }

    private val meta = ModUiMeta(
        modId = "sb-live-tracker",
        title = "SB Live Tracker",
        accentColor = 0xFF66EE99.toInt(),
        repoUrl = "https://github.com/TomVernierFetu/sb-live-tracker",
        configTarget = "sb-live-tracker",
        tips = listOf(
            "Type /sbtracker for this menu or /sbtracker config to jump straight to settings.",
            "Type /sbtracker storage (or /sbtracker chests) to open the unified Storage UI.",
            "Type /sbtracker recipes (or /sbtracker craft) to plan SkyBlock & Forge recipes.",
            "Type /sbtracker scan on your Private Island to highlight unscanned chests in red.",
            "Type /sbtracker status to print your live powder & chest session rates in chat."
        ),
        statusProvider = {
            val state = if (TrackerConfig.data.enabled) "§aEnabled" else "§cDisabled"
            "§7Status: $state"
        },
        onCheckUpdate = { onResult -> AutoUpdater.checkAsync(onResult) }
    )

    fun createMainScreen(parent: Screen?): Screen =
        ModMainScreen(parent, meta) { main -> createConfigScreen(main) }

    fun createChestsScreen(parent: Screen?): Screen? {
        val tracker = islandChestsRef ?: return null
        val storages = storagesRef ?: return null
        return IslandChestsScreen(parent, tracker, storages)
    }

    fun createRecipesScreen(parent: Screen?, query: String = ""): Screen? {
        val recipes = recipesRef ?: return null
        val tracker = islandChestsRef ?: return null
        val storages = storagesRef ?: return null
        return RecipesScreen(parent, recipes, tracker, storages, query)
    }

    fun createConfigScreen(parent: Screen?): Screen {
        var updateBadge = AutoUpdater.downloadedVersion?.let { "Update $it ready" } ?: currentVersion()

        val categories = listOf(
            ConfigCategory(
                id = "general",
                name = "General",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "SB Live Tracker Main Menu",
                            description = "Open the main home screen with quick shortcuts to config folder, logs and GitHub.",
                            buttonLabel = { "Open" },
                            onPress = {
                                val mc = Minecraft.getInstance()
                                if (parent is ModMainScreen) {
                                    mc.gui.setScreen(parent)
                                } else {
                                    mc.gui.setScreen(createMainScreen(parent))
                                }
                            }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable SB Live Tracker",
                            description = "Master switch for live player state and storage snapshots.",
                            getter = { TrackerConfig.data.enabled },
                            setter = { TrackerConfig.data.enabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.IntSlider(
                            title = "Capture Interval (s)",
                            description = "State polling interval in seconds (dirty-check active, writes only when changed).",
                            min = 1,
                            max = 10,
                            defaultValue = 2,
                            getter = { TrackerConfig.data.pollIntervalSeconds },
                            setter = { TrackerConfig.data.pollIntervalSeconds = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Reset Config",
                            description = "Restore all tracker settings to their default values.",
                            buttonLabel = { "Reset" },
                            onPress = { TrackerConfig.resetToDefaults() }
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "tracker",
                name = "Tracker",
                nodes = listOf(
                    ConfigNode.Group(
                        id = "capture",
                        title = "Captured Data",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Track Inventory",
                                    description = "Include player inventory items (with SkyBlock IDs) in state.json.",
                                    getter = { TrackerConfig.data.trackInventory },
                                    setter = { TrackerConfig.data.trackInventory = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Track SkyBlock Menus",
                                    description = "Automatically record HOTM, Forge, Maxwell, Sacks and Wardrobe into menus.json when opened.",
                                    getter = { TrackerConfig.data.trackMenus },
                                    setter = { TrackerConfig.data.trackMenus = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Track Chat Events",
                                    description = "Log rare drops, commissions, forge completions and chests into events.jsonl.",
                                    getter = { TrackerConfig.data.trackChatEvents },
                                    setter = { TrackerConfig.data.trackChatEvents = it }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "island_chests",
                        title = "Storage & Island Chests",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Open Storage UI",
                                    description = "Browse all items across Island Chests, Ender Chest, Backpacks, Vault, Sacks, Inventory and Forge.",
                                    buttonLabel = { "Open" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createChestsScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Open Recipe Tracker",
                                    description = "Browse SkyBlock Crafting & Forge recipes and track missing ingredients against all your storage.",
                                    buttonLabel = { "Open" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createRecipesScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Pinned Recipe HUD",
                                    description = "Display your pinned craft recipe and live missing materials on screen while playing.",
                                    getter = { TrackerConfig.data.showRecipeHud },
                                    setter = { TrackerConfig.data.showRecipeHud = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Index Island Chests (/is)",
                                    description = "Automatically update island_chests.json whenever you open or modify a chest on Private Island.",
                                    getter = { TrackerConfig.data.trackIslandChests },
                                    setter = { TrackerConfig.data.trackIslandChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Index EC, Backpacks, Vault & Sacks",
                                    description = "Automatically index Ender Chest, Backpacks, Personal Vault, Forge, Wardrobe and live Sacks.",
                                    getter = { TrackerConfig.data.trackStorages },
                                    setter = { TrackerConfig.data.trackStorages = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Indexed Storage Pages",
                                    description = "Captured EC/BP/Vault/Forge containers and active Sack entries.",
                                    badgeProvider = {
                                        val s = storagesRef?.statsSummary()
                                        if (s == null) "0" else "${s.first} pages | ${s.second} sacks"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "3D Waypoint & Highlight",
                                    description = "Draw a 3D waypoint beam and chest highlight when locating items for 30s.",
                                    getter = { TrackerConfig.data.highlightFoundChests },
                                    setter = { TrackerConfig.data.highlightFoundChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Indexed Island Chests",
                                    description = "Total chests and items currently indexed on your Private Island.",
                                    badgeProvider = {
                                        val s = islandChestsRef?.summary()
                                        if (s == null) "0 chests" else "${s.chestCount} chests | ${s.totalItems}"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Visual 3D Scan Mode",
                                    description = "Highlight unscanned chests in red and indexed chests in green on your island.",
                                    buttonLabel = { if (islandChestsRef?.scanModeEnabled == true) "ON" else "OFF" },
                                    onPress = { islandChestsRef?.toggleScanMode() }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Clear Island Chest Cache",
                                    description = "Reset island_chests.json to re-index your island from scratch.",
                                    buttonLabel = { "Reset" },
                                    onPress = { islandChestsRef?.clearCache() }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "session",
                        title = "Live Session",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Session Activity",
                                    description = "Session duration and powder chests detected since launch or last reset.",
                                    badgeProvider = {
                                        val s = chatTrackerRef?.sessionSnapshot()
                                        if (s == null) "0m | 0" else "${s.sessionMinutes}m | ${s.chestsOpened} chests"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Flush Snapshot Now",
                                    description = "Force an immediate write of state.json without waiting for the next cycle.",
                                    buttonLabel = { "Flush" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        collectorRef?.onTick(mc, force = true)
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Reset Session Counters",
                                    description = "Reset session duration, chest count and powder/h counters.",
                                    buttonLabel = { "Reset" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        chatTrackerRef?.resetSession()
                                        collectorRef?.onTick(mc, force = true)
                                    }
                                )
                            )
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "updates",
                name = "Updates",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Info(
                            title = "Version Status",
                            description = "Currently installed mod version on Fabric 26.2.",
                            badgeProvider = { updateBadge }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Cycle(
                            title = "Update Channel",
                            description = "Stable: validated releases only. Beta: also receives test (-beta) builds.",
                            valueLabel = { if (TrackerConfig.isBetaChannel()) "Beta" else "Stable" },
                            onCycle = { TrackerConfig.toggleUpdateChannel() }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Check for Updates",
                            description = "Check GitHub Releases for the selected channel and download if newer.",
                            buttonLabel = { "Check" },
                            onPress = {
                                updateBadge = "Checking..."
                                AutoUpdater.checkAsync { msg ->
                                    Minecraft.getInstance().execute {
                                        updateBadge = AutoUpdater.downloadedVersion?.let { "Update $it ready" }
                                            ?: if (msg.contains("up to date", ignoreCase = true)) "Up to date" else "Error"
                                    }
                                }
                            }
                        )
                    )
                )
            )
        )

        return ModConfigScreen(parent, meta, categories, onSave = { TrackerConfig.save() })
    }

    private fun currentVersion(): String =
        FabricLoader.getInstance().getModContainer("sb-live-tracker").orElse(null)?.metadata?.version?.friendlyString ?: "dev"
}
