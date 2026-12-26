package com.dualplane.kdp.sync

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.dualplane.kdp.data.KdpMathEngine
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate

sealed class KdpFetchOutcome {
    data class Success(val rawBundle: JSONObject) : KdpFetchOutcome()
    data class SessionExpired(val reason: String) : KdpFetchOutcome()
    data class NetworkError(val message: String) : KdpFetchOutcome()
}

object KdpLiveFetcher {
    private const val BASE_URL = "https://kdpreports.amazon.com"
    private const val MAX_PAYMENT_PAGES = 10
    @Volatile
    private var resolvedUserAgent: String =
        "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36"

    private fun resolveUa(context: Context): String {
        return try {
            val ua = WebSettings.getDefaultUserAgent(context).replace("; wv", "")
            if (ua.isNotBlank()) {
                resolvedUserAgent = ua
            }
            resolvedUserAgent
        } catch (_: Exception) {
            resolvedUserAgent
        }
    }

    fun hasSessionCookies(): Boolean {
        val cookies = getCookieHeaderForUrl(BASE_URL)
        return !cookies.isNullOrBlank() && cookies.contains("=")
    }

    private fun getCookieHeaderForUrl(url: String): String? {
        return KdpCookieBridge.getMergedCookieHeader(url)
    }

    private fun persistResponseCookies(url: String, conn: HttpURLConnection) {
        val cm = CookieManager.getInstance()
        val headers = conn.headerFields ?: return
        var anySet = false
        for ((k, values) in headers) {
            if (k != null && k.equals("Set-Cookie", ignoreCase = true) && values != null) {
                for (v in values) {
                    if (!v.isNullOrBlank()) {
                        cm.setCookie(url, v)
                        if (v.contains(".amazon.com", ignoreCase = true)) {
                            cm.setCookie(BASE_URL, v)
                            cm.setCookie("https://kdp.amazon.com", v)
                        }
                        anySet = true
                    }
                }
            }
        }
        if (anySet) cm.flush()
    }

    /**
     * Attempts a silent Amazon OpenID SSO bounce using stored CookieManager cookies
     * so short-lived kdpreports session tokens refresh automatically without user interaction.
     */
    private fun trySilentSsoRefresh(): Boolean {
        var currentUrl = "$BASE_URL/dashboard"
        for (hop in 0 until 6) {
            var conn: HttpURLConnection? = null
            try {
                val cookieHeader = getCookieHeaderForUrl(currentUrl) ?: return false
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 10000
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    setRequestProperty("Cookie", cookieHeader)
                    setRequestProperty("User-Agent", resolvedUserAgent)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                }
                val code = conn.responseCode
                persistResponseCookies(currentUrl, conn)
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location") ?: return false
                    currentUrl = if (loc.startsWith("http")) loc else URL(URL(currentUrl), loc).toString()
                    continue
                }
                // Landed on a 200 page: success only if we are back on kdpreports without /ap/signin
                return code == 200 &&
                    currentUrl.startsWith(BASE_URL) &&
                    !currentUrl.contains("/ap/signin", ignoreCase = true)
            } catch (_: Exception) {
                return false
            } finally {
                conn?.disconnect()
            }
        }
        return false
    }

    fun fetchAll(context: Context): KdpFetchOutcome {
        resolveUa(context)
        KdpCookieBridge.importStagedCookies(context)
        KdpCookieBridge.restoreCookiesFromPrefsIfNeeded(context)

        if (!hasSessionCookies()) {
            return KdpFetchOutcome.SessionExpired("No KDP session cookies found")
        }

        // Use device local date instead of UTC to prevent midnight date drift
        val todayParam = "${LocalDate.now()}T00%3A00%3A00Z"
        val bundle = JSONObject()

        // 1. Paginated payments (up to 10 pages)
        val allPayments = JSONArray()
        var nextToken: String? = null
        var retriedSso = false
        var page = 0
        while (page < MAX_PAYMENT_PAGES) {
            val pagePath = if (nextToken.isNullOrBlank()) {
                "/karsPayments/payments?pageSize=100&filter=&orderBy="
            } else {
                val enc = URLEncoder.encode(nextToken, "UTF-8")
                "/karsPayments/payments?pageSize=100&filter=&orderBy=&paginationToken=$enc"
            }
            when (val res = fetchJson(pagePath)) {
                is EndpointResult.SessionExpired -> {
                    if (!retriedSso && trySilentSsoRefresh()) {
                        retriedSso = true
                        continue
                    }
                    return KdpFetchOutcome.SessionExpired(res.reason)
                }
                is EndpointResult.Error -> {
                    if (page == 0) return KdpFetchOutcome.NetworkError("payments: ${res.message}")
                    break
                }
                is EndpointResult.Ok -> {
                    val rows = res.json.optJSONArray("payments")
                    if (rows != null) {
                        for (i in 0 until rows.length()) {
                            allPayments.put(rows.get(i))
                        }
                    }
                    val token = res.json.optString("paginationToken", "")
                        .ifBlank { res.json.optString("nextPageToken", "") }
                    if (token.isBlank() || rows == null || rows.length() < 100) {
                        break
                    }
                    nextToken = token
                    page++
                }
            }
        }
        bundle.put("payments", JSONObject().put("payments", allPayments))

        // 2. Remaining 9 live KDP dashboard & account endpoints
        val endpoints = linkedMapOf(
            "overview_today" to "/reports/dashboard/overview?date=$todayParam&viewOption=TODAY",
            "overview_yesterday" to "/reports/dashboard/overview?date=$todayParam&viewOption=YESTERDAY",
            "overview_month" to "/reports/dashboard/overview?date=$todayParam&viewOption=THIS_MONTH",
            "overview_last_month" to "/reports/dashboard/overview?date=$todayParam&viewOption=LAST_MONTH",
            "top_titles_month" to "/reports/dashboard/topEarningTitles?date=$todayParam&viewOption=THIS_MONTH",
            "histogram_royalties" to "/reports/dashboard/histogramOverview/ROYALTIES?date=$todayParam",
            "marketplaces" to "/reports/dashboard/marketplaceDistributionOverview?date=$todayParam",
            "formats" to "/reports/dashboard/formatDistributionOverview?date=$todayParam",
            "account" to "/metadata/customer/accountInfo"
        )

        var succeeded = 0
        var lastExpiredReason = ""
        for ((key, path) in endpoints) {
            when (val res = fetchJson(path)) {
                is EndpointResult.SessionExpired -> {
                    if (!retriedSso && trySilentSsoRefresh()) {
                        retriedSso = true
                        when (val retry = fetchJson(path)) {
                            is EndpointResult.Ok -> {
                                bundle.put(key, retry.json)
                                succeeded++
                            }
                            is EndpointResult.SessionExpired -> lastExpiredReason = retry.reason
                            is EndpointResult.Error -> { /* continue remaining */ }
                        }
                    } else {
                        lastExpiredReason = res.reason
                    }
                }
                is EndpointResult.Ok -> {
                    bundle.put(key, res.json)
                    succeeded++
                }
                is EndpointResult.Error -> {
                    // Continue fetching remaining endpoints so a single transient 5xx does not wipe everything
                }
            }
        }
        if (succeeded == 0 && allPayments.length() == 0 && lastExpiredReason.isNotBlank()) {
            return KdpFetchOutcome.SessionExpired(lastExpiredReason)
        }

        if (succeeded == 0 && allPayments.length() == 0) {
            return KdpFetchOutcome.NetworkError("All KDP dashboard endpoints failed")
        }
        KdpCookieBridge.backupCookiesToPrefs(context)
        return KdpFetchOutcome.Success(bundle)
    }

    /**
     * Merges a freshly fetched 10-endpoint KDP bundle into an existing kdp_live.json object,
     * deriving amazon_last_fx directly from settled payment rows.
     */
    fun mergeBundleIntoPayload(
        existing: JSONObject,
        bundle: JSONObject,
        syncSource: String
    ): JSONObject {
        existing.put("schema_version", 2)
        existing.put("synced_at_utc", Instant.now().toString())
        existing.put("synced_at_epoch_ms", System.currentTimeMillis())
        existing.put("sync_source", syncSource)
        existing.put("session_expired", false)
        existing.put("last_sync_error", "")

        bundle.optJSONObject("account")?.optJSONObject("customerAccountInfoModel")?.let { acct ->
            existing.put(
                "account",
                JSONObject()
                    .put("vendor_code", acct.optString("vendorCode", ""))
                    .put("catalog_size", acct.optInt("catalogSize", 0))
                    .put("created_at", acct.optString("accountCreationDate", ""))
            )
        }
        bundle.optJSONObject("overview_today")?.optJSONObject("overviewWidget")
            ?.let { existing.put("overview_today", it) }
        bundle.optJSONObject("overview_yesterday")?.optJSONObject("overviewWidget")
            ?.let { existing.put("overview_yesterday", it) }
        bundle.optJSONObject("overview_month")?.optJSONObject("overviewWidget")
            ?.let { existing.put("overview_month", it) }
        bundle.optJSONObject("overview_last_month")?.optJSONObject("overviewWidget")
            ?.let { existing.put("overview_last_month", it) }
        bundle.optJSONObject("top_titles_month")?.optJSONObject("topTitlesWidget")?.optJSONArray("topTitles")
            ?.let { existing.put("top_titles_month", it) }
        bundle.optJSONObject("histogram_royalties")?.optJSONObject("histogram")?.optJSONArray("data")
            ?.let { existing.put("histogram_30d", it) }
        bundle.optJSONObject("marketplaces")?.optJSONObject("histogram")?.optJSONArray("data")
            ?.let { existing.put("marketplaces_month", it) }
        bundle.optJSONObject("formats")?.optJSONObject("histogram")?.optJSONArray("data")
            ?.let { existing.put("formats_month", it) }

        val paymentsArr = bundle.optJSONObject("payments")?.optJSONArray("payments")
        if (paymentsArr != null) {
            existing.put("payments", paymentsArr)
            val fxObj = existing.optJSONObject("fx") ?: JSONObject()
            val derivedAmzFx = KdpMathEngine.extractLatestAmazonFxFromPayments(paymentsArr)
            fxObj.put("amazon_last_fx", derivedAmzFx)
            val liveUsd = fxObj.optJSONObject("inr_per")?.optDouble("USD", 0.0) ?: 0.0
            val amzUsd = derivedAmzFx.optDouble("USD", 0.0)
            if (liveUsd > 0.0 && amzUsd > 0.0) {
                val spread = ((1.0 - (amzUsd / liveUsd)) * 100.0).coerceIn(0.0, 10.0)
                fxObj.put("observed_amazon_spread_pct", Math.round(spread * 100.0) / 100.0)
            }
            existing.put("fx", fxObj)
        }
        return existing
    }

    private sealed class EndpointResult {
        data class Ok(val json: JSONObject) : EndpointResult()
        data class SessionExpired(val reason: String) : EndpointResult()
        data class Error(val message: String) : EndpointResult()
    }

    private fun fetchJson(path: String): EndpointResult {
        val fullUrl = "$BASE_URL$path"
        val cookieHeader = getCookieHeaderForUrl(fullUrl)
            ?: return EndpointResult.SessionExpired("No cookies for kdpreports")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 15000
                requestMethod = "GET"
                instanceFollowRedirects = false
                setRequestProperty("Cookie", cookieHeader)
                setRequestProperty("User-Agent", resolvedUserAgent)
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("Referer", "$BASE_URL/dashboard")
            }
            val code = conn.responseCode
            persistResponseCookies(fullUrl, conn)
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: "redirect"
                return EndpointResult.SessionExpired("HTTP $code redirect to $loc")
            }
            if (code == 401 || code == 403) {
                return EndpointResult.SessionExpired("HTTP $code unauthorized")
            }
            if (code != 200) {
                return EndpointResult.Error("HTTP $code")
            }
            val contentType = conn.contentType ?: ""
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
            if (contentType.contains("text/html", ignoreCase = true) || body.startsWith("<")) {
                return EndpointResult.SessionExpired("HTML sign-in page returned")
            }
            EndpointResult.Ok(JSONObject(body))
        } catch (e: Exception) {
            EndpointResult.Error(e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }
}
