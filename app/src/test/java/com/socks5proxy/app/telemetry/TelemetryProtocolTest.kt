package com.socks5proxy.app.telemetry

import org.junit.Assert.*
import org.junit.Test

class TelemetryProtocolTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val profileId = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"

    @Test fun endpointMustBeHttpsExactPathAndNoSecrets() {
        assertNotNull(TelemetryProtocol.endpoint("https://example.invalid/v1/events"))
        for (u in listOf("", "http://example.invalid/v1/events", "https://a:b@example.invalid/v1/events",
            "https://example.invalid/v1/events?secret=x", "https://example.invalid/v1/events#x",
            "https://example.invalid/v1/events/other", "https://example.invalid:8000/v1/events"))
            assertNull(u, TelemetryProtocol.endpoint(u))
    }

    @Test fun reviewsEndpointMatchesHost() {
        val events = TelemetryProtocol.endpoint("https://hdb-telemetry.kotpers67.workers.dev/v1/events")!!
        assertEquals(
            "https://hdb-telemetry.kotpers67.workers.dev/v1/reviews",
            TelemetryProtocol.reviewsEndpoint(events).toString()
        )
    }

    @Test fun startupPayloadContainsOnlyAllowedFields() {
        val body = TelemetryProtocol.payload("1.2.3", id, "startup")
        assertEquals(
            """{"project":"socks5-proxy-android","version":"1.2.3","install_id":"$id","event":"startup","consent":true,"os":"android"}""",
            body
        )
    }

    @Test fun heartbeatPayloadSupportsProfileHardwareAndFeatures() {
        val body = TelemetryProtocol.payload(
            version = "1.5.6",
            id = id,
            event = "heartbeat",
            profileId = profileId,
            cpu = "qualcomm-snapdragon",
            ramGb = 8,
            features = listOf("theme_dark", "design_v1")
        )
        assertEquals(
            """{"project":"socks5-proxy-android","version":"1.5.6","install_id":"$id","profile_id":"$profileId","event":"heartbeat","consent":true,"os":"android","cpu":"qualcomm-snapdragon","ram_gb":8,"features":["theme_dark","design_v1"]}""",
            body
        )
    }

    @Test fun featuresAllowedOnlyOnHeartbeatAndRejectsForbiddenSlugs() {
        assertNull(TelemetryProtocol.payload("1.5.6", id, "startup", features = listOf("theme_dark")))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "error", code = "CRASH", features = listOf("theme_dark")))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "heartbeat", features = listOf("user_email")))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "heartbeat", features = listOf("ip_addr")))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "heartbeat", features = listOf("theme_dark", "theme_dark")))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "heartbeat", features = listOf("Bad Uppercase")))
        assertEquals(
            listOf("theme_light", "design_v1"),
            TelemetryProtocol.normalizeFeatures(listOf("theme_light", "ip", "password", "design_v1", "theme_light"))
        )
    }

    @Test fun hardwareAllowlistsAreStrict() {
        assertNull(TelemetryProtocol.payload("1.5.6", id, "startup", cpu = "snapdragon-8-gen-3"))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "startup", gpu = "rtx-4090"))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "startup", ramGb = 12))
        assertNull(TelemetryProtocol.payload("1.5.6", id, "startup", profileId = "not-a-uuid"))
        assertEquals(8, TelemetryProtocol.bucketRamGb(8L * 1024 * 1024 * 1024))
        assertEquals("qualcomm-snapdragon", TelemetryProtocol.detectCpuSlug("Qualcomm SM8550"))
        assertEquals("mediatek-dimensity", TelemetryProtocol.detectCpuSlug("MediaTek Dimensity 9200"))
        assertEquals("other", TelemetryProtocol.detectCpuSlug("Exynos 2400"))
    }

    @Test fun onlyFixedErrorsAllowed() {
        assertNotNull(TelemetryProtocol.payload("1.2.3", id, "error", "CRASH"))
        assertNull(TelemetryProtocol.payload("1.2.3", id, "error", "raw exception"))
        assertNull(TelemetryProtocol.payload("1.2.3", id, "error"))
        assertNull(TelemetryProtocol.payload("1.2.3", id, "heartbeat", "CRASH"))
        assertNull(TelemetryProtocol.payload("\"secret\"", id, "startup"))
        assertNull(TelemetryProtocol.payload("1.2.3", "serial", "startup"))
        assertNull(TelemetryProtocol.payload("1.2.3", id, "anything"))
    }

    @Test fun noChoiceOrMismatchedEndpointKeepsConsentOff() {
        val endpoint = TelemetryProtocol.endpoint("https://example.invalid/v1/events")!!
        assertNull(TelemetryProtocol.parseChoice(null, endpoint))
        assertNull(TelemetryProtocol.parseChoice("disabled", endpoint))
        assertNull(TelemetryProtocol.parseChoice("https://different.invalid/v1/events\n$id\n0", endpoint))
        assertNull(TelemetryProtocol.parseChoice("${endpoint}\n$id\n0", null))
    }

    @Test fun acceptAndDeclinePersistExactEndpointAndProfileId() {
        val endpoint = TelemetryProtocol.endpoint("https://example.invalid/v1/events")!!
        val yes = TelemetryProtocol.Choice(endpoint.toString(), id, false, profileId)
        val no = TelemetryProtocol.Choice(endpoint.toString(), null, false, profileId)
        assertEquals(yes, TelemetryProtocol.parseChoice(TelemetryProtocol.encodeChoice(yes), endpoint))
        val encodedNo = TelemetryProtocol.encodeChoice(no)
        assertFalse(encodedNo.contains(id))
        assertEquals(no, TelemetryProtocol.parseChoice(encodedNo, endpoint))
        assertNull(TelemetryProtocol.parseChoice(encodedNo, TelemetryProtocol.endpoint("https://different.invalid/v1/events")))
        // Legacy 3-line format stays readable
        val legacy = "$endpoint\n$id\n1"
        assertEquals(TelemetryProtocol.Choice(endpoint.toString(), id, true, null), TelemetryProtocol.parseChoice(legacy, endpoint))
    }

    @Test fun reviewPayloadSupportsStarOnlyAndEscapesText() {
        assertEquals(
            """{"project":"socks5-proxy-android","rating":5,"version":"1.5.6"}""",
            TelemetryProtocol.reviewPayload(5, "1.5.6")
        )
        assertEquals(
            """{"project":"socks5-proxy-android","rating":4,"version":"1.5.6","message":"Great \"app\"\nfast"}""",
            TelemetryProtocol.reviewPayload(4, "1.5.6", "  Great \"app\"\nfast  ")
        )
        assertNull(TelemetryProtocol.reviewPayload(0, "1.5.6"))
        assertNull(TelemetryProtocol.reviewPayload(6, "1.5.6"))
        assertNull(TelemetryProtocol.reviewPayload(5, "bad version"))
    }

    @Test fun portalUrlsIncludeProjectAndVersion() {
        assertEquals(
            "https://hdb-telemetry.kotpers67.workers.dev/feedback?project=socks5-proxy-android&version=1.5.6",
            TelemetryProtocol.feedbackUrl("1.5.6")
        )
        assertEquals(
            "https://hdb-telemetry.kotpers67.workers.dev/reviews?project=socks5-proxy-android&version=1.5.6",
            TelemetryProtocol.reviewsUrl("1.5.6")
        )
        assertEquals(
            "https://hdb-telemetry.kotpers67.workers.dev/reviews?project=socks5-proxy-android&tab=list",
            TelemetryProtocol.reviewsListUrl()
        )
    }

    @Test fun generatedIdsAreRandomUuid4() {
        val a = TelemetryProtocol.newInstallId()
        val b = TelemetryProtocol.newProfileId()
        assertTrue(TelemetryProtocol.validId(a))
        assertTrue(TelemetryProtocol.validId(b))
        assertNotEquals(a, b)
    }
}
