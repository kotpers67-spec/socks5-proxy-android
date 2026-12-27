package com.socks5proxy.app.telemetry

import java.net.URI
import java.net.URLEncoder
import java.util.UUID

/** Strict, dependency-free allowlist. No raw exceptions, IPs, user content or device identifiers. */
internal object TelemetryProtocol {
    const val PROJECT = "socks5-proxy-android"
    const val BASE_URL = "https://hdb-telemetry.kotpers67.workers.dev"

    val allowedErrors = setOf(
        "UNHANDLED_EXCEPTION", "STARTUP_FAILED", "NETWORK_TIMEOUT", "NETWORK_ERROR",
        "UPDATE_FAILED", "AUTH_FAILED", "DATABASE_ERROR", "IO_ERROR", "CONFIG_ERROR", "CRASH",
        "VALIDATION_ERROR", "UNKNOWN", "OTHER"
    )
    val allowedCpu = setOf(
        "intel-core-i3", "intel-core-i5", "intel-core-i7", "intel-core-i9", "intel-core-ultra",
        "intel-celeron", "intel-pentium", "amd-ryzen-3", "amd-ryzen-5", "amd-ryzen-7", "amd-ryzen-9",
        "apple-m", "qualcomm-snapdragon", "mediatek-dimensity", "other"
    )
    val allowedGpu = setOf(
        "nvidia-rtx", "nvidia-gtx", "amd-radeon", "intel-arc", "intel-uhd",
        "apple-gpu", "arm-mali", "adreno", "other"
    )
    val allowedRam = setOf(2, 4, 8, 16, 32, 64, 128, 256)

    private val versionPattern = Regex("""v?\d+(?:\.\d+){0,3}(?:[-+][A-Za-z0-9][A-Za-z0-9.-]{0,20})?""")
    private val uuidPattern = Regex("""[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}""")
    private val featurePattern = Regex("""[a-z0-9][a-z0-9_-]{0,40}""")
    private val forbiddenFeaturePattern = Regex(
        """(salary|schedule|payroll|worktime|phone|email|passw|token|secret|cookie|ssn|iban|card|addr|birth|gps|coord)""",
        RegexOption.IGNORE_CASE
    )
    private const val MAX_FEATURES = 32
    private const val MAX_REVIEW_MESSAGE = 2000
    private const val MAX_AUTHOR = 60

    fun endpoint(raw: String): URI? = runCatching {
        URI(raw.trim()).takeIf {
            it.scheme == "https" && !it.host.isNullOrBlank() && it.userInfo == null &&
                it.rawPath == "/v1/events" && it.rawQuery == null && it.rawFragment == null &&
                (it.port == -1 || it.port == 443)
        }
    }.getOrNull()

    fun reviewsEndpoint(eventsEndpoint: URI): URI =
        URI(eventsEndpoint.scheme, null, eventsEndpoint.host, eventsEndpoint.port, "/v1/reviews", null, null)

    fun feedbackUrl(version: String): String {
        val ver = version.trim().takeIf { it.isNotEmpty() && it.length <= 40 && versionPattern.matches(it) }
        val suffix = if (ver != null) "&version=${urlEncode(ver)}" else ""
        return "$BASE_URL/feedback?project=$PROJECT$suffix"
    }

    fun reviewsUrl(version: String): String {
        val ver = version.trim().takeIf { it.isNotEmpty() && it.length <= 40 && versionPattern.matches(it) }
        val suffix = if (ver != null) "&version=${urlEncode(ver)}" else ""
        return "$BASE_URL/reviews?project=$PROJECT$suffix"
    }

    fun reviewsListUrl(): String = "$BASE_URL/reviews?project=$PROJECT&tab=list"

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun newInstallId(): String = UUID.randomUUID().toString().lowercase()
    fun newProfileId(): String = UUID.randomUUID().toString().lowercase()
    fun validId(id: String) = uuidPattern.matches(id)

    fun validFeatureSlug(slug: String): Boolean {
        if (!featurePattern.matches(slug)) return false
        if (forbiddenFeaturePattern.containsMatchIn(slug)) return false
        if (slug == "ip" || slug.startsWith("ip_") || slug.endsWith("_ip") || slug.contains("_ip_")) return false
        return true
    }

    fun normalizeFeatures(features: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (raw in features) {
            val slug = raw.trim().lowercase()
            if (validFeatureSlug(slug)) {
                seen.add(slug)
                if (seen.size >= MAX_FEATURES) break
            }
        }
        return seen.toList()
    }

    fun bucketRamGb(totalBytes: Long): Int? {
        if (totalBytes <= 0L) return null
        val gb = totalBytes / (1024.0 * 1024.0 * 1024.0)
        return when {
            gb < 3.0 -> 2
            gb < 6.0 -> 4
            gb < 12.0 -> 8
            gb < 24.0 -> 16
            gb < 48.0 -> 32
            gb < 96.0 -> 64
            gb < 192.0 -> 128
            else -> 256
        }
    }

    fun detectCpuSlug(raw: String?): String? {
        val text = raw?.trim()?.lowercase().orEmpty()
        if (text.isEmpty()) return null
        return when {
            "qualcomm" in text || "snapdragon" in text || "qcom" in text -> "qualcomm-snapdragon"
            "mediatek" in text || "dimensity" in text || Regex("""\bmt[68]\d+""").containsMatchIn(text) -> "mediatek-dimensity"
            else -> "other"
        }
    }

    /** Local choice is bound to the exact endpoint; a refusal contains no installation ID. */
    data class Choice(
        val endpoint: String,
        val installId: String?,
        val crash: Boolean = false,
        val profileId: String? = null
    )

    fun parseChoice(raw: String?, configured: URI?): Choice? {
        if (raw == null || configured == null) return null
        val lines = raw.split('\n')
        if (lines.size !in 3..4 || lines[0] != configured.toString()) return null
        val profileId = if (lines.size == 4 && lines[3] != "-") {
            lines[3].takeIf { validId(it) } ?: return null
        } else null
        if (lines[1] == "-" && lines[2] == "0") return Choice(lines[0], null, false, profileId)
        if (!validId(lines[1]) || lines[2] !in setOf("0", "1")) return null
        return Choice(lines[0], lines[1], lines[2] == "1", profileId)
    }

    fun encodeChoice(choice: Choice): String {
        val prof = choice.profileId?.takeIf { validId(it) } ?: "-"
        return "${choice.endpoint}\n${choice.installId ?: "-"}\n${if (choice.crash && choice.installId != null) "1" else "0"}\n$prof"
    }

    fun payload(
        version: String,
        id: String,
        event: String,
        code: String? = null,
        profileId: String? = null,
        cpu: String? = null,
        gpu: String? = null,
        ramGb: Int? = null,
        features: List<String> = emptyList()
    ): String? {
        if (version.length > 40 || !versionPattern.matches(version) || !validId(id)) return null
        if (profileId != null && !validId(profileId)) return null
        if (event !in setOf("startup", "heartbeat", "error")) return null
        if ((event == "error") != (code != null) || (code != null && code !in allowedErrors)) return null
        if (cpu != null && cpu !in allowedCpu) return null
        if (gpu != null && gpu !in allowedGpu) return null
        if (ramGb != null && ramGb !in allowedRam) return null
        if (features.isNotEmpty()) {
            if (event != "heartbeat") return null
            if (features.size > MAX_FEATURES) return null
            if (features.distinct().size != features.size) return null
            if (features.any { !validFeatureSlug(it) }) return null
        }
        val sb = StringBuilder(256)
        sb.append("""{"project":"$PROJECT","version":"$version","install_id":"$id"""")
        if (profileId != null) sb.append(""","profile_id":"$profileId"""")
        sb.append(""","event":"$event","consent":true,"os":"android"""")
        if (cpu != null) sb.append(""","cpu":"$cpu"""")
        if (gpu != null) sb.append(""","gpu":"$gpu"""")
        if (ramGb != null) sb.append(""","ram_gb":$ramGb""")
        if (code != null) sb.append(""","error_code":"$code"""")
        if (features.isNotEmpty()) {
            sb.append(""","features":[""")
            features.forEachIndexed { i, f ->
                if (i > 0) sb.append(',')
                sb.append('"').append(f).append('"')
            }
            sb.append(']')
        }
        sb.append('}')
        return sb.toString()
    }

    fun reviewPayload(
        rating: Int,
        version: String?,
        message: String? = null,
        author: String? = null
    ): String? {
        if (rating !in 1..5) return null
        val cleanVersion = version?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanVersion != null && (cleanVersion.length > 40 || !versionPattern.matches(cleanVersion))) return null
        val cleanMessage = message?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanMessage != null && cleanMessage.length > MAX_REVIEW_MESSAGE) return null
        val cleanAuthor = author?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanAuthor != null && cleanAuthor.length > MAX_AUTHOR) return null
        val sb = StringBuilder(256)
        sb.append("""{"project":"$PROJECT","rating":$rating""")
        if (cleanVersion != null) sb.append(""","version":"${jsonEscape(cleanVersion)}"""")
        if (cleanAuthor != null) sb.append(""","author":"${jsonEscape(cleanAuthor)}"""")
        if (cleanMessage != null) sb.append(""","message":"${jsonEscape(cleanMessage)}"""")
        sb.append('}')
        return sb.toString()
    }

    private fun jsonEscape(value: String): String {
        val out = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch < ' ') {
                    out.append(String.format("\\u%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
        return out.toString()
    }
}
