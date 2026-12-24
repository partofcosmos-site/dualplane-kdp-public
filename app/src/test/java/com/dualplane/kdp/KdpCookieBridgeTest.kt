package com.dualplane.kdp

import com.dualplane.kdp.sync.KdpCookieBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KdpCookieBridgeTest {

    @Test
    fun buildSetCookieHeader_formatsDomainPathMaxAgeAndFlags() {
        val header = KdpCookieBridge.buildSetCookieHeader(
            host = ".amazon.com",
            name = "at-main",
            value = "sample_tok",
            path = "/",
            isSecure = true,
            isHttpOnly = true,
            expiryEpochSec = 2000L,
            nowEpochSec = 1000L
        )
        assertEquals(
            "at-main=sample_tok; Domain=.amazon.com; Path=/; Max-Age=1000; Secure; HttpOnly",
            header
        )
    }

    @Test
    fun urlForHost_stripsLeadingDot() {
        assertEquals("https://amazon.com/", KdpCookieBridge.urlForHost(".amazon.com"))
        assertEquals("https://kdpreports.amazon.com/", KdpCookieBridge.urlForHost("kdpreports.amazon.com"))
    }

    @Test
    fun extractCookieArray_supportsWrappedAndRawArrays() {
        val wrapped = KdpCookieBridge.extractCookieArray("""{"source":"firefox","cookies":[{"name":"a"},{"name":"b"}]}""")
        assertEquals(2, wrapped.length())

        val raw = KdpCookieBridge.extractCookieArray("""[{"name":"x"}]""")
        assertEquals(1, raw.length())
        assertTrue(raw.getJSONObject(0).getString("name") == "x")
    }
}
