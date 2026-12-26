package com.dualplane.kdp.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.content.Context
import android.view.View
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dualplane.kdp.KdpLoginSyncActivity
import com.dualplane.kdp.ai.DesktopPageContext
import com.dualplane.kdp.data.KdpComputedSnapshot
import com.dualplane.kdp.data.KdpRepository
import com.dualplane.kdp.sync.KdpCookieBridge
import com.dualplane.kdp.sync.KdpLiveFetcher
import com.dualplane.kdp.widget.KdpWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

internal const val DESKTOP_CHROME_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

private data class KdpPortalShortcut(val label: String, val url: String)

private val KdpShortcuts = listOf(
    KdpPortalShortcut("Dashboard", "https://kdpreports.amazon.com/dashboard"),
    KdpPortalShortcut("Payments", "https://kdpreports.amazon.com/payments"),
    KdpPortalShortcut("Orders", "https://kdpreports.amazon.com/orders"),
    KdpPortalShortcut("KENP Read", "https://kdpreports.amazon.com/kenp"),
    KdpPortalShortcut("Month-to-Date", "https://kdpreports.amazon.com/month-to-date"),
    KdpPortalShortcut("Royalties", "https://kdpreports.amazon.com/royalties"),
    KdpPortalShortcut("Bookshelf", "https://kdp.amazon.com/en_US/bookshelf"),
    KdpPortalShortcut("Marketing", "https://kdp.amazon.com/en_US/marketing")
)

private enum class DesktopZoomPreset(val label: String, val viewportScale: String, val initialScalePct: Int) {
    FIT("Fit", "0.32", 32),
    HUNDRED("100%", "0.65", 65),
    LARGE("125%", "0.90", 90)
}

/**
 * Full Desktop-Mode Amazon KDP Studio v4.1.1:
 * - Kept alive in MainActivity across tab switches (zero reload when switching tabs)
 * - Clean 2-row spacious browser chrome with labeled Harvest Sync, AI Inspect & Autofill pills
 * - Explicit Android AutofillManager support for Bitwarden password insertion
 * - Zoom presets (Fit / 100% / 125%) + Fullscreen toggle for maximum desktop visibility
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun KdpDesktopStudioTab(
    isVisible: Boolean,
    onSnapshotSynced: (KdpComputedSnapshot) -> Unit,
    onDesktopContextUpdated: (DesktopPageContext) -> Unit,
    onAskAiAboutPage: (DesktopPageContext) -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var desktopMode by remember { mutableStateOf(true) }
    var zoomPreset by remember { mutableStateOf(DesktopZoomPreset.FIT) }
    var isFullscreen by remember { mutableStateOf(false) }
    var activeShortcutIdx by remember { mutableIntStateOf(0) }
    var currentUrl by remember { mutableStateOf(KdpShortcuts[0].url) }
    var currentTitle by remember { mutableStateOf("KDP Desktop Reports") }
    var loadProgress by remember { mutableIntStateOf(0) }
    var statusChip by remember { mutableStateOf("Desktop 1366px") }

    fun applyViewportJs(wv: WebView?, preset: DesktopZoomPreset) {
        if (!desktopMode || wv == null) return
        wv.evaluateJavascript(
            """
            (function(){
              var m = document.querySelector('meta[name=viewport]');
              if (!m) { m = document.createElement('meta'); m.name='viewport'; document.head.appendChild(m); }
              m.content = 'width=1366, initial-scale=${preset.viewportScale}, minimum-scale=0.22, maximum-scale=3.0, user-scalable=yes';
            })();
            """.trimIndent(),
            null
        )
    }

    fun capturePageForAi(triggerSheet: Boolean) {
        val wv = webViewRef ?: return
        val js = """
            (function(){
              try {
                var txt = (document.body && document.body.innerText) ? document.body.innerText.replace(/\s+/g,' ').trim().slice(0, 3200) : '';
                KdpDesktopBridge.onDomCaptured(location.href, document.title || '', txt, ${if (triggerSheet) "true" else "false"});
              } catch(e) {
                KdpDesktopBridge.onDomCaptured(location.href, document.title || '', '', ${if (triggerSheet) "true" else "false"});
              }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    fun triggerLiveHarvest() {
        val wv = webViewRef ?: return
        statusChip = "Harvesting..."
        val js = KdpLoginSyncActivity.buildKdpWebViewPullScript(LocalDate.now().toString())
        wv.evaluateJavascript(js, null)
    }

    fun triggerAutofill() {
        val wv = webViewRef ?: return
        wv.requestFocus()
        context.getSystemService(AutofillManager::class.java)?.requestAutofill(wv)
        statusChip = "Autofill requested"
    }

    LaunchedEffect(isVisible, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isVisible) {
            wv.visibility = View.VISIBLE
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
            wv.onResume()
            applyViewportJs(wv, zoomPreset)
        } else {
            isFullscreen = false
            wv.clearFocus()
            wv.visibility = View.GONE
            wv.isFocusable = false
            wv.isFocusableInTouchMode = false
            wv.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            wv.onPause()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(wv.windowToken, 0)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                onPause()
                destroy()
            }
            webViewRef = null
        }
    }

    Box(modifier = if (isVisible) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
        Column(modifier = if (isVisible) Modifier.fillMaxSize() else Modifier.size(0.dp)) {
            if (isVisible && !isFullscreen) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(KdpExpressive.CardSurfaceSoft)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StudioCircleBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Back") {
                            webViewRef?.takeIf { it.canGoBack() }?.goBack()
                        }
                        StudioCircleBtn(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") {
                            webViewRef?.takeIf { it.canGoForward() }?.goForward()
                        }
                        StudioCircleBtn(Icons.Rounded.Refresh, "Reload") {
                            webViewRef?.reload()
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(KdpExpressive.CardSurface)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = currentTitle.ifBlank { "Amazon KDP Desktop" },
                                color = KdpExpressive.InkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "$statusChip · ${currentUrl.removePrefix("https://").take(38)}",
                                color = KdpExpressive.InkMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        StudioCircleBtn(Icons.Rounded.Fullscreen, "Fullscreen") {
                            isFullscreen = true
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StudioActionPill(
                            label = "Harvest Sync",
                            icon = Icons.Rounded.CloudDownload,
                            bg = KdpExpressive.PastelMint,
                            fg = KdpExpressive.InkOnPastel,
                            onClick = { triggerLiveHarvest() }
                        )
                        StudioActionPill(
                            label = "AI Inspect",
                            icon = Icons.Rounded.AutoAwesome,
                            bg = KdpExpressive.PastelLavender,
                            fg = KdpExpressive.InkOnPastel,
                            onClick = { capturePageForAi(triggerSheet = true) }
                        )
                        StudioActionPill(
                            label = "Autofill",
                            icon = Icons.Rounded.Key,
                            bg = KdpExpressive.PastelPeach,
                            fg = KdpExpressive.InkOnPastel,
                            onClick = { triggerAutofill() }
                        )
                        StudioActionPill(
                            label = if (desktopMode) "Desktop" else "Mobile",
                            icon = if (desktopMode) Icons.Rounded.DesktopWindows else Icons.Rounded.PhoneAndroid,
                            bg = if (desktopMode) KdpExpressive.PastelSky else KdpExpressive.CardSurfaceElevated,
                            fg = if (desktopMode) KdpExpressive.InkOnPastel else KdpExpressive.InkPrimary,
                            onClick = {
                                desktopMode = !desktopMode
                                statusChip = if (desktopMode) "Desktop 1366px" else "Mobile view"
                                webViewRef?.let { wv ->
                                    wv.settings.userAgentString = if (desktopMode) {
                                        DESKTOP_CHROME_UA
                                    } else {
                                        wv.settings.userAgentString.replace("Windows NT 10.0; Win64; x64", "Linux; Android 15")
                                    }
                                    wv.settings.useWideViewPort = desktopMode
                                    wv.settings.loadWithOverviewMode = desktopMode
                                    wv.reload()
                                }
                            }
                        )
                        DesktopZoomPreset.entries.forEach { preset ->
                            val sel = zoomPreset == preset
                            Text(
                                text = preset.label,
                                color = if (sel) KdpExpressive.InkPrimary else KdpExpressive.InkMuted,
                                fontSize = 11.sp,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (sel) KdpExpressive.CardSurfaceElevated else KdpExpressive.CardSurface)
                                    .clickable {
                                        zoomPreset = preset
                                        webViewRef?.setInitialScale(preset.initialScalePct)
                                        applyViewportJs(webViewRef, preset)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KdpShortcuts.forEachIndexed { idx, item ->
                            val selected = idx == activeShortcutIdx
                            Text(
                                text = item.label,
                                color = if (selected) KdpExpressive.InkOnPastel else KdpExpressive.InkSecondary,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (selected) KdpExpressive.PastelSky else KdpExpressive.CardSurface)
                                    .clickable {
                                        activeShortcutIdx = idx
                                        currentUrl = item.url
                                        webViewRef?.loadUrl(item.url)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            if (isVisible && loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = KdpExpressive.AccentSky,
                    trackColor = KdpExpressive.CardSurface
                )
            }

            AndroidView(
                modifier = if (isVisible) {
                    Modifier.fillMaxWidth().weight(1f)
                } else {
                    Modifier.size(0.dp)
                },
                update = { wv ->
                    val desiredVis = if (isVisible) View.VISIBLE else View.GONE
                    if (wv.visibility != desiredVis) wv.visibility = desiredVis
                    if (wv.isFocusable != isVisible) wv.isFocusable = isVisible
                    if (wv.isFocusableInTouchMode != isVisible) wv.isFocusableInTouchMode = isVisible
                    wv.importantForAutofill = if (isVisible) {
                        View.IMPORTANT_FOR_AUTOFILL_YES
                    } else {
                        View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    }
                },
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setOnTouchListener { v, _ ->
                            if (!v.hasFocus()) v.requestFocus()
                            false
                        }
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        KdpCookieBridge.restoreCookiesFromPrefsIfNeeded(ctx)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.userAgentString = DESKTOP_CHROME_UA
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        setInitialScale(DesktopZoomPreset.FIT.initialScalePct)

                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onData(rawBundle: String) {
                                CoroutineScope(Dispatchers.IO).launch {
                                    try {
                                        CookieManager.getInstance().flush()
                                        val bundle = JSONObject(rawBundle)
                                        val existing = KdpRepository.readRawJson(ctx)
                                            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                                        KdpLiveFetcher.mergeBundleIntoPayload(
                                            existing = existing,
                                            bundle = bundle,
                                            syncSource = "Desktop KDP Studio"
                                        )
                                        existing.put("session_expired", false)
                                        existing.put("last_sync_error", "")
                                        KdpRepository.saveRawJson(ctx, existing.toString(2))
                                        val updated = KdpRepository.refreshLiveFxOnly(ctx).getOrElse {
                                            KdpRepository.loadSnapshot(ctx)
                                        }
                                        KdpWidgetUpdater.updateAllWidgets(ctx)
                                        mainHandler.post {
                                            statusChip = "Synced Live"
                                            onSnapshotSynced(updated)
                                        }
                                    } catch (_: Exception) {
                                        mainHandler.post { statusChip = "Harvest error" }
                                    }
                                }
                            }

                            @JavascriptInterface
                            fun onError(msg: String) {
                                mainHandler.post { statusChip = "Sign in on KDP" }
                            }
                        }, "KdpNativeBridge")

                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onDomCaptured(url: String, title: String, text: String, openSheet: Boolean) {
                                val pageCtx = DesktopPageContext(
                                    url = url,
                                    title = title,
                                    extractedText = text,
                                    capturedAtMs = System.currentTimeMillis()
                                )
                                mainHandler.post {
                                    onDesktopContextUpdated(pageCtx)
                                    if (openSheet) onAskAiAboutPage(pageCtx)
                                }
                            }
                        }, "KdpDesktopBridge")

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }

                            override fun onReceivedTitle(view: WebView?, title: String?) {
                                if (!title.isNullOrBlank()) currentTitle = title
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (url != null) currentUrl = url
                                if (url != null && url.contains("/ap/signin", ignoreCase = true)) {
                                    view?.evaluateJavascript(
                                        "(function(){var cb=document.querySelector('input[name=rememberMe]');if(cb&&!cb.checked){cb.checked=true;cb.dispatchEvent(new Event('change',{bubbles:true}));}})();",
                                        null
                                    )
                                } else if (url != null && (url.contains("kdpreports.amazon.com") || url.contains("kdp.amazon.com")) && !url.contains("/ap/", ignoreCase = true)) {
                                    KdpCookieBridge.backupCookiesToPrefs(ctx)
                                }
                                CookieManager.getInstance().flush()
                                applyViewportJs(view, zoomPreset)
                                mainHandler.postDelayed({ capturePageForAi(triggerSheet = false) }, 1200L)
                            }
                        }

                        loadUrl(KdpShortcuts[0].url)
                    }
                }
            )
        }

        if (isVisible && isFullscreen) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(KdpExpressive.NavBarGlass)
                    .clickable { isFullscreen = false }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.FullscreenExit,
                    contentDescription = "Exit Fullscreen",
                    tint = KdpExpressive.InkPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "Controls",
                    color = KdpExpressive.InkPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun StudioCircleBtn(
    icon: ImageVector,
    desc: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(KdpExpressive.CardSurface)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(imageVector = icon, contentDescription = desc, tint = KdpExpressive.InkPrimary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun StudioActionPill(
    label: String,
    icon: ImageVector,
    bg: Color,
    fg: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = label, tint = fg, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}
