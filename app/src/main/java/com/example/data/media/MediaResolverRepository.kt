package com.example.data.media

import com.example.model.MediaFormatOption
import com.example.model.MediaType
import com.example.model.ResolvedMedia
import com.example.model.SocialPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface AnalyzeResult {
    data class Success(val media: ResolvedMedia) : AnalyzeResult
    data class NeedsExtractorSetup(
        val url: String,
        val platform: SocialPlatform,
        val title: String?,
        val thumbnailUrl: String?,
        val reason: String
    ) : AnalyzeResult
    data class Error(val message: String) : AnalyzeResult
}

class MediaResolverRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    suspend fun analyzeUrl(
        rawInput: String,
        customExtractorBaseUrl: String = "",
        customExtractorApiKey: String = ""
    ): AnalyzeResult = withContext(Dispatchers.IO) {
        val cleanedUrl = extractFirstUrl(rawInput)
            ?: return@withContext AnalyzeResult.Error("Please paste a valid HTTP or HTTPS media link.")

        val parsedHttpUrl = cleanedUrl.toHttpUrlOrNull()
            ?: return@withContext AnalyzeResult.Error("Invalid URL format. Make sure the link starts with https://")

        val normalizedUrl = parsedHttpUrl.toString()
        val platform = SocialPlatform.detectFromUrl(normalizedUrl)

        // 1. If user configured a Custom Extractor API endpoint and it's a social link (or any page), query it first
        if (customExtractorBaseUrl.isNotBlank() && platform != SocialPlatform.DIRECT) {
            val apiResult = resolveViaCustomExtractorApi(
                targetUrl = normalizedUrl,
                platform = platform,
                extractorBaseUrl = customExtractorBaseUrl,
                apiKey = customExtractorApiKey
            )
            if (apiResult != null) return@withContext apiResult
        }

        // 2. Direct HEAD / Range probe to check if this is already a direct video/audio/image file
        val headInfo = probeMediaUrl(normalizedUrl)
        if (headInfo != null && headInfo.mediaType != null) {
            val fileName = deriveTitleFromUrl(normalizedUrl, headInfo.dispositionFileName)
            val ext = extensionForMime(headInfo.mimeType, normalizedUrl)
            val option = MediaFormatOption(
                id = UUID.randomUUID().toString(),
                mediaType = headInfo.mediaType,
                qualityLabel = qualityLabelFromMime(headInfo.mediaType, headInfo.mimeType, ext),
                subtitle = "${ext.uppercase(Locale.US)} • Direct Stream",
                mimeType = headInfo.mimeType,
                extension = ext,
                fileSizeBytes = headInfo.contentLength,
                downloadUrl = headInfo.finalUrl,
                isHd = headInfo.mediaType == MediaType.VIDEO || headInfo.mediaType == MediaType.IMAGE
            )
            return@withContext AnalyzeResult.Success(
                ResolvedMedia(
                    sourceUrl = normalizedUrl,
                    platform = platform,
                    title = fileName,
                    thumbnailUrl = if (headInfo.mediaType == MediaType.IMAGE) headInfo.finalUrl else null,
                    options = listOf(option)
                )
            )
        }

        // 3. Fetch public HTML / OpenGraph metadata to discover embedded video, audio, or photo assets
        try {
            val htmlRequest = Request.Builder()
                .url(normalizedUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                .build()

            client.newCall(htmlRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext if (platform != SocialPlatform.DIRECT) {
                        AnalyzeResult.NeedsExtractorSetup(
                            url = normalizedUrl,
                            platform = platform,
                            title = "${platform.displayName} Media",
                            thumbnailUrl = null,
                            reason = "${platform.displayName} returned HTTP ${response.code}. Connect a custom extractor API endpoint in Settings to unlock multi-quality ${platform.displayName} streams."
                        )
                    } else {
                        AnalyzeResult.Error("Server responded with HTTP ${response.code}. Please verify the link is public.")
                    }
                }

                val contentType = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                val directType = classifyMimeType(contentType)
                if (directType != null) {
                    val contentLength = response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                    val ext = extensionForMime(contentType, normalizedUrl)
                    val title = deriveTitleFromUrl(normalizedUrl, null)
                    val opt = MediaFormatOption(
                        id = UUID.randomUUID().toString(),
                        mediaType = directType,
                        qualityLabel = qualityLabelFromMime(directType, contentType, ext),
                        subtitle = "${ext.uppercase(Locale.US)} • Direct File",
                        mimeType = contentType.substringBefore(';').ifBlank { defaultMimeFor(directType) },
                        extension = ext,
                        fileSizeBytes = contentLength,
                        downloadUrl = response.request.url.toString(),
                        isHd = true
                    )
                    return@withContext AnalyzeResult.Success(
                        ResolvedMedia(
                            sourceUrl = normalizedUrl,
                            platform = platform,
                            title = title,
                            thumbnailUrl = if (directType == MediaType.IMAGE) opt.downloadUrl else null,
                            options = listOf(opt)
                        )
                    )
                }

                // Read up to 512KB of HTML for metadata extraction
                val bodyBytes = response.body?.source()?.let { source ->
                    source.request(512 * 1024L)
                    source.buffer.clone().readByteArray(minOf(source.buffer.size, 512 * 1024L))
                } ?: ByteArray(0)
                val html = String(bodyBytes, Charsets.UTF_8)

                val pageTitle = extractMetaContent(html, "og:title")
                    ?: extractMetaContent(html, "twitter:title")
                    ?: extractHtmlTitle(html)
                    ?: deriveTitleFromUrl(normalizedUrl, null)

                val ogImage = resolveRelativeUrl(
                    normalizedUrl,
                    extractMetaContent(html, "og:image:secure_url")
                        ?: extractMetaContent(html, "og:image")
                        ?: extractMetaContent(html, "twitter:image")
                )

                val discoveredOptions = mutableListOf<MediaFormatOption>()
                val seenUrls = mutableSetOf<String>()

                val videoCandidates = buildList {
                    extractMetaContent(html, "og:video:secure_url")?.let { add(it) }
                    extractMetaContent(html, "og:video:url")?.let { add(it) }
                    extractMetaContent(html, "og:video")?.let { add(it) }
                    extractMetaContent(html, "twitter:player:stream")?.let { add(it) }
                    addAll(extractTagMediaSources(html, "video"))
                    addAll(extractJsonMediaUrls(html, listOf("mp4", "webm", "mov")))
                }.mapNotNull { resolveRelativeUrl(normalizedUrl, decodeHtmlEntities(it)) }
                    .distinct()
                    .take(6)

                for ((index, candidate) in videoCandidates.withIndex()) {
                    if (!seenUrls.add(candidate)) continue
                    val probe = probeMediaUrl(candidate)
                    if (probe != null && (probe.mediaType == MediaType.VIDEO || candidate.contains(".mp4", true) || candidate.contains(".webm", true))) {
                        val mime = probe.mimeType.ifBlank { "video/mp4" }
                        val ext = extensionForMime(mime, candidate)
                        val quality = guessQualityLabel(candidate, index, MediaType.VIDEO)
                        discoveredOptions.add(
                            MediaFormatOption(
                                id = UUID.randomUUID().toString(),
                                mediaType = MediaType.VIDEO,
                                qualityLabel = quality,
                                subtitle = "${ext.uppercase(Locale.US)} Video",
                                mimeType = mime,
                                extension = ext,
                                fileSizeBytes = probe.contentLength,
                                downloadUrl = probe.finalUrl,
                                isHd = quality.contains("1080") || quality.contains("720") || quality.contains("HD")
                            )
                        )
                    }
                }

                val audioCandidates = buildList {
                    extractMetaContent(html, "og:audio:secure_url")?.let { add(it) }
                    extractMetaContent(html, "og:audio")?.let { add(it) }
                    addAll(extractTagMediaSources(html, "audio"))
                    addAll(extractJsonMediaUrls(html, listOf("mp3", "m4a", "wav", "ogg")))
                }.mapNotNull { resolveRelativeUrl(normalizedUrl, decodeHtmlEntities(it)) }
                    .distinct()
                    .take(4)

                for ((index, candidate) in audioCandidates.withIndex()) {
                    if (!seenUrls.add(candidate)) continue
                    val probe = probeMediaUrl(candidate)
                    if (probe != null && (probe.mediaType == MediaType.AUDIO || candidate.contains(".mp3", true) || candidate.contains(".m4a", true))) {
                        val mime = probe.mimeType.ifBlank { "audio/mpeg" }
                        val ext = extensionForMime(mime, candidate)
                        discoveredOptions.add(
                            MediaFormatOption(
                                id = UUID.randomUUID().toString(),
                                mediaType = MediaType.AUDIO,
                                qualityLabel = if (index == 0) "Original Audio (${ext.uppercase(Locale.US)})" else "Audio Stream ${index + 1}",
                                subtitle = "${ext.uppercase(Locale.US)} Audio",
                                mimeType = mime,
                                extension = ext,
                                fileSizeBytes = probe.contentLength,
                                downloadUrl = probe.finalUrl,
                                isHd = false
                            )
                        )
                    }
                }

                if (ogImage != null && seenUrls.add(ogImage)) {
                    val imgProbe = probeMediaUrl(ogImage)
                    if (imgProbe != null && imgProbe.mediaType == MediaType.IMAGE) {
                        val ext = extensionForMime(imgProbe.mimeType, ogImage)
                        discoveredOptions.add(
                            MediaFormatOption(
                                id = UUID.randomUUID().toString(),
                                mediaType = MediaType.IMAGE,
                                qualityLabel = if (discoveredOptions.isEmpty()) "Original Photo" else "Cover / Thumbnail Photo",
                                subtitle = "${ext.uppercase(Locale.US)} Image",
                                mimeType = imgProbe.mimeType,
                                extension = ext,
                                fileSizeBytes = imgProbe.contentLength,
                                downloadUrl = imgProbe.finalUrl,
                                isHd = true
                            )
                        )
                    }
                }

                // If we found video/audio, or found an image on a direct link, return Success
                val hasPrimaryPlayable = discoveredOptions.any { it.mediaType == MediaType.VIDEO || it.mediaType == MediaType.AUDIO }
                if (hasPrimaryPlayable || (discoveredOptions.isNotEmpty() && platform == SocialPlatform.DIRECT)) {
                    return@withContext AnalyzeResult.Success(
                        ResolvedMedia(
                            sourceUrl = normalizedUrl,
                            platform = platform,
                            title = decodeHtmlEntities(pageTitle).take(140),
                            thumbnailUrl = ogImage,
                            options = discoveredOptions
                        )
                    )
                }

                // Social link only exposed thumbnail/preview without raw video stream
                if (platform != SocialPlatform.DIRECT) {
                    return@withContext if (discoveredOptions.isNotEmpty()) {
                        // Return the discoverable photo/cover AND inform user in option subtitle, OR allow downloading cover + hint
                        AnalyzeResult.Success(
                            ResolvedMedia(
                                sourceUrl = normalizedUrl,
                                platform = platform,
                                title = decodeHtmlEntities(pageTitle).take(140),
                                thumbnailUrl = ogImage,
                                author = "Connect Extractor API in Settings for multi-quality ${platform.displayName} video streams",
                                options = discoveredOptions
                            )
                        )
                    } else {
                        AnalyzeResult.NeedsExtractorSetup(
                            url = normalizedUrl,
                            platform = platform,
                            title = decodeHtmlEntities(pageTitle).take(140),
                            thumbnailUrl = ogImage,
                            reason = "${platform.displayName} protects video streams behind signed tokens. Add your Extractor API URL (Cobalt / yt-dlp REST) in Settings to select 1080p, 720p, 480p, or MP3 streams with sizes."
                        )
                    }
                }

                AnalyzeResult.Error("No downloadable video, audio, or photo stream was found at that link.")
            }
        } catch (e: Exception) {
            AnalyzeResult.Error(e.localizedMessage ?: "Unable to inspect link. Check your internet connection.")
        }
    }

    private fun resolveViaCustomExtractorApi(
        targetUrl: String,
        platform: SocialPlatform,
        extractorBaseUrl: String,
        apiKey: String
    ): AnalyzeResult? {
        val base = extractorBaseUrl.trim()
        val parsedBase = base.toHttpUrlOrNull() ?: return null
        val jsonMediaType = "application/json; charset=utf-8".toMediaType()
        val options = mutableListOf<MediaFormatOption>()
        var title = "${platform.displayName} Media"
        var thumb: String? = null

        try {
            // Query primary JSON endpoint (compatible with Cobalt v10 and custom multi-format JSON resolvers)
            val requestBodyJson = JSONObject().apply {
                put("url", targetUrl)
                put("videoQuality", "1080")
                put("downloadMode", "auto")
            }.toString()

            val reqBuilder = Request.Builder()
                .url(parsedBase)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", userAgent)
                .post(requestBodyJson.toRequestBody(jsonMediaType))

            if (apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Api-Key $apiKey")
                reqBuilder.header("X-API-Key", apiKey)
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                if (raw.isBlank()) return null
                val json = JSONObject(raw)

                title = json.optString("title").takeIf { it.isNotBlank() }
                    ?: json.optString("filename").takeIf { it.isNotBlank() }
                    ?: title
                thumb = json.optString("thumbnail").takeIf { it.isNotBlank() }

                // Format A: Custom multi-quality resolver returning `formats: [...]`
                val formatsArray: JSONArray? = json.optJSONArray("formats") ?: json.optJSONArray("picker")
                if (formatsArray != null && formatsArray.length() > 0) {
                    for (i in 0 until formatsArray.length()) {
                        val item = formatsArray.optJSONObject(i) ?: continue
                        val url = item.optString("url").takeIf { it.isNotBlank() } ?: continue
                        val rawType = item.optString("type").lowercase(Locale.US)
                        val rawMime = item.optString("mimeType")
                        val mediaType = when {
                            rawType.contains("audio") || rawMime.startsWith("audio/") -> MediaType.AUDIO
                            rawType.contains("photo") || rawType.contains("image") || rawMime.startsWith("image/") -> MediaType.IMAGE
                            else -> MediaType.VIDEO
                        }
                        val sizeFromJson = item.optLong("size", -1L).takeIf { it > 0 }
                            ?: item.optLong("filesize", -1L).takeIf { it > 0 }
                        val probedSize = sizeFromJson ?: probeMediaUrl(url)?.contentLength
                        val mime = rawMime.ifBlank { defaultMimeFor(mediaType) }
                        val ext = item.optString("ext").ifBlank { extensionForMime(mime, url) }
                        val quality = item.optString("quality").ifBlank {
                            when (mediaType) {
                                MediaType.VIDEO -> "HD Video"
                                MediaType.AUDIO -> "Audio (${ext.uppercase(Locale.US)})"
                                MediaType.IMAGE -> "Original Photo"
                            }
                        }
                        options.add(
                            MediaFormatOption(
                                id = UUID.randomUUID().toString(),
                                mediaType = mediaType,
                                qualityLabel = quality,
                                subtitle = "${ext.uppercase(Locale.US)} • Extractor API",
                                mimeType = mime,
                                extension = ext,
                                fileSizeBytes = probedSize,
                                downloadUrl = url,
                                isHd = quality.contains("1080") || quality.contains("720") || quality.contains("4K") || quality.contains("HD")
                            )
                        )
                    }
                } else {
                    // Format B: Single tunnel/redirect URL (Cobalt style) — fetch 1080p, 720p, 480p, and Audio options
                    val directUrl = json.optString("url").takeIf { it.isNotBlank() }
                    if (directUrl != null) {
                        val probe = probeMediaUrl(directUrl)
                        val mime = probe?.mimeType ?: "video/mp4"
                        val mediaType = probe?.mediaType ?: MediaType.VIDEO
                        val ext = extensionForMime(mime, directUrl)
                        options.add(
                            MediaFormatOption(
                                id = UUID.randomUUID().toString(),
                                mediaType = mediaType,
                                qualityLabel = if (mediaType == MediaType.VIDEO) "1080p Full HD" else qualityLabelFromMime(mediaType, mime, ext),
                                subtitle = "${ext.uppercase(Locale.US)} • Extractor API",
                                mimeType = mime,
                                extension = ext,
                                fileSizeBytes = probe?.contentLength,
                                downloadUrl = directUrl,
                                isHd = true
                            )
                        )
                    }
                }
            }

            // If Cobalt-style single stream returned only 1 video, request 720p & Audio MP3 variants as well
            if (options.size == 1 && options.first().mediaType == MediaType.VIDEO) {
                val extraSpecs = listOf(
                    Triple("720", "auto", "720p HD"),
                    Triple("480", "auto", "480p Data Saver"),
                    Triple("1080", "audio", "MP3 Audio (High)")
                )
                for ((qualityParam, mode, label) in extraSpecs) {
                    val body = JSONObject().apply {
                        put("url", targetUrl)
                        put("videoQuality", qualityParam)
                        put("downloadMode", mode)
                    }.toString()
                    val req = Request.Builder()
                        .url(parsedBase)
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("User-Agent", userAgent)
                        .apply {
                            if (apiKey.isNotBlank()) {
                                header("Authorization", "Api-Key $apiKey")
                                header("X-API-Key", apiKey)
                            }
                        }
                        .post(body.toRequestBody(jsonMediaType))
                        .build()
                    runCatching {
                        client.newCall(req).execute().use { r ->
                            if (!r.isSuccessful) return@use
                            val j = JSONObject(r.body?.string().orEmpty())
                            val u = j.optString("url").takeIf { it.isNotBlank() } ?: return@use
                            if (options.any { it.downloadUrl == u }) return@use
                            val p = probeMediaUrl(u)
                            val mType = if (mode == "audio") MediaType.AUDIO else MediaType.VIDEO
                            val mime = p?.mimeType ?: defaultMimeFor(mType)
                            val ext = if (mType == MediaType.AUDIO) "mp3" else extensionForMime(mime, u)
                            options.add(
                                MediaFormatOption(
                                    id = UUID.randomUUID().toString(),
                                    mediaType = mType,
                                    qualityLabel = label,
                                    subtitle = "${ext.uppercase(Locale.US)} • Extractor API",
                                    mimeType = mime,
                                    extension = ext,
                                    fileSizeBytes = p?.contentLength,
                                    downloadUrl = u,
                                    isHd = qualityParam == "720"
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }

        if (options.isEmpty()) return null
        return AnalyzeResult.Success(
            ResolvedMedia(
                sourceUrl = targetUrl,
                platform = platform,
                title = title.take(140),
                thumbnailUrl = thumb,
                options = options
            )
        )
    }

    private data class ProbeInfo(
        val finalUrl: String,
        val mimeType: String,
        val mediaType: MediaType?,
        val contentLength: Long?,
        val dispositionFileName: String?
    )

    private fun probeMediaUrl(url: String): ProbeInfo? {
        return try {
            val headReq = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", userAgent)
                .build()

            client.newCall(headReq).execute().use { response ->
                if (response.isSuccessful) {
                    val mime = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
                    val length = response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                    val mediaType = classifyMimeType(mime) ?: classifyByExtension(response.request.url.toString())
                    return ProbeInfo(
                        finalUrl = response.request.url.toString(),
                        mimeType = mime.ifBlank { mediaType?.let { defaultMimeFor(it) } ?: "" },
                        mediaType = mediaType,
                        contentLength = length,
                        dispositionFileName = parseDispositionFilename(response.header("Content-Disposition"))
                    )
                }
            }

            // Fallback: light ranged GET (some CDNs disallow HEAD)
            val rangeReq = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", userAgent)
                .header("Range", "bytes=0-1023")
                .build()
            client.newCall(rangeReq).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) return null
                val mime = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
                val contentRangeTotal = response.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.toLongOrNull()
                    ?.takeIf { it > 0 }
                val length = contentRangeTotal ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                val mediaType = classifyMimeType(mime) ?: classifyByExtension(response.request.url.toString())
                ProbeInfo(
                    finalUrl = response.request.url.toString(),
                    mimeType = mime.ifBlank { mediaType?.let { defaultMimeFor(it) } ?: "" },
                    mediaType = mediaType,
                    contentLength = length,
                    dispositionFileName = parseDispositionFilename(response.header("Content-Disposition"))
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractFirstUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val regex = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
        val match = regex.find(trimmed)?.value
        if (match != null) return match.trimEnd('.', ',', ')', ']')
        if (trimmed.contains('.') && !trimmed.contains(' ')) {
            return "https://$trimmed"
        }
        return null
    }

    private fun classifyMimeType(mime: String): MediaType? = when {
        mime.startsWith("video/") -> MediaType.VIDEO
        mime.startsWith("audio/") -> MediaType.AUDIO
        mime.startsWith("image/") -> MediaType.IMAGE
        else -> null
    }

    private fun classifyByExtension(url: String): MediaType? {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return when {
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv") || path.endsWith(".mov") -> MediaType.VIDEO
            path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".wav") || path.endsWith(".ogg") || path.endsWith(".aac") -> MediaType.AUDIO
            path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".gif") -> MediaType.IMAGE
            else -> null
        }
    }

    private fun defaultMimeFor(type: MediaType): String = when (type) {
        MediaType.VIDEO -> "video/mp4"
        MediaType.AUDIO -> "audio/mpeg"
        MediaType.IMAGE -> "image/jpeg"
    }

    private fun extensionForMime(mime: String, url: String): String {
        val cleanMime = mime.substringBefore(';').trim().lowercase(Locale.US)
        return when (cleanMime) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "video/quicktime" -> "mov"
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/ogg" -> "ogg"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> {
                val urlExt = url.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.US)
                if (urlExt.length in 2..4 && urlExt.all { it.isLetterOrDigit() }) urlExt else "mp4"
            }
        }
    }

    private fun qualityLabelFromMime(type: MediaType, mime: String, ext: String): String = when (type) {
        MediaType.VIDEO -> "Original Video (${ext.uppercase(Locale.US)})"
        MediaType.AUDIO -> "Original Audio (${ext.uppercase(Locale.US)})"
        MediaType.IMAGE -> "Original Photo (${ext.uppercase(Locale.US)})"
    }

    private fun guessQualityLabel(url: String, index: Int, type: MediaType): String {
        val lower = url.lowercase(Locale.US)
        return when {
            lower.contains("2160") || lower.contains("4k") -> "4K Ultra HD"
            lower.contains("1080") -> "1080p Full HD"
            lower.contains("720") -> "720p HD"
            lower.contains("480") -> "480p SD"
            lower.contains("360") -> "360p Compact"
            index == 0 -> if (type == MediaType.VIDEO) "HD Video" else "Original"
            else -> "Stream ${index + 1}"
        }
    }

    private fun deriveTitleFromUrl(url: String, dispositionName: String?): String {
        if (!dispositionName.isNullOrBlank()) {
            return dispositionName.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Media File" }
        }
        val segment = url.substringBefore('?').substringAfterLast('/')
        val decoded = runCatching { URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
        val clean = decoded.substringBeforeLast('.').replace(Regex("[_\\-]+"), " ").trim()
        return clean.takeIf { it.length >= 2 } ?: "Ezee Media"
    }

    private fun parseDispositionFilename(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""filename\*?=(?:UTF-8''|")?([^";]+)""", RegexOption.IGNORE_CASE).find(header)
        return match?.groupValues?.getOrNull(1)?.trim('"')
    }

    private fun extractMetaContent(html: String, key: String): String? {
        val escaped = Regex.escape(key)
        val patterns = listOf(
            Regex("""<meta[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$escaped["']""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val found = pattern.find(html)?.groupValues?.getOrNull(1)?.trim()
            if (!found.isNullOrBlank()) return found
        }
        return null
    }

    private fun extractHtmlTitle(html: String): String? {
        return Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractTagMediaSources(html: String, tag: String): List<String> {
        val results = mutableListOf<String>()
        val tagSrc = Regex("""<$tag[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        tagSrc.findAll(html).forEach { results.add(it.groupValues[1]) }
        val sourceSrc = Regex("""<source[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        sourceSrc.findAll(html).forEach { results.add(it.groupValues[1]) }
        return results
    }

    private fun extractJsonMediaUrls(html: String, extensions: List<String>): List<String> {
        val extGroup = extensions.joinToString("|")
        val regex = Regex("""https?:\\?/\\?/[^"'\s<>\\]+\.(?:$extGroup)(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
        return regex.findAll(html)
            .map { it.value.replace("\\/", "/").replace("\\u0026", "&") }
            .distinct()
            .take(6)
            .toList()
    }

    private fun resolveRelativeUrl(baseUrl: String, candidate: String?): String? {
        if (candidate.isNullOrBlank()) return null
        val parsedBase = baseUrl.toHttpUrlOrNull() ?: return null
        return parsedBase.resolve(candidate)?.toString()
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }
}
