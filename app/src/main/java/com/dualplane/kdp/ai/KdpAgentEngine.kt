package com.dualplane.kdp.ai

import android.content.Context
import com.dualplane.kdp.data.KdpComputedSnapshot
import com.dualplane.kdp.data.KdpMathEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

enum class KdpAiModel(
    val id: String,
    val label: String,
    val subtitle: String,
    val isGatewayPreferred: Boolean
) {
    AUTO_BEST_FAST("auto/best-fast", "Auto Fast", "Yuma OmniRoute + Gemini cascade", true),
    GEMINI_3_FLASH("gemini-3-flash-preview", "Gemini 3 Flash", "Fast direct reasoning (~1.5s)", false),
    OMNI_G4_NEON("openrouter/google/gemini-4-neon", "G4 Neon", "OmniRoute DualPlane Hub", true)
}

data class DesktopPageContext(
    val url: String = "",
    val title: String = "",
    val extractedText: String = "",
    val capturedAtMs: Long = 0L
)

data class AgentTraceStep(
    val toolName: String,
    val label: String,
    val resultSummary: String
)

data class AgentTurnResponse(
    val answer: String,
    val trace: List<AgentTraceStep>,
    val providerUsed: String,
    val latencyMs: Long,
    val isOfflineFallback: Boolean = false
)

data class AiHealthCheckResult(
    val ok: Boolean,
    val summary: String,
    val latencyMs: Long
)

data class KdpAiRuntimeConfig(
    val geminiApiKeys: List<String> = emptyList(),
    val omniRouteUrls: List<String> = DEFAULT_OMNIROUTE_URLS,
    val omniRouteToken: String = "",
    val localColabProxyUrl: String = DEFAULT_LOCAL_COLAB_PROXY
) {
    val hasDirectKeys: Boolean get() = geminiApiKeys.isNotEmpty()
    val hasGatewayToken: Boolean get() = omniRouteToken.isNotBlank()
    val hasGateway: Boolean get() = omniRouteUrls.isNotEmpty()
    val isConfigured: Boolean get() = hasDirectKeys || hasGateway || localColabProxyUrl.isNotBlank()

    companion object {
        val DEFAULT_OMNIROUTE_URLS = listOf(
            "http://127.0.0.1:20128",
            "http://127.0.0.1:20128",
            "http://127.0.0.1:20128",
            "http://127.0.0.1:20128"
        )
        const val DEFAULT_LOCAL_COLAB_PROXY = "http://127.0.0.1:18779"
    }
}

/**
 * Autonomous multi-tool Agentic AI engine for DualPlane KDP Pulse v4.1.
 *
 * Cascade priority:
 *  1) Direct Google AI Studio (if Gemini API key is configured)
 *  2) Yuma-standard OmniRoute (`http://127.0.0.1:20128`, `http://127.0.0.1:20128`)
 *     using `auto/best-fast` -> `openrouter/google/gemini-4-neon` (works with or without token)
 *  3) Zero-auth Local DualPlane Colab Proxy (`http://127.0.0.1:18779/v1/chat/completions`)
 *  4) Deterministic Offline Quantitative Math Engine fallback
 */
object KdpAgentEngine {

    private const val CONFIG_FILE_NAME = "kdp_ai_config.json"
    private const val PREFS_NAME = "kdp_agent_prefs"
    private const val KEY_USER_GEMINI_KEY = "user_gemini_api_key"
    private const val KEY_USER_OMNI_URL = "user_omni_url"
    private const val KEY_USER_OMNI_TOKEN = "user_omni_token"
    private const val KEY_CACHED_BRIEF_HASH = "cached_brief_hash"
    private const val KEY_CACHED_BRIEF_TEXT = "cached_brief_text"
    private const val KEY_CACHED_BRIEF_PROVIDER = "cached_brief_provider"
    @Volatile private var lastLlmError: String = ""

    fun loadConfig(context: Context): KdpAiRuntimeConfig {
        val keys = LinkedHashSet<String>()
        val urls = LinkedHashSet<String>()
        var token = ""

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(KEY_USER_GEMINI_KEY, "")?.trim()?.takeIf { it.isNotBlank() }?.let { keys.add(it) }
        prefs.getString(KEY_USER_OMNI_URL, "")?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }?.let { urls.add(it) }
        prefs.getString(KEY_USER_OMNI_TOKEN, "")?.trim()?.takeIf { it.isNotBlank() }?.let { token = it }

        val candidates = listOfNotNull(
            context.getExternalFilesDir(null)?.let { File(it, CONFIG_FILE_NAME) },
            File(context.filesDir, CONFIG_FILE_NAME)
        )
        for (f in candidates) {
            if (!f.exists() || f.length() < 5) continue
            runCatching {
                val obj = JSONObject(f.readText(Charsets.UTF_8))
                val arr = obj.optJSONArray("gemini_api_keys")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i, "").trim()
                        if (k.isNotBlank()) keys.add(k)
                    }
                }
                val singleKey = obj.optString("gemini_api_key", "").trim()
                if (singleKey.isNotBlank()) keys.add(singleKey)

                val gwUrls = obj.optJSONArray("omniroute_urls")
                if (gwUrls != null) {
                    for (i in 0 until gwUrls.length()) {
                        val u = gwUrls.optString(i, "").trim().trimEnd('/')
                        if (u.isNotBlank()) urls.add(u)
                    }
                }
                val gwSingle = obj.optString("omniroute_url", "").trim().trimEnd('/')
                if (gwSingle.isNotBlank()) urls.add(gwSingle)

                val gwTok = obj.optString("omniroute_token", "").trim()
                if (gwTok.isNotBlank() && token.isBlank()) token = gwTok
            }
        }

        // Always keep Yuma Tailscale + local ADB reverse & LAN OmniRoute hops available
        KdpAiRuntimeConfig.DEFAULT_OMNIROUTE_URLS.forEach { urls.add(it) }

        return KdpAiRuntimeConfig(
            geminiApiKeys = keys.toList(),
            omniRouteUrls = urls.toList(),
            omniRouteToken = token,
            localColabProxyUrl = KdpAiRuntimeConfig.DEFAULT_LOCAL_COLAB_PROXY
        )
    }

    fun saveUserApiKey(context: Context, apiKey: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_USER_GEMINI_KEY, apiKey.trim())
            .apply()
    }

    fun saveOmniRouteConfig(context: Context, url: String, token: String) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        if (url.isNotBlank()) editor.putString(KEY_USER_OMNI_URL, url.trim().trimEnd('/'))
        if (token.isNotBlank()) editor.putString(KEY_USER_OMNI_TOKEN, token.trim())
        editor.apply()
    }

    fun getSavedOmniUrl(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_USER_OMNI_URL, KdpAiRuntimeConfig.DEFAULT_OMNIROUTE_URLS.first()) ?: ""

    suspend fun testConnection(context: Context): AiHealthCheckResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val config = loadConfig(context)
        val res = invokeLlmCascade(
            config = config,
            preferredModel = KdpAiModel.AUTO_BEST_FAST,
            systemPrompt = "Reply with OK only.",
            userContent = "Health check ping."
        )
        val ms = System.currentTimeMillis() - start
        if (res != null) {
            AiHealthCheckResult(ok = true, summary = "Live: ${res.second} (${ms}ms)", latencyMs = ms)
        } else {
            AiHealthCheckResult(
                ok = false,
                summary = if (lastLlmError.isNotBlank()) "AI offline: ${lastLlmError.take(90)}" else "No live AI reachable · Add Gemini Key or OmniRoute Token below",
                latencyMs = ms
            )
        }
    }

    fun getCachedBrief(context: Context, snapshot: KdpComputedSnapshot): Pair<String, String>? {
        val hash = snapshotBriefHash(snapshot)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_CACHED_BRIEF_HASH, "") == hash) {
            val txt = prefs.getString(KEY_CACHED_BRIEF_TEXT, "") ?: ""
            val prov = prefs.getString(KEY_CACHED_BRIEF_PROVIDER, "Gemini") ?: "Gemini"
            if (txt.isNotBlank()) return txt to prov
        }
        return null
    }

    private fun saveCachedBrief(context: Context, snapshot: KdpComputedSnapshot, text: String, provider: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_BRIEF_HASH, snapshotBriefHash(snapshot))
            .putString(KEY_CACHED_BRIEF_TEXT, text)
            .putString(KEY_CACHED_BRIEF_PROVIDER, provider)
            .apply()
    }

    private fun snapshotBriefHash(s: KdpComputedSnapshot): String =
        "${s.syncedAtEpochMs}:${s.mtdGrossUsd}:${s.mtdOrders}:${s.nextPayoutTotalInr}:${s.usdEstAmazonEft}"

    /**
     * Generates a crisp 3-point live AI Executive Brief for the Pulse dashboard.
     */
    suspend fun generateExecutiveBrief(
        context: Context,
        snapshot: KdpComputedSnapshot,
        forceRefresh: Boolean = false
    ): AgentTurnResponse {
        if (!forceRefresh) {
            getCachedBrief(context, snapshot)?.let { (txt, prov) ->
                return AgentTurnResponse(
                    answer = txt,
                    trace = listOf(AgentTraceStep("cache", "Loaded live brief", "Fresh for current sync")),
                    providerUsed = prov,
                    latencyMs = 1L,
                    isOfflineFallback = prov.contains("Offline", ignoreCase = true)
                )
            }
        }
        val prompt = """
            Produce a sharp, zero-fluff 3-bullet KDP Executive Pulse for today based on my live numbers:
            1) Revenue Momentum & Pace (exact INR net-to-bank vs last month & daily pace)
            2) FX Spread & Tax Alert (exact INR lost to Amazon's EFT spread and next payout deposit)
            3) #1 Highest-ROI Action for my top-performing title or marketplace right now.
            Keep each bullet to 1-2 tight sentences with concrete numbers. No intro or outro filler.
        """.trimIndent()
        val resp = runAgentMission(
            context = context,
            userPrompt = prompt,
            snapshot = snapshot,
            desktopContext = DesktopPageContext(),
            preferredModel = KdpAiModel.AUTO_BEST_FAST,
            maxToolRounds = 2
        )
        if (resp.answer.isNotBlank() && !resp.isOfflineFallback) {
            saveCachedBrief(context, snapshot, resp.answer, resp.providerUsed)
        }
        return resp
    }

    /**
     * Core autonomous agent loop: lets the LLM call up to [maxToolRounds] real on-device KDP tools
     * before synthesizing its grounded final response.
     */
    suspend fun runAgentMission(
        context: Context,
        userPrompt: String,
        snapshot: KdpComputedSnapshot,
        desktopContext: DesktopPageContext,
        preferredModel: KdpAiModel = KdpAiModel.AUTO_BEST_FAST,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        maxToolRounds: Int = 4,
        onTraceUpdate: ((AgentTraceStep) -> Unit)? = null
    ): AgentTurnResponse = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val config = loadConfig(context)
        val trace = mutableListOf<AgentTraceStep>()

        val systemInstruction = buildSystemPrompt(snapshot, desktopContext)
        val scratchpad = StringBuilder()
        if (conversationHistory.isNotEmpty()) {
            scratchpad.append("Recent conversation:\n")
            for ((role, msg) in conversationHistory.takeLast(6)) {
                scratchpad.append("$role: ${msg.take(600)}\n")
            }
            scratchpad.append("\n")
        }
        scratchpad.append("User request:\n$userPrompt\n")

        var lastProvider = ""
        for (round in 0 until maxToolRounds) {
            val llmResult = invokeLlmCascade(
                config = config,
                preferredModel = preferredModel,
                systemPrompt = systemInstruction,
                userContent = scratchpad.toString()
            )
            if (llmResult == null) {
                val fallback = buildOfflineQuantitativeFallback(userPrompt, snapshot, desktopContext, trace, onTraceUpdate)
                return@withContext AgentTurnResponse(
                    answer = fallback,
                    trace = trace,
                    providerUsed = "Offline Math · Configure AI in FX & Sync",
                    latencyMs = System.currentTimeMillis() - startMs,
                    isOfflineFallback = true
                )
            }
            val (rawText, providerName) = llmResult
            lastProvider = providerName

            val toolCall = parseToolCallJson(rawText)
            if (toolCall == null) {
                return@withContext AgentTurnResponse(
                    answer = cleanAgentResponse(rawText),
                    trace = trace,
                    providerUsed = providerName,
                    latencyMs = System.currentTimeMillis() - startMs,
                    isOfflineFallback = false
                )
            }

            val (toolName, args) = toolCall
            val (label, toolOutput) = KdpAgentTools.execute(toolName, args, snapshot, desktopContext)
            val step = AgentTraceStep(
                toolName = toolName,
                label = label,
                resultSummary = toolOutput.take(140).replace("\n", " ")
            )
            trace.add(step)
            onTraceUpdate?.invoke(step)

            scratchpad.append("\n[Tool Result: $toolName]\n$toolOutput\n")
            if (round == maxToolRounds - 1) {
                scratchpad.append("\nYou have reached the tool limit. Now write the final, complete answer for the user using all tool results above. Do NOT emit another JSON tool call.\n")
            } else {
                scratchpad.append("\nIf you need another tool, emit a single JSON tool call; otherwise write your final answer directly.\n")
            }
        }

        val finalLlm = invokeLlmCascade(
            config = config,
            preferredModel = preferredModel,
            systemPrompt = systemInstruction,
            userContent = scratchpad.toString()
        )
        val finalText = finalLlm?.first?.let { cleanAgentResponse(it) }
            ?: buildOfflineQuantitativeFallback(userPrompt, snapshot, desktopContext, trace, onTraceUpdate)

        AgentTurnResponse(
            answer = finalText,
            trace = trace,
            providerUsed = finalLlm?.second ?: lastProvider.ifBlank { "Offline Math" },
            latencyMs = System.currentTimeMillis() - startMs,
            isOfflineFallback = finalLlm == null
        )
    }

    internal fun parseToolCallJson(raw: String): Pair<String, JSONObject>? {
        val trimmed = raw.trim()
        val unwrapped = when {
            trimmed.startsWith("```json") -> trimmed.removePrefix("```json").removeSuffix("```").trim()
            trimmed.startsWith("```") -> trimmed.removePrefix("```").removeSuffix("```").trim()
            else -> trimmed
        }
        if (!unwrapped.startsWith("{") || !unwrapped.contains("\"tool\"")) return null
        return runCatching {
            val obj = JSONObject(unwrapped)
            val tool = obj.optString("tool", "").trim()
            if (tool.isBlank()) return null
            val args = obj.optJSONObject("args") ?: JSONObject()
            tool to args
        }.getOrNull()
    }

    private fun cleanAgentResponse(raw: String): String {
        return raw.trim()
            .replace(Regex("^```markdown\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("```$"), "")
            .trim()
    }

    private fun buildSystemPrompt(snapshot: KdpComputedSnapshot, desktopContext: DesktopPageContext): String {
        val desktopHint = if (desktopContext.url.isNotBlank()) {
            "Active Desktop KDP tab: ${desktopContext.url} (${desktopContext.title})."
        } else {
            "Desktop KDP tab not opened yet."
        }
        return """
            You are DualPlane KDP Agent, an autonomous financial & publishing strategist embedded inside the author's Amazon KDP Pulse Android app (India-based author receiving INR via Amazon EFT).
            Style rules:
            - Be sharp, quantitative, direct, and zero-fluff. Use exact INR (₹) and USD ($) figures from tools.
            - Never invent royalties, ASINs, or payment rows.
            - Structure responses cleanly with short bold headings and concise bullets.

            Available live on-device tools (to call a tool, respond ONLY with a single JSON object {"tool": "<name>", "args": {...}}):
            1. get_live_revenue_summary {} — MTD gross/tax/net/INR, Today/Yesterday/LastMo, daily/hourly velocity, projected month INR.
            2. analyze_fx_and_tax_leakage {} — Mid-market vs Amazon EFT rates per currency, exact INR spread loss, US-India 15% treaty vs EU 0% vs IN 10% TDS.
            3. inspect_catalog_titles {"sort_by": "royalties"|"orders"|"kenp"} — Ranked titles with ASIN, orders, KENP, USD royalties, revenue share.
            4. audit_payment_ledger {"status_filter": "all"|"paid"|"pending"|"rejected"} — Full payment rows, settled vs pending vs rejected audit.
            5. simulate_royalty_scenario {"extra_usd_per_day": 5.0, "custom_fx_rate": 90.0, "target_monthly_inr": 10000.0} — Exact what-if INR simulation.
            6. forecast_60d_cashflow {} — 3-month KDP 60-day payout schedule (29th / Mar 1 roll) with settled & estimated INR.
            7. inspect_desktop_kdp_page {} — Reads live URL, title, and visible DOM text captured from the embedded Desktop KDP browser.

            Quick context: MTD Net Est = ${KdpMathEngine.formatInr(snapshot.mtdNetInrAmazonEft, 2)}, Catalog = ${snapshot.catalogSize} titles, Payments = ${snapshot.payments.size} rows. $desktopHint
            Always call at least one relevant tool when answering quantitative, ledger, catalog, FX, or desktop-page questions so your numbers are 100% verified.
        """.trimIndent()
    }

    private fun invokeLlmCascade(
        config: KdpAiRuntimeConfig,
        preferredModel: KdpAiModel,
        systemPrompt: String,
        userContent: String
    ): Pair<String, String>? {
        val directModels = listOf("gemini-3-flash-preview", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        val gatewayModels = when (preferredModel) {
            KdpAiModel.OMNI_G4_NEON -> listOf("openrouter/google/gemini-4-neon", "auto/best-fast")
            else -> listOf("auto/best-fast", "openrouter/google/gemini-4-neon")
        }

        if (preferredModel.isGatewayPreferred) {
            callOmniRoute(config, gatewayModels, systemPrompt, userContent)?.let { return it }
            if (config.hasDirectKeys) {
                callDirectGemini(config, directModels, systemPrompt, userContent)?.let { return it }
            }
        } else {
            if (config.hasDirectKeys) {
                callDirectGemini(config, directModels, systemPrompt, userContent)?.let { return it }
            }
            callOmniRoute(config, gatewayModels, systemPrompt, userContent)?.let { return it }
        }

        // Zero-auth local DualPlane Colab Proxy fallback over ADB reverse (:18779)
        callLocalColabProxy(config, systemPrompt, userContent)?.let { return it }
        return null
    }

    private fun callDirectGemini(
        config: KdpAiRuntimeConfig,
        models: List<String>,
        systemPrompt: String,
        userContent: String
    ): Pair<String, String>? {
        for (model in models) {
            for (apiKey in config.geminiApiKeys) {
                try {
                    val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 6000
                        readTimeout = 20000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    val body = JSONObject().apply {
                        put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                        put(
                            "contents",
                            JSONArray().put(
                                JSONObject()
                                    .put("role", "user")
                                    .put("parts", JSONArray().put(JSONObject().put("text", userContent)))
                            )
                        )
                        put(
                            "generationConfig",
                            JSONObject()
                                .put("temperature", 0.25)
                                .put("maxOutputTokens", 2048)
                        )
                    }
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                    val code = conn.responseCode
                    if (code == 200) {
                        val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        conn.disconnect()
                        val root = JSONObject(txt)
                        val candidates = root.optJSONArray("candidates")
                        val parts = candidates?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                        val out = StringBuilder()
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val t = parts.optJSONObject(i)?.optString("text", "") ?: ""
                                if (t.isNotBlank()) out.append(t)
                            }
                        }
                        if (out.isNotBlank()) {
                            return out.toString() to "Direct $model"
                        }
                    } else {
                        lastLlmError = "$model HTTP $code"
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    lastLlmError = "${e.javaClass.simpleName}: ${e.message ?: "err"}"
                }
            }
        }
        return null
    }

    private fun callOmniRoute(
        config: KdpAiRuntimeConfig,
        models: List<String>,
        systemPrompt: String,
        userContent: String
    ): Pair<String, String>? {
        for (baseUrl in config.omniRouteUrls) {
            for (model in models) {
                try {
                    val conn = (URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 2500
                        readTimeout = 12000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        if (config.omniRouteToken.isNotBlank()) {
                            setRequestProperty("Authorization", "Bearer ${config.omniRouteToken}")
                        }
                    }
                    val body = JSONObject().apply {
                        put("model", model)
                        put("temperature", 0.25)
                        put("max_tokens", 2048)
                        put(
                            "messages",
                            JSONArray()
                                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                                .put(JSONObject().put("role", "user").put("content", userContent))
                        )
                    }
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                    val respCode = conn.responseCode
                    if (respCode == 200) {
                        val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        conn.disconnect()
                        val msg = JSONObject(txt)
                            .optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("message")
                            ?.optString("content", "") ?: ""
                        if (msg.isNotBlank()) {
                            return msg to "OmniRoute (${model.substringAfterLast('/')})"
                        }
                    } else {
                        lastLlmError = "$model HTTP $respCode"
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    lastLlmError = "${e.javaClass.simpleName}: ${e.message ?: "err"}"
                }
            }
        }
        return null
    }

    private fun callLocalColabProxy(
        config: KdpAiRuntimeConfig,
        systemPrompt: String,
        userContent: String
    ): Pair<String, String>? {
        val baseUrl = config.localColabProxyUrl.trimEnd('/')
        if (baseUrl.isBlank()) return null
        return try {
            val conn = (URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 1500
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            val body = JSONObject().apply {
                put("model", "dualplane-colab-t4")
                put("temperature", 0.25)
                put("max_tokens", 1024)
                put(
                    "messages",
                    JSONArray()
                        .put(JSONObject().put("role", "system").put("content", systemPrompt))
                        .put(JSONObject().put("role", "user").put("content", userContent))
                )
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            if (conn.responseCode == 200) {
                val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                conn.disconnect()
                val msg = JSONObject(txt)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content", "") ?: ""
                if (msg.isNotBlank()) msg to "DualPlane Local AI" else null
            } else {
                conn.disconnect()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildOfflineQuantitativeFallback(
        prompt: String,
        snapshot: KdpComputedSnapshot,
        desktopContext: DesktopPageContext,
        trace: MutableList<AgentTraceStep>,
        onTraceUpdate: ((AgentTraceStep) -> Unit)?
    ): String {
        val (l1, rev) = KdpAgentTools.execute("get_live_revenue_summary", JSONObject(), snapshot, desktopContext)
        val s1 = AgentTraceStep("get_live_revenue_summary", l1, rev.take(100))
        trace.add(s1)
        onTraceUpdate?.invoke(s1)

        val (l2, fx) = KdpAgentTools.execute("analyze_fx_and_tax_leakage", JSONObject(), snapshot, desktopContext)
        val s2 = AgentTraceStep("analyze_fx_and_tax_leakage", l2, fx.take(100))
        trace.add(s2)
        onTraceUpdate?.invoke(s2)

        return buildString {
            append("**Live Quantitative Audit**\n")
            append("- **${snapshot.currentMonthLabel} Net-to-Bank**: ${KdpMathEngine.formatInr(snapshot.mtdNetInrAmazonEft, 2)} ")
            append("(Gross $${String.format(Locale.US, "%.2f", snapshot.mtdGrossUsd)}, ${snapshot.mtdOrders} units, ${snapshot.mtdKenp} KENP).\n")
            append("- **FX Spread & Tax**: Tax withheld -$${String.format(Locale.US, "%.2f", snapshot.mtdTaxWithheldUsd)}; ")
            append("Amazon EFT spread (${String.format(Locale.US, "%.2f", snapshot.observedAmazonSpreadPct)}%) costs ")
            append("${KdpMathEngine.formatInr(snapshot.mtdFxSpreadCostInr, 2)} this month at ₹${String.format(Locale.US, "%.2f", snapshot.usdEstAmazonEft)}/$ vs ₹${String.format(Locale.US, "%.2f", snapshot.usdMidMarket)}/$ mid-market.\n")
            append("- **Next Payout (${snapshot.nextPayoutDate})**: ${KdpMathEngine.formatInr(snapshot.nextPayoutTotalInr, 2)} ")
            append("(${snapshot.allTimePaidCount} paid / ${snapshot.allTimeRejectedCount} rejected all-time, ${KdpMathEngine.formatInr(snapshot.allTimeSettledInr, 2)} lifetime settled).\n")
            if (desktopContext.url.isNotBlank() && prompt.contains("desktop", ignoreCase = true)) {
                append("- **Desktop KDP Page**: ${desktopContext.title} (${desktopContext.url}).\n")
            }
        }
    }
}

/**
 * Deterministic Kotlin tool suite invoked autonomously by KdpAgentEngine.
 */
object KdpAgentTools {

    fun execute(
        toolName: String,
        args: JSONObject,
        snapshot: KdpComputedSnapshot,
        desktopContext: DesktopPageContext
    ): Pair<String, String> = when (toolName) {
        "get_live_revenue_summary" -> "Queried live revenue & pace" to buildRevenueSummary(snapshot)
        "analyze_fx_and_tax_leakage" -> "Computed FX spread & tax leakage" to buildFxTaxAudit(snapshot)
        "inspect_catalog_titles" -> "Audited book catalog performance" to buildCatalogAudit(snapshot, args.optString("sort_by", "royalties"))
        "audit_payment_ledger" -> "Audited ${snapshot.payments.size} payment rows" to buildLedgerAudit(snapshot, args.optString("status_filter", "all"))
        "simulate_royalty_scenario" -> "Simulated royalty & FX scenario" to buildSimulation(snapshot, args)
        "forecast_60d_cashflow" -> "Forecasted 60-day payout pipeline" to buildCashflowForecast(snapshot)
        "inspect_desktop_kdp_page" -> "Inspected live Desktop KDP DOM" to buildDesktopInspection(desktopContext)
        else -> "Checked KDP snapshot" to buildRevenueSummary(snapshot)
    }

    private fun buildRevenueSummary(s: KdpComputedSnapshot): String {
        val momPct = if (s.hasLastMonthData && s.lastMonthGrossUsd > 0.01) {
            ((s.mtdGrossUsd - s.lastMonthGrossUsd) / s.lastMonthGrossUsd) * 100.0
        } else null
        return JSONObject().apply {
            put("month", s.currentMonthLabel)
            put("mtd_gross_usd", round2(s.mtdGrossUsd))
            put("mtd_tax_usd", round2(s.mtdTaxWithheldUsd))
            put("mtd_net_usd", round2(s.mtdNetUsd))
            put("mtd_orders", s.mtdOrders)
            put("mtd_kenp", s.mtdKenp)
            put("mtd_net_inr_amazon_eft", round2(s.mtdNetInrAmazonEft))
            put("mtd_net_inr_mid_market", round2(s.mtdNetInrMidMarket))
            put("daily_velocity_inr", round2(s.dailyVelocityInr))
            put("projected_month_inr", round2(s.projectedMonthInr))
            put("today_usd", round2(s.todayGrossUsd))
            put("today_orders", s.todayOrders)
            put("yesterday_usd", round2(s.yesterdayGrossUsd))
            put("last_month_label", s.lastMonthLabel)
            put("last_month_gross_usd", round2(s.lastMonthGrossUsd))
            put("last_month_net_inr_eft", round2(s.lastMonthNetInrAmazonEft))
            if (momPct != null) put("mom_delta_pct", round2(momPct))
            put("all_time_settled_inr", round2(s.allTimeSettledInr))
            put("catalog_size", s.catalogSize)
        }.toString()
    }

    private fun buildFxTaxAudit(s: KdpComputedSnapshot): String {
        val quotes = JSONArray()
        for (q in s.fxQuotes) {
            quotes.put(
                JSONObject()
                    .put("currency", q.currency)
                    .put("mid_market_inr", round2(q.midMarketInr))
                    .put("est_amazon_eft_inr", round2(q.estimatedAmazonEftInr))
                    .put("spread_pct", round2(q.spreadPct))
                    .put("last_amazon_paid_inr", q.lastAmazonPaidInr)
            )
        }
        val mkts = JSONArray()
        for (m in s.marketplacesMonth) {
            mkts.put(JSONObject().put("marketplace", m.label).put("orders", m.orders).put("usd", round2(m.royaltiesUsd)))
        }
        return JSONObject().apply {
            put("usd_mid_market_inr", round2(s.usdMidMarket))
            put("usd_est_amazon_eft_inr", round2(s.usdEstAmazonEft))
            put("observed_amazon_spread_pct", round2(s.observedAmazonSpreadPct))
            put("mtd_fx_spread_loss_inr", round2(s.mtdFxSpreadCostInr))
            put("mtd_tax_withheld_usd", round2(s.mtdTaxWithheldUsd))
            put("treaty_notes", "US/CA 15% treaty withholding, IN 10% TDS, EU/UK/AU/JP 0% withholding")
            put("fx_quotes", quotes)
            put("month_marketplaces", mkts)
        }.toString()
    }

    private fun buildCatalogAudit(s: KdpComputedSnapshot, sortBy: String): String {
        val sorted = when (sortBy.lowercase(Locale.US)) {
            "orders" -> s.topTitles.sortedByDescending { it.orders }
            "kenp" -> s.topTitles.sortedByDescending { it.pagesRead }
            else -> s.topTitles.sortedByDescending { it.royaltiesUsd }
        }
        val totalUsd = max(0.01, sorted.sumOf { it.royaltiesUsd })
        val arr = JSONArray()
        for (t in sorted.take(15)) {
            arr.put(
                JSONObject()
                    .put("asin", t.asin)
                    .put("title", t.title)
                    .put("orders", t.orders)
                    .put("kenp", t.pagesRead)
                    .put("royalties_usd", round2(t.royaltiesUsd))
                    .put("est_net_inr_eft", round2(t.royaltiesUsd * s.usdEstAmazonEft))
                    .put("share_pct", round2((t.royaltiesUsd / totalUsd) * 100.0))
            )
        }
        return JSONObject()
            .put("catalog_size", s.catalogSize)
            .put("active_titles_returned", arr.length())
            .put("titles", arr)
            .toString()
    }

    private fun buildLedgerAudit(s: KdpComputedSnapshot, statusFilter: String): String {
        val filtered = when (statusFilter.lowercase(Locale.US)) {
            "paid" -> s.payments.filter { it.status.equals("Paid", ignoreCase = true) }
            "pending" -> s.payments.filter { it.isPendingBankConfirmation || it.status.contains("Pending", ignoreCase = true) }
            "rejected" -> s.payments.filter { it.status.contains("Reject", ignoreCase = true) || it.status.contains("Fail", ignoreCase = true) }
            else -> s.payments
        }
        val arr = JSONArray()
        for (p in filtered.take(20)) {
            arr.put(
                JSONObject()
                    .put("date", p.paymentDate)
                    .put("marketplace", p.marketplaceName)
                    .put("status", p.status)
                    .put("native_currency", p.nativeCurrency)
                    .put("accrued", round2(p.accruedRoyalty))
                    .put("tax", round2(p.taxWithholding))
                    .put("net", round2(p.netEarning))
                    .put("fx_rate", p.fxRate)
                    .put("paid_inr", p.paidAmount)
                    .put("pending_bank", p.isPendingBankConfirmation)
            )
        }
        return JSONObject()
            .put("total_rows", s.payments.size)
            .put("paid_count", s.allTimePaidCount)
            .put("pending_count", s.allTimePendingCount)
            .put("rejected_count", s.allTimeRejectedCount)
            .put("all_time_settled_inr", round2(s.allTimeSettledInr))
            .put("matched_rows", arr)
            .toString()
    }

    private fun buildSimulation(s: KdpComputedSnapshot, args: JSONObject): String {
        val extraUsdDay = args.optDouble("extra_usd_per_day", 5.0)
        val fx = args.optDouble("custom_fx_rate", if (s.usdEstAmazonEft > 0.0) s.usdEstAmazonEft else 89.3)
        val targetInr = args.optDouble("target_monthly_inr", 10000.0)
        val effectiveTax = if (s.mtdGrossUsd > 0.01) (s.mtdTaxWithheldUsd / s.mtdGrossUsd).coerceIn(0.0, 0.30) else 0.10

        val addMonthlyGrossUsd = extraUsdDay * 30.0
        val addMonthlyNetUsd = addMonthlyGrossUsd * (1.0 - effectiveTax)
        val addMonthlyInr = addMonthlyNetUsd * fx
        val newProjectedInr = s.projectedMonthInr + addMonthlyInr

        val requiredMonthlyNetUsd = targetInr / max(1.0, fx)
        val requiredMonthlyGrossUsd = requiredMonthlyNetUsd / max(0.5, 1.0 - effectiveTax)
        val requiredDailyGrossUsd = requiredMonthlyGrossUsd / 30.0

        return JSONObject()
            .put("assumed_eft_fx_inr", round2(fx))
            .put("effective_tax_rate_pct", round2(effectiveTax * 100.0))
            .put("extra_usd_per_day", round2(extraUsdDay))
            .put("additional_monthly_inr", round2(addMonthlyInr))
            .put("new_projected_monthly_inr", round2(newProjectedInr))
            .put("target_monthly_inr", round2(targetInr))
            .put("required_daily_gross_usd_for_target", round2(requiredDailyGrossUsd))
            .toString()
    }

    private fun buildCashflowForecast(s: KdpComputedSnapshot): String {
        val nextRows = JSONArray()
        for (r in s.nextPayoutRows) {
            nextRows.put(
                JSONObject()
                    .put("marketplace", r.marketplaceName)
                    .put("status", r.status)
                    .put("net_native", round2(r.netEarning))
                    .put("currency", r.nativeCurrency)
                    .put("paid_inr", r.paidAmount)
            )
        }
        return JSONObject()
            .put("next_payout_date", s.nextPayoutDate)
            .put("days_until_next_payout", s.daysToNextPayout)
            .put("next_payout_settled_inr", round2(s.nextPayoutSettledInr))
            .put("next_payout_pending_est_inr", round2(s.nextPayoutPendingEstInr))
            .put("next_payout_total_inr", round2(s.nextPayoutTotalInr))
            .put("next_payout_rows", nextRows)
            .put("last_month_sales", s.lastMonthLabel)
            .put("last_month_payout_date", s.lastMonthPayoutDateFormatted)
            .put("last_month_est_inr", round2(s.lastMonthNetInrAmazonEft))
            .put("current_month_sales", s.currentMonthLabel)
            .put("current_month_payout_date", s.currentMonthPayoutDateFormatted)
            .put("current_month_est_inr", round2(s.mtdNetInrAmazonEft))
            .toString()
    }

    private fun buildDesktopInspection(d: DesktopPageContext): String {
        if (d.url.isBlank()) {
            return JSONObject()
                .put("status", "not_loaded")
                .put("note", "Open the Desktop tab first to inspect live KDP Desktop DOM.")
                .toString()
        }
        return JSONObject()
            .put("status", "captured")
            .put("url", d.url)
            .put("title", d.title)
            .put("visible_text_excerpt", d.extractedText.take(2800))
            .toString()
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}
