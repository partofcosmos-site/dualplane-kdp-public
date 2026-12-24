package com.dualplane.kdp.data

import android.content.Context
import com.dualplane.kdp.sync.KdpFetchOutcome
import com.dualplane.kdp.sync.KdpLiveFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

sealed class KdpSyncResult {
    data class Synced(val snapshot: KdpComputedSnapshot) : KdpSyncResult()
    data class SessionExpired(val reason: String, val snapshot: KdpComputedSnapshot) : KdpSyncResult()
    data class Error(val message: String, val snapshot: KdpComputedSnapshot) : KdpSyncResult()
}

object KdpRepository {
    private const val FILE_NAME = "kdp_live.json"

    private fun externalFile(context: Context): File? =
        context.getExternalFilesDir(null)?.let { File(it, FILE_NAME) }

    private fun internalFile(context: Context): File =
        File(context.filesDir, FILE_NAME)

    fun readRawJson(context: Context): String? {
        val ext = externalFile(context)
        val internal = internalFile(context)
        // Prefer whichever file exists and is newer (ADB bridge pushes to externalFilesDir, on-device fetcher writes both)
        val chosen = listOfNotNull(ext, internal)
            .filter { it.exists() && it.length() > 10 }
            .maxByOrNull { it.lastModified() }
        return chosen?.readText(Charsets.UTF_8)
    }

    fun saveRawJson(context: Context, json: String) {
        internalFile(context).writeText(json, Charsets.UTF_8)
        try {
            externalFile(context)?.writeText(json, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun loadSnapshot(context: Context): KdpComputedSnapshot {
        val raw = readRawJson(context)
        if (raw.isNullOrBlank()) {
            return KdpMathEngine.parseAndCompute("{}")
        }
        return try {
            KdpMathEngine.parseAndCompute(raw)
        } catch (_: Exception) {
            KdpMathEngine.parseAndCompute("{}")
        }
    }

    /**
     * Full autonomous sync: pulls all 10 live kdpreports.amazon.com JSON endpoints using
     * CookieManager cookies AND refreshes live FX rates from open.er-api.com.
     */
    suspend fun syncLiveKdpAndFx(context: Context): KdpSyncResult = withContext(Dispatchers.IO) {
        val existing = readRawJson(context)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

        // Always try to refresh FX rates first/concurrently so FX is fresh even if KDP session expired
        val fxUpdated = runCatching { fetchFxIntoJson(existing) }.isSuccess

        when (val kdpOutcome = KdpLiveFetcher.fetchAll(context)) {
            is KdpFetchOutcome.Success -> {
                KdpLiveFetcher.mergeBundleIntoPayload(
                    existing = existing,
                    bundle = kdpOutcome.rawBundle,
                    syncSource = "Native KDP Live Fetcher"
                )
                recomputeSpread(existing)
                saveRawJson(context, existing.toString(2))
                KdpSyncResult.Synced(KdpMathEngine.parseAndCompute(existing.toString()))
            }
            is KdpFetchOutcome.SessionExpired -> {
                existing.put("session_expired", true)
                existing.put("last_sync_error", kdpOutcome.reason)
                if (fxUpdated) recomputeSpread(existing)
                saveRawJson(context, existing.toString(2))
                KdpSyncResult.SessionExpired(
                    reason = kdpOutcome.reason,
                    snapshot = KdpMathEngine.parseAndCompute(existing.toString())
                )
            }
            is KdpFetchOutcome.NetworkError -> {
                existing.put("last_sync_error", kdpOutcome.message)
                if (fxUpdated) {
                    recomputeSpread(existing)
                    saveRawJson(context, existing.toString(2))
                }
                KdpSyncResult.Error(
                    message = kdpOutcome.message,
                    snapshot = KdpMathEngine.parseAndCompute(existing.toString())
                )
            }
        }
    }

    suspend fun refreshLiveFxOnly(context: Context): Result<KdpComputedSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = readRawJson(context)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
            fetchFxIntoJson(existing)
            recomputeSpread(existing)
            saveRawJson(context, existing.toString(2))
            KdpMathEngine.parseAndCompute(existing.toString())
        }
    }

    private fun fetchFxIntoJson(existing: JSONObject) {
        val urls = listOf(
            "https://open.er-api.com/v6/latest/INR",
            "https://api.exchangerate-api.com/v4/latest/INR"
        )
        var fxJson: JSONObject? = null
        var lastErr: Exception? = null
        for (u in urls) {
            try {
                val conn = (URL(u).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "DualPlane-KDP-Pulse/2.0")
                }
                if (conn.responseCode == 200) {
                    val txt = conn.inputStream.bufferedReader().use { it.readText() }
                    fxJson = JSONObject(txt)
                    conn.disconnect()
                    break
                }
                conn.disconnect()
            } catch (e: Exception) {
                lastErr = e
            }
        }
        val fetched = fxJson ?: throw (lastErr ?: IllegalStateException("FX fetch failed"))
        val rates = fetched.optJSONObject("rates") ?: JSONObject()
        val inrPer = JSONObject().put("INR", 1.0)
        for (cur in listOf("USD", "EUR", "GBP", "CAD", "AUD", "JPY", "BRL", "MXN")) {
            val r = rates.optDouble(cur, 0.0)
            if (r > 0.0) {
                inrPer.put(cur, Math.round((1.0 / r) * 10000.0) / 10000.0)
            }
        }
        val fxObj = existing.optJSONObject("fx") ?: JSONObject()
        fxObj.put("source", "open.er-api.com (Live)")
        fxObj.put("updated_utc", fetched.optString("time_last_update_utc", ""))
        fxObj.put("fetched_epoch_ms", System.currentTimeMillis())
        fxObj.put("inr_per", inrPer)
        existing.put("fx", fxObj)
    }

    private fun recomputeSpread(existing: JSONObject) {
        val fxObj = existing.optJSONObject("fx") ?: return
        val inrPer = fxObj.optJSONObject("inr_per") ?: return
        var amzLast = fxObj.optJSONObject("amazon_last_fx")
        if (amzLast == null || amzLast.length() <= 1) {
            val derived = KdpMathEngine.extractLatestAmazonFxFromPayments(existing.optJSONArray("payments"))
            if (derived.length() > 1) {
                fxObj.put("amazon_last_fx", derived)
                amzLast = derived
            }
        }
        val lastUsd = amzLast?.optDouble("USD", 0.0) ?: 0.0
        val liveUsd = inrPer.optDouble("USD", 0.0)
        if (lastUsd > 0.0 && liveUsd > 0.0) {
            val spread = ((1.0 - (lastUsd / liveUsd)) * 100.0).coerceIn(0.0, 10.0)
            fxObj.put("observed_amazon_spread_pct", Math.round(spread * 100.0) / 100.0)
        }
    }
}
