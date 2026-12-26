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
    private const val KEY_VAULT_JSON = "persisted_cookie_vault_v1"

    private val AMAZON_DOMAINS = listOf(
        "https://kdpreports.amazon.com/",
        "https://kdp.amazon.com/",
        "https://www.amazon.com/",
        "https://amazon.com/"
    )

    private val AUTH_COOKIE_NAMES = listOf(
        "at-main",
        "sess-at-main",
        "x-main",
        "sso-state-main"
    )

    fun hasRealAuthCookies(url: String = "https://kdpreports.amazon.com/"): Boolean {
        return try {
            val raw = getMergedCookieHeader(url) ?: return false
            AUTH_COOKIE_NAMES.any { name -> raw.contains("$name=", ignoreCase = true) }
        } catch (_: Exception) {
            false
        }
    }

    fun backupCookiesToPrefs(context: Context, force: Boolean = false) {
        try {
            val cm = CookieManager.getInstance()
            cm.flush()
            if (!force && !hasRealAuthCookies()) return
            val vault = JSONObject()
            var any = false
            for (u in AMAZON_DOMAINS) {
                val c = cm.getCookie(u)
                if (!c.isNullOrBlank() && c.contains("=")) {
                    vault.put(u, c)
                    any = true
                }
            }
            if (any) {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString(KEY_VAULT_JSON, vault.toString())
                    .apply()
            }
        } catch (_: Exception) {}
    }

    fun restoreCookiesFromPrefsIfNeeded(context: Context): Boolean {
        return try {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            // Only skip restore when REAL auth cookies exist (anonymous session-id is NOT logged in!)
            if (hasRealAuthCookies("https://kdpreports.amazon.com/")) {
                return false
            }
            val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_VAULT_JSON, null) ?: return false
            val vault = JSONObject(raw)
            var restored = false
            for (u in AMAZON_DOMAINS) {
                val cookieStr = vault.optString(u, "")
                if (cookieStr.isBlank()) continue
                for (pair in cookieStr.split(";")) {
                    val trimmed = pair.trim()
                    if (trimmed.contains("=")) {
                        val header = "$trimmed; Path=/; Secure; Max-Age=2592000"
                        cm.setCookie(u, header)
                        if (u.contains("www.amazon.com") || u.contains("https://amazon.com")) {
                            cm.setCookie("https://kdpreports.amazon.com/", header)
                            cm.setCookie("https://kdp.amazon.com/", header)
                        }
                        restored = true
                    }
                }
            }
            if (restored) cm.flush()
            restored
        } catch (_: Exception) {
            false
        }
    }

    fun getMergedCookieHeader(url: String): String? {
        val cm = CookieManager.getInstance()
        val merged = LinkedHashMap<String, String>()
        val sources = listOf(
            "https://amazon.com/",
            "https://www.amazon.com/",
            "https://kdp.amazon.com/",
            "https://kdpreports.amazon.com/",
            url
        )
        for (src in sources) {
            val raw = cm.getCookie(src) ?: continue
            for (part in raw.split(";")) {
                val idx = part.indexOf('=')
                if (idx > 0) {
                    val k = part.substring(0, idx).trim()
                    val v = part.substring(idx + 1).trim()
                    if (k.isNotEmpty()) merged[k] = v
                }
            }
        }
        if (merged.isEmpty()) return null
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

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
                if (host.equals(".amazon.com", ignoreCase = true)) {
                    cm.setCookie("https://kdpreports.amazon.com/", header)
                    cm.setCookie("https://kdp.amazon.com/", header)
                    cm.setCookie("https://www.amazon.com/", header)
                }
                imported++
            }
            cm.flush()
            backupCookiesToPrefs(context)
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
        } else {
            sb.append("; Max-Age=2592000")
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
