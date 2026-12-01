package com.voidlauncher.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.movtery.zalithlauncher.game.download.addon.platform.Platform
import com.movtery.zalithlauncher.game.download.addon.platform.PlatformClasses
import com.movtery.zalithlauncher.game.download.addon.platform.PlatformSearchData
import com.movtery.zalithlauncher.game.download.addon.platform.PlatformSearchFilter
import com.movtery.zalithlauncher.game.download.addon.platform.curseforge.CurseForgeSearcher
import com.movtery.zalithlauncher.game.download.addon.platform.curseforge.MCIM_CURSEFORGE_API
import com.movtery.zalithlauncher.game.download.addon.platform.getProjectByVersion
import com.movtery.zalithlauncher.game.download.addon.platform.getVersions
import com.movtery.zalithlauncher.game.download.addon.platform.modrinth.ModrinthSearcher
import com.movtery.zalithlauncher.game.version.installed.VersionFolders
import com.movtery.zalithlauncher.game.version.installed.VersionsManager
import com.voidlauncher.util.Net
import com.voidlauncher.util.VoidPaths
import java.io.File

data class VoidModVersionOption(
    val id: String,
    val label: String,
    val fileName: String,
    val gameVersions: List<String>,
    val compatible: Boolean,
    val installed: Boolean,
    val recommended: Boolean = false,
    val downloadUrl: String = "",
    val sha1: String? = null,
)

data class VoidModResult(
    val id: String,
    val name: String,
    val summary: String,
    val platform: String,
    val platformKind: Platform,
    val iconUrl: String? = null,
    val installed: Boolean = false,
    val loaders: List<String> = emptyList(),
    val data: PlatformSearchData,
)

/** Full project detail fetched on demand for a mod's detail tab. */
data class VoidModDetail(
    val title: String,
    val description: String,
    val images: List<String> = emptyList(),
    val iconUrl: String? = null,
    val author: String = "",
    val downloads: Long = 0L,
    val projectUrl: String? = null,
)

/** Downloads real mod files into the selected version's mods folder, with live progress. */
object VoidModInstaller {

    /** Searches Modrinth and CurseForge. */
    suspend fun search(query: String, minecraftVersion: String?): List<VoidModResult> {
        val filter = PlatformSearchFilter(searchName = query, gameVersion = minecraftVersion.orEmpty())
        val results = mutableListOf<VoidModResult>()

        runCatching {
            ModrinthSearcher().searchAddons(query, filter, PlatformClasses.MOD)
                .getAddonPage(PlatformClasses.MOD).data.forEach { (data, info) ->
                    results += VoidModResult(
                        id = data.platformId(),
                        name = data.platformTitle().ifBlank { query },
                        summary = data.platformDescription(), platform = Platform.MODRINTH.displayName,
                        platformKind = Platform.MODRINTH, iconUrl = data.platformIconUrl(),
                        loaders = data.platformModLoaders().orEmpty().map { it.getDisplayName() },
                        data = data,
                    )
                }
        }

        runCatching {
            CurseForgeSearcher().searchAddons(query, filter, PlatformClasses.MOD)
                .getAddonPage(PlatformClasses.MOD).data.forEach { (data, info) ->
                    results += VoidModResult(
                        id = data.platformId(),
                        name = data.platformTitle().ifBlank { query },
                        summary = data.platformDescription(), platform = Platform.CURSEFORGE.displayName,
                        platformKind = Platform.CURSEFORGE, iconUrl = data.platformIconUrl(),
                        loaders = data.platformModLoaders().orEmpty().map { it.getDisplayName() },
                        data = data,
                    )
                }
        }

        return results.distinctBy { it.platform to it.id }
    }

    /** Fetches the mod's long description and screenshots from its platform. */
    suspend fun detail(result: VoidModResult): VoidModDetail = runCatching {
        val project = getProjectByVersion(result.id, result.platformKind)
        val body = (project as? com.movtery.zalithlauncher.game.download.addon.platform.modrinth.models.ModrinthSingleProject)?.body.orEmpty()
        val images = (
            project.platformScreenshots().map { it.imageUrl } +
                com.voidlauncher.engine.VoidModBrowser.extractImageUrls(body)
        ).map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
        VoidModDetail(
            title = project.platformTitle(),
            description = body.ifBlank { project.platformSummary() },
            images = images,
            iconUrl = project.platformIconUrl(),
            author = project.platformAuthors()?.joinToString(", ").orEmpty(),
            downloads = project.platformDownloadCount(),
            projectUrl = project.platformUrls(PlatformClasses.MOD).projectUrl,
        )
    }.getOrDefault(
        VoidModDetail(
            title = result.name,
            description = result.summary,
            images = emptyList(),
            iconUrl = result.iconUrl,
        ),
    )

    /** Lists versions of a mod, newest compatible first. */
    suspend fun listVersions(
        projectId: String,
        platform: Platform,
        minecraftVersion: String,
        installedFiles: Set<String>,
    ): List<VoidModVersionOption> {
        val fetched = if (platform == Platform.CURSEFORGE) {
            // The official CurseForge API requires a key we do not ship. The MCIM mirror serves
            // the same version metadata and file URLs without one.
            runCatching {
                CurseForgeSearcher(api = MCIM_CURSEFORGE_API, source = "CurseForge mirror")
                    .getVersions(projectId)
            }.getOrElse { getVersions(projectId, platform) }
        } else {
            getVersions(projectId, platform)
        }
        return fetched.mapNotNull { candidate ->
            // Some platform versions need an extra metadata fetch before their download URL is
            // available. Try it, but keep the version in the list even if that extra step fails —
            // otherwise the download window can be empty despite the mod having many files.
            runCatching { candidate.initFile(projectId) }
            val games = runCatching { candidate.platformGameVersion().toList() }.getOrDefault(emptyList())
            val fileName = runCatching { candidate.platformFileName() }.getOrNull().orEmpty()
            val id = runCatching { candidate.platformId() }.getOrNull().orEmpty()
            if (id.isBlank()) return@mapNotNull null
            VoidModVersionOption(
                id = id,
                label = runCatching { candidate.platformDisplayName() }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: fileName.ifBlank { id },
                fileName = fileName,
                gameVersions = games,
                compatible = minecraftVersion.isBlank() || minecraftVersion in games,
                installed = fileName.isNotBlank() && fileName in installedFiles,
                downloadUrl = runCatching { candidate.platformDownloadUrl() }.getOrDefault(""),
                sha1 = runCatching { candidate.platformSha1() }.getOrNull(),
            )
        }.sortedWith(
            compareByDescending<VoidModVersionOption> { it.installed }
                .thenByDescending { it.compatible }
                .thenByDescending { it.gameVersions.firstOrNull().orEmpty() },
        ).take(80)
    }

    /**
     * Downloads one mod version with real byte progress and copies it into the
     * version's mods folder. Returns fileName to projectId.
     */
    suspend fun downloadExact(
        context: Context,
        projectId: String,
        platform: Platform,
        option: VoidModVersionOption,
        minecraftVersion: String,
        installedVersionId: String,
        onProgress: (bytesDone: Long, bytesTotal: Long) -> Unit = { _, _ -> },
    ): Pair<String, String> {
        if (option.downloadUrl.isBlank()) {
            throw IllegalStateException("That mod file has no download URL")
        }

        val gameHome = VoidPaths.root(context).absolutePath
        val version = VersionsManager.loadVersion(gameHome, installedVersionId)
            ?: throw IllegalStateException("$installedVersionId is not installed")

        // The filename comes from a remote platform, so never trust it as a path component.
        val rawName = option.fileName.ifBlank { option.id }
        val fileName = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\p{Cntrl}]"), "")
            .trim()
            .let { if (it.isEmpty() || it == "." || it == "..") "mod-${option.id}.jar" else it }
        val cache = File(context.cacheDir, "void-addons/${option.sha1 ?: option.id}")
        cache.parentFile?.mkdirs()

        // Mirror-first candidates. The device DNS often cannot resolve cdn.modrinth.com or the
        // Forge CDN; the MCIM mirror serves the same files under the same path.
        val mirror = when {
            option.downloadUrl.startsWith("https://cdn.modrinth.com") ->
                option.downloadUrl.replaceFirst("https://cdn.modrinth.com", "https://mod.mcimirror.top")
            option.downloadUrl.startsWith("https://edge.forgecdn.net") ->
                option.downloadUrl.replaceFirst("https://edge.forgecdn.net", "https://mod.mcimirror.top")
            option.downloadUrl.startsWith("https://media.forgecdn.net") ->
                option.downloadUrl.replaceFirst("https://media.forgecdn.net", "https://mod.mcimirror.top")
            else -> null
        }
        val urls = listOfNotNull(mirror, option.downloadUrl).distinct()
        var lastError: Throwable? = null
        withContext(Dispatchers.IO) {
            for (url in urls) {
                try {
                    Net.downloadToFile(
                        url = url,
                        destination = cache,
                        expectedSha1 = option.sha1,
                        onProgress = onProgress,
                    )
                    lastError = null
                    break
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            if (lastError != null) throw lastError

            val modsDir = File(version.getGameDir(), VersionFolders.MOD.folderName)
            modsDir.mkdirs()
            val target = File(modsDir, fileName)
            cache.copyTo(target, overwrite = true)
        }
        return fileName to projectId
    }
}
