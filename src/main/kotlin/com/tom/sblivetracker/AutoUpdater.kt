package com.tom.sblivetracker

import com.google.gson.JsonObject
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

    private data class ReleaseCandidate(
        val tagName: String,
        val assetName: String,
        val downloadUrl: String
    )

    private val atomTitleRegex = Regex("<title>([^<]+)</title>")

    private fun checkAndDownload(onStatus: ((String) -> Unit)?) {
        val container = FabricLoader.getInstance().getModContainer(MOD_ID).orElse(null) ?: return
        val origin = container.origin
        if (origin.kind != ModOrigin.Kind.PATH) return
        val currentJar = origin.paths.firstOrNull() ?: return
        if (!currentJar.toString().endsWith(".jar")) return

        val modsDir = currentJar.parent ?: return
        val currentVer = container.metadata.version.friendlyString

        cleanupOldJars(modsDir, currentJar)

        val includeBeta = TrackerConfig.isBetaChannel()
        val channelLabel = if (includeBeta) "Beta" else "Stable"

        val candidate = findTargetRelease(includeBeta, currentVer, onStatus) ?: return
        if (compareSemver(candidate.tagName, currentVer) <= 0) {
            onStatus?.invoke("Deja a jour ($currentVer | $channelLabel).")
            return
        }

        val targetJar = modsDir.resolve(candidate.assetName)
        val tmpJar = modsDir.resolve("${candidate.assetName}.part")

        if (!downloadFile(candidate.downloadUrl, tmpJar)) {
            runCatching { Files.deleteIfExists(tmpJar) }
            onStatus?.invoke("Echec du telechargement de ${candidate.tagName}.")
            return
        }

        Files.move(tmpJar, targetJar, StandardCopyOption.REPLACE_EXISTING)
        if (targetJar != currentJar) {
            scheduleOldJarDeletion(currentJar)
        }
        downloadedVersion = candidate.tagName
        notifiedInGame = false
        onStatus?.invoke("Mise a jour ${candidate.tagName} ($channelLabel) telechargee ! Active au prochain lancement.")
    }

    private fun toCandidate(rel: JsonObject): ReleaseCandidate? {
        val tag = rel.get("tag_name")?.asString ?: return null
        val asset = selectJarAsset(rel) ?: return null
        val name = asset.get("name")?.asString ?: return null
        val url = asset.get("browser_download_url")?.asString ?: return null
        return ReleaseCandidate(tag, name, url)
    }

    private fun findTargetRelease(includeBeta: Boolean, currentVer: String, onStatus: ((String) -> Unit)?): ReleaseCandidate? {
        val channelLabel = if (includeBeta) "Beta" else "Stable"
        var best: ReleaseCandidate? = null
        var anyNetworkSuccess = false

        fetchJson("https://api.github.com/repos/$REPO/releases?per_page=15")?.let { json ->
            anyNetworkSuccess = true
            selectReleaseFromList(json, includeBeta)?.let { rel ->
                best = toCandidate(rel)
            }
        }

        // Fallback Stable via /releases/latest si l'index /releases a du retard
        if (!includeBeta) {
            fetchJson("https://api.github.com/repos/$REPO/releases/latest")?.let { json ->
                anyNetworkSuccess = true
                val rel = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
                if (rel != null && isEligibleRelease(rel, includeBeta = false)) {
                    best = pickNewerCandidate(best, toCandidate(rel))
                }
            }
        }

        // Fallback /tags + /releases/tags/<tag> (utile pour Beta ou si /releases est decale)
        fetchJson("https://api.github.com/repos/$REPO/tags?per_page=12")?.let { tagsJson ->
            anyNetworkSuccess = true
            val bestTag = selectBestTag(tagsJson, includeBeta)
            if (bestTag != null) {
                val bestKnownVer = best?.tagName ?: currentVer
                if (compareSemver(bestTag, bestKnownVer) > 0) {
                    fetchJson("https://api.github.com/repos/$REPO/releases/tags/$bestTag")?.let { relJson ->
                        val rel = runCatching { JsonParser.parseString(relJson).asJsonObject }.getOrNull()
                        if (rel != null && isEligibleRelease(rel, includeBeta)) {
                            best = pickNewerCandidate(best, toCandidate(rel))
                        }
                    }
                }
            }
        }

        // Fallback Flux Atom GitHub (evite la limite 60 req/h de api.github.com)
        fetchAtomCandidate(includeBeta, best?.tagName ?: currentVer)?.let { (atomReachable, atomCand) ->
            if (atomReachable) anyNetworkSuccess = true
            best = pickNewerCandidate(best, atomCand)
        }

        if (!anyNetworkSuccess) {
            onStatus?.invoke("Impossible de joindre GitHub pour verifier les mises a jour.")
            return null
        }
        if (best == null) {
            onStatus?.invoke("Aucune release $channelLabel trouvee.")
            return null
        }
        return best
    }

    private fun fetchAtomCandidate(includeBeta: Boolean, minVer: String): Pair<Boolean, ReleaseCandidate?>? {
        val atom = fetchText("https://github.com/$REPO/releases.atom", "application/atom+xml,application/xml,text/xml")
            ?: return null
        val tags = atomTitleRegex.findAll(atom)
            .map { it.groupValues[1].trim() }
            .filter {
                it.length >= 2 && it[0].equals('v', ignoreCase = true) && it[1].isDigit() &&
                    (includeBeta || !isBetaTagName(it))
            }
            .toList()
        val bestTag = tags.maxWithOrNull { a, b -> compareSemver(a, b) } ?: return (true to null)
        if (compareSemver(bestTag, minVer) <= 0) return (true to null)
        val cleanVer = bestTag.removePrefix("v").removePrefix("V")
        val assetName = "$MOD_ID-$cleanVer+$MC_TARGET.jar"
        val url = "https://github.com/$REPO/releases/download/$bestTag/$assetName"
        return if (headExists(url)) {
            true to ReleaseCandidate(bestTag, assetName, url)
        } else {
            true to null
        }
    }

    private fun isBetaTagName(tag: String): Boolean =
        tag.contains("-beta", ignoreCase = true) || tag.contains("-alpha", ignoreCase = true)

    private fun isEligibleRelease(rel: JsonObject, includeBeta: Boolean): Boolean {
        val isDraft = rel.get("draft")?.asBoolean ?: false
        val isPrerelease = rel.get("prerelease")?.asBoolean ?: false
        val tag = rel.get("tag_name")?.asString.orEmpty()
        val isBeta = isPrerelease || isBetaTagName(tag)
        return !isDraft && (includeBeta || !isBeta) && selectJarAsset(rel) != null
    }

    private fun pickNewerCandidate(a: ReleaseCandidate?, b: ReleaseCandidate?): ReleaseCandidate? {
        if (b == null) return a
        if (a == null) return b
        return if (compareSemver(b.tagName, a.tagName) > 0) b else a
    }

    private fun selectReleaseFromList(releasesJson: String, includeBeta: Boolean): JsonObject? {
        val array = runCatching { JsonParser.parseString(releasesJson).asJsonArray }.getOrNull() ?: return null
        return array.asSequence()
            .map { it.asJsonObject }
            .filter { isEligibleRelease(it, includeBeta) }
            .maxWithOrNull { a, b ->
                compareSemver(a.get("tag_name")?.asString.orEmpty(), b.get("tag_name")?.asString.orEmpty())
            }
    }

    internal fun selectBestTag(tagsJson: String, includeBeta: Boolean): String? {
        val array = runCatching { JsonParser.parseString(tagsJson).asJsonArray }.getOrNull() ?: return null
        return array.asSequence()
            .mapNotNull { it.asJsonObject.get("name")?.asString }
            .filter { tag -> tag.startsWith("v", ignoreCase = true) && (includeBeta || !isBetaTagName(tag)) }
            .maxWithOrNull { a, b -> compareSemver(a, b) }
    }

    private fun selectJarAsset(release: JsonObject): JsonObject? {
        val assets = release.getAsJsonArray("assets") ?: return null
        val list = assets.map { it.asJsonObject }
        return list.firstOrNull { obj ->
            val name = obj.get("name")?.asString.orEmpty()
            name.endsWith(".jar") && !name.contains("-sources") && name.contains(MC_TARGET)
        } ?: list.firstOrNull { obj ->
            val name = obj.get("name")?.asString.orEmpty()
            name.endsWith(".jar") && !name.contains("-sources")
        }
    }

    internal fun cleanupOldJars(modsDir: Path, keepJar: Path) {
        val keepName = keepJar.fileName.toString()
        val keepVer = keepName.removePrefix("$MOD_ID-").removeSuffix(".jar")
        runCatching {
            Files.list(modsDir).use { stream ->
                stream.filter { path ->
                    val name = path.fileName.toString()
                    name.startsWith("$MOD_ID-") && name != keepName &&
                        (name.endsWith(".jar") || name.endsWith(".jar.part"))
                }.forEach { oldPath ->
                    val name = oldPath.fileName.toString()
                    if (name.endsWith(".jar.part")) {
                        runCatching { Files.deleteIfExists(oldPath) }
                    } else {
                        val oldVer = name.removePrefix("$MOD_ID-").removeSuffix(".jar")
                        if (compareSemver(oldVer, keepVer) < 0) {
                            runCatching { Files.deleteIfExists(oldPath) }
                        }
                    }
                }
            }
        }
    }

    private fun scheduleOldJarDeletion(oldJar: Path) {
        // Ne jamais supprimer le .jar actif pendant que le jeu tourne (evite NoSuchFileException Fabric)
        runCatching { oldJar.toFile().deleteOnExit() }
    }

    private fun fetchJson(url: String): String? =
        fetchText(url, "application/vnd.github+json")

    private fun fetchText(url: String, accept: String): String? = runCatching {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", accept)
        conn.setRequestProperty("User-Agent", "$MOD_ID-Updater/1.0")
        if (conn.responseCode != 200) return null
        conn.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()

    private fun headExists(url: String): Boolean = runCatching {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "HEAD"
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "$MOD_ID-Updater/1.0")
        conn.responseCode in listOf(200, 301, 302, 303, 307, 308)
    }.getOrDefault(false)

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
        if (Files.size(dest) < 100) return false
        val header = ByteArray(2)
        Files.newInputStream(dest).use { it.read(header) }
        header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
    }.getOrDefault(false)

    private fun parseVersion(raw: String): Pair<List<Int>, String> {
        val cleaned = raw.trim().substringBefore("+").removePrefix("v").removePrefix("V")
        val coreStr = cleaned.substringBefore("-")
        val pre = cleaned.substringAfter("-", "")
        val nums = coreStr.split(".").map { it.toIntOrNull() ?: 0 }
        return nums to pre.lowercase()
    }

    // SemVer complet : 1.2.0-beta.1 < 1.2.0-beta.2 < 1.2.0 (stable)
    internal fun compareSemver(a: String, b: String): Int {
        val (pa, preA) = parseVersion(a)
        val (pb, preB) = parseVersion(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        if (preA.isEmpty() && preB.isEmpty()) return 0
        if (preA.isEmpty()) return 1
        if (preB.isEmpty()) return -1

        val ta = preA.split(".")
        val tb = preB.split(".")
        val preLen = maxOf(ta.size, tb.size)
        for (i in 0 until preLen) {
            val sa = ta.getOrElse(i) { "" }
            val sb = tb.getOrElse(i) { "" }
            val na = sa.toIntOrNull()
            val nb = sb.toIntOrNull()
            val cmp = if (na != null && nb != null) na.compareTo(nb) else sa.compareTo(sb)
            if (cmp != 0) return cmp
        }
        return 0
    }
}
