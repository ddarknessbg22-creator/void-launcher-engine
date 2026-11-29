package com.voidlauncher.engine

import com.movtery.zalithlauncher.game.download.addon.platform.Platform
import com.movtery.zalithlauncher.game.download.addon.platform.PlatformClasses
import com.movtery.zalithlauncher.game.download.addon.platform.PlatformSearchData
import com.movtery.zalithlauncher.game.download.addon.platform.PlatformSearchFilter
import com.movtery.zalithlauncher.game.download.addon.platform.curseforge.CurseForgeSearcher
import com.movtery.zalithlauncher.game.download.addon.platform.curseforge.MCIM_CURSEFORGE_API
import com.movtery.zalithlauncher.game.download.addon.platform.modrinth.ModrinthSearcher

/** Search outcome: results plus per-provider warnings the UI can show instead of failing silently. */
data class VoidModSearchResult(
    val results: List<VoidModResult>,
    val warnings: List<String>,
)

/**
 * Real search against Modrinth and CurseForge using the engine's proven API clients.
 *
 * CurseForge's official endpoint requires an API key we cannot ship, so the keyless MCIM mirror is
 * tried as a fallback. A provider failure must never discard the other provider's results — that
 * was why CurseForge mods appeared to be missing.
 */
object VoidModBrowser {
    /** "1.21.11-fabric" -> "1.21.11"; mod APIs only understand base MC versions. */
    fun baseMinecraftVersion(versionId: String?): String? =
        versionId?.substringBefore('-')?.takeIf { it.isNotBlank() }

    private val MARKDOWN_IMAGE = Regex("!\\[[^\\]]*\\]\\(([^)\\s]+)[^)]*\\)")
    private val HTML_IMAGE = Regex("<img[^>]+src=[\"']([^\"']+)[\"'][^>]*>", RegexOption.IGNORE_CASE)
    private val MARKDOWN_LINK = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)")
    private val HTML_TAG = Regex("<[^>]+>")

    /** Image URLs embedded in a Modrinth description body. */
    fun extractImageUrls(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val markdown = MARKDOWN_IMAGE.findAll(raw).map { it.groupValues[1] }.toList()
        val html = HTML_IMAGE.findAll(raw).map { it.groupValues[1] }.toList()
        return (markdown + html)
            .map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct()
    }

    /** Turns raw platform Markdown/HTML into readable plain text for the detail view. */
    fun cleanDescription(raw: String?): String {
        if (raw.isNullOrBlank()) return "No description provided."
        var text = raw.replace("\r", "")
        text = MARKDOWN_IMAGE.replace(text, "")
        text = HTML_IMAGE.replace(text, "")
        text = MARKDOWN_LINK.replace(text, "$1")
        text = Regex("(?m)^\\s{0,3}#{1,6}\\s*").replace(text, "")
        text = Regex("(?m)^\\s{0,3}>\\s?").replace(text, "")
        text = HTML_TAG.replace(text, " ")
        text = Regex("&nbsp;?", RegexOption.IGNORE_CASE).replace(text, " ")
        text = Regex("&amp;", RegexOption.IGNORE_CASE).replace(text, "&")
        text = Regex("&lt;", RegexOption.IGNORE_CASE).replace(text, "<")
        text = Regex("&gt;", RegexOption.IGNORE_CASE).replace(text, ">")
        text = Regex("&quot;", RegexOption.IGNORE_CASE).replace(text, "\"")
        text = Regex("&#39;|&apos;", RegexOption.IGNORE_CASE).replace(text, "'")
        text = Regex("&[a-z]+;", RegexOption.IGNORE_CASE).replace(text, "")
        text = Regex("(?m)^[ \\t]{4,}").replace(text, "")
        text = Regex("\\n{3,}").replace(text, "\n\n")
        text = text.trim()
        if (text.length > 6000) text = text.take(6000) + "\n\n… (truncated)"
        return text.ifBlank { "No description provided." }
    }

    suspend fun search(query: String, versionId: String?): VoidModSearchResult {
        val minecraftVersion = baseMinecraftVersion(versionId)
        val filter = PlatformSearchFilter(
            searchName = query,
            gameVersion = minecraftVersion.orEmpty(),
        )
        val results = mutableListOf<VoidModResult>()
        val warnings = mutableListOf<String>()

        runCatching {
            ModrinthSearcher().searchAddons(query, filter, PlatformClasses.MOD)
                .getAddonPage(PlatformClasses.MOD).data.forEach { (data, info) ->
                    results += VoidModResult(
                        id = data.platformId(),
                        // Use the platform's original title/description. The localized translation
                        // registry prefers Chinese names on this device.
                        name = data.platformTitle().ifBlank { query },
                        summary = data.platformDescription(),
                        platform = Platform.MODRINTH.displayName,
                        platformKind = Platform.MODRINTH,
                        iconUrl = data.platformIconUrl(),
                        loaders = data.platformModLoaders().orEmpty().map { it.getDisplayName() },
                        data = data,
                    )
                }
        }.onFailure { warnings += "Modrinth: ${it.message ?: it::class.simpleName}" }

        // Official CurseForge first, then the keyless mirror. Stop at the first that answers.
        var cfError: Exception? = null
        for (searcher in listOf(
            CurseForgeSearcher(),
            CurseForgeSearcher(api = MCIM_CURSEFORGE_API, source = "CurseForge mirror"),
        )) {
            val before = results.size
            runCatching {
                searcher.searchAddons(query, filter, PlatformClasses.MOD)
                    .getAddonPage(PlatformClasses.MOD).data.forEach { (data, info) ->
                        results += VoidModResult(
                            id = data.platformId(),
                            // Original platform title, never the localized/Chinese translation
                            // or a generic "CurseForge mod" placeholder.
                            name = data.platformTitle().ifBlank { query },
                            summary = data.platformDescription(),
                            platform = Platform.CURSEFORGE.displayName,
                            platformKind = Platform.CURSEFORGE,
                            iconUrl = data.platformIconUrl(),
                            loaders = data.platformModLoaders().orEmpty().map { it.getDisplayName() },
                            data = data,
                        )
                    }
            }.onFailure { cfError = it as? Exception }
            if (results.size > before) break
        }
        if (results.none { it.platformKind == Platform.CURSEFORGE }) {
            warnings += "CurseForge: ${cfError?.message ?: "no results"}"
        }

        return VoidModSearchResult(
            results = results.distinctBy { it.platform to it.id },
            warnings = warnings,
        )
    }
}
