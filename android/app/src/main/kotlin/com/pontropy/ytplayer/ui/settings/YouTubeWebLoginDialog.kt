package com.pontropy.ytplayer.ui.settings

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeWebLoginDialog(
    onCookiesCaptured: (netscapeText: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var statusText by remember { mutableStateOf("Войдите в аккаунт Google/YouTube и нажмите «Сохранить сессию».") }
    var capturedCookiesHeader by remember { mutableStateOf("") }
    var webViewError by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(onBack = onDismiss)
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Вход в YouTube (Cookies)",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = webViewError ?: statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (webViewError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                HorizontalDivider()

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        try {
                            val cm = runCatching { CookieManager.getInstance() }.getOrNull()
                            runCatching { cm?.setAcceptCookie(true) }
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.userAgentString = settings.userAgentString
                                    .replace("; wv", "")
                                    .replace(Regex("""Version/\S+\s*"""), "")
                                runCatching { cm?.setAcceptThirdPartyCookies(this, true) }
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
                                        val c1 = runCatching { cm?.getCookie("https://www.youtube.com").orEmpty() }.getOrDefault("")
                                        val c2 = runCatching { cm?.getCookie("https://music.youtube.com").orEmpty() }.getOrDefault("")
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
                        } catch (t: Throwable) {
                            webViewError = "WebView недоступен: ${t.message ?: t.javaClass.simpleName}"
                            android.widget.FrameLayout(ctx)
                        }
                    },
                    onRelease = { view ->
                        if (view is WebView) {
                            runCatching {
                                view.stopLoading()
                                view.webChromeClient = null
                                view.webViewClient = WebViewClient()
                                view.loadUrl("about:blank")
                                (view.parent as? android.view.ViewGroup)?.removeView(view)
                                view.removeAllViews()
                                view.destroy()
                            }
                        }
                    },
                )

                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("Отмена") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = webViewError == null,
                        onClick = {
                            val cm = runCatching { CookieManager.getInstance() }.getOrNull()
                            runCatching { cm?.flush() }
                            val expiry = (System.currentTimeMillis() / 1000L) + 86400L * 180L
                            val ytMainRaw = runCatching { cm?.getCookie("https://www.youtube.com").orEmpty() }.getOrDefault("")
                            val ytMusicRaw = runCatching { cm?.getCookie("https://music.youtube.com").orEmpty() }.getOrDefault("")
                            val googleRaw = runCatching { cm?.getCookie("https://accounts.google.com").orEmpty() }.getOrDefault("")

                            val netscapeMap = LinkedHashMap<String, String>()
                            val ytMainNames = LinkedHashSet<String>()
                            fun addCookies(raw: String, domain: String, includeSubdomains: String, skipNames: Set<String> = emptySet(), recordNames: MutableSet<String>? = null) {
                                raw.split(';').map { it.trim() }.filter { '=' in it }.forEach { pair ->
                                    val k = pair.substringBefore('=').replace(Regex("[\\r\\n\\t]"), "").trim()
                                    val v = pair.substringAfter('=').replace(Regex("[\\r\\n\\t]"), "").trim()
                                    if (k.isEmpty() || v.isEmpty()) return@forEach
                                    if (k in skipNames) return@forEach
                                    val isHostPrefix = k.startsWith("__Host-")
                                    val effectiveDom = when {
                                        isHostPrefix && domain == ".google.com" -> "accounts.google.com"
                                        isHostPrefix && domain == ".youtube.com" -> "www.youtube.com"
                                        else -> domain
                                    }
                                    val effectiveSub = if (isHostPrefix) "FALSE" else includeSubdomains
                                    netscapeMap["$effectiveDom|$k"] = "$effectiveDom\t$effectiveSub\t/\tTRUE\t$expiry\t$k\t$v"
                                    recordNames?.add(k)
                                }
                            }

                            addCookies(ytMainRaw, ".youtube.com", "TRUE", recordNames = ytMainNames)
                            addCookies(ytMusicRaw, "music.youtube.com", "FALSE", skipNames = ytMainNames)
                            addCookies(googleRaw, ".google.com", "TRUE")

                            val combinedAuthCheck = listOf(ytMainRaw, ytMusicRaw, capturedCookiesHeader).joinToString("; ")
                            if (!hasAuthenticatedYouTubeCookie(combinedAuthCheck)) {
                                statusText = "Вход не завершён — авторизуйтесь в аккаунте Google/YouTube выше."
                                return@Button
                            }
                            if (netscapeMap.isNotEmpty()) {
                                onCookiesCaptured((listOf("# Netscape HTTP Cookie File") + netscapeMap.values).joinToString("\n"))
                            } else if (capturedCookiesHeader.isNotBlank()) {
                                addCookies(capturedCookiesHeader, ".youtube.com", "TRUE")
                                if (netscapeMap.isNotEmpty()) {
                                    onCookiesCaptured((listOf("# Netscape HTTP Cookie File") + netscapeMap.values).joinToString("\n"))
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
                }
            }
        }
    }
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
