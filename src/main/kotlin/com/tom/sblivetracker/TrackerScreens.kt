package com.tom.sblivetracker

import com.tom.sblivetracker.ui.ConfigCategory
import com.tom.sblivetracker.ui.ConfigNode
import com.tom.sblivetracker.ui.ConfigOption
import com.tom.sblivetracker.ui.IslandChestsScreen
import com.tom.sblivetracker.ui.ModConfigScreen
import com.tom.sblivetracker.ui.ModMainScreen
import com.tom.sblivetracker.ui.ModUiMeta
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

    fun bind(
        chatTracker: ChatTracker,
        collector: StateCollector,
        islandChests: IslandChestTracker,
        storages: StorageTracker
    ) {
        chatTrackerRef = chatTracker
        collectorRef = collector
        islandChestsRef = islandChests
        storagesRef = storages
    }

    private val meta = ModUiMeta(
        modId = "sb-live-tracker",
        title = "SB Live Tracker",
        accentColor = 0xFF66EE99.toInt(),
        repoUrl = "https://github.com/TomVernierFetu/sb-live-tracker",
        configTarget = "sb-live-tracker",
        tips = listOf(
            "Tape /sbtracker pour ce menu ou /sbtracker config pour aller aux options.",
            "Sur ton ile (/is), chaque coffre ouvert est indexe en direct dans island_chests.json.",
            "Tape /sbtracker scan pour voir en rouge les coffres pas encore ouverts, ou /sbtracker find <nom>.",
            "Utilise /sbtracker status pour voir tes gains de session directement dans le chat."
        ),
        statusProvider = {
            val state = if (TrackerConfig.data.enabled) "§aActive" else "§cDesactive"
            "§7Etat : $state"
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

    fun createConfigScreen(parent: Screen?): Screen {
        var updateBadge = AutoUpdater.downloadedVersion?.let { "MAJ $it prete" } ?: currentVersion()

        val categories = listOf(
            ConfigCategory(
                id = "general",
                name = "General",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "SB Live Tracker Menu Principal",
                            description = "Ouvre l'ecran d'accueil general avec acces rapide au dossier config/sb-live-tracker et GitHub.",
                            buttonLabel = { "Ouvrir" },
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
                            title = "Activer SB Live Tracker",
                            description = "Active ou met en pause la capture de l'etat du joueur vers state.json.",
                            getter = { TrackerConfig.data.enabled },
                            setter = { TrackerConfig.data.enabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.IntSlider(
                            title = "Intervalle de capture (s)",
                            description = "Frequence de verification des changements d'etat en secondes (dirty-check actif, ecrit uniquement si modifie).",
                            min = 1,
                            max = 10,
                            defaultValue = 2,
                            getter = { TrackerConfig.data.pollIntervalSeconds },
                            setter = { TrackerConfig.data.pollIntervalSeconds = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Reinitialiser la config",
                            description = "Remet les options du tracker a leurs valeurs par defaut.",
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
                        title = "Donnees capturees",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Capturer l'inventaire",
                                    description = "Inclut les items d'inventaire (avec IDs SkyBlock) dans state.json.",
                                    getter = { TrackerConfig.data.trackInventory },
                                    setter = { TrackerConfig.data.trackInventory = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Capturer les menus SkyBlock",
                                    description = "Enregistre automatiquement HOTM, Forge, Maxwell, Sacks et Wardrobe dans menus.json a l'ouverture.",
                                    getter = { TrackerConfig.data.trackMenus },
                                    setter = { TrackerConfig.data.trackMenus = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Capturer les evenements chat",
                                    description = "Journalise drops rares, commissions, forge et coffres dans events.jsonl.",
                                    getter = { TrackerConfig.data.trackChatEvents },
                                    setter = { TrackerConfig.data.trackChatEvents = it }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "island_chests",
                        title = "Coffres de l'ile (/is)",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Terminal Stockage AE2",
                                    description = "Ouvre l'interface AE2 unifiee : Coffres de l'ile, EC, Backpacks, Coffre-fort, Sacks, Inventaire et Forge.",
                                    buttonLabel = { "Ouvrir" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createChestsScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Indexer les coffres de l'ile",
                                    description = "Met a jour island_chests.json automatiquement a chaque ouverture ou modification d'un coffre sur Private Island.",
                                    getter = { TrackerConfig.data.trackIslandChests },
                                    setter = { TrackerConfig.data.trackIslandChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Indexer EC, BP, Vault & Sacs",
                                    description = "Enregistre automatiquement Ender Chest, Backpacks, Coffre-fort, Forge, Wardrobe et lit les Sacks.",
                                    getter = { TrackerConfig.data.trackStorages },
                                    setter = { TrackerConfig.data.trackStorages = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Stockages indexes",
                                    description = "Pages EC/BP/Vault/Forge capturees + entrees de Sacks actives.",
                                    badgeProvider = {
                                        val s = storagesRef?.statsSummary()
                                        if (s == null) "0" else "${s.first} pages | ${s.second} sacks"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Surlignage 3D (Scan & Find)",
                                    description = "Surligne en cyan les coffres trouves via /sbtracker find <item>.",
                                    getter = { TrackerConfig.data.highlightFoundChests },
                                    setter = { TrackerConfig.data.highlightFoundChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Coffres indexes",
                                    description = "Nombre total de coffres et d'items connus sur votre Private Island.",
                                    badgeProvider = {
                                        val s = islandChestsRef?.summary()
                                        if (s == null) "0 coffre" else "${s.chestCount} coffres | ${s.totalItems}"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Mode Scan Visuel",
                                    description = "Affiche en rouge les coffres pas encore ouverts sur l'ile et en vert ceux deja indexes.",
                                    buttonLabel = { if (islandChestsRef?.scanModeEnabled == true) "Actif" else "Inactif" },
                                    onPress = { islandChestsRef?.toggleScanMode() }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Vider le cache des coffres",
                                    description = "Reinitialise island_chests.json pour refaire un inventaire propre.",
                                    buttonLabel = { "Reset" },
                                    onPress = { islandChestsRef?.clearCache() }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "session",
                        title = "Session en direct",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Activite de session",
                                    description = "Duree de session et nombre de coffres detectes depuis le lancement ou le dernier reset.",
                                    badgeProvider = {
                                        val s = chatTrackerRef?.sessionSnapshot()
                                        if (s == null) "0m | 0" else "${s.sessionMinutes}m | ${s.chestsOpened} coffres"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Sauvegarder Snapshot maintenant",
                                    description = "Force l'ecriture immediate de state.json sans attendre le prochain cycle.",
                                    buttonLabel = { "Flush" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        collectorRef?.onTick(mc, force = true)
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Remettre a zero la session",
                                    description = "Reinitialise les compteurs de session (coffres, powder/h, duree).",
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
                name = "Mises a jour",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Info(
                            title = "Statut de version",
                            description = "Version actuelle installee sur cette instance Fabric 26.2.",
                            badgeProvider = { updateBadge }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Cycle(
                            title = "Canal de mise a jour",
                            description = "Stable : uniquement les versions validees. Beta : recoit aussi les builds de test (-beta) des qu'ils sortent.",
                            valueLabel = { if (TrackerConfig.isBetaChannel()) "Beta" else "Stable" },
                            onCycle = { TrackerConfig.toggleUpdateChannel() }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Verifier les mises a jour",
                            description = "Interroge GitHub Releases selon le canal choisi et telecharge la derniere version disponible.",
                            buttonLabel = { "Verifier" },
                            onPress = {
                                updateBadge = "Verification..."
                                AutoUpdater.checkAsync { msg ->
                                    Minecraft.getInstance().execute {
                                        updateBadge = AutoUpdater.downloadedVersion?.let { "MAJ $it prete" }
                                            ?: if (msg.contains("a jour", ignoreCase = true)) "A jour" else "Erreur"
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
