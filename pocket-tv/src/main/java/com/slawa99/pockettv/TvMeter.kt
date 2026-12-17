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
        private const val MS = 1_000_000L
        private const val GAP_NS = 500 * MS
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
    private var firstFrame = 0L
    private var lastFrame = 0L
    private var frames = 0
    private var cadenceAt = 0L
    private var cadenceCount = 0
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
        if (firstFrame > 0) resets++
        seconds = 0
        firstFrame = 0L
        stableMs = 0L
        frames = 0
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
        if (now - lastPoll > 2500) {
            reset()
            bufferingSince = -1L
        }
        lastPoll = now
        val elapsed = now - began
        if (s.front.isNotBlank() && s.front != YOUTUBE) return finish("pause", "открыт другой экран")

        // Only a sustained BUFFERING state belonging to this specific launch
        // is strong enough to blame a stall. A login screen, an error dialog,
        // missing frame counters or an ad must not reject a candidate.
        val current = s.front == YOUTUBE && s.session && !s.ad &&
            (s.updated <= 0 || s.updated in began..now) && matches(s)
        if (s.ad || s.error || current && s.frames.isNotEmpty()) cannotInferSupport = true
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
        if (elapsed > VideoMeter.LIMIT_MS || startup == 0L && elapsed > VideoMeter.START_MS)
            return finish("unknown", reason)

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
            reset()
            reason = problem
            if (buffering || s.ad) {
                missingSince = -1L
                return null
            }
            return missing(now)
        }

        // SurfaceFlinger's ring may wrap, repeat old rows or contain pending
        // timestamps. Only actual, fresh presentations after launch count.
        if (layer != s.layer) {
            reset()
            layer = s.layer
            lastFrame = 0L
        }
        val fresh = s.frames.asSequence()
            .filter { it > lastFrame && it <= nano && nano - it <= minOf(elapsed, 2500L) * MS }
            .distinct().sorted().toList()
        if (fresh.isEmpty() || nano - fresh.last() > GAP_NS) {
            if (firstFrame > 0 && nano - lastFrame > GAP_NS) reset()
            reason = "нет свежих кадров"
            return missing(now)
        }

        // A single unchanging snapshot is normal. If the player does send
        // updates, reject drift from the anchor, not just individual seeks.
        if (s.position >= 0 && s.updated > 0) {
            if (anchorUpdate > 0 && (s.updated < anchorUpdate ||
                    kotlin.math.abs((s.position - anchorPosition) - (s.updated - anchorUpdate)) > 2000L))
                reset()
            if (anchorUpdate < 0) {
                anchorUpdate = s.updated
                anchorPosition = s.position
            }
        }
        for (frame in fresh) {
            if (firstFrame > 0 && frame - lastFrame > GAP_NS) reset()
            lastFrame = frame
            frames++
            // Rapid frames before a stall cannot subsidise sparse refreshes
            // later in the same interval. Both test clips exceed 10 fps.
            if (firstFrame > 0 && frame - cadenceAt >= 1000 * MS) {
                if (frames - cadenceCount < 10) reset()
                cadenceAt = frame
                cadenceCount = frames
            }
        }
        // A single refreshed poster or the occasional UI repaint is not a
        // video. Start the observed interval at this poll, never retroactively.
        if (firstFrame == 0L) {
            if (elapsed <= 0 || fresh.size < 3) {
                reason = "слишком мало кадров"
                return missing(now)
            }
            if (startup == 0L) startup = elapsed
            stableMs = elapsed
            firstFrame = lastFrame
            cadenceAt = lastFrame
            cadenceCount = 0
            frames = 0
        }
        missingSince = -1L
        reason = "идёт видео"
        val spanMs = minOf(elapsed - stableMs, (lastFrame - firstFrame) / MS)
        seconds = (spanMs / 1000).toInt().coerceIn(0,20)
        best = maxOf(best, seconds)
        if (seconds < 20) return null
        if (frames < 200) return finish("unknown", "недостаточная частота кадров")
        return finish("pass", "воспроизведение подтверждено")
    }

    private fun missing(now: Long): String? {
        if (missingSince < 0) missingSince = now
        return if (now - missingSince >= MISSING_MS) finish("unknown", reason) else null
    }

    fun report() = "YouTube · $reason · лучший отрезок $best с · сбросов $resets · попытка ${(lastPoll - began) / 1000} с"
}
