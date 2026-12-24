package com.dualplane.kdp.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class MarketplaceMeta(
    val id: String,
    val name: String,
    val currency: String,
    val defaultTaxRate: Double
)

object MarketplaceRegistry {
    private val map = mapOf(
        "1" to MarketplaceMeta("1", "Amazon.com", "USD", 0.15),
        "3" to MarketplaceMeta("3", "Amazon.co.uk", "GBP", 0.00),
        "4" to MarketplaceMeta("4", "Amazon.de", "EUR", 0.00),
        "5" to MarketplaceMeta("5", "Amazon.fr", "EUR", 0.00),
        "6" to MarketplaceMeta("6", "Amazon.co.jp", "JPY", 0.00),
        "7" to MarketplaceMeta("7", "Amazon.ca", "CAD", 0.15),
        "35691" to MarketplaceMeta("35691", "Amazon.it", "EUR", 0.00),
        "44551" to MarketplaceMeta("44551", "Amazon.es", "EUR", 0.00),
        "44571" to MarketplaceMeta("44571", "Amazon.in", "INR", 0.10),
        "111172" to MarketplaceMeta("111172", "Amazon.com.au", "AUD", 0.00),
        "328451" to MarketplaceMeta("328451", "Amazon.nl", "EUR", 0.00),
        "526970" to MarketplaceMeta("526970", "Amazon.com.br", "BRL", 0.00),
        "771770" to MarketplaceMeta("771770", "Amazon.com.mx", "MXN", 0.00),
    )

    fun byId(id: String): MarketplaceMeta =
        map[id] ?: MarketplaceMeta(id, "Amazon #$id", "USD", 0.0)

    fun taxRateByName(name: String): Double = when {
        name.contains(".com", ignoreCase = true) && !name.contains(".com.", ignoreCase = true) -> 0.15
        name.contains(".in", ignoreCase = true) -> 0.10
        name.contains(".ca", ignoreCase = true) -> 0.15
        else -> 0.0
    }
}

data class KdpPayment(
    val paymentNumber: String,
    val marketplaceId: String,
    val marketplaceName: String,
    val nativeCurrency: String,
    val status: String,
    val paymentDate: String,
    val salesPeriod: String,
    val paymentMethod: String,
    val accruedRoyalty: Double,
    val taxWithholding: Double,
    val netEarning: Double,
    val fxRate: Double?,
    val paidAmount: Double?,
    val paidCurrency: String,
    val isPendingBankConfirmation: Boolean
)

data class KdpTopTitle(
    val asin: String,
    val title: String,
    val orders: Int,
    val pagesRead: Int,
    val royaltiesUsd: Double
)

data class KdpHistogramPoint(
    val dateLabel: String,
    val orders: Int,
    val royaltiesUsd: Double
)

data class KdpDistributionSlice(
    val label: String,
    val orders: Int,
    val royaltiesUsd: Double
)

data class FxCurrencyQuote(
    val currency: String,
    val midMarketInr: Double,
    val estimatedAmazonEftInr: Double,
    val lastAmazonPaidInr: Double?,
    val spreadPct: Double
)

data class KdpComputedSnapshot(
    val syncedAtUtc: String,
    val syncedAtEpochMs: Long,
    val syncSource: String,
    val sessionExpired: Boolean,
    val lastSyncError: String,
    val vendorCode: String,
    val catalogSize: Int,
    val fxSource: String,
    val fxUpdatedUtc: String,
    val hasFxRates: Boolean,
    val observedAmazonSpreadPct: Double,
    val fxQuotes: List<FxCurrencyQuote>,
    val usdMidMarket: Double,
    val usdEstAmazonEft: Double,
    val todayGrossUsd: Double,
    val todayOrders: Int,
    val todayKenp: Int,
    val yesterdayGrossUsd: Double,
    val yesterdayOrders: Int,
    val yesterdayKenp: Int,
    val lastMonthGrossUsd: Double,
    val lastMonthOrders: Int,
    val lastMonthKenp: Int,
    val lastMonthNetInrAmazonEft: Double,
    val hasLastMonthData: Boolean,
    val mtdGrossUsd: Double,
    val mtdTaxWithheldUsd: Double,
    val mtdNetUsd: Double,
    val mtdOrders: Int,
    val mtdKenp: Int,
    val mtdNetInrMidMarket: Double,
    val mtdNetInrAmazonEft: Double,
    val mtdFxSpreadCostInr: Double,
    val dailyVelocityInr: Double,
    val hourlyVelocityInr: Double,
    val projectedMonthInr: Double,
    val currentMonthLabel: String,
    val lastMonthLabel: String,
    val twoMonthsAgoLabel: String,
    val currentMonthPayoutDateFormatted: String,
    val lastMonthPayoutDateFormatted: String,
    val nextPayoutDate: String,
    val daysToNextPayout: Long,
    val nextPayoutSettledInr: Double,
    val nextPayoutPendingEstInr: Double,
    val nextPayoutTotalInr: Double,
    val nextPayoutRows: List<KdpPayment>,
    val allTimeSettledInr: Double,
    val allTimePaidCount: Int,
    val allTimeRejectedCount: Int,
    val allTimePendingCount: Int,
    val topTitles: List<KdpTopTitle>,
    val histogram30d: List<KdpHistogramPoint>,
    val marketplacesMonth: List<KdpDistributionSlice>,
    val formatsMonth: List<KdpDistributionSlice>,
    val payments: List<KdpPayment>,
    val hasLiveData: Boolean
)

object KdpMathEngine {

    private val monthYearFmt = DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)
    private val payoutDateFmt = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    /**
     * KDP pays ~60 days after the end of a sales month: the 29th of (salesMonth + 2),
     * rolling to March 1 when (salesMonth + 2) is a 28-day February in a non-leap year.
     */
    fun kdpPayoutDateForSalesMonth(salesMonth: YearMonth): LocalDate {
        val payoutMonth = salesMonth.plusMonths(2)
        return if (payoutMonth.month == Month.FEBRUARY && !payoutMonth.isLeapYear) {
            LocalDate.of(payoutMonth.year, Month.MARCH, 1)
        } else {
            payoutMonth.atDay(29)
        }
    }

    /**
     * Derives the latest observed Amazon EFT FX rate per native currency directly
     * from real settled payment rows (ordered newest-first as returned by KDP).
     */
    fun extractLatestAmazonFxFromPayments(paymentsArray: JSONArray?): JSONObject {
        val out = JSONObject().put("INR", 1.0)
        if (paymentsArray == null) return out
        for (i in 0 until paymentsArray.length()) {
            val p = paymentsArray.optJSONObject(i) ?: continue
            val mktId = p.optString("marketplaceId", "")
            val cur = MarketplaceRegistry.byId(mktId).currency
            if (out.has(cur)) continue
            val fxStr = p.optString("fxRate", "")
            val fxVal = if (fxStr.isBlank() || fxStr == "null") null else fxStr.toDoubleOrNull()
            if (fxVal != null && fxVal > 0.0) {
                out.put(cur, Math.round(fxVal * 10000.0) / 10000.0)
            }
        }
        return out
    }

    fun parseAndCompute(rawJson: String, referenceDate: LocalDate = LocalDate.now()): KdpComputedSnapshot {
        val root = JSONObject(rawJson)
        val syncedAtUtc = root.optString("synced_at_utc", "")
        val syncedAtEpochMs = root.optLong("synced_at_epoch_ms", 0L)
        val syncSource = root.optString("sync_source", "Not synced yet")
        val sessionExpired = root.optBoolean("session_expired", false)
        val lastSyncError = root.optString("last_sync_error", "")

        val acct = root.optJSONObject("account") ?: JSONObject()
        val vendorCode = acct.optString("vendor_code", "")
        val catalogSize = acct.optInt("catalog_size", 0)

        // Parse Payments Ledger first so amazon_last_fx can be derived directly if missing
        val payArr = root.optJSONArray("payments") ?: JSONArray()
        val payments = mutableListOf<KdpPayment>()
        for (i in 0 until payArr.length()) {
            val p = payArr.optJSONObject(i) ?: continue
            val mktId = p.optString("marketplaceId", "1")
            val meta = MarketplaceRegistry.byId(mktId)
            val fxStr = p.optString("fxRate", "")
            val paidStr = p.optString("paidAmount", "")
            payments.add(
                KdpPayment(
                    paymentNumber = p.optString("paymentNumber", ""),
                    marketplaceId = mktId,
                    marketplaceName = meta.name,
                    nativeCurrency = meta.currency,
                    status = p.optString("status", "Unknown"),
                    paymentDate = p.optString("paymentDate", "").take(10),
                    salesPeriod = p.optString("salesPeriod", ""),
                    paymentMethod = p.optString("paymentMethod", "EFT"),
                    accruedRoyalty = p.optString("accruedRoyalty", "0").toDoubleOrNull() ?: 0.0,
                    taxWithholding = p.optString("taxWithholding", "0").toDoubleOrNull() ?: 0.0,
                    netEarning = p.optString("netEarning", "0").toDoubleOrNull() ?: 0.0,
                    fxRate = if (fxStr.isBlank() || fxStr == "null") null else fxStr.toDoubleOrNull(),
                    paidAmount = if (paidStr.isBlank() || paidStr == "null") null else paidStr.toDoubleOrNull(),
                    paidCurrency = p.optString("paidCurrency", "INR"),
                    isPendingBankConfirmation = p.optBoolean("isPendingForBankConfirmation", false)
                )
            )
        }

        val fxObj = root.optJSONObject("fx") ?: JSONObject()
        val fxSource = fxObj.optString("source", "")
        val fxUpdatedUtc = fxObj.optString("updated_utc", "")
        val inrPerObj = fxObj.optJSONObject("inr_per") ?: JSONObject()
        val amzLastObj = fxObj.optJSONObject("amazon_last_fx")

        val inrPer = mutableMapOf("INR" to 1.0)
        val keys = inrPerObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = inrPerObj.optDouble(k, 0.0)
            if (v > 0.0) inrPer[k] = v
        }

        val amzLast = mutableMapOf("INR" to 1.0)
        if (amzLastObj != null) {
            val aKeys = amzLastObj.keys()
            while (aKeys.hasNext()) {
                val k = aKeys.next()
                val v = amzLastObj.optDouble(k, 0.0)
                if (v > 0.0) amzLast[k] = v
            }
        }
        // Backfill amazon_last_fx directly from live payment rows for any currency not already present
        for (p in payments) {
            if (!amzLast.containsKey(p.nativeCurrency) && p.fxRate != null && p.fxRate > 0.0) {
                amzLast[p.nativeCurrency] = p.fxRate
            }
        }

        val usdMid = inrPer["USD"] ?: 0.0
        val hasFxRates = usdMid > 0.0
        val usdAmzLast = amzLast["USD"]
        val observedSpreadPct = when {
            fxObj.has("observed_amazon_spread_pct") && fxObj.optDouble("observed_amazon_spread_pct", -1.0) >= 0.0 ->
                fxObj.optDouble("observed_amazon_spread_pct", 0.0).coerceIn(0.0, 10.0)
            usdAmzLast != null && usdMid > 0.0 ->
                Math.round(((1.0 - (usdAmzLast / usdMid)) * 100.0).coerceIn(0.0, 10.0) * 100.0) / 100.0
            else -> 0.0
        }
        val spreadFactor = 1.0 - (observedSpreadPct / 100.0)

        val fxQuotes = listOf("USD", "EUR", "GBP", "CAD", "AUD", "JPY").mapNotNull { cur ->
            val mid = inrPer[cur] ?: return@mapNotNull null
            val lastPaid = amzLast[cur]
            val estEft = mid * spreadFactor
            FxCurrencyQuote(
                currency = cur,
                midMarketInr = mid,
                estimatedAmazonEftInr = estEft,
                lastAmazonPaidInr = lastPaid,
                spreadPct = observedSpreadPct
            )
        }
        val usdEstEft = usdMid * spreadFactor

        // Today, Yesterday, Month, Last Month Overviews
        val ovToday = root.optJSONObject("overview_today") ?: JSONObject()
        val todayGrossUsd = ovToday.optDouble("totalRoyalties", 0.0)
        val todayOrders = ovToday.optInt("printOrders", 0) + ovToday.optInt("digitalOrders", 0) + ovToday.optInt("vvabOrders", 0)
        val todayKenp = ovToday.optInt("kenpRead", 0)

        val ovYesterday = root.optJSONObject("overview_yesterday") ?: JSONObject()
        val yesterdayGrossUsd = ovYesterday.optDouble("totalRoyalties", 0.0)
        val yesterdayOrders = ovYesterday.optInt("printOrders", 0) + ovYesterday.optInt("digitalOrders", 0) + ovYesterday.optInt("vvabOrders", 0)
        val yesterdayKenp = ovYesterday.optInt("kenpRead", 0)

        val ovMonth = root.optJSONObject("overview_month") ?: JSONObject()
        val mtdGrossUsd = ovMonth.optDouble("totalRoyalties", 0.0)
        val mtdOrders = ovMonth.optInt("printOrders", 0) + ovMonth.optInt("digitalOrders", 0) + ovMonth.optInt("vvabOrders", 0)
        val mtdKenp = ovMonth.optInt("kenpRead", 0)

        val ovLastMonth = root.optJSONObject("overview_last_month")
        val hasLastMonthData = ovLastMonth != null && ovLastMonth.length() > 0
        val lastMonthGrossUsd = ovLastMonth?.optDouble("totalRoyalties", 0.0) ?: 0.0
        val lastMonthOrders = (ovLastMonth?.optInt("printOrders", 0) ?: 0) +
            (ovLastMonth?.optInt("digitalOrders", 0) ?: 0) +
            (ovLastMonth?.optInt("vvabOrders", 0) ?: 0)
        val lastMonthKenp = ovLastMonth?.optInt("kenpRead", 0) ?: 0

        // Marketplaces & Formats
        val mktArr = root.optJSONArray("marketplaces_month") ?: JSONArray()
        val marketplaces = mutableListOf<KdpDistributionSlice>()
        for (i in 0 until mktArr.length()) {
            val item = mktArr.optJSONObject(i) ?: continue
            val vals = item.optJSONObject("values") ?: JSONObject()
            marketplaces.add(
                KdpDistributionSlice(
                    label = item.optString("bin", "Unknown"),
                    orders = vals.optInt("Orders", 0),
                    royaltiesUsd = vals.optDouble("Royalties", 0.0)
                )
            )
        }

        // Exact marketplace-weighted tax withholding for MTD
        val mtdTaxWithheldUsd = if (marketplaces.isNotEmpty()) {
            marketplaces.sumOf { it.royaltiesUsd * MarketplaceRegistry.taxRateByName(it.label) }
        } else {
            mtdGrossUsd * 0.15
        }
        val effectiveTaxRatio = if (mtdGrossUsd > 0.0) (mtdTaxWithheldUsd / mtdGrossUsd).coerceIn(0.0, 0.30) else 0.15
        val mtdNetUsd = max(0.0, mtdGrossUsd - mtdTaxWithheldUsd)
        val mtdNetInrMid = mtdNetUsd * usdMid
        val mtdNetInrEft = mtdNetUsd * usdEstEft
        val mtdFxSpreadCostInr = max(0.0, mtdNetInrMid - mtdNetInrEft)
        val lastMonthNetInrEft = max(0.0, lastMonthGrossUsd * (1.0 - effectiveTaxRatio)) * usdEstEft

        val dayOfMonth = max(1, referenceDate.dayOfMonth)
        val daysInMonth = referenceDate.lengthOfMonth()
        val dailyVelocityInr = mtdNetInrEft / dayOfMonth.toDouble()
        val hourlyVelocityInr = dailyVelocityInr / 24.0
        val projectedMonthInr = dailyVelocityInr * daysInMonth.toDouble()

        val fmtArr = root.optJSONArray("formats_month") ?: JSONArray()
        val formats = mutableListOf<KdpDistributionSlice>()
        for (i in 0 until fmtArr.length()) {
            val item = fmtArr.optJSONObject(i) ?: continue
            val vals = item.optJSONObject("values") ?: JSONObject()
            val roy = vals.optDouble("Royalties", 0.0)
            val ord = vals.optInt("Orders", 0)
            if (roy > 0.0 || ord > 0) {
                formats.add(
                    KdpDistributionSlice(
                        label = prettyFormat(item.optString("bin", "")),
                        orders = ord,
                        royaltiesUsd = roy
                    )
                )
            }
        }

        // Top Titles
        val titlesArr = root.optJSONArray("top_titles_month") ?: JSONArray()
        val topTitles = mutableListOf<KdpTopTitle>()
        for (i in 0 until titlesArr.length()) {
            val item = titlesArr.optJSONObject(i) ?: continue
            topTitles.add(
                KdpTopTitle(
                    asin = item.optString("asin", ""),
                    title = item.optString("title", "Untitled"),
                    orders = item.optInt("orders", 0),
                    pagesRead = item.optInt("pagesRead", 0),
                    royaltiesUsd = item.optDouble("royalties", 0.0)
                )
            )
        }

        // Histogram 30d
        val histArr = root.optJSONArray("histogram_30d") ?: JSONArray()
        val histogram = mutableListOf<KdpHistogramPoint>()
        for (i in 0 until histArr.length()) {
            val item = histArr.optJSONObject(i) ?: continue
            val vals = item.optJSONObject("values") ?: JSONObject()
            histogram.add(
                KdpHistogramPoint(
                    dateLabel = item.optString("bin", "").take(10),
                    orders = vals.optInt("Orders", 0),
                    royaltiesUsd = vals.optDouble("Royalties", 0.0)
                )
            )
        }

        var allTimeSettledInr = 0.0
        var paidCount = 0
        var rejectedCount = 0
        var pendingActiveCount = 0
        for (p in payments) {
            when {
                p.status.equals("Rejected", ignoreCase = true) || p.status.equals("Failed", ignoreCase = true) -> {
                    rejectedCount++
                }
                p.status.equals("Paid", ignoreCase = true) -> {
                    paidCount++
                    if (p.paidAmount != null && p.paidCurrency == "INR") {
                        allTimeSettledInr += p.paidAmount
                    } else if (p.isPendingBankConfirmation) {
                        pendingActiveCount++
                    }
                }
                else -> pendingActiveCount++
            }
        }

        // Dynamic 60-day payout calendar labels
        val currentYm = YearMonth.from(referenceDate)
        val lastYm = currentYm.minusMonths(1)
        val twoMonthsAgoYm = currentYm.minusMonths(2)
        val currentMonthLabel = currentYm.format(monthYearFmt)
        val lastMonthLabel = lastYm.format(monthYearFmt)
        val twoMonthsAgoLabel = twoMonthsAgoYm.format(monthYearFmt)
        val currentMonthPayoutDateFormatted = kdpPayoutDateForSalesMonth(currentYm).format(payoutDateFmt)
        val lastMonthPayoutDateFormatted = kdpPayoutDateForSalesMonth(lastYm).format(payoutDateFmt)

        // Next / Latest Payout cycle
        val latestDateStr = payments.mapNotNull { it.paymentDate.takeIf { d -> d.length == 10 } }.maxOrNull()
            ?: kdpPayoutDateForSalesMonth(twoMonthsAgoYm).toString()
        val nextPayoutRows = payments.filter { it.paymentDate == latestDateStr && !it.status.equals("Rejected", true) }
        var nextSettledInr = 0.0
        var nextPendingEstInr = 0.0
        for (row in nextPayoutRows) {
            if (row.paidAmount != null && row.paidCurrency == "INR") {
                nextSettledInr += row.paidAmount
            } else {
                val curRate = (inrPer[row.nativeCurrency] ?: usdMid) * if (row.nativeCurrency == "INR") 1.0 else spreadFactor
                nextPendingEstInr += row.netEarning * curRate
            }
        }
        val daysToNext = try {
            val target = LocalDate.parse(latestDateStr, DateTimeFormatter.ISO_LOCAL_DATE)
            ChronoUnit.DAYS.between(referenceDate, target)
        } catch (_: Exception) {
            0L
        }

        return KdpComputedSnapshot(
            syncedAtUtc = syncedAtUtc,
            syncedAtEpochMs = syncedAtEpochMs,
            syncSource = syncSource,
            sessionExpired = sessionExpired,
            lastSyncError = lastSyncError,
            vendorCode = vendorCode,
            catalogSize = catalogSize,
            fxSource = fxSource,
            fxUpdatedUtc = fxUpdatedUtc,
            hasFxRates = hasFxRates,
            observedAmazonSpreadPct = observedSpreadPct,
            fxQuotes = fxQuotes,
            usdMidMarket = usdMid,
            usdEstAmazonEft = usdEstEft,
            todayGrossUsd = todayGrossUsd,
            todayOrders = todayOrders,
            todayKenp = todayKenp,
            yesterdayGrossUsd = yesterdayGrossUsd,
            yesterdayOrders = yesterdayOrders,
            yesterdayKenp = yesterdayKenp,
            lastMonthGrossUsd = lastMonthGrossUsd,
            lastMonthOrders = lastMonthOrders,
            lastMonthKenp = lastMonthKenp,
            lastMonthNetInrAmazonEft = lastMonthNetInrEft,
            hasLastMonthData = hasLastMonthData,
            mtdGrossUsd = mtdGrossUsd,
            mtdTaxWithheldUsd = mtdTaxWithheldUsd,
            mtdNetUsd = mtdNetUsd,
            mtdOrders = mtdOrders,
            mtdKenp = mtdKenp,
            mtdNetInrMidMarket = mtdNetInrMid,
            mtdNetInrAmazonEft = mtdNetInrEft,
            mtdFxSpreadCostInr = mtdFxSpreadCostInr,
            dailyVelocityInr = dailyVelocityInr,
            hourlyVelocityInr = hourlyVelocityInr,
            projectedMonthInr = projectedMonthInr,
            currentMonthLabel = currentMonthLabel,
            lastMonthLabel = lastMonthLabel,
            twoMonthsAgoLabel = twoMonthsAgoLabel,
            currentMonthPayoutDateFormatted = currentMonthPayoutDateFormatted,
            lastMonthPayoutDateFormatted = lastMonthPayoutDateFormatted,
            nextPayoutDate = latestDateStr,
            daysToNextPayout = daysToNext,
            nextPayoutSettledInr = nextSettledInr,
            nextPayoutPendingEstInr = nextPendingEstInr,
            nextPayoutTotalInr = nextSettledInr + nextPendingEstInr,
            nextPayoutRows = nextPayoutRows,
            allTimeSettledInr = allTimeSettledInr,
            allTimePaidCount = paidCount,
            allTimeRejectedCount = rejectedCount,
            allTimePendingCount = pendingActiveCount,
            topTitles = topTitles,
            histogram30d = histogram,
            marketplacesMonth = marketplaces,
            formatsMonth = formats,
            payments = payments,
            hasLiveData = payments.isNotEmpty() || mtdGrossUsd > 0.0 || catalogSize > 0 || syncedAtEpochMs > 0L
        )
    }

    private fun prettyFormat(raw: String): String = when (raw) {
        "PRINT_HARDCOVER" -> "Hardcover"
        "PRINT_STANDARD" -> "Paperback"
        "DIGITAL_STANDARD" -> "Kindle eBook"
        "KENP" -> "Kindle Unlimited"
        else -> raw.replace("_", " ").lowercase(Locale.US).replaceFirstChar { it.uppercase() }
    }

    fun formatInr(amount: Double, decimals: Int = 2): String {
        val sign = if (amount < 0) "-" else ""
        val absVal = abs(amount)
        val rounded = if (decimals == 0) {
            absVal.roundToInt().toLong().toString()
        } else {
            val df = DecimalFormat("0." + "0".repeat(decimals), DecimalFormatSymbols(Locale.US))
            df.format(absVal)
        }
        val parts = rounded.split(".")
        val intPart = parts[0]
        val grouped = if (intPart.length <= 3) {
            intPart
        } else {
            val last3 = intPart.takeLast(3)
            val rest = intPart.dropLast(3)
            val sb = StringBuilder()
            var rem = rest
            while (rem.length > 2) {
                sb.insert(0, "," + rem.takeLast(2))
                rem = rem.dropLast(2)
            }
            sb.insert(0, rem)
            sb.append(",").append(last3)
            sb.toString()
        }
        return if (parts.size == 2) "${sign}\u20B9${grouped}.${parts[1]}" else "${sign}\u20B9${grouped}"
    }

    fun formatCurrency(amount: Double, currency: String): String {
        val sym = when (currency) {
            "USD" -> "$"
            "EUR" -> "\u20AC"
            "GBP" -> "\u00A3"
            "INR" -> "\u20B9"
            "CAD" -> "CA$"
            "AUD" -> "A$"
            "JPY" -> "\u00A5"
            else -> "$currency "
        }
        return if (currency == "INR") formatInr(amount, 2)
        else "$sym${String.format(Locale.US, "%.2f", amount)}"
    }
}
