package com.socks5proxy.app.telemetry

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Default-on anonymous diagnostics with instant opt-out toggle.
 * Sends no proxy credentials, VPN traffic, passwords, accounts, or device identifiers.
 */
internal object InstallTelemetry {
    private const val DESIGN_VERSION_FEATURE = "design_v1"
    private const val REVIEW_MIN_LAUNCHES = 3
    private const val REVIEW_SNOOZE_LAUNCHES = 5

    private data class State(
        val endpoint: String,
        val id: String,
        val profileId: String,
        val crash: Boolean = false
    )

    private data class ReviewState(
        val launches: Int = 0,
        val dismissedForever: Boolean = false,
        val submitted: Boolean = false,
        val remindAfterLaunch: Int = REVIEW_MIN_LAUNCHES
    )

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(8),
        { task -> Thread(task, "install-diagnostics").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    private var context: Context? = null
    private var state: State? = null
    private var persistedProfileId: String? = null
    private var reviewState = ReviewState()
    private var endpoint: URI? = null
    private var version: String = ""
    private var cpuSlug: String? = null
    private var ramGb: Int? = null
    private var themeFeature: String = "theme_dark"
    private var generation = 0L
    private var foregroundAt = 0L
    private var errorAt = 0L
    private var startupQueued = false
    private var crashQueued = false
    private var active: HttpURLConnection? = null
    private var choiceMade = false
    private var recentErrorCode: String? = null

    data class UiStatus(
        val enabled: Boolean = false,
        val needsChoice: Boolean = false,
        val host: String? = null,
        val version: String = "",
        val recentErrorCode: String? = null,
        val showReviewPrompt: Boolean = false
    )

    private val _status = MutableStateFlow(UiStatus())
    val status = _status.asStateFlow()

    private fun shouldShowReviewLocked(): Boolean =
        !reviewState.dismissedForever &&
            !reviewState.submitted &&
            reviewState.launches >= maxOf(REVIEW_MIN_LAUNCHES, reviewState.remindAfterLaunch)

    private fun publishStatus() {
        _status.value = UiStatus(
            enabled = state != null,
            needsChoice = endpoint != null && !choiceMade,
            host = endpoint?.host,
            version = version,
            recentErrorCode = recentErrorCode,
            showReviewPrompt = shouldShowReviewLocked()
        )
    }

    private fun storage(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "hdb-telemetry-consent-v1"))
    private fun reviewStorage(ctx: Context) = AtomicFile(File(ctx.noBackupFilesDir, "hdb-review-state-v1"))

    private fun read(ctx: Context): TelemetryProtocol.Choice? = runCatching {
        TelemetryProtocol.parseChoice(String(storage(ctx).readFully(), Charsets.UTF_8), endpoint)
    }.getOrNull()

    private fun writeChoice(ctx: Context, choice: TelemetryProtocol.Choice) {
        val file = storage(ctx)
        val out = file.startWrite()
        try {
            out.write(TelemetryProtocol.encodeChoice(choice).toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun save(ctx: Context, s: State) =
        writeChoice(ctx, TelemetryProtocol.Choice(s.endpoint, s.id, s.crash, s.profileId))

    private fun readReviewState(ctx: Context): ReviewState = runCatching {
        val lines = String(reviewStorage(ctx).readFully(), Charsets.UTF_8).split('\n')
        if (lines.size != 4) return@runCatching ReviewState()
        ReviewState(
            launches = lines[0].toIntOrNull()?.coerceAtLeast(0) ?: 0,
            dismissedForever = lines[1] == "1",
            submitted = lines[2] == "1",
            remindAfterLaunch = lines[3].toIntOrNull()?.coerceAtLeast(REVIEW_MIN_LAUNCHES) ?: REVIEW_MIN_LAUNCHES
        )
    }.getOrDefault(ReviewState())

    private fun writeReviewState(ctx: Context, rs: ReviewState) {
        val file = reviewStorage(ctx)
        val out = file.startWrite()
        try {
            val raw = "${rs.launches}\n${if (rs.dismissedForever) "1" else "0"}\n${if (rs.submitted) "1" else "0"}\n${rs.remindAfterLaunch}"
            out.write(raw.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }

    private fun detectDeviceSpecs(app: Context) {
        cpuSlug = runCatching {
            val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}".trim()
            } else {
                Build.HARDWARE
            }
            TelemetryProtocol.detectCpuSlug(soc)
        }.getOrNull()
        ramGb = runCatching {
            val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching null
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            TelemetryProtocol.bucketRamGb(info.totalMem)
        }.getOrNull()
    }

    fun initialize(ctx: Context) = synchronized(lock) {
        if (context != null) return@synchronized
        val app = ctx.applicationContext
        context = app
        endpoint = TelemetryProtocol.endpoint(app.getString(com.socks5proxy.app.R.string.hdb_telemetry_endpoint))
        version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty() }.getOrDefault("")
        detectDeviceSpecs(app)

        val stored = read(app)
        val currentEndpoint = endpoint
        when {
            stored != null -> {
                choiceMade = true
                val profileId = stored.profileId ?: TelemetryProtocol.newProfileId()
                persistedProfileId = profileId
                state = stored.installId?.let { installId ->
                    val s = State(stored.endpoint, installId, profileId, stored.crash)
                    if (stored.profileId == null) runCatching { save(app, s) }
                    s
                }
            }
            currentEndpoint != null -> {
                // Default-on telemetry on first launch unless user explicitly opted out.
                val profileId = TelemetryProtocol.newProfileId()
                val newState = State(currentEndpoint.toString(), TelemetryProtocol.newInstallId(), profileId)
                persistedProfileId = profileId
                choiceMade = true
                state = if (runCatching { save(app, newState) }.isSuccess) newState else newState
            }
            else -> {
                choiceMade = false
                state = null
                runCatching { storage(app).delete() }
            }
        }

        reviewState = readReviewState(app).let { it.copy(launches = it.launches + 1) }
        writeReviewState(app, reviewState)
        publishStatus()

        // Best effort: record just a fixed marker; preserve the Android crash handler.
        val prior = Thread.getDefaultUncaughtExceptionHandler()
        if (prior != null) Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                synchronized(lock) {
                    val current = state
                    if (current != null) {
                        val marked = current.copy(crash = true)
                        save(app, marked)
                        state = marked
                    }
                }
            } catch (_: Exception) { /* diagnostics must not interfere with crash handling */ }
            finally { prior.uncaughtException(thread, error) }
        }
    }

    fun isEnabled(): Boolean = synchronized(lock) { state != null }
    fun configuredHost(): String? = synchronized(lock) { endpoint?.host }
    fun appVersion(): String = synchronized(lock) { version }
    fun feedbackUrl(): String = TelemetryProtocol.feedbackUrl(appVersion())
    fun reviewsUrl(): String = TelemetryProtocol.reviewsUrl(appVersion())
    fun reviewsListUrl(): String = TelemetryProtocol.reviewsListUrl()

    fun setThemeFeature(isDarkTheme: Boolean) = synchronized(lock) {
        themeFeature = if (isDarkTheme) "theme_dark" else "theme_light"
    }

    fun dismissErrorPrompt() = synchronized(lock) {
        if (recentErrorCode != null) {
            recentErrorCode = null
            publishStatus()
        }
    }

    fun remindReviewLater() = synchronized(lock) {
        val ctx = context ?: return@synchronized
        reviewState = reviewState.copy(remindAfterLaunch = reviewState.launches + REVIEW_SNOOZE_LAUNCHES)
        writeReviewState(ctx, reviewState)
        publishStatus()
    }

    fun dismissReviewForever() = synchronized(lock) {
        val ctx = context ?: return@synchronized
        reviewState = reviewState.copy(dismissedForever = true)
        writeReviewState(ctx, reviewState)
        publishStatus()
    }

    fun submitReview(rating: Int, message: String?, onResult: (Boolean) -> Unit = {}) {
        val dest: URI
        val payloadBytes: ByteArray
        synchronized(lock) {
            val eventsDest = endpoint ?: run {
                mainHandler.post { onResult(false) }
                return
            }
            dest = TelemetryProtocol.reviewsEndpoint(eventsDest)
            payloadBytes = TelemetryProtocol.reviewPayload(rating, version, message)?.toByteArray(Charsets.UTF_8) ?: run {
                mainHandler.post { onResult(false) }
                return
            }
        }
        worker.execute {
            var connection: HttpURLConnection? = null
            var accepted = false
            try {
                connection = (dest.toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 6000
                    readTimeout = 6000
                    instanceFollowRedirects = false
                    useCaches = false
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "HDB-Install-Diagnostics/1")
                    setFixedLengthStreamingMode(payloadBytes.size)
                }
                connection.outputStream.use { it.write(payloadBytes) }
                accepted = connection.responseCode in 200..299
            } catch (_: Exception) {
                accepted = false
            } finally {
                connection?.disconnect()
            }
            if (accepted) {
                synchronized(lock) {
                    val ctx = context
                    reviewState = reviewState.copy(submitted = true)
                    if (ctx != null) writeReviewState(ctx, reviewState)
                    publishStatus()
                }
            }
            mainHandler.post { onResult(accepted) }
        }
    }

    fun setAllowed(allowed: Boolean): Boolean {
        synchronized(lock) {
            val ctx = context ?: return false
            if (!allowed) {
                generation++
                state = null
                worker.queue.clear()
                active?.disconnect()
                active = null
                startupQueued = false
                crashQueued = false
                foregroundAt = 0L
                errorAt = 0L
                val currentEndpoint = endpoint
                choiceMade = if (currentEndpoint != null) {
                    runCatching {
                        writeChoice(ctx, TelemetryProtocol.Choice(currentEndpoint.toString(), null, false, persistedProfileId))
                    }.onFailure { runCatching { storage(ctx).delete() } }.isSuccess
                } else {
                    runCatching { storage(ctx).delete() }
                    false
                }
                publishStatus()
                return false
            }
            val verifiedEndpoint = endpoint ?: return false
            if (state != null) return true
            val profileId = persistedProfileId ?: TelemetryProtocol.newProfileId().also { persistedProfileId = it }
            val newState = State(verifiedEndpoint.toString(), TelemetryProtocol.newInstallId(), profileId)
            if (runCatching { save(ctx, newState) }.isFailure) {
                publishStatus()
                return false
            }
            generation++
            state = newState
            choiceMade = true
            publishStatus()
        }
        foreground()
        return true
    }

    /** Once per process startup; heartbeat no more than once per day per foregrounded process. */
    fun foreground() = synchronized(lock) {
        if (state == null || endpoint == null) return@synchronized
        val now = SystemClock.elapsedRealtime()
        if (!startupQueued) {
            startupQueued = true
            foregroundAt = now
            enqueue("startup")
        } else if (now - foregroundAt >= TimeUnit.DAYS.toMillis(1)) {
            foregroundAt = now
            enqueue("heartbeat", features = currentHeartbeatFeatures())
        }
        if (state?.crash == true && !crashQueued) {
            crashQueued = true
            enqueue("error", "CRASH", pendingCrash = true)
        }
    }

    private fun currentHeartbeatFeatures(): List<String> =
        TelemetryProtocol.normalizeFeatures(listOf(themeFeature, DESIGN_VERSION_FEATURE))

    /** Fixed safe code only (not the text, throwable, URL or traceback). */
    fun recordError(code: String) = synchronized(lock) {
        if (code !in TelemetryProtocol.allowedErrors) return@synchronized
        recentErrorCode = code
        publishStatus()
        if (state == null) return@synchronized
        val now = SystemClock.elapsedRealtime()
        if (errorAt != 0L && now - errorAt < TimeUnit.HOURS.toMillis(1)) return@synchronized
        errorAt = now
        enqueue("error", code)
    }

    private fun enqueue(
        event: String,
        code: String? = null,
        pendingCrash: Boolean = false,
        features: List<String> = emptyList()
    ) {
        val consent = state ?: return
        val dest = endpoint ?: return
        val token = generation
        val body = TelemetryProtocol.payload(
            version = version,
            id = consent.id,
            event = event,
            code = code,
            profileId = consent.profileId,
            cpu = cpuSlug,
            gpu = null,
            ramGb = ramGb,
            features = if (event == "heartbeat") features else emptyList()
        )?.toByteArray(Charsets.UTF_8) ?: return
        worker.execute {
            var connection: HttpURLConnection? = null
            var accepted = false
            try {
                synchronized(lock) {
                    if (token != generation || state?.id != consent.id) return@execute
                    val c = dest.toURL().openConnection() as HttpURLConnection
                    c.apply {
                        requestMethod = "POST"
                        connectTimeout = 4000
                        readTimeout = 4000
                        instanceFollowRedirects = false
                        useCaches = false
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("User-Agent", "HDB-Install-Diagnostics/1")
                        setFixedLengthStreamingMode(body.size)
                    }
                    active = c
                    connection = c
                }
                val conn = connection ?: return@execute
                // Recheck immediately before initiating the request.
                synchronized(lock) { if (token != generation || state?.id != consent.id) return@execute }
                conn.outputStream.use { it.write(body) }
                accepted = conn.responseCode in 200..299
            } catch (_: Exception) {
                // Intentionally offline-first, no retries or error logs containing data.
            } finally {
                connection?.disconnect()
                synchronized(lock) {
                    if (active == connection) active = null
                    if (pendingCrash && token == generation && state?.id == consent.id) {
                        crashQueued = false
                        if (accepted) {
                            val cleared = state!!.copy(crash = false)
                            val ctx = context
                            if (ctx != null && runCatching { save(ctx, cleared) }.isSuccess) state = cleared
                        }
                    }
                }
            }
        }
    }
}
