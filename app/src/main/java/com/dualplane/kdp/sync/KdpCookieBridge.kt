package com.dualplane.kdp.sync

import android.content.Context
import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object KdpCookieBridge {
    const val STAGE_FILE_NAME = "kdp_cookies_stage.json"
    private const val PREFS_NAME = "kdp_cookie_bridge_prefs"
    private const val KEY_LAST_IMPORT_MS = "last_import_ms"
    private const val KEY_LAST_IMPORT_COUNT = "last_import_count"

    /**
     * Imports staged Firefox cookies from app-specific external files dir into Android CookieManager,
     * flushes immediately, and securely wipes & deletes the staging file.
     */
    fun importStagedCookies(context: Context): Int {
        val candidates = listOfNotNull(
            context.getExternalFilesDir(null)?.let { File(it, STAGE_FILE_NAME) },
            File(context.filesDir, STAGE_FILE_NAME)
        )
        val stageFile = candidates.firstOrNull { it.exists() && it.length() > 2 } ?: return 0

        val raw = try {
            stageFile.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            secureDelete(stageFile)
            return 0
        }

        val count = try {
            val arr = extractCookieArray(raw)
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            val nowSec = System.currentTimeMillis() / 1000L
            var imported = 0
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val host = obj.optString("host", "").trim()
                val name = obj.optString("name", "").trim()
                val value = obj.optString("value", "")
                if (host.isEmpty() || name.isEmpty()) continue
                val path = obj.optString("path", "/").ifBlank { "/" }
                val isSecure = obj.optBoolean("isSecure", true)
                val isHttpOnly = obj.optBoolean("isHttpOnly", false)
                val rawExp = obj.optLong("expiry", 0L)
                val expSec = if (rawExp > 1_000_000_000_000L) rawExp / 1000L else rawExp

                val header = buildSetCookieHeader(
                    host = host,
                    name = name,
                    value = value,
                    path = path,
                    isSecure = isSecure,
                    isHttpOnly = isHttpOnly,
                    expiryEpochSec = expSec,
                    nowEpochSec = nowSec
                )
                val targetUrl = urlForHost(host)
                cm.setCookie(targetUrl, header)
                // Also bind root .amazon.com cookies explicitly to kdpreports.amazon.com & kdp.amazon.com
                if (host.equals(".amazon.com", ignoreCase = true)) {
                    cm.setCookie("https://kdpreports.amazon.com/", header)
                    cm.setCookie("https://kdp.amazon.com/", header)
                    cm.setCookie("https://www.amazon.com/", header)
                }
                imported++
            }
            cm.flush()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putLong(KEY_LAST_IMPORT_MS, System.currentTimeMillis())
                .putInt(KEY_LAST_IMPORT_COUNT, imported)
                .apply()
            imported
        } catch (_: Exception) {
            0
        } finally {
            for (f in candidates) {
                if (f.exists()) secureDelete(f)
            }
        }
        return count
    }

    fun getLastImportCount(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_LAST_IMPORT_COUNT, 0)

    internal fun extractCookieArray(raw: String): JSONArray {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("cookies") ?: JSONArray()
        }
    }

    internal fun urlForHost(host: String): String {
        val clean = host.trimStart('.')
        return "https://$clean/"
    }

    internal fun buildSetCookieHeader(
        host: String,
        name: String,
        value: String,
        path: String,
        isSecure: Boolean,
        isHttpOnly: Boolean,
        expiryEpochSec: Long,
        nowEpochSec: Long
    ): String {
        val sb = StringBuilder()
        sb.append(name).append("=").append(value)
        sb.append("; Domain=").append(host)
        sb.append("; Path=").append(path.ifBlank { "/" })
        if (expiryEpochSec > nowEpochSec) {
            sb.append("; Max-Age=").append(expiryEpochSec - nowEpochSec)
        }
        if (isSecure) sb.append("; Secure")
        if (isHttpOnly) sb.append("; HttpOnly")
        return sb.toString()
    }

    private fun secureDelete(file: File) {
        try {
            if (file.exists()) {
                file.writeText("{}", Charsets.UTF_8)
                file.delete()
            }
        } catch (_: Exception) {
            runCatching { file.delete() }
        }
    }
}
