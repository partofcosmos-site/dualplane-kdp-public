package com.dualplane.kdp

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.autofill.AutofillManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dualplane.kdp.data.KdpRepository
import com.dualplane.kdp.sync.KdpCookieBridge
import com.dualplane.kdp.ui.DESKTOP_CHROME_UA
import com.dualplane.kdp.sync.KdpLiveFetcher
import com.dualplane.kdp.sync.KdpSyncScheduler
import com.dualplane.kdp.ui.KdpExpressive
import com.dualplane.kdp.widget.KdpWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

class KdpLoginSyncActivity : ComponentActivity() {
    private var webViewRef: WebView? = null
    private var statusText by mutableStateOf("Sign in to Amazon KDP — auto-syncs once authenticated")
    private var isPulling by mutableStateOf(false)
    private var pullSucceeded = false
    private var autoAttempts = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF0E0F13.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF0E0F13.toInt())
        )
        setContent {
            Surface(modifier = Modifier.fillMaxSize(), color = KdpExpressive.CanvasBg) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .systemBarsPadding()
                        .imePadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(KdpExpressive.CardSurfaceSoft)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(KdpExpressive.CardSurface)
                                .clickable { finish() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = KdpExpressive.InkPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Amazon KDP Session",
                                color = KdpExpressive.InkPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                statusText,
                                color = KdpExpressive.InkMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        // On-demand Autofill trigger for Bitwarden / Android AutofillManager
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(KdpExpressive.PastelLavender)
                                .clickable { requestWebViewAutofill() }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Key,
                                contentDescription = "Autofill",
                                tint = KdpExpressive.InkOnPastel,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "Autofill",
                                color = KdpExpressive.InkOnPastel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (isPulling) KdpExpressive.CardSurfaceElevated else KdpExpressive.PastelMint)
                                .clickable(enabled = !isPulling) { triggerPull(manual = true) }
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isPulling) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 2.dp,
                                    color = KdpExpressive.InkPrimary
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.Sync,
                                    contentDescription = null,
                                    tint = KdpExpressive.InkOnPastel,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Spacer(Modifier.width(5.dp))
                            Text(
                                if (isPulling) "Syncing" else "Sync",
                                color = if (isPulling) KdpExpressive.InkPrimary else KdpExpressive.InkOnPastel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                                isFocusable = true
                                isFocusableInTouchMode = true
                                setOnTouchListener { v, _ ->
                                    if (!v.hasFocus()) v.requestFocus()
                                    false
                                }
                                CookieManager.getInstance().setAcceptCookie(true)
                                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                KdpCookieBridge.restoreCookiesFromPrefsIfNeeded(ctx)
                                settings.userAgentString = DESKTOP_CHROME_UA
                                addJavascriptInterface(KdpJsBridge(), "KdpNativeBridge")
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        if (url == null || pullSucceeded) return
                                        if (url.contains("/ap/signin", ignoreCase = true)) {
                                            view?.evaluateJavascript(
                                                "(function(){var cb=document.querySelector('input[name=rememberMe]');if(cb&&!cb.checked){cb.checked=true;cb.dispatchEvent(new Event('change',{bubbles:true}));}})();",
                                                null
                                            )
                                        }
                                        if (url.startsWith("https://kdpreports.amazon.com") &&
                                            !url.contains("signin", ignoreCase = true) &&
                                            !url.contains("/ap/", ignoreCase = true)
                                        ) {
                                            CookieManager.getInstance().flush()
                                            KdpCookieBridge.backupCookiesToPrefs(this@KdpLoginSyncActivity)
                                            if (!isPulling && autoAttempts < 3) {
                                                autoAttempts++
                                                statusText = "Authenticated — pulling live KDP data..."
                                                mainHandler.postDelayed({
                                                    if (!pullSucceeded && !isPulling) {
                                                        triggerPull(manual = false)
                                                    }
                                                }, 1100L)
                                            }
                                        }
                                    }
                                }
                                loadUrl("https://kdpreports.amazon.com/payments")
                                webViewRef = this
                            }
                        }
                    )
                }
            }
        }
    }

    private fun requestWebViewAutofill() {
        val wv = webViewRef ?: return
        wv.requestFocus()
        val afm = getSystemService(AutofillManager::class.java)
        if (afm != null && afm.isEnabled) {
            afm.requestAutofill(wv)
            Toast.makeText(
                this,
                "Autofill requested — tap a field or add androidapp://com.dualplane.kdp in Bitwarden",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(this, "Enable Bitwarden in Android Autofill settings", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        webViewRef?.destroy()
        webViewRef = null
        super.onDestroy()
    }

    private fun triggerPull(manual: Boolean) {
        if (isPulling) return
        isPulling = true
        CookieManager.getInstance().flush()
        statusText = "Pulling all 10 live KDP endpoints..."
        val js = buildKdpWebViewPullScript(LocalDate.now().toString())
        webViewRef?.evaluateJavascript(js, null)
    }

    inner class KdpJsBridge {
        @JavascriptInterface
        fun onData(rawBundle: String) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    CookieManager.getInstance().flush()
                    KdpCookieBridge.backupCookiesToPrefs(this@KdpLoginSyncActivity)
                    val bundle = JSONObject(rawBundle)
                    val existing = KdpRepository.readRawJson(this@KdpLoginSyncActivity)
                        ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

                    KdpLiveFetcher.mergeBundleIntoPayload(
                        existing = existing,
                        bundle = bundle,
                        syncSource = "On-Device KDP Session"
                    )
                    existing.put("session_expired", false)
                    existing.put("last_sync_error", "")
                    KdpRepository.saveRawJson(this@KdpLoginSyncActivity, existing.toString(2))
                    KdpRepository.refreshLiveFxOnly(this@KdpLoginSyncActivity)
                    KdpSyncScheduler.ensureScheduled(this@KdpLoginSyncActivity)
                    KdpWidgetUpdater.updateAllWidgets(this@KdpLoginSyncActivity)
                    pullSucceeded = true
                    runOnUiThread {
                        isPulling = false
                        Toast.makeText(
                            this@KdpLoginSyncActivity,
                            "Live KDP + FX synced",
                            Toast.LENGTH_SHORT
                        ).show()
                        finish()
                    }
                } catch (e: Exception) {
                    onError(e.message ?: "Parse failed")
                }
            }
        }

        @JavascriptInterface
        fun onError(msg: String) {
            runOnUiThread {
                isPulling = false
                if (!pullSucceeded && autoAttempts < 2) {
                    statusText = "Waiting for KDP session cookies..."
                    mainHandler.postDelayed({
                        if (!pullSucceeded && !isPulling) {
                            autoAttempts++
                            triggerPull(manual = false)
                        }
                    }, 1800L)
                } else {
                    statusText = "Sign in to Amazon KDP, then tap Sync ($msg)"
                }
            }
        }
    }

    companion object {
        fun buildKdpWebViewPullScript(localDate: String): String = """
            (async () => {
              try {
                const today = '${localDate}T00%3A00%3A00Z';
                const allPayments = [];
                let nextToken = null;
                let okCount = 0;
                for (let page = 0; page < 10; page++) {
                  const pUrl = nextToken
                    ? '/karsPayments/payments?pageSize=100&filter=&orderBy=&paginationToken=' + encodeURIComponent(nextToken)
                    : '/karsPayments/payments?pageSize=100&filter=&orderBy=';
                  const pr = await fetch(pUrl, { credentials: 'include' });
                  if (!pr.ok) {
                    if (page === 0) throw new Error('payments HTTP ' + pr.status);
                    break;
                  }
                  const ct = (pr.headers.get('content-type') || '').toLowerCase();
                  if (!ct.includes('json')) {
                    if (page === 0) throw new Error('payments non-json (auth required)');
                    break;
                  }
                  const pj = await pr.json();
                  const rows = pj.payments || [];
                  for (const row of rows) allPayments.push(row);
                  okCount++;
                  const tok = pj.paginationToken || pj.nextPageToken || '';
                  if (!tok || rows.length < 100) break;
                  nextToken = tok;
                }
                const endpoints = {
                  overview_today: '/reports/dashboard/overview?date=' + today + '&viewOption=TODAY',
                  overview_yesterday: '/reports/dashboard/overview?date=' + today + '&viewOption=YESTERDAY',
                  overview_month: '/reports/dashboard/overview?date=' + today + '&viewOption=THIS_MONTH',
                  overview_last_month: '/reports/dashboard/overview?date=' + today + '&viewOption=LAST_MONTH',
                  top_titles_month: '/reports/dashboard/topEarningTitles?date=' + today + '&viewOption=THIS_MONTH',
                  histogram_royalties: '/reports/dashboard/histogramOverview/ROYALTIES?date=' + today,
                  marketplaces: '/reports/dashboard/marketplaceDistributionOverview?date=' + today,
                  formats: '/reports/dashboard/formatDistributionOverview?date=' + today,
                  account: '/metadata/customer/accountInfo'
                };
                const out = { payments: { payments: allPayments } };
                for (const [k, u] of Object.entries(endpoints)) {
                  try {
                    const r = await fetch(u, { credentials: 'include' });
                    if (r.ok) {
                      const ct = (r.headers.get('content-type') || '').toLowerCase();
                      if (ct.includes('json')) {
                        out[k] = await r.json();
                        okCount++;
                      }
                    }
                  } catch (_err) {}
                }
                if (okCount === 0) throw new Error('No KDP endpoints returned JSON');
                KdpNativeBridge.onData(JSON.stringify(out));
              } catch (e) {
                KdpNativeBridge.onError(String(e));
              }
            })();
        """.trimIndent()
    }
}
