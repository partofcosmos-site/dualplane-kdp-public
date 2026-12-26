package com.dualplane.kdp

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.view.View
import android.webkit.WebViewClient
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dualplane.kdp.ai.*
import com.dualplane.kdp.data.*
import com.dualplane.kdp.sync.KdpCookieBridge
import com.dualplane.kdp.sync.KdpLiveFetcher
import com.dualplane.kdp.sync.KdpSyncScheduler
import com.dualplane.kdp.ui.*
import com.dualplane.kdp.widget.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF0E0F13.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF0E0F13.toInt())
        )
        KdpSyncScheduler.ensureScheduled(this)
        setContent {
            val darkScheme = darkColorScheme(
                primary = KdpExpressive.PastelSky,
                onPrimary = KdpExpressive.InkOnPastel,
                secondary = KdpExpressive.PastelLavender,
                onSecondary = KdpExpressive.InkOnPastel,
                tertiary = KdpExpressive.PastelMint,
                background = KdpExpressive.CanvasBg,
                onBackground = KdpExpressive.InkPrimary,
                surface = KdpExpressive.CardSurface,
                onSurface = KdpExpressive.InkPrimary,
                surfaceVariant = KdpExpressive.CardSurfaceElevated,
                onSurfaceVariant = KdpExpressive.InkSecondary,
                outline = KdpExpressive.BorderHairline
            )
            MaterialTheme(colorScheme = darkScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = KdpExpressive.CanvasBg) {
                    KdpPulseExpressiveApp()
                }
            }
        }
    }
}

private data class NavDest(val label: String, val icon: ImageVector)

private val NavDestinations = listOf(
    NavDest("Pulse", Icons.Rounded.Insights),
    NavDest("Agent", Icons.Rounded.AutoAwesome),
    NavDest("Desktop", Icons.Rounded.DesktopWindows),
    NavDest("Ledger", Icons.Rounded.ReceiptLong),
    NavDest("FX & Sync", Icons.Rounded.Tune)
)

@Composable
private fun KdpPulseExpressiveApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf(KdpRepository.loadSnapshot(context)) }
    var activeTab by remember { mutableIntStateOf(0) }
    var desktopEverOpened by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var silentWebRefreshActive by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var needsManualSignIn by remember { mutableStateOf(false) }
    var lastAutoSyncAttemptMs by remember { mutableLongStateOf(0L) }
    var syncIntervalMin by remember { mutableIntStateOf(KdpSyncScheduler.getIntervalMinutes(context)) }

    // Agentic AI State (shared across all 5 tabs)
    var selectedModel by remember { mutableStateOf(KdpAiModel.AUTO_BEST_FAST) }
    val agentMessages = remember { mutableStateListOf<AgentChatMessage>() }
    val agentBgState by KdpAgentSession.state.collectAsState()
    var desktopContext by remember { mutableStateOf(DesktopPageContext()) }
    var executiveBrief by remember { mutableStateOf<AgentTurnResponse?>(null) }
    var briefLoading by remember { mutableStateOf(false) }
    var modalAiRequest by remember { mutableStateOf<Pair<String, String>?>(null) }

    fun selectTab(idx: Int) {
        if (activeTab != idx) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
        if (idx == 1) KdpAgentSession.markRead()
        if (idx == 2) desktopEverOpened = true
        activeTab = idx
    }

    fun openLoginActivity() {
        context.startActivity(Intent(context, KdpLoginSyncActivity::class.java))
    }

    fun refreshBrief(force: Boolean = false) {
        if (briefLoading || !snapshot.hasLiveData) return
        briefLoading = true
        scope.launch {
            executiveBrief = KdpAgentEngine.generateExecutiveBrief(context, snapshot, forceRefresh = force)
            briefLoading = false
        }
    }

    fun runLiveSync(force: Boolean = false) {
        if (isSyncing || silentWebRefreshActive) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastAutoSyncAttemptMs) < 90_000L && snapshot.hasLiveData && !snapshot.sessionExpired) {
            return
        }
        lastAutoSyncAttemptMs = now
        isSyncing = true
        statusBanner = "Syncing live KDP + FX..."

        scope.launch {
            withContext(Dispatchers.IO) {
                KdpCookieBridge.importStagedCookies(context)
            }
            when (val res = KdpRepository.syncLiveKdpAndFx(context)) {
                is KdpSyncResult.Synced -> {
                    snapshot = res.snapshot
                    needsManualSignIn = false
                    statusBanner = null
                    isSyncing = false
                    KdpWidgetUpdater.updateAllWidgets(context)
                    refreshBrief(force = false)
                }
                is KdpSyncResult.SessionExpired -> {
                    snapshot = res.snapshot
                    statusBanner = "Refreshing KDP session silently..."
                    isSyncing = false
                    silentWebRefreshActive = true
                }
                is KdpSyncResult.Error -> {
                    snapshot = res.snapshot
                    statusBanner = "FX synced · KDP: ${res.message.take(48)}"
                    isSyncing = false
                    KdpWidgetUpdater.updateAllWidgets(context)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        val loaded = KdpRepository.loadSnapshot(context)
        snapshot = loaded
        KdpWidgetUpdater.updateAllWidgets(context)
        if (loaded.hasLiveData) {
            refreshBrief(force = false)
        }
        val stale = (System.currentTimeMillis() - loaded.syncedAtEpochMs) > 2 * 60 * 1000L
        if (!loaded.hasLiveData || loaded.sessionExpired || stale) {
            runLiveSync(force = true)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val loaded = KdpRepository.loadSnapshot(context)
                snapshot = loaded
                KdpWidgetUpdater.updateAllWidgets(context)
                val stale = (System.currentTimeMillis() - loaded.syncedAtEpochMs) > 2 * 60 * 1000L
                if (!loaded.hasLiveData || loaded.sessionExpired || stale) {
                    runLiveSync(force = false)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ObsidianMeshBackdrop()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
        ) {
            // Compact Expressive Top Header
            ExpressiveTopBar(
                snapshot = snapshot,
                isSyncing = isSyncing || silentWebRefreshActive,
                onSync = { runLiveSync(force = true) },
                onOpenDesktop = { selectTab(2) }
            )

            // Quiet inline status pill if syncing or session needs renewal
            if (statusBanner != null || needsManualSignIn) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (needsManualSignIn) KdpExpressive.PastelPeach.copy(alpha = 0.16f) else KdpExpressive.CardSurfaceElevated)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (needsManualSignIn) "KDP reports cookie expired · showing latest verified numbers" else (statusBanner ?: ""),
                        color = if (needsManualSignIn) KdpExpressive.AccentPeach else KdpExpressive.InkSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (needsManualSignIn) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Open Desktop",
                            color = KdpExpressive.InkOnPastel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(KdpExpressive.PastelPeach)
                                .clickable { selectTab(2) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Main Content Stage (Desktop Studio kept alive once opened so tab switching never reloads KDP)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (desktopEverOpened) {
                    Box(
                        modifier = if (activeTab == 2) Modifier.fillMaxSize() else Modifier.size(0.dp)
                    ) {
                        KdpDesktopStudioTab(
                            isVisible = activeTab == 2,
                            onSnapshotSynced = { updated ->
                                snapshot = updated
                                needsManualSignIn = false
                                statusBanner = null
                                refreshBrief(force = true)
                            },
                            onDesktopContextUpdated = { desktopContext = it },
                            onAskAiAboutPage = { pageCtx ->
                                desktopContext = pageCtx
                                modalAiRequest = "AI Desktop Page Audit" to
                                    "Inspect the active Desktop KDP page I am viewing (${pageCtx.title} — ${pageCtx.url}) using inspect_desktop_kdp_page and cross-check it against my live KDP revenue & ledger. Highlight anything important."
                            }
                        )
                    }
                }

                when (activeTab) {
                    0 -> PulseExpressiveTab(
                        snapshot = snapshot,
                        brief = executiveBrief,
                        briefLoading = briefLoading,
                        onRefreshBrief = { refreshBrief(force = true) },
                        onOpenAgent = { selectTab(1) },
                        onOpenDesktop = { selectTab(2) },
                        onAskAi = { title, prompt -> modalAiRequest = title to prompt }
                    )
                    1 -> KdpAgentTab(
                        snapshot = snapshot,
                        desktopContext = desktopContext,
                        messages = agentMessages,
                        selectedModel = selectedModel,
                        onSelectModel = { selectedModel = it },
                        isVisible = activeTab == 1
                    )
                    2 -> { /* Hosted persistently above */ }
                    3 -> LedgerAndCatalogTab(
                        snapshot = snapshot,
                        onAskAi = { title, prompt -> modalAiRequest = title to prompt }
                    )
                    4 -> FxAndSyncExpressiveTab(
                        snapshot = snapshot,
                        syncIntervalMin = syncIntervalMin,
                        onSelectInterval = { mins ->
                            syncIntervalMin = mins
                            KdpSyncScheduler.setIntervalMinutes(context, mins)
                        },
                        onSyncNow = { runLiveSync(force = true) },
                        onRefreshFx = {
                            scope.launch {
                                statusBanner = "Refreshing live FX rates..."
                                KdpRepository.refreshLiveFxOnly(context).onSuccess { updated ->
                                    snapshot = updated
                                    KdpWidgetUpdater.updateAllWidgets(context)
                                }
                                statusBanner = null
                            }
                        },
                        onOpenSignIn = { openLoginActivity() },
                        onAskAi = { title, prompt -> modalAiRequest = title to prompt }
                    )
                }
            }

            // Terminal Bottom Navigation (auto-hides when keyboard opens to prevent clipping/slipping)
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            if (!imeVisible) {
                ExpressiveBottomNavPill(
                    activeTab = activeTab,
                    agentRunning = agentBgState.isRunning,
                    agentUnread = agentBgState.hasUnreadResult,
                    onSelect = { selectTab(it) }
                )
            }
        }

        // Silent 1x1dp Hidden WebView Session Refresher
        if (silentWebRefreshActive) {
            SilentKdpSessionRefresher(
                onSynced = { updated ->
                    snapshot = updated
                    needsManualSignIn = false
                    statusBanner = null
                    silentWebRefreshActive = false
                    KdpWidgetUpdater.updateAllWidgets(context)
                    refreshBrief(force = false)
                },
                onRequiresInteractiveLogin = {
                    needsManualSignIn = true
                    statusBanner = null
                    silentWebRefreshActive = false
                    KdpWidgetUpdater.updateAllWidgets(context)
                }
            )
        }

        // Contextual AI Deep-Dive Modal Sheet
        modalAiRequest?.let { (title, prompt) ->
            AiDeepDiveModal(
                title = title,
                prompt = prompt,
                snapshot = snapshot,
                desktopContext = desktopContext,
                model = selectedModel,
                onDismiss = { modalAiRequest = null }
            )
        }
    }
}

@Composable
private fun ExpressiveTopBar(
    snapshot: KdpComputedSnapshot,
    isSyncing: Boolean,
    onSync: () -> Unit,
    onOpenDesktop: () -> Unit
) {
    val syncStamp = remember(snapshot.syncedAtEpochMs) {
        if (snapshot.syncedAtEpochMs > 0L) {
            SimpleDateFormat("dd MMM · HH:mm", Locale.US).format(Date(snapshot.syncedAtEpochMs))
        } else "Ready"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PastelIconBadge(
            icon = Icons.Rounded.AutoGraph,
            tintBg = KdpExpressive.PastelSky,
            size = 42.dp,
            iconSize = 20.dp,
            glyphShape = ExpressiveGlyphShape.Clover
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "KDP Pulse",
                    color = KdpExpressive.InkPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isSyncing) KdpExpressive.AccentAmber else KdpExpressive.AccentMint)
                )
            }
            Text(
                text = if (isSyncing) "Syncing live royalties..." else "$syncStamp · ${snapshot.catalogSize} books",
                color = KdpExpressive.InkMuted,
                fontSize = 11.sp,
                style = KdpExpressive.TabularStyle
            )
        }

        // Quick Desktop Portal button
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(KdpExpressive.CardSurface)
                .clickable { onOpenDesktop() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.DesktopWindows,
                contentDescription = "Desktop KDP",
                tint = KdpExpressive.InkPrimary,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(8.dp))
        // Sync Pill
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(KdpExpressive.PastelMint)
                .clickable(enabled = !isSyncing) { onSync() }
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isSyncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = KdpExpressive.InkOnPastel
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Sync",
                    tint = KdpExpressive.InkOnPastel,
                    modifier = Modifier.size(15.dp)
                )
            }
            Spacer(Modifier.width(5.dp))
            Text(
                text = "Sync",
                color = KdpExpressive.InkOnPastel,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun ExpressiveBottomNavPill(
    activeTab: Int,
    agentRunning: Boolean = false,
    agentUnread: Boolean = false,
    onSelect: (Int) -> Unit
) {
    var pulseBright by remember { mutableStateOf(true) }
    LaunchedEffect(agentRunning) {
        if (agentRunning) {
            while (true) {
                pulseBright = !pulseBright
                kotlinx.coroutines.delay(650L)
            }
        } else {
            pulseBright = true
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(30.dp))
                .background(KdpExpressive.NavBarGlass)
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            NavDestinations.forEachIndexed { idx, dest ->
                val selected = idx == activeTab
                val pillBg = when {
                    !selected -> Color.Transparent
                    idx == 1 -> KdpExpressive.PastelLavender
                    idx == 2 -> KdpExpressive.PastelSky
                    else -> KdpExpressive.CardSurfaceElevated
                }
                val contentTint = when {
                    selected && (idx == 1 || idx == 2) -> KdpExpressive.InkOnPastel
                    selected -> KdpExpressive.InkPrimary
                    else -> KdpExpressive.InkMuted
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .background(pillBg)
                        .clickable { onSelect(idx) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = dest.icon,
                            contentDescription = dest.label,
                            tint = contentTint,
                            modifier = Modifier.size(19.dp)
                        )
                        if (idx == 1 && (agentRunning || agentUnread)) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 5.dp, y = (-2).dp)
                                    .size(6.5.dp)
                                    .alpha(if (agentRunning && !pulseBright) 0.35f else 1f)
                                    .clip(CircleShape)
                                    .background(
                                        if (agentRunning) KdpExpressive.AccentAmber
                                        else KdpExpressive.AccentMint
                                    )
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = dest.label,
                        color = contentTint,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun PulseExpressiveTab(
    snapshot: KdpComputedSnapshot,
    brief: AgentTurnResponse?,
    briefLoading: Boolean,
    onRefreshBrief: () -> Unit,
    onOpenAgent: () -> Unit,
    onOpenDesktop: () -> Unit,
    onAskAi: (String, String) -> Unit
) {
    var heroMode by remember { mutableIntStateOf(0) } // 0=MTD, 1=Next Payout, 2=All-Time
    var selectedChartIdx by remember { mutableIntStateOf(-1) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        // 1. Expressive Hero Net-to-Bank Stack (Segmented 26dp outer / 4dp inner, 2.5dp gap)
        Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
            ExpressiveCard(position = StackPos.Top, padding = PaddingValues(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("This Month", "Next Payout", "All-Time").forEachIndexed { i, lbl ->
                            val sel = heroMode == i
                            Text(
                                text = lbl,
                                color = if (sel) KdpExpressive.InkOnPastel else KdpExpressive.InkSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (sel) KdpExpressive.PastelSky else KdpExpressive.CardSurfaceElevated)
                                    .clickable { heroMode = i }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    AiSparkChip(label = "Audit", onClick = {
                        onAskAi(
                            "Hero Revenue Audit",
                            "Audit my current month revenue, daily velocity, and net-to-bank INR projection. Explain what is driving my numbers and what I should optimize next."
                        )
                    })
                }

                Spacer(Modifier.height(18.dp))

                val heroAmount = when (heroMode) {
                    0 -> if (snapshot.hasFxRates) KdpMathEngine.formatInr(snapshot.mtdNetInrAmazonEft, 2) else "--"
                    1 -> KdpMathEngine.formatInr(snapshot.nextPayoutTotalInr, 2)
                    else -> KdpMathEngine.formatInr(snapshot.allTimeSettledInr, 2)
                }
                val heroSubtitle = when (heroMode) {
                    0 -> String.format(
                        Locale.US,
                        "Gross $%.2f · %d units · %,d KENP · Pays %s",
                        snapshot.mtdGrossUsd, snapshot.mtdOrders, snapshot.mtdKenp, snapshot.currentMonthPayoutDateFormatted
                    )
                    1 -> "${snapshot.nextPayoutDate} · ${if (snapshot.daysToNextPayout >= 0) "in ${snapshot.daysToNextPayout} days" else "Settled"} · ${snapshot.nextPayoutRows.size} deposits"
                    else -> "${snapshot.allTimePaidCount} paid · ${snapshot.allTimeRejectedCount} rejected · ${snapshot.catalogSize} books"
                }

                ExpressiveMoneyText(
                    formatted = heroAmount,
                    mainSize = 42.sp,
                    mainColor = KdpExpressive.InkPrimary,
                    secondaryColor = KdpExpressive.InkSecondary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = heroSubtitle,
                    color = KdpExpressive.InkSecondary,
                    fontSize = 12.sp,
                    style = KdpExpressive.TabularStyle
                )
            }

            // Generous 2x2 Expressive Stat Grid (replaces cramped 4-column micro row)
            ExpressiveCard(position = StackPos.Bottom, padding = PaddingValues(16.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SpaciousStatTile(
                            label = "Today",
                            value = String.format(Locale.US, "$%.2f", snapshot.todayGrossUsd),
                            sub = "${snapshot.todayOrders} orders",
                            valueColor = if (snapshot.todayGrossUsd > 0) KdpExpressive.AccentMint else KdpExpressive.InkPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        SpaciousStatTile(
                            label = "Yesterday",
                            value = String.format(Locale.US, "$%.2f", snapshot.yesterdayGrossUsd),
                            sub = "${snapshot.yesterdayOrders} orders",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SpaciousStatTile(
                            label = "Month Pace",
                            value = KdpMathEngine.formatInr(snapshot.projectedMonthInr, 0),
                            sub = "${KdpMathEngine.formatInr(snapshot.dailyVelocityInr, 0)} / day",
                            valueColor = KdpExpressive.AccentSky,
                            modifier = Modifier.weight(1f)
                        )
                        SpaciousStatTile(
                            label = "Amazon EFT Rate",
                            value = String.format(Locale.US, "\u20B9%.2f", snapshot.usdEstAmazonEft),
                            sub = String.format(Locale.US, "-%.2f%% spread", snapshot.observedAmazonSpreadPct),
                            valueColor = KdpExpressive.AccentPeach,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 2. Live AI Executive Pulse Card
        ExpressiveSectionHeader(
            title = "AI Executive Pulse",
            subtitle = brief?.providerUsed ?: "Live autonomous KDP strategist",
            actionLabel = "Open Agent",
            onAction = onOpenAgent
        )

        ExpressiveCard(
            position = StackPos.Single,
            containerColor = KdpExpressive.CardSurface,
            padding = PaddingValues(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PastelIconBadge(
                        icon = Icons.Rounded.AutoAwesome,
                        tintBg = KdpExpressive.PastelLavender,
                        size = 38.dp,
                        iconSize = 18.dp,
                        glyphShape = ExpressiveGlyphShape.Flower
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = "Live Strategy Brief",
                        color = KdpExpressive.InkPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(onClick = onRefreshBrief, modifier = Modifier.size(32.dp)) {
                    if (briefLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = KdpExpressive.PastelLavender
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh AI Brief",
                            tint = KdpExpressive.InkSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (briefLoading && brief == null) {
                Text(
                    text = "Running live KDP revenue, FX spread & catalog analysis...",
                    color = KdpExpressive.InkSecondary,
                    fontSize = 12.sp
                )
            } else if (brief != null) {
                FormattedAgentText(brief.answer)
            } else {
                Text(
                    text = "Tap refresh to generate your live AI revenue & FX briefing.",
                    color = KdpExpressive.InkSecondary,
                    fontSize = 12.sp
                )
            }
        }

        // 3. Smooth Cubic-Bezier Area + Bar 30-Day Revenue Chart
        if (snapshot.histogram30d.isNotEmpty()) {
            val activePoint = snapshot.histogram30d.getOrNull(selectedChartIdx)
                ?: snapshot.histogram30d.maxByOrNull { it.royaltiesUsd }
            ExpressiveSectionHeader(
                title = "30-day revenue rhythm",
                subtitle = activePoint?.let {
                    "${it.dateLabel} · $${String.format(Locale.US, "%.2f", it.royaltiesUsd)} (${it.orders} orders)"
                } ?: "Daily gross USD",
                actionLabel = "Desktop View",
                onAction = onOpenDesktop
            )
            ExpressiveCard(position = StackPos.Single, padding = PaddingValues(18.dp)) {
                val points = snapshot.histogram30d
                val maxVal = max(1.0, points.maxOf { it.royaltiesUsd })

                Box(modifier = Modifier.fillMaxWidth().height(110.dp)) {
                    // Smooth cubic-bezier area curve overlay
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val n = points.size
                        if (n >= 2) {
                            val stepX = size.width / (n - 1).toFloat()
                            val pts = points.mapIndexed { i, p ->
                                val yNorm = (p.royaltiesUsd / maxVal).toFloat().coerceIn(0f, 1f)
                                Offset(i * stepX, size.height * (0.92f - yNorm * 0.80f))
                            }
                            val linePath = Path().apply {
                                moveTo(pts.first().x, pts.first().y)
                                for (i in 0 until pts.lastIndex) {
                                    val midX = (pts[i].x + pts[i + 1].x) / 2f
                                    cubicTo(midX, pts[i].y, midX, pts[i + 1].y, pts[i + 1].x, pts[i + 1].y)
                                }
                            }
                            val fillPath = Path().apply {
                                addPath(linePath)
                                lineTo(pts.last().x, size.height)
                                lineTo(pts.first().x, size.height)
                                close()
                            }
                            drawPath(
                                path = fillPath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(KdpExpressive.PastelSky.copy(alpha = 0.28f), Color.Transparent)
                                )
                            )
                            drawPath(
                                path = linePath,
                                color = KdpExpressive.PastelSky,
                                style = Stroke(width = 2.4f, cap = StrokeCap.Round)
                            )
                            val selIdx = if (selectedChartIdx in pts.indices) selectedChartIdx else points.indices.maxByOrNull { points[it].royaltiesUsd } ?: 0
                            val selPt = pts[selIdx]
                            drawCircle(color = KdpExpressive.PastelLavender, radius = 6.5f, center = selPt)
                            drawCircle(color = KdpExpressive.InkOnPastel, radius = 2.6f, center = selPt)
                        }
                    }

                    // Invisible tap hit targets per day
                    Row(modifier = Modifier.fillMaxSize()) {
                        points.indices.forEach { idx ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clickable { selectedChartIdx = idx }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(points.first().dateLabel, color = KdpExpressive.InkMuted, fontSize = 10.sp, style = KdpExpressive.TabularStyle)
                    Text(points[points.size / 2].dateLabel, color = KdpExpressive.InkMuted, fontSize = 10.sp, style = KdpExpressive.TabularStyle)
                    Text(points.last().dateLabel, color = KdpExpressive.InkMuted, fontSize = 10.sp, style = KdpExpressive.TabularStyle)
                }
            }
        }

        // 4. Money-to-Bank Waterfall (Yuma Organic MaterialShapes per row!)
        ExpressiveSectionHeader(
            title = "Money-to-bank waterfall",
            subtitle = "Exact INR conversion after tax & Amazon EFT spread",
            actionLabel = "Explain Loss",
            onAction = {
                onAskAi(
                    "FX Spread & Tax Leakage",
                    "Use analyze_fx_and_tax_leakage to break down every rupee I lose to tax withholding and Amazon's EFT FX spread this month, and suggest practical ways to reduce leakage."
                )
            }
        )

        Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
            WaterfallRow(
                pos = StackPos.Top,
                icon = Icons.Rounded.AttachMoney,
                tint = KdpExpressive.PastelSky,
                glyphShape = ExpressiveGlyphShape.Clover,
                title = "Gross Royalties",
                subtitle = "${snapshot.mtdOrders} units · ${snapshot.mtdKenp} KENP",
                value = String.format(Locale.US, "$%.2f", snapshot.mtdGrossUsd),
                valueColor = KdpExpressive.InkPrimary
            )
            WaterfallRow(
                pos = StackPos.Middle,
                icon = Icons.Rounded.AccountBalance,
                tint = KdpExpressive.PastelRose,
                glyphShape = ExpressiveGlyphShape.Arch,
                title = "Tax Withholding",
                subtitle = "15% US/CA treaty · 10% IN TDS · 0% EU",
                value = String.format(Locale.US, "-$%.2f", snapshot.mtdTaxWithheldUsd),
                valueColor = KdpExpressive.AccentRose
            )
            WaterfallRow(
                pos = StackPos.Middle,
                icon = Icons.Rounded.CurrencyExchange,
                tint = KdpExpressive.PastelPeach,
                glyphShape = ExpressiveGlyphShape.TiltedOval,
                title = "Amazon EFT FX Spread",
                subtitle = String.format(Locale.US, "Mkt \u20B9%.2f -> EFT \u20B9%.2f (-%.2f%%)", snapshot.usdMidMarket, snapshot.usdEstAmazonEft, snapshot.observedAmazonSpreadPct),
                value = "-${KdpMathEngine.formatInr(snapshot.mtdFxSpreadCostInr, 2)}",
                valueColor = KdpExpressive.AccentPeach
            )
            WaterfallRow(
                pos = StackPos.Bottom,
                icon = Icons.Rounded.Savings,
                tint = KdpExpressive.PastelMint,
                glyphShape = ExpressiveGlyphShape.Scallop,
                title = "Expected Bank Deposit",
                subtitle = "Pays ${snapshot.currentMonthPayoutDateFormatted}",
                value = KdpMathEngine.formatInr(snapshot.mtdNetInrAmazonEft, 2),
                valueColor = KdpExpressive.AccentMint
            )
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SpaciousStatTile(
    label: String,
    value: String,
    sub: String,
    valueColor: Color = KdpExpressive.InkPrimary,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(KdpExpressive.CardSurfaceElevated)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(label, color = KdpExpressive.InkMuted, fontSize = 11.sp, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            style = KdpExpressive.TabularStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(sub, color = KdpExpressive.InkSecondary, fontSize = 11.sp, style = KdpExpressive.TabularStyle, maxLines = 1)
    }
}

@Composable
private fun WaterfallRow(
    pos: StackPos,
    icon: ImageVector,
    tint: Color,
    glyphShape: ExpressiveGlyphShape,
    title: String,
    subtitle: String,
    value: String,
    valueColor: Color
) {
    ExpressiveCard(position = pos, padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PastelIconBadge(icon = icon, tintBg = tint, size = 40.dp, iconSize = 18.dp, glyphShape = glyphShape)
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = KdpExpressive.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = KdpExpressive.InkMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                color = valueColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                style = KdpExpressive.TabularStyle
            )
        }
    }
}

@Composable
private fun LedgerAndCatalogTab(
    snapshot: KdpComputedSnapshot,
    onAskAi: (String, String) -> Unit
) {
    var subMode by remember { mutableIntStateOf(0) }
    var filterMode by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        // Segmented Toggle: Payouts & Ledger | Book Catalog
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(KdpExpressive.CardSurface)
                .padding(4.dp)
        ) {
            listOf("Payouts & Ledger", "Book Catalog (${snapshot.topTitles.size})").forEachIndexed { idx, lbl ->
                val sel = idx == subMode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (sel) KdpExpressive.PastelSky else Color.Transparent)
                        .clickable { subMode = idx }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = lbl,
                        color = if (sel) KdpExpressive.InkOnPastel else KdpExpressive.InkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (subMode == 0) {
            ExpressiveSectionHeader(
                title = "60-day payout pipeline",
                subtitle = "Next deposit: ${snapshot.nextPayoutDate}",
                actionLabel = "AI Forecast",
                onAction = {
                    onAskAi(
                        "60-Day Cashflow Forecast",
                        "Use forecast_60d_cashflow and audit_payment_ledger to summarize my next 3 KDP payouts, settled vs pending amounts, and any rejected payment risks."
                    )
                }
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
                WaterfallRow(
                    pos = StackPos.Top,
                    icon = Icons.Rounded.EventAvailable,
                    tint = KdpExpressive.PastelMint,
                    glyphShape = ExpressiveGlyphShape.Scallop,
                    title = "${snapshot.nextPayoutDate} (${snapshot.twoMonthsAgoLabel} sales)",
                    subtitle = "${snapshot.nextPayoutRows.size} marketplace deposits",
                    value = KdpMathEngine.formatInr(snapshot.nextPayoutTotalInr, 2),
                    valueColor = KdpExpressive.AccentMint
                )
                WaterfallRow(
                    pos = StackPos.Middle,
                    icon = Icons.Rounded.Schedule,
                    tint = KdpExpressive.PastelSky,
                    glyphShape = ExpressiveGlyphShape.Clover,
                    title = "${snapshot.lastMonthPayoutDateFormatted} (${snapshot.lastMonthLabel} sales)",
                    subtitle = String.format(Locale.US, "Gross $%.2f", snapshot.lastMonthGrossUsd),
                    value = KdpMathEngine.formatInr(snapshot.lastMonthNetInrAmazonEft, 2),
                    valueColor = KdpExpressive.AccentSky
                )
                WaterfallRow(
                    pos = StackPos.Bottom,
                    icon = Icons.Rounded.TrendingUp,
                    tint = KdpExpressive.PastelLavender,
                    glyphShape = ExpressiveGlyphShape.Flower,
                    title = "${snapshot.currentMonthPayoutDateFormatted} (${snapshot.currentMonthLabel} MTD)",
                    subtitle = String.format(Locale.US, "Gross $%.2f · live", snapshot.mtdGrossUsd),
                    value = KdpMathEngine.formatInr(snapshot.mtdNetInrAmazonEft, 2),
                    valueColor = KdpExpressive.AccentLavender
                )
            }

            ExpressiveSectionHeader(
                title = "Payment ledger (${snapshot.payments.size})",
                subtitle = "${snapshot.allTimePaidCount} paid · ${snapshot.allTimeRejectedCount} rejected",
                actionLabel = "Audit Rejects",
                onAction = {
                    onAskAi(
                        "Rejected Payment Audit",
                        "Call audit_payment_ledger with status_filter='rejected' and explain why those payments failed and what action I should take."
                    )
                }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
                listOf("All", "Pending", "Rejected").forEachIndexed { idx, lbl ->
                    val sel = filterMode == idx
                    Text(
                        text = lbl,
                        color = if (sel) KdpExpressive.InkOnPastel else KdpExpressive.InkSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (sel) KdpExpressive.PastelMint else KdpExpressive.CardSurface)
                            .clickable { filterMode = idx }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            val rows = remember(snapshot.payments, filterMode) {
                when (filterMode) {
                    1 -> snapshot.payments.filter { it.isPendingBankConfirmation || it.status.contains("Pending", true) }
                    2 -> snapshot.payments.filter { it.status.contains("Reject", true) || it.status.contains("Fail", true) }
                    else -> snapshot.payments
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
                rows.take(35).forEachIndexed { idx, p ->
                    val pos = when {
                        rows.size == 1 -> StackPos.Single
                        idx == 0 -> StackPos.Top
                        idx == minOf(rows.lastIndex, 34) -> StackPos.Bottom
                        else -> StackPos.Middle
                    }
                    val isRej = p.status.contains("Reject", true) || p.status.contains("Fail", true)
                    val isPend = p.isPendingBankConfirmation || p.status.contains("Pending", true)
                    val badgeTint = when {
                        isRej -> KdpExpressive.PastelRose
                        isPend -> KdpExpressive.PastelButter
                        else -> KdpExpressive.PastelMint
                    }
                    val badgeShape = when {
                        isRej -> ExpressiveGlyphShape.TiltedOval
                        isPend -> ExpressiveGlyphShape.Arch
                        else -> ExpressiveGlyphShape.Scallop
                    }
                    val valTxt = p.paidAmount?.let { KdpMathEngine.formatInr(it, 2) }
                        ?: KdpMathEngine.formatCurrency(p.netEarning, p.nativeCurrency)

                    ExpressiveCard(
                        position = pos,
                        padding = PaddingValues(horizontal = 15.dp, vertical = 13.dp),
                        onClick = {
                            onAskAi(
                                "Payment Row Audit",
                                "Inspect payment ${p.paymentNumber} on ${p.paymentDate} from ${p.marketplaceName} (Status: ${p.status}, Net: ${p.netEarning} ${p.nativeCurrency}, FX: ${p.fxRate}, Paid: ${p.paidAmount} INR). Explain the tax, FX spread, and status."
                            )
                        }
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PastelIconBadge(
                                icon = if (isRej) Icons.Rounded.ErrorOutline else if (isPend) Icons.Rounded.HourglassBottom else Icons.Rounded.CheckCircleOutline,
                                tintBg = badgeTint,
                                size = 38.dp,
                                iconSize = 18.dp,
                                glyphShape = badgeShape
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${p.marketplaceName} · ${p.paymentDate}",
                                    color = KdpExpressive.InkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = KdpExpressive.TabularStyle
                                )
                                Text(
                                    text = "${p.status} · ${p.salesPeriod}${p.fxRate?.let { " · FX ${String.format(Locale.US, "%.2f", it)}" } ?: ""}",
                                    color = KdpExpressive.InkMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = valTxt,
                                color = if (isRej) KdpExpressive.AccentRose else if (isPend) KdpExpressive.AccentAmber else KdpExpressive.AccentMint,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                style = KdpExpressive.TabularStyle
                            )
                        }
                    }
                }
            }
        } else {
            ExpressiveSectionHeader(
                title = "Top earning titles",
                subtitle = "Tap any book for instant AI title & pricing audit",
                actionLabel = "Full Catalog AI",
                onAction = {
                    onAskAi(
                        "Catalog Growth Audit",
                        "Use inspect_catalog_titles to rank my books and recommend the highest-ROI pricing, A+ content, and marketplace expansion strategy."
                    )
                }
            )
            val shapesCycle = listOf(
                ExpressiveGlyphShape.Clover,
                ExpressiveGlyphShape.Arch,
                ExpressiveGlyphShape.Scallop,
                ExpressiveGlyphShape.TiltedOval,
                ExpressiveGlyphShape.Flower
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
                snapshot.topTitles.forEachIndexed { idx, t ->
                    val pos = when {
                        snapshot.topTitles.size == 1 -> StackPos.Single
                        idx == 0 -> StackPos.Top
                        idx == snapshot.topTitles.lastIndex -> StackPos.Bottom
                        else -> StackPos.Middle
                    }
                    val estInr = t.royaltiesUsd * snapshot.usdEstAmazonEft
                    ExpressiveCard(
                        position = pos,
                        padding = PaddingValues(horizontal = 15.dp, vertical = 14.dp),
                        onClick = {
                            onAskAi(
                                "AI Title Audit",
                                "Audit my KDP title '${t.title}' (ASIN: ${t.asin}, Orders: ${t.orders}, KENP: ${t.pagesRead}, Royalties: $${String.format(Locale.US, "%.2f", t.royaltiesUsd)}). Give concrete pricing, keyword, and international marketplace recommendations."
                            )
                        }
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PastelIconBadge(
                                icon = Icons.Rounded.MenuBook,
                                tintBg = if (idx == 0) KdpExpressive.PastelPeach else if (idx % 2 == 1) KdpExpressive.PastelSky else KdpExpressive.PastelSlate,
                                size = 40.dp,
                                iconSize = 18.dp,
                                glyphShape = shapesCycle[idx % shapesCycle.size]
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = t.title,
                                    color = KdpExpressive.InkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${t.asin} · ${t.orders} orders · ${t.pagesRead} KENP",
                                    color = KdpExpressive.InkMuted,
                                    fontSize = 11.sp,
                                    style = KdpExpressive.TabularStyle
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = String.format(Locale.US, "$%.2f", t.royaltiesUsd),
                                    color = KdpExpressive.AccentMint,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    style = KdpExpressive.TabularStyle
                                )
                                Text(
                                    text = KdpMathEngine.formatInr(estInr, 0),
                                    color = KdpExpressive.InkSecondary,
                                    fontSize = 11.sp,
                                    style = KdpExpressive.TabularStyle
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun FxAndSyncExpressiveTab(
    snapshot: KdpComputedSnapshot,
    syncIntervalMin: Int,
    onSelectInterval: (Int) -> Unit,
    onSyncNow: () -> Unit,
    onRefreshFx: () -> Unit,
    onOpenSignIn: () -> Unit,
    onAskAi: (String, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var aiConfig by remember { mutableStateOf(KdpAgentEngine.loadConfig(context)) }
    var targetMonthlyInr by remember { mutableFloatStateOf(10000f) }

    var manualKeyInput by remember { mutableStateOf("") }
    var omniUrlInput by remember { mutableStateOf(KdpAgentEngine.getSavedOmniUrl(context)) }
    var omniTokenInput by remember { mutableStateOf("") }
    var aiHealthMsg by remember { mutableStateOf<String?>(null) }
    var aiHealthOk by remember { mutableStateOf(false) }
    var testingAi by remember { mutableStateOf(false) }

    fun pinWidget(providerClass: Class<*>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = AppWidgetManager.getInstance(context)
            if (mgr.isRequestPinAppWidgetSupported) {
                val extras = Bundle().apply {
                    putParcelable(
                        AppWidgetManager.EXTRA_APPWIDGET_PREVIEW,
                        KdpWidgetUpdater.buildPreviewRemoteViews(context, providerClass)
                    )
                }
                mgr.requestPinAppWidget(ComponentName(context, providerClass), extras, null)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        // 1. Live Multi-Currency FX Matrix
        ExpressiveSectionHeader(
            title = "Live FX vs Amazon EFT",
            subtitle = "Observed spread: -${String.format(Locale.US, "%.2f", snapshot.observedAmazonSpreadPct)}%",
            actionLabel = "Refresh FX",
            onAction = onRefreshFx
        )

        val fxShapes = listOf(
            ExpressiveGlyphShape.Clover,
            ExpressiveGlyphShape.Scallop,
            ExpressiveGlyphShape.Arch,
            ExpressiveGlyphShape.TiltedOval,
            ExpressiveGlyphShape.Flower
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
            val quotes = snapshot.fxQuotes.filter { it.currency != "INR" }
            quotes.forEachIndexed { idx, q ->
                val pos = when {
                    quotes.size == 1 -> StackPos.Single
                    idx == 0 -> StackPos.Top
                    idx == quotes.lastIndex -> StackPos.Bottom
                    else -> StackPos.Middle
                }
                ExpressiveCard(position = pos, padding = PaddingValues(horizontal = 16.dp, vertical = 13.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        PastelIconBadge(
                            icon = Icons.Rounded.CurrencyExchange,
                            tintBg = if (q.currency == "USD") KdpExpressive.PastelMint else KdpExpressive.PastelSky,
                            size = 38.dp,
                            iconSize = 18.dp,
                            glyphShape = fxShapes[idx % fxShapes.size]
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${q.currency} -> INR",
                                color = KdpExpressive.InkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = String.format(Locale.US, "Mid-market \u20B9%.2f · -%.1f%% spread", q.midMarketInr, q.spreadPct),
                                color = KdpExpressive.InkMuted,
                                fontSize = 11.sp,
                                style = KdpExpressive.TabularStyle
                            )
                        }
                        Text(
                            text = String.format(Locale.US, "\u20B9%.2f", q.estimatedAmazonEftInr),
                            color = KdpExpressive.AccentMint,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            style = KdpExpressive.TabularStyle
                        )
                    }
                }
            }
        }

        // 2. Interactive Income Target Simulator
        ExpressiveSectionHeader(
            title = "Interactive income simulator",
            subtitle = "Slide to calculate required daily USD royalties",
            actionLabel = "AI Plan",
            onAction = {
                onAskAi(
                    "Target Income Plan",
                    "Run simulate_royalty_scenario with target_monthly_inr=${targetMonthlyInr.toInt()} and give me an exact book-by-book action plan to hit \u20B9${targetMonthlyInr.toInt()}/month."
                )
            }
        )

        val fx = if (snapshot.usdEstAmazonEft > 1.0) snapshot.usdEstAmazonEft else 89.33
        val effTax = if (snapshot.mtdGrossUsd > 0.01) (snapshot.mtdTaxWithheldUsd / snapshot.mtdGrossUsd).coerceIn(0.0, 0.25) else 0.10
        val reqDailyUsd = (targetMonthlyInr.toDouble() / fx) / (1.0 - effTax) / 30.0

        ExpressiveCard(position = StackPos.Single, padding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text("Monthly INR Goal", color = KdpExpressive.InkMuted, fontSize = 11.sp)
                    ExpressiveMoneyText(
                        formatted = KdpMathEngine.formatInr(targetMonthlyInr.toDouble(), 0),
                        mainSize = 26.sp
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Required Daily Gross", color = KdpExpressive.InkMuted, fontSize = 11.sp)
                    Text(
                        text = String.format(Locale.US, "$%.2f / day", reqDailyUsd),
                        color = KdpExpressive.AccentSky,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        style = KdpExpressive.TabularStyle
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Slider(
                value = targetMonthlyInr,
                onValueChange = { targetMonthlyInr = it },
                valueRange = 2000f..50000f,
                steps = 23,
                colors = SliderDefaults.colors(
                    thumbColor = KdpExpressive.PastelLavender,
                    activeTrackColor = KdpExpressive.PastelLavender,
                    inactiveTrackColor = KdpExpressive.CardSurfaceElevated
                )
            )
        }

        // 3. Home-Screen Expressive Widgets
        ExpressiveSectionHeader(title = "Home-screen widgets", subtitle = "Pin obsidian M3 Expressive widgets")
        Column(verticalArrangement = Arrangement.spacedBy(2.5.dp)) {
            WidgetPinRow(StackPos.Top, "KDP Pulse Compact (4x2)", "Net INR, EFT rate & payout countdown", KdpExpressive.PastelSky, ExpressiveGlyphShape.Clover) {
                pinWidget(KdpCompactWidgetProvider::class.java)
            }
            WidgetPinRow(StackPos.Middle, "KDP Pulse Pro (4x4)", "Full waterfall, top title & multi-currency FX", KdpExpressive.PastelMint, ExpressiveGlyphShape.Scallop) {
                pinWidget(KdpProWidgetProvider::class.java)
            }
            WidgetPinRow(StackPos.Bottom, "KDP Live FX Ticker (4x1)", "Slim MTD + Payout + live EFT bar", KdpExpressive.PastelPeach, ExpressiveGlyphShape.Arch) {
                pinWidget(KdpTickerWidgetProvider::class.java)
            }
        }

        // 4. Sync Cadence & Live Agentic AI Routing
        ExpressiveSectionHeader(title = "Sync & AI engine", subtitle = "Auto-sync interval, OmniRoute & Gemini")
        ExpressiveCard(position = StackPos.Single, padding = PaddingValues(18.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15 to "15m", 30 to "30m", 60 to "1h", 240 to "4h").forEach { (mins, lbl) ->
                    val sel = syncIntervalMin == mins
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (sel) KdpExpressive.PastelSky else KdpExpressive.CardSurfaceElevated)
                            .clickable { onSelectInterval(mins) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = lbl,
                            color = if (sel) KdpExpressive.InkOnPastel else KdpExpressive.InkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onSyncNow,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = KdpExpressive.PastelMint, contentColor = KdpExpressive.InkOnPastel)
                ) {
                    Text("Sync Live Now", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onOpenSignIn,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("KDP Session", fontSize = 12.sp, color = KdpExpressive.InkPrimary)
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = KdpExpressive.BorderHairline)
            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Agentic AI Routing",
                        color = KdpExpressive.InkPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "OmniRoute (auto/best-fast) · ${if (aiConfig.hasDirectKeys) "${aiConfig.geminiApiKeys.size} Gemini key(s)" else "Optional Direct key"}",
                        color = KdpExpressive.InkMuted,
                        fontSize = 11.sp
                    )
                }
                Text(
                    text = if (testingAi) "Testing..." else "Test AI",
                    color = KdpExpressive.InkOnPastel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(KdpExpressive.PastelLavender)
                        .clickable(enabled = !testingAi) {
                            testingAi = true
                            scope.launch {
                                val res = KdpAgentEngine.testConnection(context)
                                aiHealthOk = res.ok
                                aiHealthMsg = res.summary
                                testingAi = false
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }

            if (aiHealthMsg != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = aiHealthMsg!!,
                    color = if (aiHealthOk) KdpExpressive.AccentMint else KdpExpressive.AccentPeach,
                    fontSize = 11.sp,
                    fontFamily = KdpExpressive.MonoFamily
                )
            }

            var showOmniToken by remember { mutableStateOf(false) }
            var showGeminiKey by remember { mutableStateOf(false) }

            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = omniUrlInput,
                onValueChange = { omniUrlInput = it },
                label = { Text("OmniRoute Base URL", fontSize = 11.sp) },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentType = ContentType.Username },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = omniTokenInput,
                    onValueChange = { omniTokenInput = it },
                    placeholder = { Text("OmniRoute Bearer Token (optional)", fontSize = 12.sp) },
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentType = ContentType.Password },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (showOmniToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showOmniToken = !showOmniToken }) {
                            Icon(
                                imageVector = if (showOmniToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showOmniToken) "Hide token" else "Show token",
                                tint = KdpExpressive.InkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        KdpAgentEngine.saveOmniRouteConfig(context, omniUrlInput, omniTokenInput)
                        omniTokenInput = ""
                        aiConfig = KdpAgentEngine.loadConfig(context)
                        aiHealthOk = true
                        aiHealthMsg = "OmniRoute config saved on device."
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = KdpExpressive.PastelSky, contentColor = KdpExpressive.InkOnPastel)
                ) {
                    Text("Save", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = manualKeyInput,
                    onValueChange = { manualKeyInput = it },
                    placeholder = { Text("Direct Gemini API Key (optional)", fontSize = 12.sp) },
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentType = ContentType.Password },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (showGeminiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showGeminiKey = !showGeminiKey }) {
                            Icon(
                                imageVector = if (showGeminiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showGeminiKey) "Hide key" else "Show key",
                                tint = KdpExpressive.InkMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (manualKeyInput.isNotBlank()) {
                            KdpAgentEngine.saveUserApiKey(context, manualKeyInput)
                            manualKeyInput = ""
                            aiConfig = KdpAgentEngine.loadConfig(context)
                            aiHealthOk = true
                            aiHealthMsg = "Direct Gemini API key saved on device."
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = KdpExpressive.PastelLavender, contentColor = KdpExpressive.InkOnPastel)
                ) {
                    Text("Save", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun WidgetPinRow(
    pos: StackPos,
    title: String,
    subtitle: String,
    tint: Color,
    glyphShape: ExpressiveGlyphShape,
    onPin: () -> Unit
) {
    ExpressiveCard(position = pos, padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp), onClick = onPin) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PastelIconBadge(icon = Icons.Rounded.Widgets, tintBg = tint, size = 40.dp, iconSize = 18.dp, glyphShape = glyphShape)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = KdpExpressive.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = KdpExpressive.InkMuted, fontSize = 11.sp)
            }
            Text(
                text = "Pin",
                color = KdpExpressive.InkOnPastel,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(tint)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SilentKdpSessionRefresher(
    onSynced: (KdpComputedSnapshot) -> Unit,
    onRequiresInteractiveLogin: () -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var finished by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val timeoutRunnable = Runnable {
            if (!finished) {
                finished = true
                onRequiresInteractiveLogin()
            }
        }
        mainHandler.postDelayed(timeoutRunnable, 18_000L)
        onDispose { mainHandler.removeCallbacksAndMessages(null) }
    }

    AndroidView(
        modifier = Modifier.size(1.dp).alpha(0f),
        factory = { ctx ->
            WebView(ctx).apply {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                KdpCookieBridge.restoreCookiesFromPrefsIfNeeded(ctx)
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = settings.userAgentString.replace("; wv", "")

                var pullTriggered = false
                var signinCheckRunnable: Runnable? = null

                addJavascriptInterface(object {
                    @JavascriptInterface
                    fun onData(rawBundle: String) {
                        if (finished) return
                        finished = true
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                CookieManager.getInstance().flush()
                                KdpCookieBridge.backupCookiesToPrefs(ctx)
                                val bundle = JSONObject(rawBundle)
                                val existing = KdpRepository.readRawJson(ctx)
                                    ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                                KdpLiveFetcher.mergeBundleIntoPayload(
                                    existing = existing,
                                    bundle = bundle,
                                    syncSource = "Auto KDP Session Refresh"
                                )
                                existing.put("session_expired", false)
                                existing.put("last_sync_error", "")
                                KdpRepository.saveRawJson(ctx, existing.toString(2))
                                val updated = KdpRepository.refreshLiveFxOnly(ctx).getOrElse {
                                    KdpRepository.loadSnapshot(ctx)
                                }
                                mainHandler.post { onSynced(updated) }
                            } catch (_: Exception) {
                                mainHandler.post { onRequiresInteractiveLogin() }
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onError(msg: String) {
                        if (finished) return
                        finished = true
                        mainHandler.post { onRequiresInteractiveLogin() }
                    }
                }, "KdpNativeBridge")

                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (finished || url == null) return
                        signinCheckRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (url.startsWith("https://kdpreports.amazon.com") &&
                            !url.contains("signin", ignoreCase = true) &&
                            !url.contains("/ap/", ignoreCase = true)
                        ) {
                            CookieManager.getInstance().flush()
                            if (!pullTriggered) {
                                pullTriggered = true
                                mainHandler.postDelayed({
                                    if (!finished) {
                                        val js = KdpLoginSyncActivity.buildKdpWebViewPullScript(
                                            LocalDate.now().toString()
                                        )
                                        view?.evaluateJavascript(js, null)
                                    }
                                }, 900L)
                            }
                        } else if (url.contains("/ap/signin", ignoreCase = true) ||
                            url.contains("/ap/mfa", ignoreCase = true) ||
                            url.contains("/ap/cvf", ignoreCase = true)
                        ) {
                            val r = Runnable {
                                if (!finished && !pullTriggered) {
                                    finished = true
                                    onRequiresInteractiveLogin()
                                }
                            }
                            signinCheckRunnable = r
                            mainHandler.postDelayed(r, 6500L)
                        }
                    }
                }
                loadUrl("https://kdpreports.amazon.com/payments")
            }
        }
    )
}
