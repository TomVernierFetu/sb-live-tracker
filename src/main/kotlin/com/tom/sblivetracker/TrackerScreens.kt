package com.tom.sblivetracker

import com.tom.sblivetracker.ui.ConfigCategory
import com.tom.sblivetracker.ui.ConfigOption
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

    fun bind(chatTracker: ChatTracker, collector: StateCollector) {
        chatTrackerRef = chatTracker
        collectorRef = collector
    }

    private val meta = ModUiMeta(
        modId = "sb-live-tracker",
        title = "SB Live Tracker",
        accentColor = 0xFF66EE99.toInt(),
        repoUrl = "https://github.com/TomVernierFetu/sb-live-tracker",
        configTarget = "sb-live-tracker",
        tips = listOf(
            "Tape /sbtracker pour ce menu ou /sbtracker config pour aller aux options.",
            "Les fichiers state.json, menus.json et events.jsonl sont ecrits en asynchrone sans lag.",
            "Ouvre ton HOTM, Forge ou Sacks en jeu pour mettre a jour menus.json instantanement.",
            "Utilise /sbtracker status pour voir tes gains de session directement dans le chat."
        ),
        statusProvider = {
            val state = if (TrackerConfig.data.enabled) "§aActive" else "§cDesactive"
            val snap = chatTrackerRef?.sessionSnapshot()
            val session = if (snap != null) "${snap.sessionMinutes}m | ${snap.chestsOpened} coffres" else "pret"
            "§7Etat : $state §8| §7Session : §f$session"
        },
        onCheckUpdate = { onResult -> AutoUpdater.checkAsync(onResult) }
    )

    fun createMainScreen(parent: Screen?): Screen =
        ModMainScreen(parent, meta) { main -> createConfigScreen(main) }

    fun createConfigScreen(parent: Screen?): Screen {
        var updateBadge = AutoUpdater.downloadedVersion?.let { "MAJ $it prete" } ?: currentVersion()

        val categories = listOf(
            ConfigCategory(
                id = "general",
                name = "General",
                options = listOf(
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
                    ),
                    ConfigOption.Toggle(
                        title = "Activer SB Live Tracker",
                        description = "Active ou met en pause la capture de l'etat du joueur vers state.json.",
                        getter = { TrackerConfig.data.enabled },
                        setter = { TrackerConfig.data.enabled = it }
                    ),
                    ConfigOption.IntSlider(
                        title = "Intervalle de capture (s)",
                        description = "Frequence de verification des changements d'etat en secondes (dirty-check actif, ecrit uniquement si modifie).",
                        min = 1,
                        max = 10,
                        defaultValue = 2,
                        getter = { TrackerConfig.data.pollIntervalSeconds },
                        setter = { TrackerConfig.data.pollIntervalSeconds = it }
                    ),
                    ConfigOption.Action(
                        title = "Reinitialiser la config",
                        description = "Remet les options du tracker a leurs valeurs par defaut.",
                        buttonLabel = { "Reset" },
                        onPress = { TrackerConfig.resetToDefaults() }
                    )
                )
            ),
            ConfigCategory(
                id = "capture",
                name = "Donnees capturees",
                options = listOf(
                    ConfigOption.Toggle(
                        title = "Capturer l'inventaire",
                        description = "Inclut les items d'inventaire (avec IDs SkyBlock) dans state.json.",
                        getter = { TrackerConfig.data.trackInventory },
                        setter = { TrackerConfig.data.trackInventory = it }
                    ),
                    ConfigOption.Toggle(
                        title = "Capturer les menus SkyBlock",
                        description = "Enregistre automatiquement HOTM, Forge, Maxwell, Sacks et Wardrobe dans menus.json a l'ouverture.",
                        getter = { TrackerConfig.data.trackMenus },
                        setter = { TrackerConfig.data.trackMenus = it }
                    ),
                    ConfigOption.Toggle(
                        title = "Capturer les evenements chat",
                        description = "Journalise drops rares, commissions, forge et coffres dans events.jsonl.",
                        getter = { TrackerConfig.data.trackChatEvents },
                        setter = { TrackerConfig.data.trackChatEvents = it }
                    )
                )
            ),
            ConfigCategory(
                id = "session",
                name = "Session en direct",
                options = listOf(
                    ConfigOption.Info(
                        title = "Activite de session",
                        description = "Duree de session et nombre de coffres detectes depuis le lancement ou le dernier reset.",
                        badgeProvider = {
                            val s = chatTrackerRef?.sessionSnapshot()
                            if (s == null) "0m | 0" else "${s.sessionMinutes}m | ${s.chestsOpened} coffres"
                        }
                    ),
                    ConfigOption.Action(
                        title = "Sauvegarder Snapshot maintenant",
                        description = "Force l'ecriture immediate de state.json sans attendre le prochain cycle.",
                        buttonLabel = { "Flush" },
                        onPress = {
                            val mc = Minecraft.getInstance()
                            collectorRef?.onTick(mc, force = true)
                        }
                    ),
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
            ),
            ConfigCategory(
                id = "updates",
                name = "Mises a jour",
                options = listOf(
                    ConfigOption.Info(
                        title = "Statut de version",
                        description = "Version actuelle installee sur cette instance Fabric 26.2.",
                        badgeProvider = { updateBadge }
                    ),
                    ConfigOption.Action(
                        title = "Verifier les mises a jour",
                        description = "Interroge GitHub Releases pour telecharger automatiquement une nouvelle version.",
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

        return ModConfigScreen(parent, meta, categories, onSave = { TrackerConfig.save() })
    }

    private fun currentVersion(): String =
        FabricLoader.getInstance().getModContainer("sb-live-tracker").orElse(null)?.metadata?.version?.friendlyString ?: "dev"
}
