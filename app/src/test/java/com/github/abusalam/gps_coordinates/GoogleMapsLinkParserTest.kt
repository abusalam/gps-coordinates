package com.github.abusalam.gps_coordinates

import com.github.abusalam.gps_coordinates.data.CandidateUrlResult
import com.github.abusalam.gps_coordinates.data.GoogleMapsLinkParser
import com.github.abusalam.gps_coordinates.data.SharedLocationParseResult
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class GoogleMapsLinkParserTest {

    @Test
    fun parseGeoUriBasic() {
        val result = GoogleMapsLinkParser.parseCoordinatesFromGeoUri("geo:37.774929,-122.419416?z=16")
        assertNotNull(result)
        assertEquals(37.774929, result!!.latitude, 0.000001)
        assertEquals(-122.419416, result.longitude, 0.000001)
    }

    @Test
    fun parseGeoUriZeroPlaceholderWithQueryAndLabel() {
        val result = GoogleMapsLinkParser.parseCoordinatesFromGeoUri(
            "geo:0,0?q=37.819929,-122.478255(Golden+Gate+Bridge)"
        )
        assertNotNull(result)
        assertEquals(37.819929, result!!.latitude, 0.000001)
        assertEquals(-122.478255, result.longitude, 0.000001)
        assertEquals("Golden Gate Bridge", result.label)
    }

    @Test
    fun parseGeoUriTextOnlyQueryDoesNotReturnNullIsland() {
        val result = GoogleMapsLinkParser.parseCoordinatesFromGeoUri("geo:0,0?q=1600+Amphitheatre+Parkway")
        assertNull(result)
    }

    @Test
    fun parsePlaceUrlPrefersExactPin3d4dOverViewportAt() {
        val url = "https://www.google.com/maps/place/Eiffel+Tower/@48.8580000,2.2900000,17z/data=!3m1!4b1!4m6!3m5!1s0x47e66e2964e34e2d:0x8ddca9ee380ef7e0!8m2!3d48.8583701!4d2.2944813!16zL20vMDJqODE"
        val result = GoogleMapsLinkParser.parseCoordinatesFromUrl(url)
        assertNotNull(result)
        assertEquals(48.8583701, result!!.latitude, 0.000001)
        assertEquals(2.2944813, result.longitude, 0.000001)
        assertEquals("Eiffel Tower", result.label)
        assertTrue(GoogleMapsLinkParser.hasExactPinCoordinates(url))
        assertFalse(GoogleMapsLinkParser.hasExactPinCoordinates("https://www.google.com/maps/@48.8580000,2.2900000,17z"))
    }

    @Test
    fun parseMapsQueryParamVariants() {
        val qLoc = GoogleMapsLinkParser.parseCoordinatesFromUrl("https://maps.google.com/maps?q=loc:28.613939,77.209021")
        assertNotNull(qLoc)
        assertEquals(28.613939, qLoc!!.latitude, 0.000001)
        assertEquals(77.209021, qLoc.longitude, 0.000001)

        val apiSearch = GoogleMapsLinkParser.parseCoordinatesFromUrl(
            "https://www.google.com/maps/search/?api=1&query=51.500729,-0.124625"
        )
        assertNotNull(apiSearch)
        assertEquals(51.500729, apiSearch!!.latitude, 0.000001)
        assertEquals(-0.124625, apiSearch.longitude, 0.000001)

        val searchPath = GoogleMapsLinkParser.parseCoordinatesFromUrl(
            "https://www.google.com/maps/search/35.676192,+139.650311"
        )
        assertNotNull(searchPath)
        assertEquals(35.676192, searchPath!!.latitude, 0.000001)
        assertEquals(139.650311, searchPath.longitude, 0.000001)
    }

    @Test
    fun parseConsentRedirectContinueUrl() {
        val consentUrl = "https://consent.google.com/m?continue=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FCentral%2BPark%2F%4040.782865%2C-73.965355%2C15z&gl=DE&m=0&pc=m"
        val result = GoogleMapsLinkParser.parseCoordinatesFromUrl(consentUrl)
        assertNotNull(result)
        assertEquals(40.782865, result!!.latitude, 0.000001)
        assertEquals(-73.965355, result.longitude, 0.000001)
        assertEquals("Central Park", result.label)
    }

    @Test
    fun parseSharedTextWithLabelAndUrl() {
        val sharedText = "Dropped pin\nNear Market St\nhttps://maps.google.com/?q=37.7749,-122.4194"
        val result = GoogleMapsLinkParser.parseCoordinatesFromInput(
            dataString = null,
            extraText = sharedText,
            extraSubject = "Dropped pin"
        )
        assertNotNull(result)
        assertEquals(37.7749, result!!.latitude, 0.0001)
        assertEquals(-122.4194, result.longitude, 0.0001)
        assertEquals("Dropped pin", result.label)
    }

    @Test
    fun parseRawCoordinatesWithSubjectFallback() {
        val result = GoogleMapsLinkParser.parseCoordinatesFromInput(
            dataString = null,
            extraText = "37.774929, -122.419416",
            extraSubject = "Base Camp"
        )
        assertNotNull(result)
        assertEquals(37.774929, result!!.latitude, 0.000001)
        assertEquals(-122.419416, result.longitude, 0.000001)
        assertEquals("Base Camp", result.label)
    }

    @Test
    fun parseHtmlMetaOgImageAndTitle() {
        val html = """
            <html>
            <head>
                <meta property="og:title" content="Taj Mahal · Agra" />
                <meta property="og:image" content="https://maps.google.com/maps/api/staticmap?center=27.175145%2C78.042142&amp;zoom=15&amp;size=900x900" />
            </head>
            </html>
        """.trimIndent()
        val result = GoogleMapsLinkParser.parseCoordinatesFromHtml(html)
        assertNotNull(result)
        assertEquals(27.175145, result!!.latitude, 0.000001)
        assertEquals(78.042142, result.longitude, 0.000001)
        assertEquals("Taj Mahal · Agra", result.label)
    }

    @Test
    fun parseHtmlIgnoresIpFallbackViewportInSpaShell() {
        val spaShellHtml = """
            <html>
            <head>
                <link href="/maps/preview/place?authuser=0&amp;q=Eiffel+Tower&amp;pb=%211m15%211s0x47e66e2964e34e2d%3A0x8ddca9ee380ef7e0%213m12%211m3%211d119085.69%212d79.085568%213d21.13536" rel="preload">
                <title> Google Maps </title>
                <meta content="Google Maps" property="og:title">
                <meta content="https://maps.google.com/maps/api/staticmap?center=21.13536%2C79.085568&amp;zoom=12&amp;size=900x900" property="og:image">
                <script>window.APP_INITIALIZATION_STATE=[[[119085.69,79.085568,21.13536],[0,0,0],[1024,768],13.1]];</script>
            </head>
            </html>
        """.trimIndent()
        assertNull(GoogleMapsLinkParser.parseCoordinatesFromHtml(spaShellHtml))
    }

    @Test
    fun parseHtmlStaticMapMarkersWithStylePrefix() {
        val html = """
            <html><head>
                <meta content="https://maps.google.com/maps/api/staticmap?center=21.13536%2C79.085568&amp;markers=color:red%7C48.858370%2C2.294481" property="og:image">
            </head></html>
        """.trimIndent()
        val result = GoogleMapsLinkParser.parseCoordinatesFromHtml(html)
        assertNotNull(result)
        assertEquals(48.858370, result!!.latitude, 0.000001)
        assertEquals(2.294481, result.longitude, 0.000001)
    }

    @Test
    fun unwrapIntentUrlVariantsAndExtractUrl() {
        val withLinkParam = "intent://maps.app.goo.gl/?link=https://www.google.com/maps/place/@48.8583,2.2944,17z#Intent;package=com.google.android.apps.maps;scheme=https;end;"
        assertEquals("https://www.google.com/maps/place/@48.8583,2.2944,17z", GoogleMapsLinkParser.unwrapIntentUrl(withLinkParam))

        val withFallback = "intent://maps.google.com/maps?q=10.0,20.0#Intent;scheme=https;S.browser_fallback_url=https%3A%2F%2Fmaps.google.com%2F%3Fq%3D10.0%2C20.0;end"
        assertEquals("https://maps.google.com/?q=10.0,20.0", GoogleMapsLinkParser.unwrapIntentUrl(withFallback))

        assertEquals(
            "https://maps.app.goo.gl/abc123",
            GoogleMapsLinkParser.extractUrlFromText("See (https://maps.app.goo.gl/abc123).")
        )
    }

    @Test
    fun resolveShortLinkViaIntentRedirect() = runBlocking {
        val client = mockOkHttpClient { request ->
            when (request.url.toString()) {
                "https://maps.app.goo.gl/xyz?g_st=ac" -> Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header(
                        "Location",
                        "intent://maps.app.goo.gl/?link=https%3A%2F%2Fwww.google.com%2Fmaps%2Fplace%2FEiffel%2BTower%2F%4048.8583701%2C2.2944813%2C17z#Intent;scheme=https;end"
                    )
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
                else -> error("Unexpected request: ${request.url}")
            }
        }

        val result = GoogleMapsLinkParser.resolveAndParse(
            dataString = null,
            extraText = "Eiffel Tower\nhttps://maps.app.goo.gl/xyz?g_st=ac",
            extraSubject = null,
            httpClient = client
        )

        assertTrue(result is SharedLocationParseResult.Success)
        val data = (result as SharedLocationParseResult.Success).data
        assertEquals(48.8583701, data.latitude, 0.000001)
        assertEquals(2.2944813, data.longitude, 0.000001)
        assertEquals("Eiffel Tower", data.label)
    }

    @Test
    fun resolveShortLinkViaMetaRefreshAndHtml3d4d() = runBlocking {
        val client = mockOkHttpClient { request ->
            when (request.url.toString()) {
                "https://goo.gl/maps/abc" -> Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """<html><head><meta content="0;url=https://www.google.com/maps/place/Louvre/data=!4m2!3m1!1s0x1:0x2" http-equiv="refresh"></head></html>"""
                            .toResponseBody("text/html".toMediaType())
                    )
                    .build()
                "https://www.google.com/maps/place/Louvre/data=!4m2!3m1!1s0x1:0x2" -> Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """<html><head><meta property="og:title" content="Louvre Museum"></head><body>!8m2!3d48.8606111!4d2.337644</body></html>"""
                            .toResponseBody("text/html".toMediaType())
                    )
                    .build()
                else -> error("Unexpected request: ${request.url}")
            }
        }

        val result = GoogleMapsLinkParser.resolveAndParse(
            dataString = "https://goo.gl/maps/abc",
            extraText = null,
            extraSubject = null,
            httpClient = client
        )

        assertTrue(result is SharedLocationParseResult.Success)
        val data = (result as SharedLocationParseResult.Success).data
        assertEquals(48.8606111, data.latitude, 0.000001)
        assertEquals(2.337644, data.longitude, 0.000001)
        assertEquals("Louvre Museum", data.label)
    }

    @Test
    fun resolveShortLinkToSpaPlaceIdRequestsWebViewFallback() = runBlocking {
        val expandedUrl = "https://www.google.com/maps/place/Eiffel+Tower/data=!4m2!3m1!1s0x47e66e2964e34e2d:0x8ddca9ee380ef7e0"
        val client = mockOkHttpClient { request ->
            when (request.url.toString()) {
                "https://maps.app.goo.gl/jsOnly?g_st=ac" -> Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", expandedUrl)
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
                expandedUrl -> Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """
                        <html><head>
                            <title> Google Maps </title>
                            <meta content="Google Maps" property="og:title">
                            <meta content="https://maps.google.com/maps/api/staticmap?center=21.13536%2C79.085568&amp;zoom=12&amp;size=900x900" property="og:image">
                            <script>window.APP_INITIALIZATION_STATE=[[[119085.69,79.085568,21.13536]]];</script>
                        </head></html>
                        """.trimIndent().toResponseBody("text/html".toMediaType())
                    )
                    .build()
                else -> error("Unexpected request: ${request.url}")
            }
        }

        val result = GoogleMapsLinkParser.resolveAndParse(
            dataString = "https://maps.app.goo.gl/jsOnly?g_st=ac",
            extraText = null,
            extraSubject = null,
            httpClient = client
        )

        assertTrue(result is SharedLocationParseResult.RequiresWebView)
        val webViewReq = result as SharedLocationParseResult.RequiresWebView
        assertEquals(expandedUrl, webViewReq.url)
        assertEquals("Eiffel Tower", webViewReq.fallbackLabel)
        assertEquals("https://maps.app.goo.gl/jsOnly?g_st=ac", webViewReq.originalUrl)
    }

    @Test
    fun parseDohJsonExtractsValidIpv4RecordsOnly() {
        val dohJson = """
            {
              "Status": 0,
              "Answer": [
                {"name": "maps.app.goo.gl.", "type": 5, "TTL": 60, "data": "alias.example.com."},
                {"name": "maps.app.goo.gl.", "type": 1, "TTL": 300, "data": "192.178.173.138"},
                {"name": "maps.app.goo.gl.", "type": 1, "TTL": 300, "data": "999.1.1.1"},
                {"name": "maps.app.goo.gl.", "type": 1, "TTL": 300, "data": "142.250.146.100"}
              ]
            }
        """.trimIndent()

        val addresses = GoogleMapsLinkParser.parseDohIpv4Addresses("maps.app.goo.gl", dohJson)
        assertEquals(2, addresses.size)
        assertEquals("192.178.173.138", addresses[0].hostAddress)
        assertEquals("142.250.146.100", addresses[1].hostAddress)
        assertEquals("maps.app.goo.gl", addresses[0].hostName)
    }

    @Test
    fun prepareCandidateUrlValidatesGoogleHosts() {
        val valid = GoogleMapsLinkParser.prepareCandidateUrl(null, "Check out https://maps.app.goo.gl/nVTMqz6i8UNKoQhu7")
        assertTrue(valid is CandidateUrlResult.Valid)
        assertEquals("https://maps.app.goo.gl/nVTMqz6i8UNKoQhu7", (valid as CandidateUrlResult.Valid).url)

        val nonGoogle = GoogleMapsLinkParser.prepareCandidateUrl("https://example.com/map", null)
        assertTrue(nonGoogle is CandidateUrlResult.Invalid)

        val empty = GoogleMapsLinkParser.prepareCandidateUrl(null, "just plain text")
        assertTrue(empty is CandidateUrlResult.Invalid)
    }

    @Test
    fun resolveAndParseReportsTimeoutAndDnsErrorsCleanly() = runBlocking {
        val timeoutClient = mockOkHttpClient { throw SocketTimeoutException("connect timed out") }
        val timeoutResult = GoogleMapsLinkParser.resolveAndParse(
            dataString = "https://maps.app.goo.gl/test123",
            extraText = null,
            extraSubject = null,
            httpClient = timeoutClient
        )
        assertTrue(timeoutResult is SharedLocationParseResult.Failure)
        val timeoutFailure = timeoutResult as SharedLocationParseResult.Failure
        assertTrue(timeoutFailure.message.contains("Timed out", ignoreCase = true))
        assertEquals("https://maps.app.goo.gl/test123", timeoutFailure.retryableUrl)

        val dnsClient = mockOkHttpClient { throw UnknownHostException("maps.app.goo.gl") }
        val dnsResult = GoogleMapsLinkParser.resolveAndParse(
            dataString = "https://maps.app.goo.gl/test123",
            extraText = null,
            extraSubject = null,
            httpClient = dnsClient
        )
        assertTrue(dnsResult is SharedLocationParseResult.Failure)
        val dnsFailure = dnsResult as SharedLocationParseResult.Failure
        assertTrue(dnsFailure.message.contains("look up", ignoreCase = true))
    }

    @Test
    fun rejectsInvalidCoordinatesAndUntrustedHosts() {
        assertNull(GoogleMapsLinkParser.parseCoordinatesFromUrl("https://maps.google.com/?q=95.0,200.0"))
        assertNull(GoogleMapsLinkParser.parseRawCoordinates("123, 456"))
        assertTrue(GoogleMapsLinkParser.isAllowedGoogleHost("maps.app.goo.gl"))
        assertTrue(GoogleMapsLinkParser.isAllowedGoogleHost("app.goo.gl"))
        assertTrue(GoogleMapsLinkParser.isAllowedGoogleHost("g.page"))
        assertTrue(GoogleMapsLinkParser.isAllowedGoogleHost("www.google.com"))
        assertTrue(GoogleMapsLinkParser.isAllowedGoogleHost("www.google.co.in"))
        assertTrue(GoogleMapsLinkParser.isAllowedGoogleHost("maps.google.co.uk"))
        assertFalse(GoogleMapsLinkParser.isAllowedGoogleHost("maps.google.evil.com"))
        assertFalse(GoogleMapsLinkParser.isAllowedGoogleHost("evil.example.com"))
        assertFalse(GoogleMapsLinkParser.isAllowedGoogleHost(null))
    }

    private fun mockOkHttpClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }
}
