package com.tom.sblivetracker

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Objects
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AsyncStateWriter(private val baseDir: Path) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val compactGson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "sb-live-tracker-io").apply { isDaemon = true }
    }

    private val stateFile: Path = baseDir.resolve("state.json")
    private val menusFile: Path = baseDir.resolve("menus.json")
    private val islandChestsFile: Path = baseDir.resolve("island_chests.json")
    private val storagesFile: Path = baseDir.resolve("storages.json")
    private val eventsFile: Path = baseDir.resolve("events.jsonl")

    private val recentEvents = ArrayDeque<String>(MAX_EVENTS)
    private var lastStateBodyHash: Int = 0
    private var lastMenusHash: Int = 0
    private var lastIslandChestsHash: Int = 0
    private var lastStoragesHash: Int = 0
    private var initialized = false

    private fun ensureDir() {
        if (!initialized) {
            Files.createDirectories(baseDir)
            loadExistingEvents()
            initialized = true
        }
    }

    private fun loadExistingEvents() {
        if (!Files.exists(eventsFile)) return
        val lines = Files.readAllLines(eventsFile, StandardCharsets.UTF_8)
        val start = maxOf(0, lines.size - MAX_EVENTS)
        for (i in start until lines.size) {
            if (lines[i].isNotBlank()) recentEvents.addLast(lines[i])
        }
    }

    // Ecrit state.json uniquement si le contenu utile a change (dirty-check hors thread principal)
    fun submitState(snapshot: TrackerSnapshot, force: Boolean = false) {
        val bodyHash = snapshot.contentHash()
        if (!force && bodyHash == lastStateBodyHash) return
        lastStateBodyHash = bodyHash

        executor.execute {
            runCatching {
                ensureDir()
                writeAtomic(stateFile, gson.toJson(snapshot))
            }
        }
    }

    // Enregistre un menu inspecte (HOTM, Forge, Maxwell, Sacks, etc.) uniquement si modifie
    fun submitMenus(menus: Map<String, MenuSnapshot>) {
        val hash = menus.hashCode()
        if (hash == lastMenusHash) return
        lastMenusHash = hash
        val copy = LinkedHashMap(menus)

        executor.execute {
            runCatching {
                ensureDir()
                writeAtomic(menusFile, gson.toJson(copy))
            }
        }
    }

    // Charge le cache des coffres de l'ile au demarrage s'il existe
    fun loadIslandChests(): IslandChestsSnapshot? {
        if (!Files.exists(islandChestsFile)) return null
        return runCatching {
            val raw = Files.readString(islandChestsFile, StandardCharsets.UTF_8)
            gson.fromJson(raw, IslandChestsSnapshot::class.java)
        }.getOrNull()
    }

    // Sauvegarde de maniere atomique les coffres indexes sur l'ile privee
    fun submitIslandChests(snapshot: IslandChestsSnapshot, force: Boolean = false) {
        val hash = Objects.hash(snapshot.chestCount, snapshot.totalItems, snapshot.chests)
        if (!force && hash == lastIslandChestsHash) return
        lastIslandChestsHash = hash

        executor.execute {
            runCatching {
                ensureDir()
                writeAtomic(islandChestsFile, gson.toJson(snapshot))
            }
        }
    }

    // Charge les stockages joueur sauvegardes (EC, Backpacks, Coffre-fort, Forge, Sacs)
    fun loadStorages(): PlayerStoragesSnapshot? {
        if (!Files.exists(storagesFile)) return null
        return runCatching {
            val raw = Files.readString(storagesFile, StandardCharsets.UTF_8)
            gson.fromJson(raw, PlayerStoragesSnapshot::class.java)
        }.getOrNull()
    }

    // Sauvegarde de maniere atomique les stockages joueur indexes
    fun submitStorages(snapshot: PlayerStoragesSnapshot, force: Boolean = false) {
        val hash = Objects.hash(snapshot.storages.size, snapshot.storages)
        if (!force && hash == lastStoragesHash) return
        lastStoragesHash = hash

        executor.execute {
            runCatching {
                ensureDir()
                writeAtomic(storagesFile, gson.toJson(snapshot))
            }
        }
    }

    // Ajoute un evenement important dans events.jsonl en gardant le fichier borne
    fun logEvent(type: String, detail: String, extra: Map<String, Any?> = emptyMap()) {
        val payload = linkedMapOf<String, Any?>(
            "ts" to System.currentTimeMillis(),
            "type" to type,
            "detail" to detail
        )
        payload.putAll(extra)
        val line = compactGson.toJson(payload)

        executor.execute {
            runCatching {
                ensureDir()
                if (recentEvents.size >= MAX_EVENTS) recentEvents.removeFirst()
                recentEvents.addLast(line)
                writeAtomic(eventsFile, recentEvents.joinToString("\n", postfix = "\n"))
            }
        }
    }

    private fun writeAtomic(target: Path, content: String) {
        val tmp = target.resolveSibling("${target.fileName}.tmp")
        Files.writeString(tmp, content, StandardCharsets.UTF_8)
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun shutdown() {
        executor.shutdown()
        runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private companion object {
        const val MAX_EVENTS = 300
    }
}
