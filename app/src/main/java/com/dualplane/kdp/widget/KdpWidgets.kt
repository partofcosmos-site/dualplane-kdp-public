package com.dualplane.kdp.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.dualplane.kdp.KdpLoginSyncActivity
import com.dualplane.kdp.MainActivity
import com.dualplane.kdp.R
import com.dualplane.kdp.data.KdpMathEngine
import com.dualplane.kdp.data.KdpRepository
import com.dualplane.kdp.sync.KdpCookieBridge
import com.dualplane.kdp.sync.KdpSyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object KdpWidgetUpdater {
    const val ACTION_SYNC_DATA = "com.dualplane.kdp.ACTION_SYNC_DATA"
    const val ACTION_SYNC_LIVE = "com.dualplane.kdp.ACTION_SYNC_LIVE"
    const val ACTION_REFRESH_FX = "com.dualplane.kdp.ACTION_REFRESH_FX"
    const val ACTION_IMPORT_COOKIES = "com.dualplane.kdp.ACTION_IMPORT_COOKIES"

    fun updateAllWidgets(context: Context) {
        val mgr = AppWidgetManager.getInstance(context)
        val snap = KdpRepository.loadSnapshot(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            100,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openLoginIntent = PendingIntent.getActivity(
            context,
            102,
            Intent(context, KdpLoginSyncActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val syncLiveIntent = PendingIntent.getBroadcast(
            context,
            101,
            Intent(context, KdpSyncReceiver::class.java).apply { action = ACTION_SYNC_LIVE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val needsSignIn = !snap.hasLiveData
        val heroInr = if (snap.hasLiveData && snap.hasFxRates) KdpMathEngine.formatInr(snap.mtdNetInrAmazonEft, 0) else "--"
        val payoutInr = if (snap.hasLiveData && snap.nextPayoutRows.isNotEmpty()) KdpMathEngine.formatInr(snap.nextPayoutTotalInr, 0) else "--"
        val allTimeInr = if (snap.hasLiveData) KdpMathEngine.formatInr(snap.allTimeSettledInr, 0) else "--"
        val eftRateStr = if (snap.hasFxRates) String.format(Locale.US, "\u20B9%.2f / $", snap.usdEstAmazonEft) else "--"
        val mktRateStr = if (snap.hasFxRates) String.format(Locale.US, "\u20B9%.2f", snap.usdMidMarket) else "--"
        val shortDate = formatShortDate(snap.nextPayoutDate)
        val countdown = when {
            !snap.hasLiveData -> "Sync"
            snap.daysToNextPayout > 0 -> "${snap.daysToNextPayout}d"
            snap.daysToNextPayout == 0L -> "Today"
            else -> "Settled"
        }
        val syncTime = if (snap.syncedAtEpochMs > 0L) {
            SimpleDateFormat("HH:mm", Locale.US).format(Date(snap.syncedAtEpochMs))
        } else "Not synced"

        // 1. Compact 4x2
        val compactIds = mgr.getAppWidgetIds(ComponentName(context, KdpCompactWidgetProvider::class.java))
        for (id in compactIds) {
            val rv = RemoteViews(context.packageName, R.layout.widget_kdp_compact)
            rv.setOnClickPendingIntent(R.id.widgetRoot, if (needsSignIn) openLoginIntent else openAppIntent)
            rv.setOnClickPendingIntent(R.id.btnRefresh, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setOnClickPendingIntent(R.id.tvSyncBadge, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setTextViewText(R.id.tvHeader, "KDP Pulse \u2022 MTD ($syncTime)")
            rv.setTextViewText(
                R.id.tvSyncBadge,
                if (needsSignIn) "Sign in" else String.format(Locale.US, "EFT -%.1f%%", snap.observedAmazonSpreadPct)
            )
            rv.setTextViewText(R.id.tvHeroInr, heroInr)
            rv.setTextViewText(
                R.id.tvHeroSub,
                if (snap.hasLiveData) String.format(Locale.US, "net ($%.2f gross)", snap.mtdGrossUsd)
                else "Tap to connect KDP"
            )
            rv.setTextViewText(R.id.tvPayoutLabel, "$shortDate \u2022 $countdown")
            rv.setTextViewText(R.id.tvPayoutValue, payoutInr)
            rv.setTextViewText(R.id.tvFxLabel, "EFT Rate (Mkt $mktRateStr)")
            rv.setTextViewText(R.id.tvFxValue, eftRateStr)
            mgr.updateAppWidget(id, rv)
        }

        // 2. Pro 4x4
        val proIds = mgr.getAppWidgetIds(ComponentName(context, KdpProWidgetProvider::class.java))
        val topBook = snap.topTitles.firstOrNull()?.let {
            val clean = it.title.substringBefore(":")
            "$clean (${KdpMathEngine.formatCurrency(it.royaltiesUsd, "USD")})"
        } ?: if (snap.hasLiveData) "No orders yet this month" else "Connect KDP to load titles"

        val eurQuote = snap.fxQuotes.firstOrNull { it.currency == "EUR" }?.estimatedAmazonEftInr
        val gbpQuote = snap.fxQuotes.firstOrNull { it.currency == "GBP" }?.estimatedAmazonEftInr
        val usdStrip = if (snap.hasFxRates) String.format(Locale.US, "\u20B9%.2f", snap.usdEstAmazonEft) else "--"
        val eurStrip = eurQuote?.let { String.format(Locale.US, "\u20B9%.2f", it) } ?: "--"
        val gbpStrip = gbpQuote?.let { String.format(Locale.US, "\u20B9%.2f", it) } ?: "--"

        val pendingSub = when {
            !snap.hasLiveData -> "Waiting for sync"
            snap.nextPayoutPendingEstInr > 0.5 ->
                "${KdpMathEngine.formatInr(snap.nextPayoutSettledInr, 0)} + ${KdpMathEngine.formatInr(snap.nextPayoutPendingEstInr, 0)} pend"
            else -> "${snap.nextPayoutRows.size} EFT deposits"
        }

        for (id in proIds) {
            val rv = RemoteViews(context.packageName, R.layout.widget_kdp_pro)
            rv.setOnClickPendingIntent(R.id.widgetRoot, if (needsSignIn) openLoginIntent else openAppIntent)
            rv.setOnClickPendingIntent(R.id.btnRefresh, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setTextViewText(R.id.tvProUpdated, if (needsSignIn) "Sign in" else syncTime)
            rv.setTextViewText(R.id.tvProHeroInr, heroInr)
            rv.setTextViewText(
                R.id.tvProHeroMeta,
                if (snap.hasLiveData) String.format(Locale.US, "$%.2f gross \u2022 %d orders", snap.mtdGrossUsd, snap.mtdOrders)
                else "Tap to connect KDP"
            )
            rv.setTextViewText(
                R.id.tvProWaterfall,
                if (snap.hasLiveData && snap.hasFxRates) {
                    String.format(
                        Locale.US,
                        "Tax -$%.2f \u2022 Mkt \u20B9%.2f \u2022 EFT \u20B9%.2f (-%.1f%%)",
                        snap.mtdTaxWithheldUsd,
                        snap.usdMidMarket,
                        snap.usdEstAmazonEft,
                        snap.observedAmazonSpreadPct
                    )
                } else {
                    "Live tax and EFT FX breakdown"
                }
            )
            rv.setTextViewText(R.id.tvProNextLabel, "$shortDate ($countdown)")
            rv.setTextViewText(R.id.tvProNextVal, payoutInr)
            rv.setTextViewText(R.id.tvProNextSub, pendingSub)
            rv.setTextViewText(R.id.tvProAllTime, allTimeInr)
            rv.setTextViewText(
                R.id.tvProAllTimeSub,
                if (snap.hasLiveData) "${snap.allTimePaidCount} paid \u2022 ${snap.catalogSize} books"
                else "No payments loaded"
            )
            rv.setTextViewText(R.id.tvProTopBook, topBook)
            rv.setTextViewText(R.id.tvProFxStrip, "USD $usdStrip  \u2022  EUR $eurStrip  \u2022  GBP $gbpStrip")
            mgr.updateAppWidget(id, rv)
        }

        // 3. Ticker 4x1
        val tickerIds = mgr.getAppWidgetIds(ComponentName(context, KdpTickerWidgetProvider::class.java))
        for (id in tickerIds) {
            val rv = RemoteViews(context.packageName, R.layout.widget_kdp_ticker)
            rv.setOnClickPendingIntent(R.id.widgetRoot, if (needsSignIn) openLoginIntent else openAppIntent)
            rv.setOnClickPendingIntent(R.id.btnRefresh, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setTextViewText(R.id.tvTickerMtd, "MTD $heroInr")
            rv.setTextViewText(R.id.tvTickerPayout, if (needsSignIn) "Sign in" else "$shortDate $payoutInr")
            rv.setTextViewText(
                R.id.tvTickerFx,
                if (snap.hasFxRates) String.format(Locale.US, "EFT \u20B9%.2f/$", snap.usdEstAmazonEft) else "EFT --"
            )
            mgr.updateAppWidget(id, rv)
        }
    }

    private fun formatShortDate(iso: String): String {
        if (iso.length < 10) return "Next 29th"
        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val m = iso.substring(5, 7).toIntOrNull()?.coerceIn(1, 12) ?: return iso
        val d = iso.substring(8, 10).toIntOrNull() ?: return iso
        return "${months[m - 1]} $d"
    }
}

class KdpSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            KdpWidgetUpdater.ACTION_SYNC_DATA -> {
                KdpSyncScheduler.ensureScheduled(context)
                KdpWidgetUpdater.updateAllWidgets(context)
            }
            KdpWidgetUpdater.ACTION_IMPORT_COOKIES -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        KdpCookieBridge.importStagedCookies(context)
                        KdpSyncScheduler.ensureScheduled(context)
                        KdpRepository.syncLiveKdpAndFx(context)
                        KdpWidgetUpdater.updateAllWidgets(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
            KdpWidgetUpdater.ACTION_SYNC_LIVE -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        KdpRepository.syncLiveKdpAndFx(context)
                        KdpWidgetUpdater.updateAllWidgets(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
            KdpWidgetUpdater.ACTION_REFRESH_FX -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        KdpRepository.refreshLiveFxOnly(context)
                        KdpWidgetUpdater.updateAllWidgets(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}

class KdpBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            KdpSyncScheduler.ensureScheduled(context)
            KdpWidgetUpdater.updateAllWidgets(context)
        }
    }
}

class KdpCompactWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
}

class KdpProWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
}

class KdpTickerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
}
