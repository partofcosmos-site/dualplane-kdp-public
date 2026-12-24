package com.dualplane.kdp

import com.dualplane.kdp.ai.DesktopPageContext
import com.dualplane.kdp.ai.KdpAgentEngine
import com.dualplane.kdp.ai.KdpAgentTools
import com.dualplane.kdp.ai.KdpAiModel
import com.dualplane.kdp.ai.KdpAiRuntimeConfig
import com.dualplane.kdp.data.KdpMathEngine
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class KdpAgentToolsTest {

    private val samplePayload = """
        {
          "synced_at_utc": "2026-12-24T10:00:00Z",
          "synced_at_epoch_ms": 1798106400000,
          "sync_source": "Unit Test",
          "account": { "vendor_code": "V123", "catalog_size": 15 },
          "fx": {
            "source": "open.er-api.com",
            "inr_per": { "USD": 92.5, "EUR": 100.0, "GBP": 118.0, "INR": 1.0 },
            "amazon_last_fx": { "USD": 89.33, "INR": 1.0 },
            "observed_amazon_spread_pct": 3.43
          },
          "payments": [
            {
              "paymentNumber": "P1",
              "marketplaceId": "1",
              "status": "Paid",
              "paymentDate": "2026-12-29",
              "salesPeriod": "Oct 2026",
              "accruedRoyalty": "12.40",
              "taxWithholding": "1.86",
              "netEarning": "10.54",
              "fxRate": "89.3273",
              "paidAmount": "941.51",
              "paidCurrency": "INR",
              "isPendingForBankConfirmation": false
            },
            {
              "paymentNumber": "P2",
              "marketplaceId": "4",
              "status": "Rejected",
              "paymentDate": "2026-10-29",
              "salesPeriod": "Aug 2026",
              "accruedRoyalty": "2.00",
              "taxWithholding": "0.00",
              "netEarning": "2.00",
              "fxRate": null,
              "paidAmount": null,
              "paidCurrency": "INR",
              "isPendingForBankConfirmation": false
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parseToolCallJson_handlesRawAndFencedJson() {
        val raw = """{"tool": "audit_payment_ledger", "args": {"status_filter": "rejected"}}"""
        val parsed = KdpAgentEngine.parseToolCallJson(raw)
        assertNotNull(parsed)
        assertEquals("audit_payment_ledger", parsed!!.first)
        assertEquals("rejected", parsed.second.optString("status_filter"))

        val fenced = "```json\n{\"tool\": \"forecast_60d_cashflow\", \"args\": {}}\n```"
        val parsed2 = KdpAgentEngine.parseToolCallJson(fenced)
        assertNotNull(parsed2)
        assertEquals("forecast_60d_cashflow", parsed2!!.first)

        assertNull(KdpAgentEngine.parseToolCallJson("Here is your normal markdown response."))
    }

    @Test
    fun runtimeConfig_defaultsIncludeYumaOmniRouteAndLocalProxy() {
        val cfg = KdpAiRuntimeConfig()
        assertTrue(cfg.isConfigured)
        assertTrue(cfg.omniRouteUrls.contains("https://your-gateway.example.com/omniroute"))
        assertTrue(cfg.omniRouteUrls.contains("http://127.0.0.1:20128"))
        assertEquals("http://127.0.0.1:18779", cfg.localColabProxyUrl)
        assertEquals("auto/best-fast", KdpAiModel.AUTO_BEST_FAST.id)
    }

    @Test
    fun agentTools_executeAllSevenToolsCleanly() {
        val snap = KdpMathEngine.parseAndCompute(samplePayload, LocalDate.of(2026, 12, 24))
        val desktop = DesktopPageContext(
            url = "https://kdpreports.amazon.com/dashboard",
            title = "KDP Reports",
            extractedText = "Total Royalties $17.88"
        )

        val (_, rev) = KdpAgentTools.execute("get_live_revenue_summary", JSONObject(), snap, desktop)
        assertTrue(JSONObject(rev).getInt("catalog_size") == 15)

        val (_, fx) = KdpAgentTools.execute("analyze_fx_and_tax_leakage", JSONObject(), snap, desktop)
        assertTrue(JSONObject(fx).getDouble("usd_mid_market_inr") > 90.0)

        val (_, ledger) = KdpAgentTools.execute(
            "audit_payment_ledger",
            JSONObject().put("status_filter", "rejected"),
            snap,
            desktop
        )
        val ledgerJson = JSONObject(ledger)
        assertEquals(1, ledgerJson.getInt("rejected_count"))
        assertEquals(1, ledgerJson.getJSONArray("matched_rows").length())

        val (_, sim) = KdpAgentTools.execute(
            "simulate_royalty_scenario",
            JSONObject().put("extra_usd_per_day", 5.0).put("target_monthly_inr", 10000.0),
            snap,
            desktop
        )
        assertTrue(JSONObject(sim).getDouble("required_daily_gross_usd_for_target") > 0.0)

        val (_, desk) = KdpAgentTools.execute("inspect_desktop_kdp_page", JSONObject(), snap, desktop)
        assertEquals("captured", JSONObject(desk).getString("status"))
    }
}
