package com.github.abusalam.gps_coordinates.data

import com.squareup.moshi.JsonReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class SharedLocationData(
    val latitude: Double,
    val longitude: Double,
    val label: String? = null,
    val sourceUrl: String? = null
)

sealed class SharedLocationParseResult {
    data class Success(val data: SharedLocationData) : SharedLocationParseResult()
    data class RequiresWebView(
        val url: String,
        val fallbackLabel: String? = null,
        val originalUrl: String? = null
    ) : SharedLocationParseResult()
    data class Failure(
        val message: String,
        val retryableUrl: String? = null
    ) : SharedLocationParseResult()
}

sealed class CandidateUrlResult {
    data class Valid(val url: String) : CandidateUrlResult()
    data class Invalid(val message: String) : CandidateUrlResult()
}

object GoogleMapsLinkParser {

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val CONSENT_COOKIES =
        "SOCS=CAESHAgBEhJnd3NfMjAyMzA4MTAtMF9SQzIaAmVuIAEaBgiA_LyaBg; CONSENT=YES+cb.20210328-17-p0.en+FX+667"

    private const val MAX_HTML_BYTES = 2L * 1024L * 1024L
    private const val DNS_CACHE_TTL_MS = 5 * 60 * 1000L

    private val shortLinkHosts = setOf(
        "maps.app.goo.gl",
        "app.goo.gl",
        "goo.gl",
        "g.co",
        "g.page"
    )

    private data class CachedDnsEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    private val dohCache = ConcurrentHashMap<String, CachedDnsEntry>()

    private val dohBootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private fun createDns(forceDohForAll: Boolean): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val normalized = hostname.lowercase().trimEnd('.')
            if (forceDohForAll || normalized in shortLinkHosts) {
                val dohResults = resolveViaDoh(normalized)
                if (dohResults.isNotEmpty()) {
                    return dohResults
                }
                return Dns.SYSTEM.lookup(hostname)
            }

            return try {
                Dns.SYSTEM.lookup(hostname)
            } catch (e: UnknownHostException) {
                val dohResults = resolveViaDoh(normalized)
                if (dohResults.isNotEmpty()) {
                    dohResults
                } else {
                    throw e
                }
            }
        }
    }

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(createDns(forceDohForAll = false))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val dohOnlyHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(createDns(forceDohForAll = true))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val allowedGoogleHosts = setOf(
        "maps.app.goo.gl",
        "app.goo.gl",
        "goo.gl",
        "g.co",
        "g.page",
        "maps.google.com",
        "www.google.com",
        "google.com",
        "consent.google.com"
    )

    private val googleCountryDomainRegex =
        Regex("""^(?:maps\.|www\.)?google\.(?:[a-z]{2,3}|co\.[a-z]{2}|com\.[a-z]{2})$""")

    private val urlRegex = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val geoRegex = Regex("""geo:[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val intentUrlRegex = Regex("""intent://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val data3d4dRegex = Regex("""(?:!|%21)3d(-?\d+(?:\.\d+)?)(?:!|%21)4d(-?\d+(?:\.\d+)?)""")
    private val pb2d3dRegex = Regex("""(?:!|%21)2d(-?\d+(?:\.\d+)?)(?:!|%21)3d(-?\d+(?:\.\d+)?)""")
    private val atCoordRegex = Regex("""@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
    private val searchPathCoordRegex = Regex("""/maps/search/(-?\d+(?:\.\d+)?)[,\s+]+(-?\d+(?:\.\d+)?)""")
    private val placePathRegex = Regex("""/maps/(?:preview/)?place/([^/@?]+)""")
    private val previewPlaceAtRegex = Regex("""/maps/preview/place/([^"'\\<>?]+?)/@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
    private val coordPairWithOptionalLabelRegex = Regex(
        """^\s*(?:loc:)?\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*(?:\(([^)]+)\))?""",
        RegexOption.IGNORE_CASE
    )
    private val decimalCoordPairRegex = Regex("""(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)""")
    private val htmlStaticMapMarkersRegex = Regex(
        """staticmap[^"']*?markers=(?:[^&"']*?(?:%7C|\|))?(-?\d+(?:\.\d+)?)(?:,|%2C)(-?\d+(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val htmlStaticMapCenterRegex = Regex(
        """staticmap[^"']*?center=(-?\d+(?:\.\d+)?)(?:,|%2C)(-?\d+(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val htmlLlRegex = Regex("""(?:\\u0026|&amp;|&|\?)ll=(-?\d+(?:\.\d+)?)(?:,|%2C)(-?\d+(?:\.\d+)?)""")
    private val htmlOgTitleRegex1 = Regex("""<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val htmlOgTitleRegex2 = Regex("""<meta[^>]*content=["']([^"']+)["'][^>]*property=["']og:title["']""", RegexOption.IGNORE_CASE)
    private val htmlTitleTagRegex = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
    private val htmlMetaRefreshRegex1 = Regex("""<meta[^>]*http-equiv=["']refresh["'][^>]*content=["'][^"']*url=([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
    private val htmlMetaRefreshRegex2 = Regex("""<meta[^>]*content=["'][^"']*url=([^"'\s>]+)["'][^>]*http-equiv=["']refresh["']""", RegexOption.IGNORE_CASE)
    private val htmlCanonicalRegex1 = Regex("""<link[^>]*rel=["']canonical["'][^>]*href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val htmlCanonicalRegex2 = Regex("""<link[^>]*href=["']([^"']+)["'][^>]*rel=["']canonical["']""", RegexOption.IGNORE_CASE)
    private val htmlJsRedirectRegex = Regex("""window\.location(?:(?:\.replace|\.assign)\s*\(|\.href\s*=)\s*["'](https?://[^"']+)["']""")

    fun isValidCoordinates(lat: Double, lon: Double): Boolean {
        return lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    }

    fun isAllowedGoogleHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.lowercase().trimEnd('.')
        return normalized in allowedGoogleHosts ||
            normalized.endsWith(".google.com") ||
            googleCountryDomainRegex.matches(normalized)
    }

    fun extractUrlFromText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        var raw = geoRegex.find(text)?.value ?: urlRegex.find(text)?.value ?: return null
        raw = raw.trimEnd('.', ',', ';', '\'', '"')
        while (raw.endsWith(")") && raw.count { it == '(' } < raw.count { it == ')' }) {
            raw = raw.dropLast(1)
        }
        return raw.ifBlank { null }
    }

    fun extractLabelFromSharedText(extraText: String?, extraSubject: String?): String? {
        if (!extraText.isNullOrBlank()) {
            val nonUrlLines = extraText
                .lineSequence()
                .map { it.trim() }
                .filter { line ->
                    line.isNotEmpty() &&
                        !line.startsWith("http://", ignoreCase = true) &&
                        !line.startsWith("https://", ignoreCase = true) &&
                        !line.startsWith("geo:", ignoreCase = true)
                }
                .map { line ->
                    urlRegex.replace(line, "").trim().trimEnd(':', '-', ' ')
                }
                .filter { line ->
                    line.isNotEmpty() &&
                        !coordPairWithOptionalLabelRegex.matches(line) &&
                        !decimalCoordPairRegex.matches(line)
                }
                .toList()

            if (nonUrlLines.isNotEmpty()) {
                return nonUrlLines.first().take(80)
            }
        }

        val cleanedSubject = extraSubject?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanedSubject != null && !cleanedSubject.startsWith("http", ignoreCase = true)) {
            return cleanedSubject.take(80)
        }

        return null
    }

    fun unwrapIntentUrl(url: String): String? {
        val trimmed = url.trim()
        if (!trimmed.startsWith("intent://", ignoreCase = true)) return null

        val beforeFragment = trimmed.substringBefore("#Intent;")
        val fragment = trimmed.substringAfter("#Intent;", "")

        // 1. Check ?link=... query parameter (used by Firebase Dynamic Links / maps.app.goo.gl)
        val query = beforeFragment.substringAfter("?", "")
        if (query.isNotEmpty()) {
            val params = parseQueryParams(query)
            params["link"]?.takeIf { it.startsWith("http", ignoreCase = true) }?.let { return it }
        }

        // 2. Check S.browser_fallback_url=... inside #Intent;...;end
        if (fragment.isNotEmpty()) {
            for (part in fragment.split(";")) {
                if (part.startsWith("S.browser_fallback_url=")) {
                    val decoded = urlDecode(part.removePrefix("S.browser_fallback_url="))
                    if (decoded.startsWith("http", ignoreCase = true) && !decoded.contains("play.google.com/store")) {
                        return decoded
                    }
                }
            }
        }

        // 3. Reconstruct https:// from intent://host/path#Intent;scheme=https;...
        val scheme = fragment.split(";")
            .firstOrNull { it.startsWith("scheme=") }
            ?.removePrefix("scheme=")
            ?.takeIf { it == "http" || it == "https" }
            ?: "https"

        val hostAndPath = beforeFragment.removePrefix("intent://")
        return if (hostAndPath.isNotEmpty()) "$scheme://$hostAndPath" else null
    }

    fun parseCoordinatesFromGeoUri(geoUri: String): SharedLocationData? {
        val trimmed = geoUri.trim()
        if (!trimmed.startsWith("geo:", ignoreCase = true)) return null

        val withoutScheme = trimmed.substring(4)
        val parts = withoutScheme.split("?", limit = 2)
        val coordSegment = parts[0]
        val queryString = parts.getOrNull(1)

        var queryLabel: String? = null
        var queryCoords: Pair<Double, Double>? = null
        var hasTextQuery = false

        if (!queryString.isNullOrBlank()) {
            val params = parseQueryParams(queryString)
            val qVal = params["q"]
            if (!qVal.isNullOrBlank()) {
                val match = coordPairWithOptionalLabelRegex.find(qVal)
                if (match != null) {
                    val lat = match.groupValues[1].toDoubleOrNull()
                    val lon = match.groupValues[2].toDoubleOrNull()
                    val lbl = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
                    if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                        queryCoords = lat to lon
                        queryLabel = lbl
                    }
                } else {
                    hasTextQuery = true
                    queryLabel = qVal.trim().takeIf { it.isNotEmpty() }
                }
            }
        }

        if (queryCoords != null) {
            return SharedLocationData(
                latitude = queryCoords.first,
                longitude = queryCoords.second,
                label = queryLabel,
                sourceUrl = trimmed
            )
        }

        val segParts = coordSegment.split(",")
        if (segParts.size >= 2) {
            val lat = segParts[0].trim().toDoubleOrNull()
            val lon = segParts[1].trim().toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                // geo:0,0?q=Address uses (0,0) as a placeholder for text search; avoid returning Null Island
                if (lat == 0.0 && lon == 0.0 && hasTextQuery) {
                    return null
                }
                return SharedLocationData(
                    latitude = lat,
                    longitude = lon,
                    label = queryLabel,
                    sourceUrl = trimmed
                )
            }
        }

        return null
    }

    fun hasExactPinCoordinates(urlString: String): Boolean {
        val trimmed = urlString.trim()
        if (trimmed.startsWith("geo:", ignoreCase = true)) {
            return parseCoordinatesFromGeoUri(trimmed) != null
        }
        if (trimmed.startsWith("intent://", ignoreCase = true)) {
            val unwrapped = unwrapIntentUrl(trimmed) ?: return false
            return hasExactPinCoordinates(unwrapped)
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
        val rawQuery = uri?.rawQuery
        val params = if (!rawQuery.isNullOrBlank()) parseQueryParams(rawQuery) else emptyMap()

        for (redirectParam in listOf("continue", "link", "url", "u")) {
            val nested = params[redirectParam]
            if (!nested.isNullOrBlank() && (nested.startsWith("http", ignoreCase = true) || nested.startsWith("geo:", ignoreCase = true))) {
                if (hasExactPinCoordinates(nested)) return true
            }
        }

        data3d4dRegex.findAll(trimmed).lastOrNull()?.let { match ->
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) return true
        }

        for (key in listOf("q", "query", "ll", "sll", "center", "destination", "daddr")) {
            val value = params[key] ?: continue
            val match = coordPairWithOptionalLabelRegex.find(value) ?: continue
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) return true
        }

        searchPathCoordRegex.find(trimmed)?.let { match ->
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) return true
        }

        return false
    }

    fun parseCoordinatesFromUrl(urlString: String): SharedLocationData? {
        val trimmed = urlString.trim()
        if (trimmed.startsWith("geo:", ignoreCase = true)) {
            return parseCoordinatesFromGeoUri(trimmed)
        }
        if (trimmed.startsWith("intent://", ignoreCase = true)) {
            val unwrapped = unwrapIntentUrl(trimmed) ?: return null
            return parseCoordinatesFromUrl(unwrapped)
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
        val rawQuery = uri?.rawQuery
        val params = if (!rawQuery.isNullOrBlank()) parseQueryParams(rawQuery) else emptyMap()

        // Check embedded redirect URLs (e.g. consent.google.com?continue=..., maps.app.goo.gl/?link=...)
        for (redirectParam in listOf("continue", "link", "url", "u")) {
            val nested = params[redirectParam]
            if (!nested.isNullOrBlank() && (nested.startsWith("http", ignoreCase = true) || nested.startsWith("geo:", ignoreCase = true))) {
                parseCoordinatesFromUrl(nested)?.let { return it }
            }
        }

        val placeNameFromPath = extractPlaceNameFromPath(uri?.rawPath ?: trimmed)

        // 1. Exact pin marker: !3d<lat>!4d<lon> (prefer last occurrence if multiple, as final target is usually last)
        val dataMatches = data3d4dRegex.findAll(trimmed).toList()
        if (dataMatches.isNotEmpty()) {
            val lastMatch = dataMatches.last()
            val lat = lastMatch.groupValues[1].toDoubleOrNull()
            val lon = lastMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(
                    latitude = lat,
                    longitude = lon,
                    label = placeNameFromPath ?: params["q"]?.takeIf { coordPairWithOptionalLabelRegex.find(it) == null },
                    sourceUrl = trimmed
                )
            }
        }

        // 2. Query parameters: q, query, ll, sll, center, destination, daddr
        for (key in listOf("q", "query", "ll", "sll", "center", "destination", "daddr")) {
            val value = params[key] ?: continue
            val match = coordPairWithOptionalLabelRegex.find(value)
            if (match != null) {
                val lat = match.groupValues[1].toDoubleOrNull()
                val lon = match.groupValues[2].toDoubleOrNull()
                val labelFromParam = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
                if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                    return SharedLocationData(
                        latitude = lat,
                        longitude = lon,
                        label = labelFromParam ?: placeNameFromPath,
                        sourceUrl = trimmed
                    )
                }
            }
        }

        // 3. Viewport/path @lat,lon
        val atMatch = atCoordRegex.find(trimmed)
        if (atMatch != null) {
            val lat = atMatch.groupValues[1].toDoubleOrNull()
            val lon = atMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                val qLabel = params["q"]?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("loc:", ignoreCase = true) }
                return SharedLocationData(
                    latitude = lat,
                    longitude = lon,
                    label = placeNameFromPath ?: qLabel,
                    sourceUrl = trimmed
                )
            }
        }

        // 4. /maps/search/<lat>,<lon>
        val searchMatch = searchPathCoordRegex.find(trimmed)
        if (searchMatch != null) {
            val lat = searchMatch.groupValues[1].toDoubleOrNull()
            val lon = searchMatch.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(
                    latitude = lat,
                    longitude = lon,
                    label = placeNameFromPath,
                    sourceUrl = trimmed
                )
            }
        }

        // 5. Protobuf pb parameter in URL: !2d<lon>!3d<lat>
        pb2d3dRegex.find(trimmed)?.let { match ->
            val lon = match.groupValues[1].toDoubleOrNull()
            val lat = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(
                    latitude = lat,
                    longitude = lon,
                    label = placeNameFromPath,
                    sourceUrl = trimmed
                )
            }
        }

        return null
    }

    fun parseRawCoordinates(text: String): SharedLocationData? {
        val match = decimalCoordPairRegex.find(text) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (!isValidCoordinates(lat, lon)) return null
        return SharedLocationData(latitude = lat, longitude = lon)
    }

    fun extractHtmlTitleLabel(html: String): String? {
        val ogTitle = (htmlOgTitleRegex1.find(html) ?: htmlOgTitleRegex2.find(html))
            ?.groupValues?.getOrNull(1)
            ?.let(::decodeHtmlEntities)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Google Maps", ignoreCase = true) }

        val titleFromTag = htmlTitleTagRegex.find(html)
            ?.groupValues?.getOrNull(1)
            ?.let(::decodeHtmlEntities)
            ?.trim()
            ?.removeSuffix(" - Google Maps")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Google Maps", ignoreCase = true) }

        return ogTitle ?: titleFromTag
    }

    fun parseCoordinatesFromHtml(html: String, fallbackUrl: String? = null): SharedLocationData? {
        val fallbackLabel = extractHtmlTitleLabel(html)

        // 1. /maps/preview/place/<name>/@<lat>,<lon>
        previewPlaceAtRegex.find(html)?.let { match ->
            val decodedPlace = urlDecode(match.groupValues[1]).trim()
                .takeIf { it.isNotEmpty() && !decimalCoordPairRegex.matches(it) }
            val lat = match.groupValues[2].toDoubleOrNull()
            val lon = match.groupValues[3].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(lat, lon, fallbackLabel ?: decodedPlace, fallbackUrl)
            }
        }

        // 2. Exact pin !3d<lat>!4d<lon>
        data3d4dRegex.findAll(html).lastOrNull()?.let { match ->
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(lat, lon, fallbackLabel, fallbackUrl)
            }
        }

        // 3. staticmap?markers=<lat>,<lon> (explicit pin marker)
        htmlStaticMapMarkersRegex.find(html)?.let { match ->
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(lat, lon, fallbackLabel, fallbackUrl)
            }
        }

        // 4. ll=lat,lon
        htmlLlRegex.find(html)?.let { match ->
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(lat, lon, fallbackLabel, fallbackUrl)
            }
        }

        // 5. staticmap?center=<lat>,<lon> ONLY when not an un-hydrated SPA shell (which sets center= to IP geolocation!)
        val isSpaShellWithGenericFallback = html.contains("APP_INITIALIZATION_STATE") && fallbackLabel == null
        if (!isSpaShellWithGenericFallback) {
            htmlStaticMapCenterRegex.find(html)?.let { match ->
                val lat = match.groupValues[1].toDoubleOrNull()
                val lon = match.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                    return SharedLocationData(lat, lon, fallbackLabel, fallbackUrl)
                }
            }
        }

        // 6. Generic /@lat,lon in HTML (e.g. canonical/og:url links)
        atCoordRegex.find(html)?.let { match ->
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && isValidCoordinates(lat, lon)) {
                return SharedLocationData(lat, lon, fallbackLabel, fallbackUrl)
            }
        }

        return null
    }

    fun extractHtmlRedirectUrl(html: String): String? {
        val refreshMatch = htmlMetaRefreshRegex1.find(html) ?: htmlMetaRefreshRegex2.find(html)
        refreshMatch?.groupValues?.getOrNull(1)
            ?.trim('\'', '"')
            ?.let(::decodeHtmlEntities)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        htmlJsRedirectRegex.find(html)?.groupValues?.getOrNull(1)
            ?.let(::decodeHtmlEntities)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        intentUrlRegex.find(html)?.value
            ?.let(::unwrapIntentUrl)
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        val canonicalMatch = htmlCanonicalRegex1.find(html) ?: htmlCanonicalRegex2.find(html)
        canonicalMatch?.groupValues?.getOrNull(1)
            ?.let(::decodeHtmlEntities)
            ?.takeIf { it.contains("google.com/maps") || it.contains("maps.google.") }
            ?.let { return it }

        return null
    }

    fun parseCoordinatesFromInput(
        dataString: String?,
        extraText: String?,
        extraSubject: String?
    ): SharedLocationData? {
        val textLabel = extractLabelFromSharedText(extraText, extraSubject)

        if (!dataString.isNullOrBlank()) {
            parseCoordinatesFromUrl(dataString)?.let { parsed ->
                return parsed.copy(label = textLabel ?: parsed.label)
            }
        }

        val extractedUrl = extractUrlFromText(extraText)
        if (!extractedUrl.isNullOrBlank()) {
            parseCoordinatesFromUrl(extractedUrl)?.let { parsed ->
                return parsed.copy(label = textLabel ?: parsed.label)
            }
        }

        if (!extraText.isNullOrBlank()) {
            parseRawCoordinates(extraText)?.let { parsed ->
                return parsed.copy(label = textLabel ?: parsed.label)
            }
        }

        return null
    }

    fun prepareCandidateUrl(
        dataString: String?,
        extraText: String?
    ): CandidateUrlResult {
        val rawCandidate = dataString?.takeIf {
            it.startsWith("http", ignoreCase = true) || it.startsWith("intent://", ignoreCase = true)
        } ?: extractUrlFromText(extraText)

        val candidateUrl = if (rawCandidate?.startsWith("intent://", ignoreCase = true) == true) {
            unwrapIntentUrl(rawCandidate)
        } else {
            rawCandidate
        }

        if (candidateUrl.isNullOrBlank()) {
            return CandidateUrlResult.Invalid(
                "No coordinates or Google Maps link found in the shared content."
            )
        }

        val initialHost = runCatching { URI(candidateUrl).host }.getOrNull()
        if (!isAllowedGoogleHost(initialHost)) {
            return CandidateUrlResult.Invalid(
                "This link does not appear to be a Google Maps location link."
            )
        }

        return CandidateUrlResult.Valid(candidateUrl)
    }

    suspend fun resolveAndParse(
        dataString: String?,
        extraText: String?,
        extraSubject: String?,
        httpClient: OkHttpClient = defaultHttpClient
    ): SharedLocationParseResult {
        // 1. Try local synchronous parsing first
        parseCoordinatesFromInput(dataString, extraText, extraSubject)?.let {
            return SharedLocationParseResult.Success(it)
        }

        // 2. Validate candidate Google Maps URL
        val candidateUrl = when (val prepared = prepareCandidateUrl(dataString, extraText)) {
            is CandidateUrlResult.Valid -> prepared.url
            is CandidateUrlResult.Invalid -> {
                return SharedLocationParseResult.Failure(message = prepared.message)
            }
        }

        val textLabel = extractLabelFromSharedText(extraText, extraSubject)

        return withContext(Dispatchers.IO) {
            try {
                var currentUrl: String = candidateUrl
                val visited = mutableSetOf<String>()
                val maxHops = 10

                repeat(maxHops) {
                    if (!visited.add(currentUrl)) {
                        return@withContext SharedLocationParseResult.Failure(
                            message = "Redirect loop while resolving Google Maps link.",
                            retryableUrl = candidateUrl
                        )
                    }

                    val uri = runCatching { URI(currentUrl) }.getOrNull()
                    if (uri == null || !isAllowedGoogleHost(uri.host)) {
                        return@withContext SharedLocationParseResult.Failure(
                            message = "Redirected outside supported Google Maps domains.",
                            retryableUrl = candidateUrl
                        )
                    }

                    val request = Request.Builder()
                        .url(currentUrl)
                        .header("User-Agent", DESKTOP_USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Cookie", CONSENT_COOKIES)
                        .get()
                        .build()

                    val response = try {
                        httpClient.newCall(request).execute()
                    } catch (e: IOException) {
                        logWarn("Request failed for $currentUrl: ${e.javaClass.simpleName}: ${e.message}", e)
                        if (httpClient === defaultHttpClient) {
                            // Retry once forcing DoH in case ISP DNS returned an unreachable edge IP
                            dohOnlyHttpClient.newCall(request).execute()
                        } else {
                            throw e
                        }
                    }

                    response.use { res ->
                        val locationHeader = res.header("Location")
                        if (res.isRedirect && !locationHeader.isNullOrBlank()) {
                            val resolvedRaw = runCatching {
                                URI(currentUrl).resolve(locationHeader).toString()
                            }.getOrElse { locationHeader }

                            val resolvedNext = if (resolvedRaw.startsWith("intent://", ignoreCase = true)) {
                                unwrapIntentUrl(resolvedRaw) ?: resolvedRaw
                            } else {
                                resolvedRaw
                            }

                            // Try parsing coordinates right from the redirect URL before following further
                            parseCoordinatesFromUrl(resolvedNext)?.let { parsed ->
                                return@withContext SharedLocationParseResult.Success(
                                    parsed.copy(
                                        label = textLabel ?: parsed.label,
                                        sourceUrl = resolvedNext
                                    )
                                )
                            }

                            currentUrl = resolvedNext
                        } else {
                            // Final response: inspect final URL first, then bounded HTML body
                            val finalUrl = res.request.url.toString()
                            parseCoordinatesFromUrl(finalUrl)?.let { parsed ->
                                return@withContext SharedLocationParseResult.Success(
                                    parsed.copy(
                                        label = textLabel ?: parsed.label,
                                        sourceUrl = finalUrl
                                    )
                                )
                            }

                            if (res.code == 404) {
                                return@withContext SharedLocationParseResult.Failure(
                                    message = "The shared Google Maps link was not found or has expired.",
                                    retryableUrl = candidateUrl
                                )
                            }

                            val body = res.body?.let { bodyObj ->
                                val source = bodyObj.source()
                                source.request(MAX_HTML_BYTES)
                                val buffer = source.buffer.clone()
                                buffer.readUtf8(minOf(buffer.size, MAX_HTML_BYTES))
                            }

                            if (!body.isNullOrBlank()) {
                                parseCoordinatesFromHtml(body, finalUrl)?.let { parsed ->
                                    return@withContext SharedLocationParseResult.Success(
                                        parsed.copy(
                                            label = textLabel ?: parsed.label,
                                            sourceUrl = finalUrl
                                        )
                                    )
                                }

                                // Some shorteners return a 200 HTML page with meta-refresh, JS redirect, or canonical link
                                val htmlRedirect = extractHtmlRedirectUrl(body)
                                if (!htmlRedirect.isNullOrBlank() && htmlRedirect != currentUrl && htmlRedirect != finalUrl) {
                                    val resolvedHtmlNext = runCatching {
                                        URI(finalUrl).resolve(htmlRedirect).toString()
                                    }.getOrElse { htmlRedirect }

                                    parseCoordinatesFromUrl(resolvedHtmlNext)?.let { parsed ->
                                        return@withContext SharedLocationParseResult.Success(
                                            parsed.copy(
                                                label = textLabel ?: parsed.label,
                                                sourceUrl = resolvedHtmlNext
                                            )
                                        )
                                    }

                                    currentUrl = resolvedHtmlNext
                                    return@use
                                }
                            }

                            // Modern Google Maps short links (?g_st=ac / place CID/FTID links) often require JS execution
                            val finalHost = runCatching { URI(finalUrl).host }.getOrNull()
                            if (isAllowedGoogleHost(finalHost)) {
                                val fallbackLabel = textLabel
                                    ?: body?.let(::extractHtmlTitleLabel)
                                    ?: extractPlaceNameFromPath(finalUrl)
                                return@withContext SharedLocationParseResult.RequiresWebView(
                                    url = finalUrl,
                                    fallbackLabel = fallbackLabel,
                                    originalUrl = candidateUrl
                                )
                            }

                            return@withContext SharedLocationParseResult.Failure(
                                message = "Could not extract GPS coordinates from the Google Maps link.",
                                retryableUrl = candidateUrl
                            )
                        }
                    }
                }

                SharedLocationParseResult.Failure(
                    message = "Too many redirects while resolving Google Maps link.",
                    retryableUrl = candidateUrl
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnknownHostException) {
                logWarn("DNS failure resolving $candidateUrl", e)
                SharedLocationParseResult.Failure(
                    message = "Could not look up Google Maps domain. Check your internet connection or DNS settings and try again.",
                    retryableUrl = candidateUrl
                )
            } catch (e: SocketTimeoutException) {
                logWarn("Timeout resolving $candidateUrl", e)
                SharedLocationParseResult.Failure(
                    message = "Timed out while resolving the shortened Google Maps link. Check your internet connection and try again.",
                    retryableUrl = candidateUrl
                )
            } catch (e: SSLException) {
                logWarn("TLS/SSL failure resolving $candidateUrl", e)
                SharedLocationParseResult.Failure(
                    message = "Secure connection failed while resolving the Google Maps link. Check your network and try again.",
                    retryableUrl = candidateUrl
                )
            } catch (e: Exception) {
                logWarn("Error resolving $candidateUrl: ${e.javaClass.simpleName}: ${e.message}", e)
                SharedLocationParseResult.Failure(
                    message = "Unable to resolve shortened Google Maps link. Check your internet connection and try again.",
                    retryableUrl = candidateUrl
                )
            }
        }
    }

    private fun resolveViaDoh(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        dohCache[hostname]?.let { cached ->
            if (cached.expiresAtMs > now && cached.addresses.isNotEmpty()) {
                return cached.addresses
            }
        }

        val endpoints = listOf(
            "https://8.8.8.8/resolve?name=${urlEncode(hostname)}&type=A",
            "https://1.1.1.1/dns-query?name=${urlEncode(hostname)}&type=A"
        )

        for (endpoint in endpoints) {
            val addresses = runCatching {
                val req = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "application/dns-json")
                    .get()
                    .build()
                dohBootstrapClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use emptyList()
                    val json = res.body?.string() ?: return@use emptyList()
                    parseDohIpv4Addresses(hostname, json)
                }
            }.getOrElse { emptyList() }

            if (addresses.isNotEmpty()) {
                dohCache[hostname] = CachedDnsEntry(addresses, now + DNS_CACHE_TTL_MS)
                return addresses
            }
        }

        return emptyList()
    }

    internal fun parseDohIpv4Addresses(hostname: String, json: String): List<InetAddress> {
        return runCatching {
            val result = mutableListOf<InetAddress>()
            val reader = JsonReader.of(Buffer().writeUtf8(json))
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "Answer" -> {
                        if (reader.peek() == JsonReader.Token.BEGIN_ARRAY) {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                var type = -1
                                var data: String? = null
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "type" -> {
                                            if (reader.peek() == JsonReader.Token.NUMBER) {
                                                type = reader.nextInt()
                                            } else {
                                                reader.skipValue()
                                            }
                                        }
                                        "data" -> {
                                            if (reader.peek() == JsonReader.Token.STRING) {
                                                data = reader.nextString()
                                            } else {
                                                reader.skipValue()
                                            }
                                        }
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                                if (type == 1 && !data.isNullOrBlank()) {
                                    parseIpv4InetAddress(hostname, data)?.let { result.add(it) }
                                }
                            }
                            reader.endArray()
                        } else {
                            reader.skipValue()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            result
        }.getOrDefault(emptyList())
    }

    private fun parseIpv4InetAddress(hostname: String, ip: String): InetAddress? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val value = parts[i].toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return InetAddress.getByAddress(hostname, bytes)
    }

    private fun logWarn(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) {
                android.util.Log.w("GoogleMapsLinkParser", message, throwable)
            } else {
                android.util.Log.w("GoogleMapsLinkParser", message)
            }
        }
    }

    fun extractPlaceNameFromPath(path: String): String? {
        val match = placePathRegex.find(path) ?: return null
        val rawSegment = match.groupValues[1]
        val decoded = urlDecode(rawSegment).trim()
        if (decoded.isEmpty()) return null
        // Skip if the place segment is purely numeric coordinates
        if (decimalCoordPairRegex.matches(decoded)) return null
        return decoded.take(80)
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) urlDecode(pair.substring(0, idx)) else urlDecode(pair)
            val value = if (idx >= 0) urlDecode(pair.substring(idx + 1)) else ""
            if (key.isNotEmpty()) {
                map[key] = value
            }
        }
        return map
    }

    private fun urlDecode(value: String): String {
        return runCatching {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        }.getOrDefault(value)
    }

    private fun urlEncode(value: String): String {
        return runCatching {
            java.net.URLEncoder.encode(value, StandardCharsets.UTF_8.name())
        }.getOrDefault(value)
    }

    private fun decodeHtmlEntities(value: String): String {
        return value
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }
}
