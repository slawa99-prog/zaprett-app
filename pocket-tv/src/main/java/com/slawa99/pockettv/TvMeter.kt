package com.slawa99.pockettv

/**
 * Read-only evidence from a single launch of the TV client. PlaybackState can be
 * extrapolated even when the picture is frozen. It is a gate, never our clock.
 * Position and metadata are not logged. Frame times use CLOCK_MONOTONIC, whereas
 * the session update and the time budget use elapsedRealtime (includes sleep).
 */
internal class TvMeter(val began: Long, val clip: Int) {
    companion object {
        private const val YOUTUBE = "com.google.android.youtube.tv"
        private const val MISSING_MS = 14_000L
        private val punctuation = Regex("[^a-z0-9]+")
    }

    var startup = 0L; private set
    var stableMs = 0L; private set
    var resets = 0; private set
    var seconds = 0; private set
    private var best = 0
    private var reason = "ожидание плеера"
    private var lastPoll = began
    private var lastCapture = -1L
    private var maxInterval = 0L
    private var missingPlayer = 0
    private var sessions = 0
    private var sparseReads = 0
    private var longReplies = 0
    private var unverified = false
    private var atStartLimit = false
    // "No start" means we could not see a session during the launch
    // window. It says nothing about the network or sign-in status.
    val noLaunch get() = terminal == "unknown" && atStartLimit && startup == 0L &&
        confirmed == 0 && sessions == 0 && missingPlayer >= 3
    val observedSeconds get() = best
    private val shown = TvFrames.Timeline("SF")
    private val ready = TvFrames.Timeline("буферы")
    private val composer = TvFrames.Counter("AM-VC")
    private val display = TvFrames.Counter("AM-out")
    private val output = TvFrames.Counter("AM-new")
    private val decoder = TvFrames.Counter("AM-dec")
    private val clocks = listOf(shown, composer, display, output, ready, decoder)
    private var source: TvFrames? = null
    private var previousPip = -1L
    private var displaySeen = false
    private var outputSeen = false
    private var confirmed = 0
    private var polls = 0
    private var slowest = 0L
    private var maxDelivery = 0L
    private var received = 0
    private var hardwareReads = 0
    private var sourceLabel = "—"
    private var layer = ""
    private var anchorPosition = -1L
    private var anchorUpdate = -1L
    private var bufferingSince = -1L
    private var missingSince = -1L
    private var terminal: String? = null
    private var noCountersSince = -1L
    private var noCountersPolls = 0
    private var cannotInferSupport = false
    // Expose an unsupported counter path only for the requested video in a
    // fresh, sustained PLAYING state. A stale ring or a stalled stream isn't it.
    val unsupported get() = terminal == "unknown" && !cannotInferSupport &&
        noCountersSince >= 0 && noCountersPolls >= 5 && lastPoll - noCountersSince >= 5000

    // Android TV may expose only the description, with no mediaId or duration.
    // Reject a conflicting ID and avoid matching a channel or an arbitrary title.
    private fun matches(s: TvSample): Boolean {
        val expected = CoverProbe.ids.getOrNull(clip) ?: return false
        val durationRange = if (clip == 0) 630_000L..638_000L else 1_340_000L..1_348_000L
        if (s.duration > 0 && s.duration !in durationRange) return false
        if (s.mediaId.isNotBlank()) return s.mediaId == expected
        val title = s.title.take(180).lowercase().replace(punctuation, " ").trim()
        return when (clip) {
            0 -> title.startsWith("big buck bunny 60fps 4k") ||
                title.startsWith("big buck bunny 60 fps 4k")
            1 -> title.startsWith("youtube developers live embedded web player customization")
            else -> false
        }
    }

    private fun reset() {
        if (source != null) resets++
        source = null
        unverified = false
        seconds = 0
        stableMs = 0L
        clocks.forEach { it.reset() }
        previousPip = -1L
        anchorPosition = -1L
        anchorUpdate = -1L
    }

    private fun finish(result: String, note: String): String {
        reason = note
        terminal = result
        return result
    }

    fun tick(s: TvSample, now: Long, nano: Long): String? {
        terminal?.let { return it }
        if (now < lastPoll || nano <= 0) return finish("unknown", "сбой часов")
        polls++
        slowest = maxOf(slowest,now - lastPoll)
        val delivery = if (s.capturedMs < 0) 0L else now - s.capturedMs
        val timed = s.capturedMs >= 0 && delivery in -20L..2000L && s.capturedMs+20 >= began
        val captured = if (timed) minOf(now,s.capturedMs) else now
        val interval = if (timed && lastCapture >= 0) captured-lastCapture else now-lastPoll
        val limit = if (timed && lastCapture >= 0) 4000L else 2500L
        // This is the last probe, not just the last PLAYING probe. A run
        // of BUFFERING samples must still have a measurable duration.
        lastCapture = if (timed) captured else -1L
        if (interval > maxInterval) maxInterval = interval
        if (interval > limit || interval < 0) {
            sparseReads++
            reset()
            bufferingSince = -1L
        }
        lastPoll = now
        val elapsed = captured - began
        if (s.front == YOUTUBE) {
            if (s.session) sessions++ else missingPlayer++
        }
        if (s.front.isNotBlank() && s.front != YOUTUBE) return finish("pause", "открыт другой экран")

        // Only a sustained BUFFERING state belonging to this specific launch
        // is strong enough to blame a stall. A login screen, an error dialog,
        // missing frame counters or an ad must not reject a candidate.
        val current = s.front == YOUTUBE && s.session && !s.ad &&
            (s.updated <= 0 || s.updated in began..now) && matches(s)
        if (s.ad || s.error || current && (s.frames.isNotEmpty() || s.readyFrames.isNotEmpty() ||
                s.hardware != null)) cannotInferSupport = true
        if (current && s.playing && !s.buffering && !cannotInferSupport) {
            if (noCountersSince < 0) {
                noCountersSince = now
                missingSince = now
            }
            noCountersPolls++
        } else {
            noCountersSince = -1L
            noCountersPolls = 0
        }
        val buffering = current && s.buffering && !s.error
        if (!buffering) bufferingSince = -1L
        else if (bufferingSince < 0) bufferingSince = now
        if (buffering && startup > 0 && now - bufferingSince >= VideoMeter.RECOVERY_MS)
            return finish("stall", "долгая буферизация после старта")
        if (startup == 0L && elapsed > VideoMeter.START_MS && buffering && now - bufferingSince >= 20_000)
            return finish("timeout", "долгая буферизация до старта")
        if (elapsed > VideoMeter.LIMIT_MS || startup == 0L && elapsed > VideoMeter.START_MS) {
            atStartLimit = startup == 0L
            val end = when {
                atStartLimit && sessions == 0 && missingPlayer >= 3 -> "запуск не подтверждён за 35 с"
                best > 0 -> "не набрано 20 с подряд"
                else -> reason
            }
            return finish("unknown", end)
        }

        val problem = when {
            s.front.isEmpty() -> "нет данных об активном окне"
            s.ad -> "реклама"
            !s.session -> "нет данных плеера"
            !current -> "ролик не подтверждён"
            s.error -> return finish("unknown", "ошибка плеера")
            buffering -> "буферизация"
            !s.playing -> "нет воспроизведения"
            s.layer.isBlank() -> "не виден видеослой"
            else -> null
        }
        if (problem != null) {
            if (!current && startup > 0 && !s.ad && s.session && s.playing &&
                s.mediaId.isNotBlank() && s.mediaId != CoverProbe.ids.getOrNull(clip))
                return finish("pause", "открыт другой ролик")
            // Allow one incomplete media_session dump only if the next
            // snapshot of the same layer proves the entire frame interval.
            // Never score, advance the clock or use hardware alone while blind.
            if (!unverified && !s.session && s.front == YOUTUBE && !s.ad && !s.error &&
                    !s.buffering && shown.moving && layer.isNotBlank() && layer == s.layer) {
                unverified = true
                reason = problem
                return null
            }
            reset()
            reason = problem
            if (buffering || s.ad) {
                missingSince = -1L
                return null
            }
            // YouTube often has no active MediaSession until the first frame.
            // Give it the same full startup budget as explicit buffering.
            if (startup == 0L && (!s.session || current && !s.playing)) return null
            return missing(now)
        }

        confirmed++
        // Cold app startup must not eat the frame-observation window.
        if (confirmed == 1) missingSince = now
        if (layer != s.layer) {
            reset()
            layer = s.layer
            shown.newLayer()
            ready.newLayer()
            displaySeen = false
            outputSeen = false
        }
        // Some players publish position once. A repeated unchanged snapshot is
        // not positive evidence. When updates do arrive, check for seeks/drift.
        if (s.position >= 0 && s.updated > 0) {
            if (anchorUpdate > 0 && (s.updated < anchorUpdate ||
                    kotlin.math.abs((s.position - anchorPosition) - (s.updated - anchorUpdate)) > 2000L))
                reset()
            if (anchorUpdate < 0) {
                anchorUpdate = s.updated
                anchorPosition = s.position
            }
        }

        if (s.capturedMs >= 0 && !timed) {
            longReplies++
            reset()
            reason = "задержка измерения"
            return missing(now)
        }
        maxDelivery = maxOf(maxDelivery,delivery)
        if (s.frames.isNotEmpty()) received++
        val lag = delivery.coerceAtLeast(0)
        // The frame ages use nanoTime at receipt. Startup and the measured
        // window use the boot timestamp taken *at capture*, not su delivery.
        shown.sample(s.frames,now-began,nano,lag)
        ready.sample(s.readyFrames,now-began,nano,lag)
        if (unverified) {
            unverified = false
            clocks.drop(1).forEach { it.reset() }
        }

        val h = s.hardware
        if (h != null) hardwareReads++
        // Do not attribute a PiP stream or an ambiguous multi-decoder
        // sample to the foreground clip. Require a sequence of live deltas.
        val pip = h?.pip ?: -1L
        val primary = h?.takeUnless { pip >= 0 && previousPip >= 0 && previousPip != pip }
        previousPip = pip
        // A 3 s read delay alone is not a pause. Each output counter must
        // prove its own 20 s, and cannot override a visible SF freeze.
        if (displaySeen && !shown.outputMoving) {
            composer.reset()
            display.reset()
            output.reset()
        }
        composer.sample(primary?.composer ?: -1, captured, elapsed, timed)
        display.sample(primary?.display ?: -1, captured, elapsed, timed)
        output.sample(primary?.newFrames ?: -1, captured, elapsed, timed)
        decoder.sample(primary?.decoded ?: -1, captured, elapsed, timed)
        // If a valid presentation clock was available, an advancing decoder
        // or producer alone cannot turn a frozen picture into a pass.
        // Even when every ring rolls over before the next read, one
        // full second of visible output establishes a presentation clock.
        // If that clock then stops, a decoder cannot conceal the freeze.
        if (shown.duration >= 1000 || shown.sampledSecond) displaySeen = true
        if (clocks.dropLast(1).any { it.duration >= 1000 }) outputSeen = true
        val eligible = when {
            displaySeen && timed && shown.outputMoving -> listOf(shown,composer,display,output)
            displaySeen -> listOf(shown)
            outputSeen -> clocks.dropLast(1)
            else -> clocks
        }
        val active = eligible.filter { it.moving }.maxByOrNull { it.duration }
        if (source != null && (active == null || active.start != stableMs && active.duration == 0L)) resets++
        source = active
        if (active == null) {
            seconds = 0
            stableMs = 0
            reason = "нет свежих кадров"
            // A TV can expose a still launch surface before its hardware
            // pipeline starts. Give it the whole startup budget.
            if (startup == 0L && cannotInferSupport) return null
            return missing(now)
        }
        missingSince = -1L
        stableMs = active.start
        if (startup == 0L || stableMs < startup) startup = stableMs
        sourceLabel = active.label
        reason = "идёт видео"
        seconds = (active.duration / 1000).toInt().coerceIn(0,20)
        best = maxOf(best, seconds)
        if (seconds < 20) return null
        return finish("pass", "воспроизведение подтверждено")
    }

    private fun missing(now: Long): String? {
        if (missingSince < 0) missingSince = now
        return if (now - missingSince >= MISSING_MS) finish("unknown", reason) else null
    }

    fun report() = "YouTube · $reason · $sourceLabel · лучший отрезок $best с · сбросов $resets" +
        " · попытка ${(lastPoll - began) / 1000} с · замеры $confirmed/$polls SF $received AM $hardwareReads" +
        " · сессий $sessions · шаг $slowest/$maxInterval мс · ответ $maxDelivery мс · разрывов $sparseReads/$longReplies"
}
