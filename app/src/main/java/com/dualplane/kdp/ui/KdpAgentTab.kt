package com.dualplane.kdp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CurrencyExchange
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dualplane.kdp.ai.*
import com.dualplane.kdp.data.KdpComputedSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AgentChatMessage(
    val isUser: Boolean,
    val text: String,
    val trace: List<AgentTraceStep> = emptyList(),
    val provider: String = "",
    val latencyMs: Long = 0L
)

private data class QuickAgentMission(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val tint: Color,
    val shape: ExpressiveGlyphShape,
    val prompt: String
)

private val DefaultMissions = listOf(
    QuickAgentMission(
        title = "Full Revenue & FX Audit",
        subtitle = "Net-to-bank, tax & spread loss",
        icon = Icons.Rounded.CurrencyExchange,
        tint = KdpExpressive.PastelMint,
        shape = ExpressiveGlyphShape.Clover,
        prompt = "Run a complete audit of my current month KDP revenue, daily pace, US/IN tax withholding, and exact INR lost to Amazon's EFT FX spread. Give me concrete action steps."
    ),
    QuickAgentMission(
        title = "60-Day Cashflow Forecast",
        subtitle = "Next 3 payout dates & INR",
        icon = Icons.Rounded.AccountBalance,
        tint = KdpExpressive.PastelSky,
        shape = ExpressiveGlyphShape.Arch,
        prompt = "Forecast my 60-day KDP payout pipeline across the next 3 payout dates with settled vs pending INR estimates and total expected bank deposits."
    ),
    QuickAgentMission(
        title = "Catalog & Royalty Optimizer",
        subtitle = "Top books, share & pricing",
        icon = Icons.Rounded.MenuBook,
        tint = KdpExpressive.PastelPeach,
        shape = ExpressiveGlyphShape.Scallop,
        prompt = "Audit my entire KDP book catalog by revenue share, orders, and KENP. Identify my highest-leverage title and recommend specific pricing, format, and marketplace optimizations."
    ),
    QuickAgentMission(
        title = "Rejected Payment Auditor",
        subtitle = "Diagnose failed & pending rows",
        icon = Icons.Rounded.GppBad,
        tint = KdpExpressive.PastelRose,
        shape = ExpressiveGlyphShape.TiltedOval,
        prompt = "Inspect all rejected and pending payments in my ledger. Summarize counts, currencies, patterns, and tell me if any money is at risk or needs bank action."
    ),
    QuickAgentMission(
        title = "Scale to ₹10,000/mo Plan",
        subtitle = "Exact daily USD & marketing plan",
        icon = Icons.Rounded.Campaign,
        tint = KdpExpressive.PastelLavender,
        shape = ExpressiveGlyphShape.Flower,
        prompt = "Simulate what it takes for me to reach ₹10,000/month net-to-bank in INR at my current EFT FX rate and tax mix, and give a concrete 30-day KDP growth playbook."
    )
)


data class KdpAgentBgState(
    val isRunning: Boolean = false,
    val activePrompt: String = "",
    val liveTraces: List<AgentTraceStep> = emptyList(),
    val messages: List<AgentChatMessage> = emptyList(),
    val hasUnreadResult: Boolean = false,
    val startedAtMs: Long = 0L
)

/**
 * Process-level persistent Agent runner so AI missions keep running in the background
 * even when switching tabs (Pulse / Desktop / Ledger / FX) or minimizing the app.
 */
object KdpAgentSession {
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(KdpAgentBgState())
    val state: StateFlow<KdpAgentBgState> = _state.asStateFlow()

    fun markRead() {
        _state.update { if (it.hasUnreadResult) it.copy(hasUnreadResult = false) else it }
    }

    fun startMission(
        context: android.content.Context,
        userPrompt: String,
        snapshot: KdpComputedSnapshot,
        desktopContext: DesktopPageContext,
        preferredModel: KdpAiModel,
        isTabVisible: () -> Boolean = { true }
    ) {
        val clean = userPrompt.trim()
        if (clean.isEmpty() || _state.value.isRunning) return
        val appCtx = context.applicationContext
        val userMsg = AgentChatMessage(isUser = true, text = clean)
        val history = _state.value.messages.map { (if (it.isUser) "User" else "Agent") to it.text }

        _state.update {
            it.copy(
                isRunning = true,
                activePrompt = clean,
                liveTraces = emptyList(),
                messages = it.messages + userMsg,
                hasUnreadResult = false,
                startedAtMs = System.currentTimeMillis()
            )
        }

        bgScope.launch {
            val result = try {
                KdpAgentEngine.runAgentMission(
                    context = appCtx,
                    userPrompt = clean,
                    snapshot = snapshot,
                    desktopContext = desktopContext,
                    preferredModel = preferredModel,
                    conversationHistory = history,
                    onTraceUpdate = { step ->
                        _state.update { st -> st.copy(liveTraces = st.liveTraces + step) }
                    }
                )
            } catch (e: Exception) {
                AgentTurnResponse(
                    answer = "Agent error: ${e.message ?: e.javaClass.simpleName}",
                    providerUsed = "Local Error Guard",
                    latencyMs = 0L,
                    trace = emptyList()
                )
            }
            val replyMsg = AgentChatMessage(
                isUser = false,
                text = result.answer,
                trace = result.trace,
                provider = result.providerUsed,
                latencyMs = result.latencyMs
            )
            _state.update {
                it.copy(
                    isRunning = false,
                    activePrompt = "",
                    liveTraces = emptyList(),
                    messages = it.messages + replyMsg,
                    hasUnreadResult = !isTabVisible()
                )
            }
        }
    }
}

@Composable
fun KdpAgentTab(
    snapshot: KdpComputedSnapshot,
    desktopContext: DesktopPageContext,
    messages: MutableList<AgentChatMessage>,
    selectedModel: KdpAiModel,
    onSelectModel: (KdpAiModel) -> Unit,
    isVisible: Boolean = true
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val sessionState by KdpAgentSession.state.collectAsState()

    var inputText by remember { mutableStateOf("") }
    val isRunning = sessionState.isRunning
    val liveTraces = sessionState.liveTraces

    LaunchedEffect(sessionState.messages) {
        if (sessionState.messages.isNotEmpty()) {
            messages.clear()
            messages.addAll(sessionState.messages)
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    LaunchedEffect(isVisible) {
        if (isVisible) KdpAgentSession.markRead()
    }

    fun sendPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty() || isRunning) return
        inputText = ""
        KdpAgentSession.startMission(
            context = context,
            userPrompt = clean,
            snapshot = snapshot,
            desktopContext = desktopContext,
            preferredModel = selectedModel,
            isTabVisible = { isVisible }
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Model Selector Strip (borderless tonal pills)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KdpAiModel.entries.forEach { m ->
                val active = m == selectedModel
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (active) KdpExpressive.PastelLavender else KdpExpressive.CardSurface)
                        .clickable { onSelectModel(m) }
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = if (active) KdpExpressive.InkOnPastel else KdpExpressive.PastelLavender,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = m.label,
                        color = if (active) KdpExpressive.InkOnPastel else KdpExpressive.InkPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Scrollable Missions + Conversation Feed
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp)
        ) {
            if (messages.isEmpty()) {
                ExpressiveCard(
                    position = StackPos.Single,
                    containerColor = KdpExpressive.CardSurface
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PastelIconBadge(
                            icon = Icons.Rounded.AutoAwesome,
                            tintBg = KdpExpressive.PastelLavender,
                            size = 44.dp,
                            iconSize = 21.dp,
                            glyphShape = ExpressiveGlyphShape.Flower
                        )
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(
                                text = "KDP Autonomous Agent",
                                color = KdpExpressive.InkPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "7 live tools wired to your ledger, catalog, FX & Desktop KDP",
                                color = KdpExpressive.InkSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                ExpressiveSectionHeader(
                    title = "One-tap autonomous missions",
                    subtitle = "Runs live tool calls against your real KDP data"
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
                    DefaultMissions.forEachIndexed { idx, mission ->
                        val pos = when {
                            DefaultMissions.size == 1 -> StackPos.Single
                            idx == 0 -> StackPos.Top
                            idx == DefaultMissions.lastIndex -> StackPos.Bottom
                            else -> StackPos.Middle
                        }
                        ExpressiveCard(
                            position = pos,
                            padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            onClick = { sendPrompt(mission.prompt) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PastelIconBadge(
                                    icon = mission.icon,
                                    tintBg = mission.tint,
                                    size = 42.dp,
                                    iconSize = 19.dp,
                                    glyphShape = mission.shape
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mission.title,
                                        color = KdpExpressive.InkPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = mission.subtitle,
                                        color = KdpExpressive.InkSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = "Run",
                                    tint = KdpExpressive.PastelLavender,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    messages.forEach { msg ->
                        AgentMessageBubble(msg)
                    }
                }
            }

            if (isRunning) {
                Spacer(Modifier.height(10.dp))
                ExpressiveCard(
                    position = StackPos.Single,
                    containerColor = KdpExpressive.CardSurfaceElevated,
                    padding = PaddingValues(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = KdpExpressive.PastelLavender
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = if (liveTraces.isEmpty()) "Agent reasoning with live KDP data..." else liveTraces.last().label,
                            color = KdpExpressive.InkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (liveTraces.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        liveTraces.forEach { step ->
                            Text(
                                text = "· ${step.label}",
                                color = KdpExpressive.AccentMint,
                                fontSize = 11.sp,
                                fontFamily = KdpExpressive.MonoFamily
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
        }

        // Clean Borderless Composer Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(KdpExpressive.CardSurfaceSoft)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = {
                    Text(
                        "Ask KDP Agent anything...",
                        color = KdpExpressive.InkMuted,
                        fontSize = 13.sp
                    )
                },
                modifier = Modifier.weight(1f),
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(22.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = KdpExpressive.CardSurface,
                    unfocusedContainerColor = KdpExpressive.CardSurface,
                    focusedBorderColor = KdpExpressive.PastelLavender.copy(alpha = 0.55f),
                    unfocusedBorderColor = Color.Transparent,
                    focusedTextColor = KdpExpressive.InkPrimary,
                    unfocusedTextColor = KdpExpressive.InkPrimary
                )
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (inputText.isNotBlank() && !isRunning) KdpExpressive.PastelLavender else KdpExpressive.CardSurfaceElevated)
                    .clickable(enabled = inputText.isNotBlank() && !isRunning) { sendPrompt(inputText) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send",
                    tint = if (inputText.isNotBlank() && !isRunning) KdpExpressive.InkOnPastel else KdpExpressive.InkMuted,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
private fun AgentMessageBubble(msg: AgentChatMessage) {
    if (msg.isUser) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                    .background(KdpExpressive.PastelSky)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(
                    text = msg.text,
                    color = KdpExpressive.InkOnPastel,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 19.sp
                )
            }
        }
    } else {
        ExpressiveCard(
            position = StackPos.Single,
            containerColor = KdpExpressive.CardSurface,
            padding = PaddingValues(16.dp)
        ) {
            if (msg.trace.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    msg.trace.forEach { t ->
                        Text(
                            text = "● ${t.label}",
                            color = KdpExpressive.AccentMint,
                            fontSize = 10.sp,
                            fontFamily = KdpExpressive.MonoFamily,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(KdpExpressive.AccentMint.copy(alpha = 0.12f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            FormattedAgentText(msg.text)

            if (msg.provider.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "${msg.provider} · ${msg.latencyMs}ms",
                    color = KdpExpressive.InkMuted,
                    fontSize = 10.sp,
                    fontFamily = KdpExpressive.MonoFamily
                )
            }
        }
    }
}

@Composable
fun FormattedAgentText(raw: String) {
    val lines = remember(raw) { raw.lines() }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        lines.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val isHeading = trimmed.startsWith("### ") || trimmed.startsWith("## ")
            val cleanLine = trimmed.removePrefix("### ").removePrefix("## ")
            val styled = buildAnnotatedString {
                var idx = 0
                val regex = Regex("\\*\\*(.+?)\\*\\*")
                for (m in regex.findAll(cleanLine)) {
                    if (m.range.first > idx) {
                        append(cleanLine.substring(idx, m.range.first))
                    }
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = KdpExpressive.InkPrimary)) {
                        append(m.groupValues[1])
                    }
                    idx = m.range.last + 1
                }
                if (idx < cleanLine.length) {
                    append(cleanLine.substring(idx))
                }
            }
            Text(
                text = styled,
                color = if (isHeading) KdpExpressive.PastelSky else KdpExpressive.InkSecondary,
                fontSize = if (isHeading) 14.sp else 13.sp,
                fontWeight = if (isHeading) FontWeight.SemiBold else FontWeight.Normal,
                lineHeight = 19.sp,
                style = KdpExpressive.TabularStyle
            )
        }
    }
}

/**
 * Contextual AI Deep-Dive Modal Sheet triggered from ANY inline AI Spark button
 * across Pulse, Ledger, Catalog, FX, or Desktop View.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiDeepDiveModal(
    title: String,
    prompt: String,
    snapshot: KdpComputedSnapshot,
    desktopContext: DesktopPageContext,
    model: KdpAiModel,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var response by remember { mutableStateOf<AgentTurnResponse?>(null) }
    var liveTrace by remember { mutableStateOf<List<AgentTraceStep>>(emptyList()) }

    LaunchedEffect(prompt) {
        loading = true
        liveTrace = emptyList()
        response = KdpAgentEngine.runAgentMission(
            context = context,
            userPrompt = prompt,
            snapshot = snapshot,
            desktopContext = desktopContext,
            preferredModel = model,
            onTraceUpdate = { step -> liveTrace = liveTrace + step }
        )
        loading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = KdpExpressive.CardSurfaceElevated,
        contentColor = KdpExpressive.InkPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    PastelIconBadge(
                        icon = Icons.Rounded.AutoAwesome,
                        tintBg = KdpExpressive.PastelLavender,
                        size = 38.dp,
                        iconSize = 18.dp,
                        glyphShape = ExpressiveGlyphShape.Flower
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = title,
                        color = KdpExpressive.InkPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = KdpExpressive.InkSecondary)
                }
            }

            Spacer(Modifier.height(12.dp))

            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = KdpExpressive.PastelLavender
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = liveTrace.lastOrNull()?.label ?: "Running live agentic tools...",
                        color = KdpExpressive.InkSecondary,
                        fontSize = 13.sp
                    )
                }
                Spacer(Modifier.height(28.dp))
            } else {
                val res = response
                if (res != null) {
                    if (res.trace.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            res.trace.forEach { t ->
                                Text(
                                    text = "● ${t.label}",
                                    color = KdpExpressive.AccentMint,
                                    fontSize = 10.sp,
                                    fontFamily = KdpExpressive.MonoFamily,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(KdpExpressive.AccentMint.copy(alpha = 0.12f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    FormattedAgentText(res.answer)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "${res.providerUsed} · ${res.latencyMs}ms",
                        color = KdpExpressive.InkMuted,
                        fontSize = 10.sp,
                        fontFamily = KdpExpressive.MonoFamily
                    )
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}
