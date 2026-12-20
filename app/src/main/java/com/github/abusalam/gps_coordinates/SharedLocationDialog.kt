package com.github.abusalam.gps_coordinates

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.github.abusalam.gps_coordinates.data.Coordinate
import com.github.abusalam.gps_coordinates.data.GoogleMapsLinkParser
import com.github.abusalam.gps_coordinates.data.SharedLocationData
import com.github.abusalam.gps_coordinates.ui.theme.AccentBlue
import com.github.abusalam.gps_coordinates.ui.theme.AccentRed
import com.github.abusalam.gps_coordinates.ui.theme.DarkBackground
import com.github.abusalam.gps_coordinates.ui.theme.DarkCardBackground
import com.github.abusalam.gps_coordinates.ui.theme.DarkCardBorder
import com.github.abusalam.gps_coordinates.ui.theme.PrimaryCyan
import com.github.abusalam.gps_coordinates.ui.theme.TextCyan
import com.github.abusalam.gps_coordinates.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

@Composable
fun SharedLocationDialog(
    state: SharedLocationUiState,
    savedCoordinates: List<Coordinate>,
    findNearbyWaypoint: (Double, Double) -> NearbyWaypoint?,
    onSaveNew: (label: String, lat: Double, lon: Double, tag: String?) -> Unit,
    onOverwriteExisting: (existing: Coordinate, label: String, lat: Double, lon: Double, tag: String?) -> Unit,
    onWebViewResolved: (SharedLocationData) -> Unit,
    onWebViewFailed: (String?, String?) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    when (state) {
        is SharedLocationUiState.Idle -> Unit

        is SharedLocationUiState.Loading -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = DarkCardBackground,
                title = {
                    Text(
                        text = "Receiving Google Maps Location",
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    )
                },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = PrimaryCyan)
                        Text(
                            text = "Extracting GPS coordinates from shared link...",
                            style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary)
                        )
                        if (!state.previewText.isNullOrBlank()) {
                            Text(
                                text = state.previewText,
                                style = MaterialTheme.typography.labelSmall.copy(color = TextCyan),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel", color = TextSecondary)
                    }
                }
            )
        }

        is SharedLocationUiState.ResolvingInWebView -> {
            GoogleMapsWebViewResolverDialog(
                url = state.url,
                fallbackLabel = state.fallbackLabel,
                originalUrl = state.originalUrl,
                onResolved = onWebViewResolved,
                onFailed = onWebViewFailed,
                onDismiss = onDismiss
            )
        }

        is SharedLocationUiState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = DarkCardBackground,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (state.isOffline) Icons.Default.WifiOff else Icons.Default.Warning,
                            contentDescription = null,
                            tint = AccentRed
                        )
                        Text(
                            text = if (state.isOffline) "No Internet Connection" else "Could Not Read Location",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodySmall.copy(color = Color.White)
                        )
                        if (!state.rawText.isNullOrBlank()) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = DarkBackground),
                                border = BorderStroke(1.dp, DarkCardBorder),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    text = state.rawText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = TextSecondary,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    if (state.canRetry) {
                        Button(
                            onClick = onRetry,
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Retry", color = DarkBackground, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss", color = TextSecondary)
                    }
                }
            )
        }

        is SharedLocationUiState.Ready -> {
            val loc = state.location
            var labelText by remember(loc) { mutableStateOf(loc.label ?: "") }
            var tagText by remember(loc) { mutableStateOf("") }
            val nearbyWaypoint = remember(loc, savedCoordinates) {
                findNearbyWaypoint(loc.latitude, loc.longitude)
            }
            val ddFormatted = remember(loc) {
                String.format(Locale.US, "%.6f, %.6f", loc.latitude, loc.longitude)
            }
            val dmsFormatted = remember(loc) {
                LocationViewModel.formatDMS(loc.latitude, loc.longitude)
            }

            AlertDialog(
                onDismissRequest = onDismiss,
                containerColor = DarkCardBackground,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = PrimaryCyan
                        )
                        Text(
                            text = if (nearbyWaypoint != null) "Nearby Waypoint Detected" else "Shared Location Received",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Coordinates Summary Card
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = DarkBackground),
                            border = BorderStroke(1.dp, DarkCardBorder),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "COORDINATES (DD)",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = TextSecondary,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                    )
                                    Text(
                                        text = ddFormatted,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            color = TextCyan,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                    Text(
                                        text = dmsFormatted,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = TextSecondary,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val clip = ClipData.newPlainText("GPS Coordinates", ddFormatted)
                                        clipboard.setPrimaryClip(clip)
                                        Toast.makeText(context, "Coordinates copied", Toast.LENGTH_SHORT).show()
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy Coordinates",
                                        tint = PrimaryCyan
                                    )
                                }
                            }
                        }

                        // Nearby waypoint warning
                        if (nearbyWaypoint != null) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = AccentRed.copy(alpha = 0.15f)),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = AccentRed,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "Very Close to Existing Waypoint!",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                color = AccentRed,
                                                fontWeight = FontWeight.Bold
                                            )
                                        )
                                        Text(
                                            text = "'${nearbyWaypoint.coordinate.label}' is only ${String.format(Locale.US, "%.1f m", nearbyWaypoint.distanceMeters)} away.",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = Color.White,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = labelText,
                            onValueChange = { labelText = it },
                            label = { Text("Waypoint Label", color = TextSecondary) },
                            placeholder = {
                                Text(
                                    text = nearbyWaypoint?.coordinate?.label ?: "Shared Location",
                                    color = TextSecondary.copy(alpha = 0.6f)
                                )
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PrimaryCyan,
                                unfocusedBorderColor = DarkCardBorder,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = tagText,
                            onValueChange = { tagText = it },
                            label = { Text("Tag (e.g. #maps #hiking)", color = TextSecondary) },
                            placeholder = {
                                nearbyWaypoint?.coordinate?.tag?.let {
                                    Text(it, color = TextSecondary.copy(alpha = 0.6f))
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PrimaryCyan,
                                unfocusedBorderColor = DarkCardBorder,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    if (nearbyWaypoint != null) {
                        Button(
                            onClick = {
                                val finalLabel = labelText.ifBlank { nearbyWaypoint.coordinate.label }
                                val finalTag = tagText.ifBlank { nearbyWaypoint.coordinate.tag }
                                onOverwriteExisting(
                                    nearbyWaypoint.coordinate,
                                    finalLabel,
                                    loc.latitude,
                                    loc.longitude,
                                    finalTag
                                )
                                Toast.makeText(context, "Overwrote '${nearbyWaypoint.coordinate.label}'!", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Overwrite", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = {
                                val finalLabel = labelText.ifBlank { "Shared Location ${System.currentTimeMillis() % 1000}" }
                                val finalTag = tagText.ifBlank { null }
                                onSaveNew(finalLabel, loc.latitude, loc.longitude, finalTag)
                                Toast.makeText(context, "Waypoint Saved!", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Save Waypoint", color = DarkBackground, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                dismissButton = {
                    if (nearbyWaypoint != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(
                                onClick = {
                                    val finalLabel = labelText.ifBlank { "Shared Location ${System.currentTimeMillis() % 1000}" }
                                    val finalTag = tagText.ifBlank { null }
                                    onSaveNew(finalLabel, loc.latitude, loc.longitude, finalTag)
                                    Toast.makeText(context, "Saved as New Waypoint!", Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Save New", color = DarkBackground, fontWeight = FontWeight.Bold)
                            }
                            TextButton(onClick = onDismiss) {
                                Text("Cancel", color = TextSecondary)
                            }
                        }
                    } else {
                        TextButton(onClick = onDismiss) {
                            Text("Dismiss", color = TextSecondary)
                        }
                    }
                }
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun GoogleMapsWebViewResolverDialog(
    url: String,
    fallbackLabel: String?,
    originalUrl: String?,
    onResolved: (SharedLocationData) -> Unit,
    onFailed: (String?, String?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var finished by remember(url) { mutableStateOf(false) }

    val webView = remember(url) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        for (cookie in GoogleMapsLinkParser.CONSENT_COOKIES.split(";")) {
            val trimmed = cookie.trim()
            if (trimmed.isNotEmpty()) {
                cookieManager.setCookie("https://www.google.com", trimmed)
                cookieManager.setCookie("https://consent.google.com", trimmed)
            }
        }
        cookieManager.flush()

        WebView(context).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setGeolocationEnabled(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                userAgentString = GoogleMapsLinkParser.DESKTOP_USER_AGENT
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val target = request?.url?.toString() ?: return false
                    if (target.startsWith("geo:", ignoreCase = true)) {
                        GoogleMapsLinkParser.parseCoordinatesFromGeoUri(target)?.let { parsed ->
                            if (!finished) {
                                finished = true
                                onResolved(parsed.copy(label = parsed.label ?: fallbackLabel))
                            }
                        }
                        return true
                    }
                    if (target.startsWith("intent://", ignoreCase = true)) {
                        val unwrapped = GoogleMapsLinkParser.unwrapIntentUrl(target)
                        if (unwrapped != null) {
                            if (GoogleMapsLinkParser.hasExactPinCoordinates(unwrapped)) {
                                GoogleMapsLinkParser.parseCoordinatesFromUrl(unwrapped)?.let { parsed ->
                                    if (!finished) {
                                        finished = true
                                        onResolved(parsed.copy(label = parsed.label ?: fallbackLabel))
                                    }
                                    return true
                                }
                            }
                            val unwrappedHost = runCatching { java.net.URI(unwrapped).host }.getOrNull()
                            if (GoogleMapsLinkParser.isAllowedGoogleHost(unwrappedHost)) {
                                view?.loadUrl(unwrapped)
                            }
                        }
                        return true
                    }
                    val host = request.url?.host
                    if (!GoogleMapsLinkParser.isAllowedGoogleHost(host)) {
                        return true
                    }
                    if (GoogleMapsLinkParser.hasExactPinCoordinates(target)) {
                        GoogleMapsLinkParser.parseCoordinatesFromUrl(target)?.let { parsed ->
                            if (!finished) {
                                finished = true
                                onResolved(parsed.copy(label = parsed.label ?: fallbackLabel))
                            }
                            return true
                        }
                    }
                    return false
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (finished || request?.isForMainFrame != true) return
                    val code = error?.errorCode ?: return
                    val errorMsg = when (code) {
                        ERROR_HOST_LOOKUP, ERROR_CONNECT ->
                            "Unable to reach Google Maps. Check your internet connection and try again."
                        ERROR_TIMEOUT ->
                            "Timed out loading Google Maps link. Check your internet connection and try again."
                        ERROR_FAILED_SSL_HANDSHAKE ->
                            "Secure connection failed while loading the Google Maps link."
                        else -> null
                    }
                    if (errorMsg != null) {
                        finished = true
                        onFailed(originalUrl ?: url, errorMsg)
                    }
                }
            }
            loadUrl(url)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    LaunchedEffect(url) {
        var initialAtCoords: Pair<Double, Double>? = null
        var lastAtCoords: Pair<Double, Double>? = null
        var stablePolls = 0
        val startTime = System.currentTimeMillis()
        val timeoutMs = 15_000L

        while (!finished && System.currentTimeMillis() - startTime < timeoutMs) {
            delay(350L)
            if (finished) break

            val jsHref = evaluateJsString(webView, "window.location.href") ?: webView.url
            val jsTitle = evaluateJsString(webView, "document.title")
                ?.removeSuffix(" - Google Maps")
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("Google Maps", ignoreCase = true) }

            val effectiveLabel = fallbackLabel ?: jsTitle

            if (!jsHref.isNullOrBlank()) {
                val parsed = GoogleMapsLinkParser.parseCoordinatesFromUrl(jsHref)
                if (parsed != null) {
                    if (GoogleMapsLinkParser.hasExactPinCoordinates(jsHref)) {
                        finished = true
                        onResolved(parsed.copy(label = parsed.label ?: effectiveLabel))
                        break
                    }

                    // Bare @lat,lon: wait briefly to ensure JS has moved past any initial IP viewport
                    val currentCoords = parsed.latitude to parsed.longitude
                    if (initialAtCoords == null) {
                        initialAtCoords = currentCoords
                    }
                    if (currentCoords == lastAtCoords) {
                        stablePolls++
                    } else {
                        lastAtCoords = currentCoords
                        stablePolls = 0
                    }

                    val elapsed = System.currentTimeMillis() - startTime
                    val movedFromInitial = currentCoords != initialAtCoords
                    if ((movedFromInitial && stablePolls >= 2) || elapsed >= 5000L) {
                        finished = true
                        onResolved(parsed.copy(label = parsed.label ?: effectiveLabel))
                        break
                    }
                }
            }
        }

        if (!finished) {
            finished = true
            onFailed(originalUrl ?: url, null)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkCardBackground,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = PrimaryCyan
                )
                Text(
                    text = "Resolving Google Maps Link",
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Loading the shared map link to read the pinned coordinates...",
                    style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary)
                )
                AndroidView(
                    factory = { webView },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, DarkCardBorder, RoundedCornerShape(12.dp))
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}

private suspend fun evaluateJsString(webView: WebView, script: String): String? {
    return suspendCancellableCoroutine { cont ->
        webView.evaluateJavascript(script) { raw ->
            if (!cont.isActive) return@evaluateJavascript
            if (raw == null || raw == "null") {
                cont.resume(null)
            } else {
                val unquoted = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
                    raw.substring(1, raw.length - 1)
                        .replace("\\\"", "\"")
                        .replace("\\\\", "\\")
                } else {
                    raw
                }
                cont.resume(unquoted)
            }
        }
    }
}
