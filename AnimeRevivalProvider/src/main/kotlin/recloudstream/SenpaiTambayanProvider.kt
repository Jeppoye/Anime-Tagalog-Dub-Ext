package recloudstream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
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

    private fun resolvePosterUrl(element: Element): String? {
        val candidates = listOfNotNull(
            element.selectFirst("img"),
            element.parent()?.selectFirst("img"),
            element.closest("figure, section, article, .post, .bookItem, li, div")?.selectFirst("img")
        )
        for (img in candidates) {
            val url = img.attr("abs:src").trim()
                .ifEmpty { img.attr("abs:data-src").trim() }
                .ifEmpty { img.attr("data-src").trim() }
                .ifEmpty { img.attr("src").trim() }
            if (url.isNotEmpty() && !url.startsWith("data:image")) {
                return if (url.startsWith("//")) "https:$url" else url
            }
        }
        return null
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val doc = app.get(mainUrl, headers = browserHeaders).document
        val items = doc.select("a").mapNotNull { element ->
            val title = element.text().trim()
            val href = element.attr("abs:href").trim()
            if (title.isNotEmpty() && href.startsWith(mainUrl) && href != "$mainUrl/") {
                newAnimeSearchResponse(title, href, TvType.Anime) {
                    posterUrl = resolvePosterUrl(element)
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
        val cleanQuery = query.trim().lowercase()
        if (cleanQuery.isEmpty()) return emptyList()

        val encodedQuery = try {
            URLEncoder.encode(cleanQuery, "UTF-8")
        } catch (_: Exception) {
            cleanQuery
        }

        val doc = app.get("$mainUrl/?s=$encodedQuery", headers = browserHeaders).document
        val blockedTitles = setOf(
            "home", "anime movies", "anime series",
            "contact", "about", "privacy policy", "dmca"
        )

        val normalizedQuery = cleanQuery.replace(Regex("""[^a-z0-9]+"""), " ").trim()
        val queryTokens = normalizedQuery.split(Regex("""\s+""")).filter { it.isNotEmpty() }

        return doc.select("a[href]").mapNotNull { el ->
            val rawText = el.text().trim()
            val altText = el.selectFirst("img")?.attr("alt")?.trim().orEmpty()
            val titleAttr = el.attr("title").trim()
            val title = when {
                rawText.isNotEmpty() -> rawText
                titleAttr.isNotEmpty() -> titleAttr
                altText.isNotEmpty() -> altText
                else -> ""
            }
            val href = el.attr("abs:href").trim()
            val lowerHref = href.lowercase()

            val isBlockedUrl = lowerHref.contains("/category/") ||
                lowerHref.contains("/tag/") ||
                lowerHref.contains("/page/") ||
                lowerHref.contains("/author/")
            val isBlockedTitle = title.isEmpty() ||
                blockedTitles.any { title.equals(it, ignoreCase = true) }

            val normalizedTitle = title.lowercase().replace(Regex("""[^a-z0-9]+"""), " ").trim()
            val normalizedHref = lowerHref.replace(Regex("""[^a-z0-9]+"""), " ").trim()

            val matchesQuery = title.lowercase().contains(cleanQuery) ||
                lowerHref.contains(cleanQuery) ||
                (normalizedQuery.isNotEmpty() && (
                    normalizedTitle.contains(normalizedQuery) ||
                        normalizedHref.contains(normalizedQuery) ||
                        queryTokens.all { token ->
                            normalizedTitle.contains(token) || normalizedHref.contains(token)
                        }
                    ))

            if (href.startsWith(mainUrl) &&
                href != "$mainUrl/" &&
                !isBlockedUrl &&
                !isBlockedTitle &&
                matchesQuery
            ) {
                newAnimeSearchResponse(title, href, TvType.Anime) {
                    posterUrl = resolvePosterUrl(el)
                }
            } else {
                null
            }
        }.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val cleanUrl = url.substringBefore("#")
        val doc = app.get(cleanUrl, headers = browserHeaders).document
        val rawTitle = doc.selectFirst("h1, h2.post-title, .entry-title")?.text()?.trim()
            ?.ifBlank { doc.title().substringBefore(" - ").trim() }
            ?: name
        val title = rawTitle.replace(Regex("""\s*Tagalog(\s+Dub(bed)?)?$""", RegexOption.IGNORE_CASE), "").trim()
            .ifBlank { rawTitle }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.trim()
            ?.ifBlank { doc.selectFirst(".post-body img, .entry-content img, img")?.attr("abs:src")?.trim() }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()

        val selectOptions = doc.select("#episode-select option")

        val parsedEpisodes = if (selectOptions.isNotEmpty()) {
            selectOptions.mapIndexedNotNull { index, option ->
                val rawLabel = option.text().trim()
                val valAttr = option.attr("value").trim()
                val epNum = Regex("""(\d+)""").find(rawLabel)?.groupValues?.get(1)?.toIntOrNull()
                    ?: valAttr.toIntOrNull()
                    ?: (index + 1)
                val epName = if (rawLabel.isNotBlank()) rawLabel else "Episode $epNum"
                val epDataUrl = "$cleanUrl#ep=${index + 1}"

                newEpisode(epDataUrl) {
                    this.name = epName
                    this.episode = epNum
                }
            }.distinctBy { it.data }
        } else {
            doc.select(
                "nav, header, footer, aside, .sidebar, .widget, .dt_mainmeta, .related, .recommended, .popular, .menu, #arc"
            ).remove()

            val gridElements = doc.select(
                "#seasons .se-a a[href*=\"/episodes/\"], #serie_contenido1 a[href*=\"/episodes/\"], #myUL a[href], .series-chapterlist a[href], .ep-item a[href]"
            )

            if (gridElements.isNotEmpty()) {
                gridElements.mapNotNull { el ->
                    val epUrl = el.attr("abs:href").trim()
                    val epText = el.text().trim()
                    if (epUrl.isBlank() || !epUrl.startsWith("http")) return@mapNotNull null

                    val epNum = epText.toIntOrNull()
                        ?: Regex("""(\d+)""").find(epText)?.groupValues?.get(1)?.toIntOrNull()
                    val epName = when {
                        epNum != null && epText.toIntOrNull() != null -> "Episode $epNum"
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

                    val isBlocked = epUrl == cleanUrl ||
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

                    if (epUrl.startsWith("http") && !isBlocked) {
                        val epNum = Regex("""\b(?:episode|ep\.?)\s*(\d+)\b""", RegexOption.IGNORE_CASE)
                            .find(epName)?.groupValues?.get(1)?.toIntOrNull()
                        newEpisode(epUrl) {
                            this.name = epName
                            this.episode = epNum
                        }
                    } else {
                        null
                    }
                }.distinctBy { it.data }
            }
        }

        val episodes = parsedEpisodes.ifEmpty {
            listOf(
                newEpisode(cleanUrl) {
                    this.name = title
                    this.episode = 1
                }
            )
        }

        return newAnimeLoadResponse(rawTitle, cleanUrl, TvType.Anime) {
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

    private fun isStaticImageLink(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("blogger.googleusercontent.com/img/")) return true
        return Regex("""\.(png|jpe?g|webp|gif)(\?|$)""").containsMatchIn(lower)
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val cleanUrl = data.substringBefore("#")
        val targetIndex = Regex("""[#&?]ep=(\d+)""", RegexOption.IGNORE_CASE)
            .find(data)?.groupValues?.get(1)?.toIntOrNull()

        val doc = app.get(cleanUrl, headers = browserHeaders).document
        val options = doc.select("#episode-select option")
        val targetOptions = if (targetIndex != null && targetIndex >= 1 && targetIndex <= options.size) {
            listOf(options[targetIndex - 1])
        } else {
            options.toList()
        }

        val addedUrls = mutableSetOf<String>()
        var found = false

        targetOptions.forEach { option ->
            val epLabel = option.text().trim().ifEmpty { "Episode ${option.attr("value").trim()}" }
            val candidates = listOf(
                "Server 1" to option.attr("data-server1"),
                "Server 2" to option.attr("data-server2")
            )

            candidates.forEach { (serverLabel, rawAttr) ->
                val videoUrl = rawAttr
                    .trim()
                    .replace("\\/", "/")
                    .replace("&amp;", "&")

                val isInvalid = videoUrl.isEmpty() ||
                    videoUrl.equals("LINK1", ignoreCase = true) ||
                    videoUrl.matches(Regex("""^X+$""", RegexOption.IGNORE_CASE)) ||
                    !videoUrl.startsWith("http", ignoreCase = true) ||
                    isStaticImageLink(videoUrl)

                if (!isInvalid && addedUrls.add(videoUrl)) {
                    val isDirectStream = videoUrl.contains(".m3u8", ignoreCase = true) ||
                        videoUrl.contains(".mp4", ignoreCase = true)

                    if (isDirectStream) {
                        callback.invoke(
                            newExtractorLink(
                                source = this.name,
                                name = "${this.name} - $epLabel ($serverLabel)",
                                url = videoUrl,
                                type = if (videoUrl.contains(".m3u8", ignoreCase = true)) {
                                    ExtractorLinkType.M3U8
                                } else {
                                    ExtractorLinkType.VIDEO
                                }
                            ) {
                                this.referer = cleanUrl
                                this.headers = browserHeaders + ("Referer" to cleanUrl)
                                this.quality = Qualities.Unknown.value
                            }
                        )
                        found = true
                    } else if (videoUrl.contains("blogger.com/video.g", ignoreCase = true)) {
                        val response = try {
                            app.get(
                                videoUrl,
                                referer = "$mainUrl/",
                                headers = browserHeaders + mapOf(
                                    "Referer" to "$mainUrl/",
                                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                                )
                            )
                        } catch (_: Exception) {
                            null
                        }

                        val body = response?.text.orEmpty()
                        val decodedBody = body
                            .replace("&quot;", "\"")
                            .replace("&#39;", "'")
                            .replace("&amp;", "&")
                            .replace("\\\"", "\"")
                            .replace("\\u003d", "=")
                            .replace("\\u0026", "&")
                            .replace("\\u002F", "/")
                            .replace("\\/", "/")

                        val playbackMatches = Regex(
                            """https?://[^"'\s<>\\]+googlevideo\.com/videoplayback[^"'\s<>\\]*""",
                            RegexOption.IGNORE_CASE
                        )
                            .findAll(decodedBody)
                            .map { it.value.trim().trimEnd('"', '\'', ',', ';', ')', ']', '\\') }
                            .filter { candidate ->
                                val lower = candidate.lowercase()
                                val isMp4 = lower.contains("mime=video/mp4") ||
                                    lower.contains("mime%3dvideo%2fmp4") ||
                                    Regex("""[?&]itag=18(?:&|$)""").containsMatchIn(lower)
                                val isUnsupported = lower.contains("mime=video/x-flv") ||
                                    lower.contains("mime%3dvideo%2fx-flv") ||
                                    lower.contains("mime=video/3gpp") ||
                                    lower.contains("mime%3dvideo%2f3gpp")
                                candidate.contains("googlevideo.com/videoplayback", ignoreCase = true) &&
                                    isMp4 &&
                                    !isUnsupported
                            }
                            .distinct()
                            .toList()

                        if (playbackMatches.isNotEmpty()) {
                            for (streamUrl in playbackMatches) {
                                if (addedUrls.add(streamUrl)) {
                                    callback.invoke(
                                        newExtractorLink(
                                            source = this.name,
                                            name = "${this.name} - $epLabel ($serverLabel · 360p MP4)",
                                            url = streamUrl,
                                            type = ExtractorLinkType.VIDEO
                                        ) {
                                            this.referer = "https://www.blogger.com/"
                                            this.headers = browserHeaders + ("Referer" to "https://www.blogger.com/")
                                            this.quality = Qualities.P360.value
                                        }
                                    )
                                    found = true
                                }
                            }
                        } else {
                            val extracted = loadExtractor(
                                url = videoUrl,
                                referer = "$mainUrl/",
                                subtitleCallback = subtitleCallback,
                                callback = callback
                            )
                            if (extracted) {
                                found = true
                            }
                        }
                    } else {
                        val extracted = loadExtractor(
                            url = videoUrl,
                            referer = cleanUrl,
                            subtitleCallback = subtitleCallback,
                            callback = callback
                        )
                        if (extracted) {
                            found = true
                        }
                    }
                }
            }
        }

        return found
    }
}
