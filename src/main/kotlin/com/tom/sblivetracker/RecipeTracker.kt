package com.tom.sblivetracker

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.resources.Identifier
import java.io.BufferedInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.math.min

enum class RecipeKind(val label: String) {
    CRAFTING("Craft"),
    FORGE("Forge")
}

data class RecipeIngredient(
    val skyblockId: String,
    val count: Int
)

data class SkyblockRecipe(
    val skyblockId: String,
    val displayName: String,
    val mcItemId: String,
    val kind: RecipeKind,
    val outputCount: Int,
    val durationSeconds: Int,
    val ingredients: List<RecipeIngredient>
)

data class PinnedRecipeEntry(
    val skyblockId: String,
    val amount: Int = 1
)

data class TrackedRecipesSnapshot(
    val schemaVersion: Int = 1,
    val pinned: List<PinnedRecipeEntry> = emptyList()
)

enum class CraftNodeStatus { READY, CRAFTABLE, MISSING }

data class CraftPlanNode(
    val depth: Int,
    val skyblockId: String,
    val displayName: String,
    val mcItemId: String,
    val neededCount: Long,
    val directStockCount: Long,
    val totalStockCount: Long,
    val status: CraftNodeStatus,
    val recipeKind: RecipeKind?,
    val sources: List<StorageSourceRef>,
    val islandChestKeys: List<String>
)

data class RawMaterialNeed(
    val skyblockId: String,
    val displayName: String,
    val mcItemId: String,
    val totalNeeded: Long,
    val directStock: Long,
    val missing: Long,
    val sources: List<StorageSourceRef>,
    val islandChestKeys: List<String>
)

data class CraftPlan(
    val recipe: SkyblockRecipe,
    val targetAmount: Int,
    val nodes: List<CraftPlanNode>,
    val rawMaterials: List<RawMaterialNeed>,
    val allReady: Boolean
)

data class NeuRepoMeta(
    val commitSha: String = "",
    val lastCheckEpochMs: Long = 0L,
    val recipeCount: Int = 0
)

class RecipeTracker(
    private val writer: AsyncStateWriter,
    private val collector: StateCollector,
    private val islandChests: IslandChestTracker,
    private val storages: StorageTracker
) {
    companion object {
        const val AUTO_UPDATE_INTERVAL_MS = 6L * 3600L * 1000L
        private const val NEU_COMMIT_API = "https://api.github.com/repos/NotEnoughUpdates/NotEnoughUpdates-REPO/commits/master"
        private const val NEU_ARCHIVE_ZIP = "https://github.com/NotEnoughUpdates/NotEnoughUpdates-REPO/archive/refs/heads/master.zip"
    }

    enum class RepoState { IDLE, LOADING, READY, NOT_FOUND, ERROR }

    private val recipes = LinkedHashMap<String, SkyblockRecipe>()
    private val itemNames = HashMap<String, String>()
    private val itemMcIds = HashMap<String, String>()
    private val pinnedRecipes = ArrayList<PinnedRecipeEntry>()

    @Volatile
    var repoState: RepoState = RepoState.IDLE
        private set

    @Volatile
    var statusDetail: String = "Not loaded"
        private set

    @Volatile
    var repoGeneration: Int = 0
        private set

    private val loadingFlag = AtomicBoolean(false)

    private var cachedHudPlan: CraftPlan? = null
    private var cachedHudGeneration = -1
    private var lastHudRefreshMs = 0L

    fun loadPinned() {
        val loaded = writer.loadTrackedRecipes()
        pinnedRecipes.clear()
        pinnedRecipes.addAll(loaded.pinned)
    }

    fun registerHud() {
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("sb-live-tracker", "recipe_tracker_hud"),
            ::renderHud
        )
    }

    fun loadRecipesAsync(forceReload: Boolean = false) {
        if (!forceReload && recipes.isNotEmpty()) {
            repoState = RepoState.READY
            return
        }
        if (!loadingFlag.compareAndSet(false, true)) return
        if (recipes.isEmpty()) {
            repoState = RepoState.LOADING
            statusDetail = "Loading NEU recipes..."
        } else {
            statusDetail = "Refreshing NEU..."
        }
        Thread({
            try {
                val gameDir = FabricLoader.getInstance().gameDir
                val configDir = FabricLoader.getInstance().configDir
                val externalDir = findExternalItemsDir(gameDir)
                val standaloneRoot = configDir.resolve("sb-live-tracker/neu-repo")
                val standaloneItemsDir = standaloneRoot.resolve("items")
                val metaFile = standaloneRoot.resolve(".repo_meta.json")

                if (externalDir != null) {
                    val count = loadFromDirectory(externalDir)
                    repoState = if (count > 0) RepoState.READY else RepoState.NOT_FOUND
                    statusDetail = if (count > 0) "$count recipes loaded" else "0 recipes found"
                    return@Thread
                }

                // Mode autonome: charge le cache local tout de suite puis verifie GitHub en silence
                var loadedCount = if (hasItemJsons(standaloneItemsDir)) loadFromDirectory(standaloneItemsDir) else 0
                if (loadedCount > 0) {
                    repoState = RepoState.READY
                    statusDetail = "$loadedCount recipes loaded"
                }

                val meta = readRepoMeta(metaFile)
                val now = System.currentTimeMillis()
                if (loadedCount == 0 || shouldCheckRemoteUpdate(meta, now, forceReload)) {
                    val synced = syncStandaloneRepo(standaloneItemsDir, metaFile, loadedCount, forceReload)
                    if (!synced && loadedCount == 0) {
                        repoState = RepoState.NOT_FOUND
                        statusDetail = "NEU repo unavailable (click Refresh)"
                    }
                }
            } catch (e: Exception) {
                if (recipes.isEmpty()) {
                    repoState = RepoState.ERROR
                    statusDetail = "Load error: ${e.message ?: "unknown"}"
                }
            } finally {
                loadingFlag.set(false)
            }
        }, "sb-live-tracker-recipes").apply { isDaemon = true }.start()
    }

    fun downloadNeuRepoAsync() {
        if (!loadingFlag.compareAndSet(false, true)) return
        if (recipes.isEmpty()) repoState = RepoState.LOADING
        statusDetail = "Updating NEU Repo..."
        Thread({
            try {
                val standaloneRoot = FabricLoader.getInstance().configDir.resolve("sb-live-tracker/neu-repo")
                val targetItemsDir = standaloneRoot.resolve("items")
                val metaFile = standaloneRoot.resolve(".repo_meta.json")
                syncStandaloneRepo(targetItemsDir, metaFile, recipes.size, forceDownload = true)
            } catch (e: Exception) {
                if (recipes.isEmpty()) repoState = RepoState.ERROR
                statusDetail = "Update error: ${e.message ?: "failed"}"
            } finally {
                loadingFlag.set(false)
            }
        }, "sb-live-tracker-repo-dl").apply { isDaemon = true }.start()
    }

    private fun syncStandaloneRepo(
        targetItemsDir: Path,
        metaFile: Path,
        cachedCount: Int,
        forceDownload: Boolean
    ): Boolean {
        val now = System.currentTimeMillis()
        val prevMeta = readRepoMeta(metaFile)
        val remoteSha = fetchLatestNeuCommitSha()

        if (cachedCount > 0 && remoteSha != null && remoteSha == prevMeta.commitSha) {
            writeRepoMeta(metaFile, prevMeta.copy(lastCheckEpochMs = now, recipeCount = cachedCount))
            statusDetail = if (forceDownload) "$cachedCount recipes (up to date)" else "$cachedCount recipes loaded"
            return true
        }
        if (cachedCount > 0 && remoteSha == null && !forceDownload) {
            // Hors-ligne avec cache deja pret: on conserve les recettes sans erreur
            statusDetail = "$cachedCount recipes loaded"
            return true
        }

        statusDetail = if (cachedCount > 0) "Updating NEU Repo..." else "Downloading NEU Repo..."
        Files.createDirectories(targetItemsDir)
        val conn = URI(NEU_ARCHIVE_ZIP).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "sb-live-tracker-Recipes/1.0")
        if (conn.responseCode != 200) {
            if (cachedCount == 0) repoState = RepoState.ERROR
            statusDetail = if (cachedCount > 0) "$cachedCount recipes (offline)" else "Download failed (HTTP ${conn.responseCode})"
            return false
        }

        ZipInputStream(BufferedInputStream(conn.inputStream)).use { zis ->
            extractNeuItemsFromZip(zis, targetItemsDir)
        }
        val count = loadFromDirectory(targetItemsDir)
        if (count > 0) {
            writeRepoMeta(
                metaFile,
                NeuRepoMeta(
                    commitSha = remoteSha ?: prevMeta.commitSha,
                    lastCheckEpochMs = now,
                    recipeCount = count
                )
            )
            repoState = RepoState.READY
            statusDetail = if (cachedCount > 0) "$count recipes (updated)" else "$count recipes downloaded"
            return true
        }
        if (cachedCount == 0) repoState = RepoState.ERROR
        statusDetail = "0 recipes found in NEU repo"
        return false
    }

    internal fun extractNeuItemsFromZip(zis: ZipInputStream, targetItemsDir: Path): Int {
        Files.createDirectories(targetItemsDir)
        val seenFiles = HashSet<String>()
        var entry = zis.nextEntry
        while (entry != null) {
            val name = entry.name
            val marker = "/items/"
            val idx = name.indexOf(marker)
            if (!entry.isDirectory && idx >= 0 && name.endsWith(".json")) {
                val fileName = name.substring(idx + marker.length)
                if (!fileName.contains('/')) {
                    seenFiles.add(fileName)
                    val outPath = targetItemsDir.resolve(fileName)
                    Files.write(outPath, zis.readAllBytes())
                }
            }
            entry = zis.nextEntry
        }
        // Supprime les anciens JSON qui ont ete retires du repo NEU
        if (seenFiles.isNotEmpty()) {
            Files.list(targetItemsDir).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".json") }.forEach { existing ->
                    if (!seenFiles.contains(existing.fileName.toString())) {
                        Files.deleteIfExists(existing)
                    }
                }
            }
        }
        return seenFiles.size
    }

    internal fun fetchLatestNeuCommitSha(): String? = runCatching {
        val conn = URI(NEU_COMMIT_API).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/vnd.github.sha")
        conn.setRequestProperty("User-Agent", "sb-live-tracker-Recipes/1.0")
        if (conn.responseCode != 200) return@runCatching null
        val sha = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText().trim() }
        if (sha.matches(Regex("[0-9a-fA-F]{7,64}"))) sha.lowercase() else null
    }.getOrNull()

    internal fun shouldCheckRemoteUpdate(meta: NeuRepoMeta, nowMs: Long, force: Boolean): Boolean {
        if (force) return true
        if (meta.commitSha.isEmpty()) return true
        return (nowMs - meta.lastCheckEpochMs) >= AUTO_UPDATE_INTERVAL_MS
    }

    internal fun readRepoMeta(metaFile: Path): NeuRepoMeta = runCatching {
        if (!Files.exists(metaFile)) return@runCatching NeuRepoMeta()
        val obj = JsonParser.parseString(Files.readString(metaFile, StandardCharsets.UTF_8)).asJsonObject
        NeuRepoMeta(
            commitSha = obj.get("commitSha")?.asString ?: "",
            lastCheckEpochMs = obj.get("lastCheckEpochMs")?.asLong ?: 0L,
            recipeCount = obj.get("recipeCount")?.asInt ?: 0
        )
    }.getOrElse { NeuRepoMeta() }

    internal fun writeRepoMeta(metaFile: Path, meta: NeuRepoMeta) {
        Files.createDirectories(metaFile.parent)
        val obj = JsonObject().apply {
            addProperty("commitSha", meta.commitSha)
            addProperty("lastCheckEpochMs", meta.lastCheckEpochMs)
            addProperty("recipeCount", meta.recipeCount)
        }
        Files.writeString(metaFile, obj.toString(), StandardCharsets.UTF_8)
    }

    internal fun findExternalItemsDir(gameDir: Path): Path? {
        val candidates = listOf(
            gameDir.resolve("skyhanni/neurepo/items"),
            gameDir.resolve("meowdding-repo-cache/neu/items"),
            gameDir.resolve("config/skyblocker/neu-repo/items"),
            gameDir.resolve("skyblocker/neu-repo/items")
        )
        return candidates.firstOrNull { hasItemJsons(it) }
    }

    private fun hasItemJsons(dir: Path): Boolean {
        if (!Files.isDirectory(dir)) return false
        return runCatching {
            Files.list(dir).use { stream ->
                stream.anyMatch { it.fileName.toString().endsWith(".json") }
            }
        }.getOrDefault(false)
    }

    internal fun loadFromDirectory(itemsDir: Path): Int {
        val loadedRecipes = LinkedHashMap<String, SkyblockRecipe>()
        val loadedNames = HashMap<String, String>()
        val loadedMcIds = HashMap<String, String>()

        Files.list(itemsDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".json") }.forEach { file ->
                runCatching {
                    val raw = Files.readString(file, StandardCharsets.UTF_8)
                    val obj = JsonParser.parseString(raw).asJsonObject
                    val id = obj.get("internalname")?.asString?.uppercase() ?: return@runCatching
                    val disp = TextUtils.clean(obj.get("displayname")?.asString ?: "")
                        .ifEmpty { TextUtils.prettifySkyblockId(id) }
                    val rawMc = obj.get("itemid")?.asString ?: ""
                    val mcId = normalizeNeuItemId(rawMc)
                    loadedNames[id] = disp
                    if (mcId.isNotEmpty()) loadedMcIds[id] = mcId

                    parseNeuRecipe(id, disp, mcId, obj)?.let { recipe ->
                        loadedRecipes[id] = recipe
                    }
                }
            }
        }

        synchronized(this) {
            recipes.clear()
            recipes.putAll(loadedRecipes)
            itemNames.clear()
            itemNames.putAll(loadedNames)
            itemMcIds.clear()
            itemMcIds.putAll(loadedMcIds)
            repoGeneration++
        }
        return loadedRecipes.size
    }

    internal fun parseNeuRecipe(id: String, disp: String, mcId: String, obj: JsonObject): SkyblockRecipe? {
        // Priorite aux recettes explicites (Forge / Crafting) puis grille top-level `recipe`
        obj.getAsJsonArray("recipes")?.let { arr ->
            for (el in arr) {
                if (!el.isJsonObject) continue
                val rObj = el.asJsonObject
                val type = rObj.get("type")?.asString?.lowercase() ?: ""
                if (type == "forge") {
                    val outCnt = (rObj.get("count")?.asInt ?: 1).coerceAtLeast(1)
                    val duration = (rObj.get("duration")?.asInt ?: 0).coerceAtLeast(0)
                    val ingMap = LinkedHashMap<String, Int>()
                    rObj.getAsJsonArray("inputs")?.forEach { inp ->
                        parseIngredientToken(inp.asString)?.let { (ingId, qty) ->
                            ingMap[ingId] = (ingMap[ingId] ?: 0) + qty
                        }
                    }
                    if (ingMap.isNotEmpty()) {
                        return SkyblockRecipe(
                            skyblockId = id,
                            displayName = disp,
                            mcItemId = mcId,
                            kind = RecipeKind.FORGE,
                            outputCount = outCnt,
                            durationSeconds = duration,
                            ingredients = ingMap.map { RecipeIngredient(it.key, it.value) }
                        )
                    }
                } else if (type == "crafting") {
                    parseCraftingGrid(rObj)?.let { (ingList, outCnt) ->
                        return SkyblockRecipe(
                            skyblockId = id,
                            displayName = disp,
                            mcItemId = mcId,
                            kind = RecipeKind.CRAFTING,
                            outputCount = outCnt,
                            durationSeconds = 0,
                            ingredients = ingList
                        )
                    }
                }
            }
        }

        obj.getAsJsonObject("recipe")?.let { grid ->
            parseCraftingGrid(grid)?.let { (ingList, outCnt) ->
                return SkyblockRecipe(
                    skyblockId = id,
                    displayName = disp,
                    mcItemId = mcId,
                    kind = RecipeKind.CRAFTING,
                    outputCount = outCnt,
                    durationSeconds = 0,
                    ingredients = ingList
                )
            }
        }

        return null
    }

    private fun parseCraftingGrid(grid: JsonObject): Pair<List<RecipeIngredient>, Int>? {
        val slots = listOf("A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3")
        val ingMap = LinkedHashMap<String, Int>()
        for (slot in slots) {
            val token = grid.get(slot)?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            parseIngredientToken(token)?.let { (ingId, qty) ->
                ingMap[ingId] = (ingMap[ingId] ?: 0) + qty
            }
        }
        if (ingMap.isEmpty()) return null
        val outCnt = (grid.get("count")?.takeIf { it.isJsonPrimitive }?.asInt ?: 1).coerceAtLeast(1)
        return ingMap.map { RecipeIngredient(it.key, it.value) } to outCnt
    }

    private fun parseIngredientToken(token: String): Pair<String, Int>? {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(':', limit = 2)
        val rawId = parts[0].trim().uppercase()
        if (rawId.isEmpty()) return null
        val qty = parts.getOrNull(1)?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return rawId to qty
    }

    private fun normalizeNeuItemId(raw: String): String {
        if (raw.isBlank()) return ""
        return when (raw) {
            "minecraft:skull" -> "minecraft:player_head"
            "minecraft:dye" -> "minecraft:lapis_lazuli"
            "minecraft:stained_glass" -> "minecraft:glass"
            "minecraft:stained_glass_pane" -> "minecraft:glass_pane"
            else -> raw
        }
    }

    fun allRecipes(): List<SkyblockRecipe> = synchronized(this) { recipes.values.toList() }

    fun recipeFor(skyblockId: String): SkyblockRecipe? = synchronized(this) { recipes[skyblockId.uppercase()] }

    fun pinnedList(): List<PinnedRecipeEntry> = pinnedRecipes.toList()

    fun isPinned(skyblockId: String): Boolean = pinnedRecipes.any { it.skyblockId.equals(skyblockId, ignoreCase = true) }

    fun togglePin(skyblockId: String, amount: Int = 1): Boolean {
        val upper = skyblockId.uppercase()
        val existingIdx = pinnedRecipes.indexOfFirst { it.skyblockId == upper }
        val pinnedNow = if (existingIdx >= 0) {
            pinnedRecipes.removeAt(existingIdx)
            false
        } else {
            pinnedRecipes.clear()
            pinnedRecipes.add(PinnedRecipeEntry(upper, amount.coerceIn(1, 999)))
            true
        }
        cachedHudPlan = null
        writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        return pinnedNow
    }

    fun updatePinnedAmount(skyblockId: String, amount: Int) {
        val upper = skyblockId.uppercase()
        val idx = pinnedRecipes.indexOfFirst { it.skyblockId == upper }
        if (idx >= 0) {
            pinnedRecipes[idx] = PinnedRecipeEntry(upper, amount.coerceIn(1, 999))
            cachedHudPlan = null
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        }
    }

    fun buildCraftPlan(
        recipe: SkyblockRecipe,
        targetAmount: Int,
        catalog: List<UnifiedStorageItem>
    ): CraftPlan {
        val available = HashMap<String, Long>()
        val initialTotals = HashMap<String, Long>()
        val sourcesMap = HashMap<String, MutableList<StorageSourceRef>>()
        val chestKeysMap = HashMap<String, MutableSet<String>>()
        val catalogMcIds = HashMap<String, String>()
        val catalogNames = HashMap<String, String>()

        for (item in catalog) {
            val id = item.skyblockId.uppercase()
            if (id.isEmpty()) continue
            val cnt = item.totalCount.toLong()
            available[id] = (available[id] ?: 0L) + cnt
            initialTotals[id] = (initialTotals[id] ?: 0L) + cnt
            sourcesMap.getOrPut(id) { ArrayList() }.addAll(item.sources)
            chestKeysMap.getOrPut(id) { LinkedHashSet() }.addAll(item.islandChestKeys)
            catalogMcIds.putIfAbsent(id, item.mcItemId)
            catalogNames.putIfAbsent(id, item.name)
        }

        val nodes = ArrayList<CraftPlanNode>()
        val rawNeededTotals = LinkedHashMap<String, Long>()
        val rawDirectUsed = LinkedHashMap<String, Long>()
        val rawMissingTotals = LinkedHashMap<String, Long>()

        fun traverse(id: String, needed: Long, depth: Int, visited: Set<String>) {
            val inPool = available[id] ?: 0L
            val directUsed = min(needed, inPool)
            available[id] = inPool - directUsed
            val remaining = needed - directUsed
            val totalStock = initialTotals[id] ?: 0L
            val subRecipe = synchronized(this) { recipes[id] }
            val canExpand = remaining > 0L && subRecipe != null && id !in visited && depth < 6

            val nodeStatus = when {
                remaining == 0L -> CraftNodeStatus.READY
                canExpand -> CraftNodeStatus.CRAFTABLE
                else -> CraftNodeStatus.MISSING
            }

            val disp = catalogNames[id]
                ?: synchronized(this) { itemNames[id] }
                ?: TextUtils.prettifySkyblockId(id)
            val mcId = catalogMcIds[id]
                ?: synchronized(this) { itemMcIds[id] }
                ?: ""

            if (depth > 0) {
                nodes.add(
                    CraftPlanNode(
                        depth = depth - 1,
                        skyblockId = id,
                        displayName = disp,
                        mcItemId = mcId,
                        neededCount = needed,
                        directStockCount = directUsed,
                        totalStockCount = totalStock,
                        status = nodeStatus,
                        recipeKind = subRecipe?.kind,
                        sources = (sourcesMap[id] ?: emptyList()).sortedByDescending { it.count },
                        islandChestKeys = (chestKeysMap[id] ?: emptySet()).toList()
                    )
                )
            }

            if (canExpand) {
                val outCnt = subRecipe.outputCount.toLong().coerceAtLeast(1L)
                val craftsNeeded = (remaining + outCnt - 1L) / outCnt
                val produced = craftsNeeded * outCnt
                if (produced > remaining) {
                    available[id] = (available[id] ?: 0L) + (produced - remaining)
                }
                val nextVisited = visited + id
                for (ing in subRecipe.ingredients) {
                    traverse(ing.skyblockId, craftsNeeded * ing.count.toLong(), depth + 1, nextVisited)
                }
            } else if (depth > 0) {
                rawNeededTotals[id] = (rawNeededTotals[id] ?: 0L) + needed
                rawDirectUsed[id] = (rawDirectUsed[id] ?: 0L) + directUsed
                if (remaining > 0L) {
                    rawMissingTotals[id] = (rawMissingTotals[id] ?: 0L) + remaining
                }
            }
        }

        val rootAmount = targetAmount.coerceIn(1, 999).toLong()
        val rootVisited = setOf(recipe.skyblockId)
        val outCnt = recipe.outputCount.toLong().coerceAtLeast(1L)
        val craftsNeeded = (rootAmount + outCnt - 1L) / outCnt
        for (ing in recipe.ingredients) {
            traverse(ing.skyblockId, craftsNeeded * ing.count.toLong(), depth = 1, visited = rootVisited)
        }

        val rawList = rawNeededTotals.map { (id, totNeed) ->
            val disp = catalogNames[id]
                ?: synchronized(this) { itemNames[id] }
                ?: TextUtils.prettifySkyblockId(id)
            val mcId = catalogMcIds[id]
                ?: synchronized(this) { itemMcIds[id] }
                ?: ""
            RawMaterialNeed(
                skyblockId = id,
                displayName = disp,
                mcItemId = mcId,
                totalNeeded = totNeed,
                directStock = rawDirectUsed[id] ?: 0L,
                missing = rawMissingTotals[id] ?: 0L,
                sources = (sourcesMap[id] ?: emptyList()).sortedByDescending { it.count },
                islandChestKeys = (chestKeysMap[id] ?: emptySet()).toList()
            )
        }.sortedWith(compareByDescending<RawMaterialNeed> { it.missing > 0L }.thenByDescending { it.missing }.thenBy { it.displayName })

        val allReady = rawList.all { it.missing == 0L } && nodes.all { it.status == CraftNodeStatus.READY }
        return CraftPlan(
            recipe = recipe,
            targetAmount = targetAmount,
            nodes = nodes,
            rawMaterials = rawList,
            allReady = allReady
        )
    }

    private fun renderHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        if (!TrackerConfig.data.enabled || !TrackerConfig.data.showRecipeHud) return
        val pin = pinnedRecipes.firstOrNull() ?: return
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null || !collector.isOnSkyblock(mc)) return
        val recipe = recipeFor(pin.skyblockId) ?: return

        val now = System.currentTimeMillis()
        val curPlan = cachedHudPlan
        val gen = repoGeneration
        if (curPlan == null || cachedHudGeneration != gen || curPlan.recipe.skyblockId != pin.skyblockId ||
            curPlan.targetAmount != pin.amount || now - lastHudRefreshMs > 1500L
        ) {
            val catalog = storages.buildUnifiedCatalog(mc, islandChests)
            cachedHudPlan = buildCraftPlan(recipe, pin.amount, catalog)
            cachedHudGeneration = gen
            lastHudRefreshMs = now
        }

        val plan = cachedHudPlan ?: return
        val font = mc.font
        val lines = ArrayList<String>()
        val headerStatus = if (plan.allReady) "§aREADY" else "§e${plan.rawMaterials.count { it.missing > 0L }} missing"
        val qtyTag = if (pin.amount > 1) " x${pin.amount}" else ""
        lines.add("§6⚒ ${recipe.displayName}$qtyTag §7($headerStatus§7)")

        val topRaw = plan.rawMaterials.take(6)
        for (raw in topRaw) {
            val icon = if (raw.missing == 0L) "§a✓" else "§c✗"
            val have = (raw.totalNeeded - raw.missing).coerceAtLeast(0L)
            lines.add(" $icon §f${raw.displayName}: §e$have§7/${raw.totalNeeded}")
        }
        val extra = plan.rawMaterials.size - topRaw.size
        if (extra > 0) lines.add(" §8... +$extra more")

        val boxW = (lines.maxOfOrNull { font.width(it) } ?: 120) + 12
        val boxH = lines.size * 11 + 8
        val x = mc.window.guiScaledWidth - boxW - 8
        val y = 8

        gui.fill(x, y, x + boxW, y + boxH, 0xB812141A.toInt())
        gui.outline(x, y, boxW, boxH, 0xFF3A4458.toInt())
        var curY = y + 5
        for (line in lines) {
            gui.text(font, line, x + 6, curY, 0xFFFFFFFF.toInt(), true)
            curY += 11
        }
    }
}
