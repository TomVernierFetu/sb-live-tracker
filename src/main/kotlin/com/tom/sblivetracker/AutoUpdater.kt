package com.tom.sblivetracker

import com.google.gson.JsonParser
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.metadata.ModOrigin
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

object AutoUpdater {
    private const val MOD_ID = "sb-live-tracker"
    private const val REPO = "TomVernierFetu/sb-live-tracker"
    private const val MC_TARGET = "26.2"

    private val checking = AtomicBoolean(false)

    @Volatile
    var downloadedVersion: String? = null
        private set

    @Volatile
    private var notifiedInGame = false

    // Lance la verification en arriere-plan sans bloquer le demarrage du jeu
    fun checkAsync(onStatus: ((String) -> Unit)? = null) {
        if (!checking.compareAndSet(false, true)) return
        Thread({
            try {
                checkAndDownload(onStatus)
            } finally {
                checking.set(false)
            }
        }, "$MOD_ID-updater").apply { isDaemon = true }.start()
    }

    fun consumePendingNotification(): String? {
        val ver = downloadedVersion ?: return null
        if (notifiedInGame) return null
        notifiedInGame = true
        return ver
    }

    private fun checkAndDownload(onStatus: ((String) -> Unit)?) {
        val container = FabricLoader.getInstance().getModContainer(MOD_ID).orElse(null) ?: return
        val origin = container.origin
        if (origin.kind != ModOrigin.Kind.PATH) return
        val currentJar = origin.paths.firstOrNull() ?: return
        if (!currentJar.toString().endsWith(".jar")) return

        val modsDir = currentJar.parent ?: return
        val currentVer = container.metadata.version.friendlyString

        cleanupOldJars(modsDir, currentJar)

        val releaseJson = fetchJson("https://api.github.com/repos/$REPO/releases/latest") ?: run {
            onStatus?.invoke("Impossible de joindre GitHub pour verifier les mises a jour.")
            return
        }

        val root = JsonParser.parseString(releaseJson).asJsonObject
        val tagName = root.get("tag_name")?.asString ?: return
        if (compareSemver(tagName, currentVer) <= 0) {
            onStatus?.invoke("Deja a jour ($currentVer).")
            return
        }

        val assets = root.getAsJsonArray("assets") ?: return
        val asset = assets
            .map { it.asJsonObject }
            .firstOrNull { obj ->
                val name = obj.get("name")?.asString.orEmpty()
                name.endsWith(".jar") && !name.contains("-sources") && name.contains(MC_TARGET)
            }
            ?: assets.map { it.asJsonObject }.firstOrNull { obj ->
                val name = obj.get("name")?.asString.orEmpty()
                name.endsWith(".jar") && !name.contains("-sources")
            }
            ?: return

        val assetName = asset.get("name").asString
        val downloadUrl = asset.get("browser_download_url").asString
        val targetJar = modsDir.resolve(assetName)
        val tmpJar = modsDir.resolve("$assetName.part")

        if (!downloadFile(downloadUrl, tmpJar)) {
            runCatching { Files.deleteIfExists(tmpJar) }
            onStatus?.invoke("Echec du telechargement de $tagName.")
            return
        }

        Files.move(tmpJar, targetJar, StandardCopyOption.REPLACE_EXISTING)
        if (targetJar != currentJar) {
            scheduleOldJarDeletion(currentJar)
        }
        downloadedVersion = tagName
        notifiedInGame = false
        onStatus?.invoke("Mise a jour $tagName telechargee ! Active au prochain lancement.")
    }

    private fun cleanupOldJars(modsDir: Path, keepJar: Path) {
        val keepName = keepJar.fileName.toString()
        runCatching {
            Files.list(modsDir).use { stream ->
                stream.filter { path ->
                    val name = path.fileName.toString()
                    name.startsWith("$MOD_ID-") && name.endsWith(".jar") && name != keepName
                }.forEach { oldPath ->
                    // Ne supprime que les versions plus anciennes que celle en cours
                    if (compareSemver(oldPath.fileName.toString(), keepName) < 0) {
                        runCatching { Files.deleteIfExists(oldPath) }
                    }
                }
            }
        }
    }

    private fun scheduleOldJarDeletion(oldJar: Path) {
        val isWindows = System.getProperty("os.name").lowercase().contains("win")
        if (!isWindows) {
            runCatching { Files.deleteIfExists(oldJar) }
        }
        runCatching { oldJar.toFile().deleteOnExit() }
    }

    private fun fetchJson(url: String): String? = runCatching {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "$MOD_ID-Updater/1.0")
        if (conn.responseCode != 200) return null
        conn.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()

    private fun downloadFile(url: String, dest: Path): Boolean = runCatching {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 15000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "$MOD_ID-Updater/1.0")
        if (conn.responseCode != 200) return false
        conn.inputStream.use { input: InputStream ->
            Files.copy(input, dest, StandardCopyOption.REPLACE_EXISTING)
        }
        // Verifie l'en-tete ZIP (PK) pour s'assurer que le fichier est bien un jar valide
        if (Files.size(dest) < 100) return false
        val header = ByteArray(2)
        Files.newInputStream(dest).use { it.read(header) }
        header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
    }.getOrDefault(false)

    private fun parseVersionParts(raw: String): List<Int> {
        val match = Regex("(\\d+(?:\\.\\d+)*)").find(raw) ?: return listOf(0)
        return match.groupValues[1].split(".").map { it.toIntOrNull() ?: 0 }
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = parseVersionParts(a)
        val pb = parseVersionParts(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
