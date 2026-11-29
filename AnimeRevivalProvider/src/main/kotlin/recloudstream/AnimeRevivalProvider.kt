package recloudstream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document

class AnimeRevivalProvider : MainAPI() {
    override var mainUrl = "https://animerevival.xyz"
    override var name = "Anime Revival"
    override val supportedTypes = setOf(TvType.Anime)
    override var lang = "tl"
    override val hasMainPage = true

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val doc = app.get(mainUrl).document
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
        val doc = app.get("$mainUrl/?s=$query").document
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
        val doc = app.get(url).document
        val rawTitle = doc.selectFirst("h1")?.text()?.trim() ?: name
        val title = rawTitle.replace(Regex("""\s*Tagalog(\s+Dub(bed)?)?$""", RegexOption.IGNORE_CASE), "").trim()
            .ifBlank { rawTitle }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()

        // Iwasan ang sidebar, nav, header, footer, at widget/release sections
        doc.select(
            "nav, header, footer, aside, .sidebar, .widget, .dt_mainmeta, .related, .recommended, .popular, .menu, #arc"
        ).remove()

        // Unahin ang eksaktong DooPlay season/episode container (#seasons .se-a)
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
            // Fallback kung iba ang layout ng series/movie page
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

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data).document
        val rawHtml = doc.html()
        var found = false
        val addedUrls = mutableSetOf<String>()

        suspend fun emitOrExtract(rawUrl: String, label: String = this.name) {
            val cleanUrl = fixUrl(rawUrl.trim())
                .replace("&amp;", "&")
                .trimEnd(',', ';', ')', ']')
            if (cleanUrl.isBlank() ||
                cleanUrl.startsWith("javascript:", ignoreCase = true) ||
                cleanUrl.contains("/chat", ignoreCase = true) ||
                cleanUrl.contains("shopee.ph", ignoreCase = true) ||
                cleanUrl.contains("popads", ignoreCase = true) ||
                cleanUrl.contains("googlesyndication", ignoreCase = true) ||
                !addedUrls.add(cleanUrl)
            ) {
                return
            }

            if (cleanUrl.contains(".m3u8", ignoreCase = true) || cleanUrl.contains(".mp4", ignoreCase = true)) {
                callback.invoke(
                    newExtractorLink(
                        source = this.name,
                        name = label,
                        url = cleanUrl,
                        type = if (cleanUrl.contains(".m3u8", ignoreCase = true)) {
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
            } else if (loadExtractor(cleanUrl, data, subtitleCallback, callback)) {
                found = true
            }
        }

        // 1. Unahin ang direktang player iframe/video/source sa #playex / .playex / .play-box-iframe
        doc.select(
            "#playex .playex .play-box-iframe iframe, #playex .playex iframe, #playex iframe, .play-box-iframe iframe, #playex video source, #playex video, .play-box-iframe source, iframe, embed, video, source"
        ).forEach { el ->
            val raw = el.attr("abs:src")
                .ifBlank { el.attr("abs:data-src") }
                .ifBlank { el.attr("abs:data-url") }
                .ifBlank { el.attr("abs:data-lazy-src") }
                .ifBlank { el.attr("src") }
                .ifBlank { el.attr("data-src") }
                .ifBlank { el.attr("data-url") }
            if (raw.isNotBlank()) {
                val optionId = el.parents().firstOrNull { it.id().startsWith("option-") }?.id()
                emitOrExtract(raw, extractServerLabel(doc, optionId))
            }
        }

        // 2. Tingnan ang mga data-* attributes sa player/embed elements
        doc.select("[data-src], [data-url], [data-link], [data-embed], [data-player]").forEach { el ->
            val raw = el.attr("abs:data-src")
                .ifBlank { el.attr("abs:data-url") }
                .ifBlank { el.attr("abs:data-link") }
                .ifBlank { el.attr("abs:data-embed") }
                .ifBlank { el.attr("abs:data-player") }
            if (raw.isNotBlank()) {
                emitOrExtract(raw)
            }
        }

        // 3. Fallback regex para sa mga direct .mp4 / .m3u8 / embed / host URLs sa HTML
        Regex(
            """https?://[^\s"'<>\\)]+(?:\.m3u8|\.mp4|abysscdn|embed|player|stream)[^\s"'<>\\)]*""",
            RegexOption.IGNORE_CASE
        )
            .findAll(rawHtml)
            .map { it.value.replace("\\/", "/") }
            .distinct()
            .forEach { mediaUrl ->
                emitOrExtract(mediaUrl)
            }

        return found
    }
}
