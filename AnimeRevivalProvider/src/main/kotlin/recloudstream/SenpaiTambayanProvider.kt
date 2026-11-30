package recloudstream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import java.util.Base64 as JavaBase64

class SenpaiTambayanProvider : MainAPI() {
    override var mainUrl = "https://www.senpaitambayan.online"
    override var name = "SenpaiTambayan"
    override val supportedTypes = setOf(TvType.Anime)
    override var lang = "tl"
    override val hasMainPage = true

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val doc = app.get(mainUrl, headers = browserHeaders).document
        val items = doc.select("a").mapNotNull { element ->
            val title = element.text().trim()
            val href = element.attr("abs:href")
            if (title.isNotEmpty() && href.startsWith(mainUrl) && href != "$mainUrl/") {
                newAnimeSearchResponse(title, href, TvType.Anime) {
                    posterUrl = element.selectFirst("img")?.attr("abs:src")
                }
            } else {
                null
            }
        }.distinctBy { it.url }.take(20)

        return newHomePageResponse(
            listOf(HomePageList("Tagalog Dubbed", items)),
            hasNext = false
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/?s=$query", headers = browserHeaders).document
        val cleanQuery = query.trim().lowercase()
        val blockedTitles = setOf(
            "home", "anime movies", "anime series",
            "contact", "about", "privacy policy", "dmca"
        )

        return doc.select("a[href]").mapNotNull { el ->
            val title = el.text().trim()
            val href = el.attr("abs:href")
            val isBlockedUrl = href.contains("/category/") ||
                href.contains("/tag/") ||
                href.contains("/page/")
            val isBlockedTitle = title.isEmpty() ||
                blockedTitles.any { title.equals(it, ignoreCase = true) }
            val matchesQuery = title.lowercase().contains(cleanQuery) ||
                href.lowercase().contains(cleanQuery)

            if (title.isNotEmpty() &&
                href.startsWith(mainUrl) &&
                href != "$mainUrl/" &&
                !isBlockedUrl &&
                !isBlockedTitle &&
                matchesQuery
            ) {
                newAnimeSearchResponse(title, href, TvType.Anime) {
                    posterUrl = el.selectFirst("img")?.attr("abs:src")
                }
            } else {
                null
            }
        }.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, headers = browserHeaders).document
        val rawTitle = doc.selectFirst("h1")?.text()?.trim() ?: name
        val title = rawTitle.replace(Regex("""\s*Tagalog(\s+Dub(bed)?)?$""", RegexOption.IGNORE_CASE), "").trim()
            .ifBlank { rawTitle }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()

        doc.select(
            "nav, header, footer, aside, .sidebar, .widget, .dt_mainmeta, .related, .recommended, .popular, .menu, #arc"
        ).remove()

        val gridElements = doc.select("#seasons .se-a a[href*=\"/episodes/\"], #serie_contenido1 a[href*=\"/episodes/\"]")

        val episodes = if (gridElements.isNotEmpty()) {
            gridElements.mapNotNull { el ->
                val epUrl = el.attr("abs:href").trim()
                val epText = el.text().trim()
                if (epUrl.isBlank() || !epUrl.startsWith(mainUrl)) return@mapNotNull null

                val epNum = epText.toIntOrNull()
                val epName = when {
                    epNum != null -> "Episode $epNum"
                    epText.isNotBlank() -> epText
                    else -> {
                        val match = Regex("""(\d+)x(\d+)/?$""").find(epUrl)
                        if (match != null) "Episode ${match.groupValues[2].toIntOrNull() ?: match.groupValues[2]}"
                        else "Episode"
                    }
                }

                newEpisode(epUrl) {
                    this.name = epName
                    this.episode = epNum
                }
            }.distinctBy { it.data }
        } else {
            val contentRoot = doc.selectFirst(
                ".entry-content, .post-body, .episode-list, .ep-list, .episodes, article, main"
            ) ?: doc

            val blockedKeywords = listOf(
                "download", "other", "opening", "ending",
                "soundtrack", "sound track", "sound trip",
                "random videos", "requests", "register",
                "account", "tv shows", "ost",
                "report dead links", "tv tokyo", "updated", "chatbox"
            )

            val seriesKeywords = title.lowercase()
                .split(Regex("""\W+"""))
                .filter { it.length >= 4 && it !in setOf("anime", "series", "movie", "movies", "tagalog", "dub", "dubbed") }

            contentRoot.select("a[href]").mapNotNull { el ->
                val epUrl = el.attr("abs:href").trim()
                val epName = el.text().trim()
                val lowerUrl = epUrl.lowercase()
                val lowerName = epName.lowercase()

                val isJunkName = epName.isBlank() ||
                    epName.length <= 1 ||
                    blockedKeywords.any { lowerName.contains(it) }

                val looksLikeOtherSeries = lowerName.contains("tagalog") &&
                    !lowerName.contains("episode") &&
                    !Regex("""\bep\.?\s*\d+""", RegexOption.IGNORE_CASE).containsMatchIn(lowerName) &&
                    seriesKeywords.isNotEmpty() &&
                    seriesKeywords.none { lowerName.contains(it) }

                val isNonEpisode = isJunkName ||
                    looksLikeOtherSeries ||
                    lowerUrl.contains("download") ||
                    lowerUrl.contains("soundtrack") ||
                    lowerUrl.contains("sound-trip") ||
                    lowerUrl.contains("opening") ||
                    lowerUrl.contains("ending") ||
                    lowerUrl.contains("register") ||
                    lowerUrl.contains("tv-shows")

                val isBlocked = epUrl == url ||
                    epUrl == "$mainUrl/" ||
                    lowerUrl.contains("/category/") ||
                    lowerUrl.contains("/tag/") ||
                    lowerUrl.contains("/page/") ||
                    lowerName == "home" ||
                    lowerName.contains("anime movies") ||
                    lowerName.contains("anime series") ||
                    lowerName.contains("contact") ||
                    lowerName.contains("privacy") ||
                    lowerName.contains("dmca") ||
                    isNonEpisode

                if (epUrl.startsWith(mainUrl) && !isBlocked) {
                    newEpisode(epUrl) {
                        this.name = epName
                    }
                } else {
                    null
                }
            }.distinctBy { it.data }
        }

        return newAnimeLoadResponse(rawTitle, url, TvType.Anime) {
            this.posterUrl = poster
            this.plot = plot
            this.episodes = mutableMapOf(DubStatus.None to episodes)
        }
    }

    private fun extractServerLabel(doc: Document, optionId: String?): String {
        if (!optionId.isNullOrBlank()) {
            val tabText = doc.selectFirst("a.options[href=\"#$optionId\"], ul.sourceslist a[href=\"#$optionId\"]")
                ?.text()
                ?.trim()
            if (!tabText.isNullOrBlank()) return "$name - $tabText"
        }
        return name
    }

    private fun decodeBase64Safe(encoded: String): String? {
        return try {
            val cleaned = encoded.replace(Regex("""\s+"""), "")
            val bytes = JavaBase64.getDecoder().decode(cleaned)
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, headers = browserHeaders).document
        val addedUrls = mutableSetOf<String>()
        var found = false

        doc.select("#episode-select option").forEach { option ->
            val epLabel = option.text().trim().ifEmpty { "Episode ${option.attr("value").trim()}" }
            val videoUrl = option.attr("data-server2")
                .trim()
                .replace("\\/", "/")
                .replace("&amp;", "&")

            val isValidVideo = videoUrl.startsWith("http", ignoreCase = true) &&
                !videoUrl.equals("LINK1", ignoreCase = true) &&
                (videoUrl.contains(".mp4", ignoreCase = true) || videoUrl.contains(".m3u8", ignoreCase = true))

            if (isValidVideo && addedUrls.add(videoUrl)) {
                callback.invoke(
                    newExtractorLink(
                        source = this.name,
                        name = "${this.name} - $epLabel",
                        url = videoUrl,
                        type = if (videoUrl.contains(".m3u8", ignoreCase = true)) {
                            ExtractorLinkType.M3U8
                        } else {
                            ExtractorLinkType.VIDEO
                        }
                    ) {
                        this.referer = data
                        this.quality = Qualities.Unknown.value
                    }
                )
                found = true
            }
        }

        return found
    }
}
