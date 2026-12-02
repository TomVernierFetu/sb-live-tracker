package com.tom.sblivetracker

import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component

object SbLiveTrackerMod : ClientModInitializer {
    private enum class PendingScreen { NONE, MAIN, CONFIG, CHESTS, RECIPES }

    private var pendingScreen = PendingScreen.NONE
    private var pendingRecipeQuery = ""

    override fun onInitializeClient() {
        runCatching { TrackerConfig.load() }
        val outputDir = FabricLoader.getInstance().configDir.resolve("sb-live-tracker")
        val writer = AsyncStateWriter(outputDir)
        val chatTracker = ChatTracker(writer)
        val collector = StateCollector(writer, chatTracker)
        val islandChests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val recipes = RecipeTracker(writer, collector, islandChests, storages)
        runCatching { islandChests.loadExisting() }
        islandChests.registerEvents()
        runCatching { storages.loadExisting() }
        runCatching { recipes.loadPinned() }
        recipes.registerHud()
        TrackerScreens.bind(chatTracker, collector, islandChests, storages, recipes)

        // Verification asynchrone et chargement des recettes NEU apres initialisation complete de Fabric
        ClientLifecycleEvents.CLIENT_STARTED.register {
            AutoUpdater.checkAsync()
            recipes.loadRecipesAsync()
        }

        // Lecture throttlee du client sans bloquer le rendu + ouverture differee du menu
        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            when (pendingScreen) {
                PendingScreen.MAIN -> {
                    pendingScreen = PendingScreen.NONE
                    mc.gui.setScreen(TrackerScreens.createMainScreen(null))
                }
                PendingScreen.CONFIG -> {
                    pendingScreen = PendingScreen.NONE
                    mc.gui.setScreen(TrackerScreens.createConfigScreen(null))
                }
                PendingScreen.CHESTS -> {
                    pendingScreen = PendingScreen.NONE
                    TrackerScreens.createChestsScreen(null)?.let { mc.gui.setScreen(it) }
                }
                PendingScreen.RECIPES -> {
                    pendingScreen = PendingScreen.NONE
                    val q = pendingRecipeQuery
                    pendingRecipeQuery = ""
                    TrackerScreens.createRecipesScreen(null, q)?.let { mc.gui.setScreen(it) }
                }
                PendingScreen.NONE -> Unit
            }
            collector.onTick(mc)
            islandChests.onTick(mc)
            storages.onTick(mc)
        }

        // Lit l'ActionBar avant modification par les mods HUD, puis le chat normal apres filtrage
        ClientReceiveMessageEvents.ALLOW_GAME.register { message, overlay ->
            if (overlay) {
                chatTracker.onGameMessage(message.string, true)
            }
            true
        }
        ClientReceiveMessageEvents.GAME.register { message, overlay ->
            if (!overlay) {
                chatTracker.onGameMessage(message.string, false)
            }
        }

        // Capture automatiquement les menus SkyBlock, les coffres sur l'ile et les stockages joueur
        ScreenEvents.AFTER_INIT.register { mc, screen, _, _ ->
            if (screen is AbstractContainerScreen<*>) {
                collector.onContainerOpen(screen.title.string)
                islandChests.onContainerScreenOpen(mc, screen)
                storages.onContainerScreenOpen(mc, screen)
            }
        }

        ClientPlayConnectionEvents.JOIN.register { _, _, mc ->
            collector.onWorldJoin()
            AutoUpdater.consumePendingNotification()?.let { ver ->
                mc.gui.hud.chat.addClientSystemMessage(
                    Component.literal("§a[SB Tracker]§f Update $ver downloaded! Active on next launch.")
                )
            }
        }

        ClientLifecycleEvents.CLIENT_STOPPING.register {
            writer.shutdown()
        }

        // Commandes locales /sbtracker [config|status|flush|reset|update]
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            dispatcher.register(
                ClientCommands.literal("sbtracker")
                    .executes {
                        pendingScreen = PendingScreen.MAIN
                        1
                    }
                    .then(ClientCommands.literal("config").executes {
                        pendingScreen = PendingScreen.CONFIG
                        1
                    })
                    .then(ClientCommands.literal("status").executes { ctx ->
                        val s = chatTracker.sessionSnapshot()
                        val glaciteSuffix = if (s.glacitePowderGained > 0L) {
                            " | Glacite: §b+${s.glacitePowderGained}§f (${s.glacitePerHour}/h)"
                        } else {
                            ""
                        }
                        ctx.source.sendFeedback(
                            Component.literal(
                                "§a[SB Tracker]§f Session ${s.sessionMinutes}m | Chests: §e${s.chestsOpened}§f | " +
                                    "Gemstone: §d+${s.gemstonePowderGained}§f (${s.gemstonePerHour}/h) | " +
                                    "Mithril: §2+${s.mithrilPowderGained}§f (${s.mithrilPerHour}/h)$glaciteSuffix"
                            )
                        )
                        1
                    })
                    .then(ClientCommands.literal("flush").executes { ctx ->
                        collector.onTick(ctx.source.client, force = true)
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Snapshot saved to config/sb-live-tracker/state.json"))
                        1
                    })
                    .then(ClientCommands.literal("reset").executes { ctx ->
                        chatTracker.resetSession()
                        collector.onTick(ctx.source.client, force = true)
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Session counters reset."))
                        1
                    })
                    .then(ClientCommands.literal("scan").executes { ctx ->
                        val active = islandChests.toggleScanMode()
                        val msg = if (active) {
                            "§a[SB Tracker]§f 3D Scan §aENABLED§f: §cRed§f = unscanned, §aGreen§f = indexed."
                        } else {
                            "§a[SB Tracker]§f 3D Scan §cdisabled§f."
                        }
                        ctx.source.sendFeedback(Component.literal(msg))
                        1
                    })
                    .then(
                        ClientCommands.literal("chests")
                            .executes {
                                pendingScreen = PendingScreen.CHESTS
                                1
                            }
                            .then(ClientCommands.literal("info").executes { ctx ->
                                val s = islandChests.summary()
                                ctx.source.sendFeedback(
                                    Component.literal(
                                        "§a[SB Tracker]§f Island: §e${s.chestCount}§f chests | §b${s.totalItems}§f items (§7${s.uniqueItemTypes} types§f)"
                                    )
                                )
                                s.totalsByItem.take(5).forEach { item ->
                                    val first = item.chests.firstOrNull()
                                    val loc = if (first != null) " (${first.x}, ${first.y}, ${first.z})" else ""
                                    ctx.source.sendFeedback(
                                        Component.literal("  §7- §ex${item.totalCount} §f${item.name}§8$loc")
                                    )
                                }
                                1
                            })
                    )
                    .then(ClientCommands.literal("storage").executes {
                        pendingScreen = PendingScreen.CHESTS
                        1
                    })
                    .then(ClientCommands.literal("ae2").executes {
                        pendingScreen = PendingScreen.CHESTS
                        1
                    })
                    .then(
                        ClientCommands.literal("recipes")
                            .executes {
                                pendingRecipeQuery = ""
                                pendingScreen = PendingScreen.RECIPES
                                1
                            }
                            .then(
                                ClientCommands.literal("reload")
                                    .executes { ctx ->
                                        recipes.loadRecipesAsync(forceReload = true)
                                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Refreshing & checking NEU recipe updates..."))
                                        1
                                    }
                            )
                            .then(
                                ClientCommands.argument("query", StringArgumentType.greedyString())
                                    .executes { ctx ->
                                        pendingRecipeQuery = StringArgumentType.getString(ctx, "query")
                                        pendingScreen = PendingScreen.RECIPES
                                        1
                                    }
                            )
                    )
                    .then(ClientCommands.literal("craft").executes {
                        pendingRecipeQuery = ""
                        pendingScreen = PendingScreen.RECIPES
                        1
                    })
                    .then(
                        ClientCommands.literal("find")
                            .then(
                                ClientCommands.argument("query", StringArgumentType.greedyString())
                                    .executes { ctx ->
                                        val query = StringArgumentType.getString(ctx, "query")
                                        val catalog = storages.buildUnifiedCatalog(ctx.source.client, islandChests)
                                        val q = query.trim().lowercase()
                                        val matches = catalog.filter {
                                            it.name.lowercase().contains(q) || it.skyblockId.lowercase().contains(q)
                                        }
                                        val chestKeys = matches.flatMap { it.islandChestKeys }.distinct()
                                        val wpLabel = matches.firstOrNull()?.name ?: query.trim()
                                        islandChests.highlightChests(chestKeys, wpLabel)
                                        if (matches.isEmpty()) {
                                            ctx.source.sendFeedback(
                                                Component.literal("§a[SB Tracker]§f No items found for §e$query§f across indexed storage.")
                                            )
                                        } else {
                                            val suffix = if (chestKeys.isNotEmpty()) " (waypoint active for 30s)" else ""
                                            ctx.source.sendFeedback(
                                                Component.literal("§a[SB Tracker]§f Results for §b$query§f$suffix:")
                                            )
                                            matches.take(8).forEach { item ->
                                                val locs = item.sources.take(3).joinToString(", ") {
                                                    "${it.category.badgeColor}[${it.sourceLabel} x${it.count}]"
                                                }
                                                ctx.source.sendFeedback(
                                                    Component.literal("  §ex${item.totalCount} §f${item.name} §7-> $locs")
                                                )
                                            }
                                        }
                                        1
                                    }
                            )
                    )
                    .then(ClientCommands.literal("clearfind").executes { ctx ->
                        islandChests.clearFindHighlights()
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Waypoints cleared."))
                        1
                    })
                    .then(ClientCommands.literal("update").executes { ctx ->
                        val mc = ctx.source.client
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Checking for updates..."))
                        AutoUpdater.checkAsync { msg ->
                            mc.execute {
                                mc.gui.hud.chat.addClientSystemMessage(Component.literal("§a[SB Tracker]§f $msg"))
                            }
                        }
                        1
                    })
            )
        }
    }
}
