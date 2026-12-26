package com.dualplane.kdp.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.widget.RemoteViews
import com.dualplane.kdp.KdpLoginSyncActivity
import com.dualplane.kdp.MainActivity
import com.dualplane.kdp.R
import com.dualplane.kdp.data.KdpComputedSnapshot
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
import kotlin.math.max

object KdpWidgetUpdater {
    const val ACTION_SYNC_DATA = "com.dualplane.kdp.ACTION_SYNC_DATA"
    const val ACTION_SYNC_LIVE = "com.dualplane.kdp.ACTION_SYNC_LIVE"
    const val ACTION_REFRESH_FX = "com.dualplane.kdp.ACTION_REFRESH_FX"
    const val ACTION_IMPORT_COOKIES = "com.dualplane.kdp.ACTION_IMPORT_COOKIES"

    private const val COLOR_INK_SECONDARY = 0xFFA2A5B0.toInt()
    private const val COLOR_ACCENT_SKY = 0xFF9BB6FF.toInt()
    private const val COLOR_ACCENT_MINT = 0xFF7BE3B5.toInt()
    private const val COLOR_ACCENT_ROSE = 0xFFF29AA8.toInt()
    private const val COLOR_ACCENT_PEACH = 0xFFF5BA82.toInt()
    private const val COLOR_TRACK_BG = 0xFF0F1218.toInt()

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
        val heroInrRaw = if (snap.hasLiveData && snap.hasFxRates) KdpMathEngine.formatInr(snap.mtdNetInrAmazonEft, 0) else "--"
        val payoutInrRaw = if (snap.hasLiveData && snap.nextPayoutRows.isNotEmpty()) KdpMathEngine.formatInr(snap.nextPayoutTotalInr, 0) else "--"
        val allTimeInrRaw = if (snap.hasLiveData) KdpMathEngine.formatInr(snap.allTimeSettledInr, 0) else "--"
        val heroInrSpan = formatExpressiveMoneySpan(heroInrRaw)
        val payoutInrSpan = formatExpressiveMoneySpan(payoutInrRaw)
        val allTimeInrSpan = formatExpressiveMoneySpan(allTimeInrRaw)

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

        val sparkPoints = extractSparklineSeries(snap)
        val compactSparkBitmap = renderSparklineBitmap(sparkPoints, 246, 102)
        val proSparkBitmap = renderSparklineBitmap(sparkPoints, 276, 108)
        val waterfallBitmap = renderWaterfallBarBitmap(snap, 660, 18)

        // 1. Compact 4x2
        val compactIds = mgr.getAppWidgetIds(ComponentName(context, KdpCompactWidgetProvider::class.java))
        for (id in compactIds) {
            val rv = RemoteViews(context.packageName, R.layout.widget_kdp_compact)
            rv.setOnClickPendingIntent(R.id.widgetRoot, if (needsSignIn) openLoginIntent else openAppIntent)
            rv.setOnClickPendingIntent(R.id.btnRefresh, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setOnClickPendingIntent(R.id.tvSyncBadge, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setTextViewText(R.id.tvHeader, "KDP Pulse")
            rv.setTextViewText(
                R.id.tvSyncBadge,
                if (needsSignIn) "Tap to sign in"
                else String.format(Locale.US, "%s \u00B7 EFT -%.1f%%", syncTime, snap.observedAmazonSpreadPct)
            )
            rv.setTextViewText(R.id.tvHeroInr, heroInrSpan)
            rv.setTextViewText(
                R.id.tvHeroSub,
                if (snap.hasLiveData) String.format(Locale.US, "MTD net \u00B7 $%.2f gross \u00B7 %d orders", snap.mtdGrossUsd, snap.mtdOrders)
                else "Tap to connect Amazon KDP"
            )
            rv.setImageViewBitmap(R.id.ivCompactSparkline, compactSparkBitmap)
            rv.setTextViewText(R.id.tvPayoutLabel, "$shortDate \u00B7 $countdown")
            rv.setTextViewText(R.id.tvPayoutValue, payoutInrSpan)
            rv.setTextViewText(R.id.tvFxLabel, "EFT Rate (Mkt $mktRateStr)")
            rv.setTextViewText(R.id.tvFxValue, eftRateStr)
            mgr.updateAppWidget(id, rv)
        }

        // 2. Pro 4x4
        val proIds = mgr.getAppWidgetIds(ComponentName(context, KdpProWidgetProvider::class.java))
        val topBook = snap.topTitles.firstOrNull()?.let {
            val clean = it.title.substringBefore(":")
            "$clean \u00B7 ${KdpMathEngine.formatCurrency(it.royaltiesUsd, "USD")}"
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
            rv.setTextViewText(
                R.id.tvProUpdated,
                if (needsSignIn) "Tap to sign in" else "$syncTime \u00B7 ${snap.catalogSize} books"
            )
            rv.setTextViewText(R.id.tvProHeroInr, heroInrSpan)
            rv.setTextViewText(
                R.id.tvProHeroMeta,
                if (snap.hasLiveData) String.format(Locale.US, "$%.2f \u00B7 %d orders", snap.mtdGrossUsd, snap.mtdOrders)
                else "Connect KDP"
            )
            rv.setImageViewBitmap(R.id.ivProSparkline, proSparkBitmap)
            rv.setImageViewBitmap(R.id.ivProWaterfallBar, waterfallBitmap)
            rv.setTextViewText(
                R.id.tvProWaterfall,
                if (snap.hasLiveData && snap.hasFxRates) {
                    String.format(
                        Locale.US,
                        "Tax -$%.2f \u00B7 Mkt \u20B9%.2f \u00B7 EFT \u20B9%.2f (-%.1f%%)",
                        snap.mtdTaxWithheldUsd,
                        snap.usdMidMarket,
                        snap.usdEstAmazonEft,
                        snap.observedAmazonSpreadPct
                    )
                } else {
                    "Live tax and EFT FX breakdown"
                }
            )
            rv.setTextViewText(R.id.tvProNextLabel, "$shortDate \u00B7 $countdown")
            rv.setTextViewText(R.id.tvProNextVal, payoutInrSpan)
            rv.setTextViewText(R.id.tvProNextSub, pendingSub)
            rv.setTextViewText(R.id.tvProAllTime, allTimeInrSpan)
            rv.setTextViewText(
                R.id.tvProAllTimeSub,
                if (snap.hasLiveData) "${snap.allTimePaidCount} paid \u00B7 ${snap.catalogSize} books"
                else "No payments loaded"
            )
            rv.setTextViewText(R.id.tvProTopBook, topBook)
            rv.setTextViewText(R.id.tvProFxStrip, "USD $usdStrip  \u00B7  EUR $eurStrip  \u00B7  GBP $gbpStrip")
            mgr.updateAppWidget(id, rv)
        }

        // 3. Ticker 4x1
        val tickerIds = mgr.getAppWidgetIds(ComponentName(context, KdpTickerWidgetProvider::class.java))
        for (id in tickerIds) {
            val rv = RemoteViews(context.packageName, R.layout.widget_kdp_ticker)
            rv.setOnClickPendingIntent(R.id.widgetRoot, if (needsSignIn) openLoginIntent else openAppIntent)
            rv.setOnClickPendingIntent(R.id.btnRefresh, if (needsSignIn) openLoginIntent else syncLiveIntent)
            rv.setTextViewText(R.id.tvTickerMtd, "MTD $heroInrRaw")
            rv.setTextViewText(R.id.tvTickerPayout, if (needsSignIn) "Sign in" else "$shortDate $payoutInrRaw")
            rv.setTextViewText(
                R.id.tvTickerFx,
                if (snap.hasFxRates) String.format(Locale.US, "\u20B9%.2f/$", snap.usdEstAmazonEft) else "EFT --"
            )
            mgr.updateAppWidget(id, rv)
        }
    }

    fun buildPreviewRemoteViews(context: Context, providerClass: Class<*>): RemoteViews {
        val snap = KdpRepository.loadSnapshot(context)
        val hasLive = snap.hasLiveData
        val heroInr = if (hasLive && snap.hasFxRates) KdpMathEngine.formatInr(snap.mtdNetInrAmazonEft, 0) else "\u20B91,517"
        val payoutInr = if (hasLive && snap.nextPayoutRows.isNotEmpty()) KdpMathEngine.formatInr(snap.nextPayoutTotalInr, 0) else "\u20B91,114"
        val allTimeInr = if (hasLive) KdpMathEngine.formatInr(snap.allTimeSettledInr, 0) else "\u20B98,822"
        val eftRate = if (snap.hasFxRates) String.format(Locale.US, "\u20B9%.2f / $", snap.usdEstAmazonEft) else "\u20B989.72 / $"
        val mktRate = if (snap.hasFxRates) String.format(Locale.US, "\u20B9%.2f", snap.usdMidMarket) else "\u20B992.91"
        val shortDate = if (hasLive) formatShortDate(snap.nextPayoutDate) else "Dec 29"
        return when (providerClass) {
            KdpCompactWidgetProvider::class.java -> RemoteViews(context.packageName, R.layout.widget_kdp_compact_preview).apply {
                setTextViewText(R.id.tvHeroInr, formatExpressiveMoneySpan(heroInr))
                setTextViewText(R.id.tvPayoutValue, formatExpressiveMoneySpan(payoutInr))
                setTextViewText(R.id.tvFxValue, eftRate)
                setTextViewText(R.id.tvFxLabel, "EFT Rate (Mkt $mktRate)")
            }
            KdpProWidgetProvider::class.java -> RemoteViews(context.packageName, R.layout.widget_kdp_pro_preview).apply {
                setTextViewText(R.id.tvProHeroInr, formatExpressiveMoneySpan(heroInr))
                setTextViewText(R.id.tvProNextVal, formatExpressiveMoneySpan(payoutInr))
                setTextViewText(R.id.tvProAllTime, formatExpressiveMoneySpan(allTimeInr))
            }
            else -> RemoteViews(context.packageName, R.layout.widget_kdp_ticker_preview).apply {
                setTextViewText(R.id.tvTickerMtd, "MTD $heroInr")
                setTextViewText(R.id.tvTickerPayout, "$shortDate $payoutInr")
                setTextViewText(R.id.tvTickerFx, eftRate.replace(" / $", "/$"))
            }
        }
    }

    /**
     * Split-weight fintech numeral matching ExpressiveMoneyText in KdpExpressiveTheme.kt:
     * muted 0.64x currency symbol + full-weight integer + quiet 0.58x fractional suffix.
     */
    private fun formatExpressiveMoneySpan(formatted: String): CharSequence {
        val trimmed = formatted.trim()
        if (trimmed.isEmpty() || trimmed == "--") return trimmed
        val ssb = SpannableStringBuilder(trimmed)
        val first = trimmed[0]
        if (first == '\u20B9' || first == '$' || first == '\u20AC' || first == '\u00A3') {
            ssb.setSpan(RelativeSizeSpan(0.64f), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(ForegroundColorSpan(COLOR_INK_SECONDARY), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val dot = trimmed.lastIndexOf('.')
        if (dot > 1 && dot < trimmed.length - 1) {
            ssb.setSpan(RelativeSizeSpan(0.58f), dot, trimmed.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(ForegroundColorSpan(COLOR_INK_SECONDARY), dot, trimmed.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return ssb
    }

    private fun extractSparklineSeries(snap: KdpComputedSnapshot): List<Float> {
        // Prefer cumulative 30d royalty curve when live histogram exists
        if (snap.histogram30d.size >= 4) {
            var running = 0.0
            val cum = snap.histogram30d.map { pt ->
                running += max(0.0, pt.royaltiesUsd)
                running.toFloat()
            }
            if ((cum.lastOrNull() ?: 0f) > 0f) return cum
        }
        // Fallback: last 10 settled INR payouts in chronological order
        val paid = snap.payments
            .filter { it.status.equals("Paid", ignoreCase = true) && (it.paidAmount ?: 0.0) > 0.0 }
            .take(10)
            .reversed()
            .map { (it.paidAmount ?: 0.0).toFloat() }
        if (paid.size >= 3) return paid
        return listOf(0.2f, 0.35f, 0.3f, 0.55f, 0.72f, 0.9f)
    }

    private fun renderSparklineBitmap(values: List<Float>, widthPx: Int, heightPx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (values.size < 2) return bmp

        val padX = 10f
        val padTop = 10f
        val padBottom = 10f
        val drawW = widthPx - padX * 2f
        val drawH = heightPx - padTop - padBottom

        val minV = values.minOrNull() ?: 0f
        val maxV = values.maxOrNull() ?: 1f
        val span = max(0.001f, maxV - minV)

        val pts = values.mapIndexed { idx, v ->
            val x = padX + (idx.toFloat() / (values.size - 1).toFloat()) * drawW
            val norm = (v - minV) / span
            val y = padTop + (1f - norm) * drawH
            x to y
        }

        val linePath = Path().apply {
            moveTo(pts[0].first, pts[0].second)
            for (i in 1 until pts.size) {
                val prev = pts[i - 1]
                val curr = pts[i]
                val midX = (prev.first + curr.first) / 2f
                cubicTo(midX, prev.second, midX, curr.second, curr.first, curr.second)
            }
        }

        val fillPath = Path(linePath).apply {
            lineTo(pts.last().first, heightPx.toFloat())
            lineTo(pts.first().first, heightPx.toFloat())
            close()
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f, padTop, 0f, heightPx.toFloat(),
                0x489BB6FF, 0x009BB6FF, Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(fillPath, fillPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = COLOR_ACCENT_SKY
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(linePath, strokePaint)

        val last = pts.last()
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x447BE3B5
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_ACCENT_MINT
        }
        canvas.drawCircle(last.first, last.second, 9.5f, haloPaint)
        canvas.drawCircle(last.first, last.second, 5.2f, dotPaint)
        return bmp
    }

    private fun renderWaterfallBarBitmap(snap: KdpComputedSnapshot, widthPx: Int, heightPx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val r = heightPx / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        // Background track
        paint.color = COLOR_TRACK_BG
        canvas.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), r, r, paint)

        val grossInr = if (snap.hasLiveData && snap.hasFxRates && snap.mtdGrossUsd > 0.0) {
            snap.mtdGrossUsd * snap.usdMidMarket
        } else 0.0
        if (grossInr <= 0.0) {
            paint.color = COLOR_ACCENT_MINT
            canvas.drawRoundRect(RectF(0f, 0f, widthPx * 0.88f, heightPx.toFloat()), r, r, paint)
            return bmp
        }

        val netFrac = (snap.mtdNetInrAmazonEft / grossInr).toFloat().coerceIn(0.05f, 1.0f)
        val fxFrac = (snap.mtdFxSpreadCostInr / grossInr).toFloat().coerceIn(0f, 1f - netFrac)
        val taxFrac = (1f - netFrac - fxFrac).coerceAtLeast(0f)

        val gap = 6f
        val netW = max(heightPx.toFloat(), widthPx * netFrac - gap)
        paint.color = COLOR_ACCENT_MINT
        canvas.drawRoundRect(RectF(0f, 0f, netW, heightPx.toFloat()), r, r, paint)

        var cursor = netW + gap
        if (fxFrac > 0.005f && cursor < widthPx - heightPx) {
            val fxW = max(heightPx.toFloat(), widthPx * fxFrac - gap)
            val right = (cursor + fxW).coerceAtMost(widthPx.toFloat())
            paint.color = COLOR_ACCENT_PEACH
            canvas.drawRoundRect(RectF(cursor, 0f, right, heightPx.toFloat()), r, r, paint)
            cursor = right + gap
        }
        if (taxFrac > 0.005f && cursor < widthPx - 4f) {
            paint.color = COLOR_ACCENT_ROSE
            canvas.drawRoundRect(RectF(cursor, 0f, widthPx.toFloat(), heightPx.toFloat()), r, r, paint)
        }
        return bmp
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
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
}

class KdpProWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
}

class KdpTickerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        KdpWidgetUpdater.updateAllWidgets(context)
    }
}
