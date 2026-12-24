package com.dualplane.kdp

import com.dualplane.kdp.data.KdpMathEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class KdpMathEngineTest {

    private val samplePayload = """
    {
      "schema_version": 2,
      "synced_at_utc": "2026-12-22T05:10:00Z",
      "synced_at_epoch_ms": 1797916200000,
      "sync_source": "Native KDP Live Fetcher",
      "account": {"vendor_code": "TESTVENDOR01", "catalog_size": 15},
      "fx": {
        "source": "open.er-api.com",
        "updated_utc": "Tue, 22 Dec 2026 00:02:31 +0000",
        "inr_per": {"INR": 1.0, "USD": 92.4984, "EUR": 98.8435, "GBP": 118.0498}
      },
      "overview_today": {"totalRoyalties": 4.20, "printOrders": 1, "digitalOrders": 0, "kenpRead": 0},
      "overview_yesterday": {"totalRoyalties": 6.00, "printOrders": 2, "digitalOrders": 0, "kenpRead": 120},
      "overview_month": {"totalRoyalties": 17.88, "printOrders": 3, "digitalOrders": 0, "kenpRead": 0},
      "overview_last_month": {"totalRoyalties": 24.50, "printOrders": 5, "digitalOrders": 1, "kenpRead": 400},
      "marketplaces_month": [
        {"bin": "Amazon.com", "values": {"Orders": 2, "Royalties": 6.0}},
        {"bin": "Amazon.de", "values": {"Orders": 1, "Royalties": 11.88}}
      ],
      "formats_month": [
        {"bin": "PRINT_HARDCOVER", "values": {"Orders": 1, "Royalties": 11.88}},
        {"bin": "PRINT_STANDARD", "values": {"Orders": 2, "Royalties": 6.0}}
      ],
      "top_titles_month": [
        {"asin": "B000TEST01", "title": "Sample Hardcover Treatise", "orders": 1, "pagesRead": 0, "royalties": 11.88}
      ],
      "payments": [
        {"paymentNumber": "1001", "marketplaceId": "1", "status": "Paid", "paymentDate": "2026-12-29T00:00:00.000Z", "salesPeriod": "Oct 2026", "accruedRoyalty": "12.40", "taxWithholding": "1.86", "netEarning": "10.54", "fxRate": "89.327324", "paidAmount": "941.51", "paidCurrency": "INR", "isPendingForBankConfirmation": false},
        {"paymentNumber": "1002", "marketplaceId": "4", "status": "Paid", "paymentDate": "2026-12-29T00:00:00.000Z", "salesPeriod": "Oct 2026", "accruedRoyalty": "1.75", "taxWithholding": "0", "netEarning": "1.75", "fxRate": null, "paidAmount": null, "paidCurrency": "EUR", "isPendingForBankConfirmation": true},
        {"paymentNumber": "1003", "marketplaceId": "44571", "status": "Paid", "paymentDate": "2026-12-29T00:00:00.000Z", "salesPeriod": "Oct 2026", "accruedRoyalty": "6.54", "taxWithholding": "0.65", "netEarning": "5.89", "fxRate": "1", "paidAmount": "5.89", "paidCurrency": "INR", "isPendingForBankConfirmation": false},
        {"paymentNumber": "1004", "marketplaceId": "44571", "status": "Rejected", "paymentDate": "2026-10-29T00:00:00.000Z", "salesPeriod": "Aug 2026", "accruedRoyalty": "10.00", "taxWithholding": "1.00", "netEarning": "9.00", "fxRate": null, "paidAmount": null, "paidCurrency": "INR", "isPendingForBankConfirmation": true}
      ]
    }
    """

    @Test
    fun verifiesMarketplaceWeightedTaxAndDerivedAmazonEftSpread() {
        val snap = KdpMathEngine.parseAndCompute(samplePayload, LocalDate.of(2026, 12, 22))
        // Amazon.com $6 * 15% = $0.90 tax; Amazon.de $11.88 * 0% = $0
        assertEquals(0.90, snap.mtdTaxWithheldUsd, 0.001)
        assertEquals(16.98, snap.mtdNetUsd, 0.001)
        // Spread derived directly from payment row 1001 (89.327324 vs 92.4984 = 3.43%)
        assertEquals(3.43, snap.observedAmazonSpreadPct, 0.02)
        assertEquals(89.33, snap.usdEstAmazonEft, 0.05)
        assertTrue(snap.mtdNetInrAmazonEft in 1510.0..1525.0)
        // Today, Yesterday, Last Month populated
        assertEquals(4.20, snap.todayGrossUsd, 0.001)
        assertEquals(6.00, snap.yesterdayGrossUsd, 0.001)
        assertEquals(2, snap.yesterdayOrders)
        assertTrue(snap.hasLastMonthData)
        assertEquals(24.50, snap.lastMonthGrossUsd, 0.001)
        assertTrue(snap.lastMonthNetInrAmazonEft > 2000.0)
        // Dec 29 payout: 941.51 + 5.89 = 947.40 settled + EUR 1.75 * 98.8435 * 0.9657 (~167.04)
        assertEquals(947.40, snap.nextPayoutSettledInr, 0.01)
        assertTrue(snap.nextPayoutPendingEstInr in 165.0..170.0)
        assertEquals(7L, snap.daysToNextPayout)
        assertEquals(1, snap.allTimeRejectedCount)
        assertEquals(1, snap.allTimePendingCount)
        assertEquals(947.40, snap.allTimeSettledInr, 0.01)
    }

    @Test
    fun verifiesDynamicSixtyDayPayoutDatesForLeapAndNonLeapFebruary() {
        assertEquals(LocalDate.of(2026, 12, 29), KdpMathEngine.kdpPayoutDateForSalesMonth(YearMonth.of(2026, 10)))
        assertEquals(LocalDate.of(2027, 1, 29), KdpMathEngine.kdpPayoutDateForSalesMonth(YearMonth.of(2026, 11)))
        // 2027 is non-leap: Dec 2026 -> Mar 1, 2027
        assertEquals(LocalDate.of(2027, 3, 1), KdpMathEngine.kdpPayoutDateForSalesMonth(YearMonth.of(2026, 12)))
        // 2028 is leap: Dec 2027 -> Feb 29, 2028
        assertEquals(LocalDate.of(2028, 2, 29), KdpMathEngine.kdpPayoutDateForSalesMonth(YearMonth.of(2027, 12)))
    }

    @Test
    fun verifiesCleanEmptyStateWithZeroHardcodedFallbacks() {
        val snap = KdpMathEngine.parseAndCompute("{}", LocalDate.of(2026, 12, 23))
        assertFalse(snap.hasLiveData)
        assertFalse(snap.hasFxRates)
        assertEquals(0.0, snap.usdMidMarket, 0.001)
        assertEquals(0.0, snap.observedAmazonSpreadPct, 0.001)
        assertEquals("Dec 2026", snap.currentMonthLabel)
        assertEquals("Nov 2026", snap.lastMonthLabel)
        assertEquals("Oct 2026", snap.twoMonthsAgoLabel)
        assertEquals("Jan 29, 2027", snap.lastMonthPayoutDateFormatted)
        assertEquals("Mar 1, 2027", snap.currentMonthPayoutDateFormatted)
    }

    @Test
    fun formatsIndianCurrencyGroupingCleanly() {
        assertEquals("\u20B98,821.56", KdpMathEngine.formatInr(8821.56, 2))
        assertEquals("\u20B91,23,456.00", KdpMathEngine.formatInr(123456.0, 2))
        assertEquals("\u20B91,517", KdpMathEngine.formatInr(1516.78, 0))
    }
}
