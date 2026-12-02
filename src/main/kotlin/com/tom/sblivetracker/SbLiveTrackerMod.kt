package com.tom.sblivetracker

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
    private enum class PendingScreen { NONE, MAIN, CONFIG }

    private var pendingScreen = PendingScreen.NONE

    override fun onInitializeClient() {
        TrackerConfig.load()
        val outputDir = FabricLoader.getInstance().configDir.resolve("sb-live-tracker")
        val writer = AsyncStateWriter(outputDir)
        val chatTracker = ChatTracker(writer)
        val collector = StateCollector(writer, chatTracker)
        TrackerScreens.bind(chatTracker, collector)

        // Verification asynchrone des mises a jour au demarrage
        AutoUpdater.checkAsync()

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
                PendingScreen.NONE -> Unit
            }
            collector.onTick(mc)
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

        // Capture automatiquement les menus SkyBlock ouverts (HOTM, Forge, Maxwell, Sacks, etc.)
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen is AbstractContainerScreen<*>) {
                collector.onContainerOpen(screen.title.string)
            }
        }

        ClientPlayConnectionEvents.JOIN.register { _, _, mc ->
            collector.onWorldJoin()
            AutoUpdater.consumePendingNotification()?.let { ver ->
                mc.gui.hud.chat.addClientSystemMessage(
                    Component.literal("§a[SB Tracker]§f Mise a jour $ver telechargee ! Active au prochain lancement.")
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
                                "§a[SB Tracker]§f Session ${s.sessionMinutes}m | Coffres: §e${s.chestsOpened}§f | " +
                                    "Gemstone: §d+${s.gemstonePowderGained}§f (${s.gemstonePerHour}/h) | " +
                                    "Mithril: §2+${s.mithrilPowderGained}§f (${s.mithrilPerHour}/h)$glaciteSuffix"
                            )
                        )
                        1
                    })
                    .then(ClientCommands.literal("flush").executes { ctx ->
                        collector.onTick(ctx.source.client, force = true)
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Snapshot sauvegarde dans config/sb-live-tracker/state.json"))
                        1
                    })
                    .then(ClientCommands.literal("reset").executes { ctx ->
                        chatTracker.resetSession()
                        collector.onTick(ctx.source.client, force = true)
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Compteurs de session remis a zero."))
                        1
                    })
                    .then(ClientCommands.literal("update").executes { ctx ->
                        val mc = ctx.source.client
                        ctx.source.sendFeedback(Component.literal("§a[SB Tracker]§f Verification des mises a jour..."))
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
