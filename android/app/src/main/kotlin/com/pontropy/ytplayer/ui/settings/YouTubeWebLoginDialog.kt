package com.pontropy.ytplayer.ui.settings

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeWebLoginDialog(
    onCookiesCaptured: (netscapeText: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var statusText by remember { mutableStateOf("Войдите в аккаунт Google/YouTube и нажмите «Сохранить сессию».") }
    var capturedCookiesHeader by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Вход в YouTube (Cookies)") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 360.dp),
                    factory = { ctx ->
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.userAgentString = settings.userAgentString
                                .replace("; wv", "")
                                .replace(Regex("""Version/\S+\s*"""), "")
                            cm.setAcceptThirdPartyCookies(this, true)
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    val c1 = cm.getCookie("https://www.youtube.com").orEmpty()
                                    val c2 = cm.getCookie("https://music.youtube.com").orEmpty()
                                    val combined = listOf(c1, c2).filter { it.isNotBlank() }.joinToString("; ")
                                    if (combined.isNotBlank()) {
                                        capturedCookiesHeader = combined
                                        if (hasAuthenticatedYouTubeCookie(combined)) {
                                            statusText = "Сессия обнаружена! Можно нажать «Сохранить сессию»."
                                        }
                                    }
                                }
                            }
                            loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")
                        }
                    },
                    onRelease = { webView ->
                        runCatching {
                            webView.stopLoading()
                            webView.webChromeClient = null
                            webView.webViewClient = WebViewClient()
                            webView.loadUrl("about:blank")
                            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
                            webView.removeAllViews()
                            webView.destroy()
                        }
                    },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cm = CookieManager.getInstance()
                    cm.flush()
                    val domains = listOf(
                        Triple(".youtube.com", "TRUE", "https://www.youtube.com"),
                        Triple("music.youtube.com", "FALSE", "https://music.youtube.com"),
                        Triple(".google.com", "TRUE", "https://accounts.google.com"),
                    )
                    val expiry = (System.currentTimeMillis() / 1000L) + 86400L * 180L
                    val netscapeLines = mutableListOf("# Netscape HTTP Cookie File")
                    val ytAuthCookies = mutableListOf<String>()
                    domains.forEach { (dom, includeSubdomains, url) ->
                        val raw = cm.getCookie(url).orEmpty()
                        if (raw.isNotBlank() && dom.contains("youtube.com")) ytAuthCookies.add(raw)
                        raw.split(';').map { it.trim() }.filter { '=' in it }.forEach { pair ->
                            val k = pair.substringBefore('=').replace(Regex("[\\r\\n\\t]"), "").trim()
                            val v = pair.substringAfter('=').replace(Regex("[\\r\\n\\t]"), "").trim()
                            if (k.isNotEmpty() && v.isNotEmpty()) {
                                netscapeLines.add("$dom\t$includeSubdomains\t/\tTRUE\t$expiry\t$k\t$v")
                            }
                        }
                    }
                    val combinedAuthCheck = (ytAuthCookies + capturedCookiesHeader).joinToString("; ")
                    if (!hasAuthenticatedYouTubeCookie(combinedAuthCheck)) {
                        statusText = "Вход не завершён — авторизуйтесь в аккаунте Google/YouTube выше."
                        return@Button
                    }
                    if (netscapeLines.size > 1) {
                        onCookiesCaptured(netscapeLines.joinToString("\n"))
                    } else if (capturedCookiesHeader.isNotBlank()) {
                        val fallbackLines = mutableListOf("# Netscape HTTP Cookie File")
                        capturedCookiesHeader.split(';').map { it.trim() }.filter { '=' in it }.forEach { pair ->
                            val k = pair.substringBefore('=').replace(Regex("[\\r\\n\\t]"), "").trim()
                            val v = pair.substringAfter('=').replace(Regex("[\\r\\n\\t]"), "").trim()
                            if (k.isNotEmpty() && v.isNotEmpty()) {
                                fallbackLines.add(".youtube.com\tTRUE\t/\tTRUE\t$expiry\t$k\t$v")
                            }
                        }
                        if (fallbackLines.size > 1) {
                            onCookiesCaptured(fallbackLines.joinToString("\n"))
                        } else {
                            statusText = "Cookies пока пусты — завершите вход в Google/YouTube выше."
                        }
                    } else {
                        statusText = "Cookies пока пусты — завершите вход в Google/YouTube выше."
                    }
                },
            ) {
                Text("Сохранить сессию")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Отмена") }
                Spacer(Modifier.width(4.dp))
            }
        },
    )
}

internal fun hasAuthenticatedYouTubeCookie(rawCookieHeader: String): Boolean {
    if (rawCookieHeader.isBlank()) return false
    val parts = rawCookieHeader.split(';')
    for (part in parts) {
        val name = part.substringBefore('=', "").trim()
        val value = part.substringAfter('=', "").trim()
        if (value.isBlank()) continue
        if (name in setOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID", "SID", "LOGIN_INFO")) {
            return true
        }
    }
    return false
}
