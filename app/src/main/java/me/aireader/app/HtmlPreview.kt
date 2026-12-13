package me.aireader.app

import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.io.FileInputStream

@Composable
fun HtmlPreview(html: String, fontSizePx: Int, fontRepository: FontRepository,
                activeFont: ImportedFont?, onFontSizeChange: (Int) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val webBackground = CardDefaults.outlinedCardColors().containerColor.toArgb()
    val cssBackground = "#" + (webBackground and 0xFFFFFF).toString(16).padStart(6, '0')
    val fontUrl = activeFont?.let { "https://appassets.androidplatform.net/fonts/${it.id}.ttf" }
    val previewHtml = html.replaceFirst("</style>",
        "html, body { background-color: $cssBackground; }\n</style>")
    val document = if (fontUrl == null) previewHtml else previewHtml
        .replace("style-src 'unsafe-inline';", "style-src 'unsafe-inline'; font-src 'self';")
        .replace("</style>", """@font-face { font-family: AIReaderCustom; src: url('$fontUrl') format('truetype'); }
body { font-family: AIReaderCustom, system-ui, sans-serif; }
pre, code { font-family: ui-monospace, monospace; }
</style>""")
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
        .statusBarsPadding().navigationBarsPadding()) {
        Surface(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(4.dp)) {
                TextButton(onClick = onClose) { UiText("返回") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onFontSizeChange(fontSizePx - 1) }, enabled = fontSizePx > 14) { UiText("A−") }
                UiText("${fontSizePx}px", modifier = Modifier.padding(top = 12.dp))
                TextButton(onClick = { onFontSizeChange(fontSizePx + 1) }, enabled = fontSizePx < 36) { UiText("A+") }
            }
        }
        key(html, activeFont?.id, webBackground) { AndroidView(factory = { viewContext ->
            WebView(viewContext).apply {
                setBackgroundColor(webBackground)
                settings.javaScriptEnabled = false
                settings.domStorageEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.loadsImagesAutomatically = false
                settings.setSupportMultipleWindows(false)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (request.isForMainFrame && request.hasGesture()) {
                            val uri = request.url
                            if (uri.scheme == "https" || uri.scheme == "http" || uri.scheme == "mailto") {
                                try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                catch (_: Exception) { /* Stay on the preview. */ }
                            }
                        }
                        return true
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        if (request.url.scheme == "data" || request.url.scheme == "about") return null
                        if (activeFont != null && request.url.toString() == fontUrl) {
                            return try {
                                val file = fontRepository.file(activeFont)
                                if (file.isFile && file.length() in 12L..FontRepository.MAX_FONT_BYTES)
                                    WebResourceResponse("font/ttf", null, FileInputStream(file))
                                else emptyResponse()
                            } catch (_: Exception) { emptyResponse() }
                        }
                        return emptyResponse()
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        if (url != null && !url.startsWith("about:blank") && !url.startsWith("data:") &&
                            url != "https://appassets.androidplatform.net/") view.stopLoading()
                    }
                }
                loadDataWithBaseURL("https://appassets.androidplatform.net/", document, "text/html", "UTF-8", null)
            }
        }, update = { /* Snapshot HTML stays fixed while this screen is open. */ },
            modifier = Modifier.weight(1f), onRelease = { it.destroy() }) }
    }
}

private fun emptyResponse() = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
