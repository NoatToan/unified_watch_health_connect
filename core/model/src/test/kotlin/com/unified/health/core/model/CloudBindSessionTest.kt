package com.unified.health.core.model

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBindSessionTest {

    private val session = CloudBindSession(
        userId = "user-1",
        cUserId = "c-user-1",
        serviceToken = "super-secret-service-token",
        security = "super-secret-security",
        region = "vn",
        phoneId = "phone-1",
        obtainedAt = Instant.parse("2026-11-29T00:00:00Z"),
    )

    @Test
    fun `toString redacts the tokens and the cloud user id`() {
        val text = session.toString()

        assertEquals(3, "<redacted>".toRegex().findAll(text).count())
        assertFalse(text.contains(session.serviceToken))
        assertFalse(text.contains(session.security))
        assertFalse(text.contains(session.cUserId))
        assertFalse(text.contains("super-secret"))
        assertTrue(text.contains("userId=user-1"))
        assertTrue(text.contains("region=vn"))
    }

    // --- XiaomiCloudEndpoints ------------------------------------------------------------------

    @Test
    fun `fixed hosts are allowed`() {
        listOf(
            XiaomiCloudEndpoints.ACCOUNT_HOST,
            XiaomiCloudEndpoints.API_ACCOUNT_HOST,
            XiaomiCloudEndpoints.STS_HOST,
            XiaomiCloudEndpoints.HEALTH_HOST,
            XiaomiCloudEndpoints.REGION_HEALTH_HOST,
        ).forEach { host ->
            assertTrue("$host should be allowed", XiaomiCloudEndpoints.isAllowedHost(host))
        }
    }

    @Test
    fun `single-label health subdomains are allowed`() {
        assertTrue(XiaomiCloudEndpoints.isAllowedHost("vn.hlth.io.mi.com"))
        assertTrue(XiaomiCloudEndpoints.isAllowedHost("de.hlth.io.mi.com"))
    }

    @Test
    fun `host matching is case-insensitive`() {
        assertTrue(XiaomiCloudEndpoints.isAllowedHost("VN.HLTH.IO.MI.COM"))
        assertTrue(XiaomiCloudEndpoints.isAllowedHost("Account.Xiaomi.Com"))
    }

    @Test
    fun `lookalike and multi-label hosts are rejected`() {
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("evil-hlth.io.mi.com"))
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("a.b.hlth.io.mi.com"))
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("hlth.io.mi.com.evil.com"))
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("xiaomi.com.evil.com"))
    }

    @Test
    fun `empty hosts, schemes and paths are rejected`() {
        assertFalse(XiaomiCloudEndpoints.isAllowedHost(""))
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("https://hlth.io.mi.com"))
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("hlth.io.mi.com/healthapp"))
        assertFalse(XiaomiCloudEndpoints.isAllowedHost("hlth.io.mi.com:443"))
    }

    @Test
    fun `health host picks the mainland host for cn and blank`() {
        assertEquals(XiaomiCloudEndpoints.HEALTH_HOST, XiaomiCloudEndpoints.healthHost("cn"))
        assertEquals(XiaomiCloudEndpoints.HEALTH_HOST, XiaomiCloudEndpoints.healthHost("CN"))
        assertEquals(XiaomiCloudEndpoints.HEALTH_HOST, XiaomiCloudEndpoints.healthHost(" "))
    }

    @Test
    fun `health host uses a regional subdomain otherwise`() {
        assertEquals("vn.hlth.io.mi.com", XiaomiCloudEndpoints.healthHost("VN"))
        assertEquals("de.hlth.io.mi.com", XiaomiCloudEndpoints.healthHost("de"))
    }
}
