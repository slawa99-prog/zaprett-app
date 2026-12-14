package com.slawa99.pockettv

internal data class VideoMark(val name: String, val status: String, val startMs: Long = 0, val detail: String = "") {
    val passed get() = status == "pass" && startMs in 1..35_000
    fun description() = when (status) {
        "pass" -> "Видео: 20 с без остановок · старт за " + java.lang.String.format(java.util.Locale.US, "%.1f", startMs / 1000.0) + " с"
        "stall" -> "Видео остановилось или буферизовалось"
        "player_error" -> "Плеер не воспроизвёл видео с этой стратегией (ошибка 5)"
        "no_service" -> "Сервис не запустился с этой стратегией"
        else -> "Видео не начало воспроизводиться за отведённое время"
    }
}

internal sealed interface VideoDecision {
    data object Continue : VideoDecision
    data class Apply(val winner: VideoMark) : VideoDecision
    data class KeepOriginal(val passes: Int) : VideoDecision
}

internal object VideoRank {
    const val GROUP = 5
    const val MIN_PASSES = 5
    private fun eligible(r: ProbeResult, m: ModuleInfo) =
        r.status == "OK" && r.total > 0 && r.name in m.strategyNames && PocketProtocol.safeName(r.name)
    fun hasCandidates(s: TestSnapshot, m: ModuleInfo) =
        s.completeForVideo && s.matches(m) && s.results.any { eligible(it, m) }
    fun candidates(s: TestSnapshot, m: ModuleInfo): List<String> =
        if (!s.completeForVideo || !s.matches(m)) emptyList()
        else s.ranked.asSequence().filter { eligible(it, m) }.map { it.name }.distinct().toList()
    // Reuse a complete YouTube rating after an interruption only on an
    // explicit request. This never satisfies the automatic launch condition.
    fun reusable(s: TestSnapshot, m: ModuleInfo): Boolean =
        s.id.isNotBlank() && s.status in setOf("completed", "interrupted") &&
            s.profile == "youtube" && !s.cancelRequested && s.restore != "failed" &&
            s.total > 0 && s.completed == s.total && s.matches(m) &&
            s.results.all { it.name in m.strategyNames && PocketProtocol.safeName(it.name) &&
                it.status in setOf("OK", "SKIP") && it.httpOk in 0..it.httpTotal &&
                it.tls12Ok in 0..it.tls12Total && it.tls13Ok in 0..it.tls13Total } &&
            s.results.distinctBy { it.name }.size == s.total && s.results.any { eligible(it, m) }

    fun manualCandidates(s: TestSnapshot, m: ModuleInfo): List<String> {
        if (s.active || m.catalogId.isBlank() || m.selected !in m.strategyNames) return emptyList()
        if (reusable(s, m)) return s.ranked.filter { eligible(it, m) }.map { it.name }
        // No trusted ranking. Test the selected strategy first, then the live catalog.
        return (listOf(m.selected) + m.strategies).filter { PocketProtocol.safeName(it) }.distinct()
    }
    // Recovery is a short health check. It never replaces a five-pass comparison.
    fun recoveryCandidates(s: TestSnapshot, m: ModuleInfo, confirmed: String,
        history: List<VideoMark>, previous: String): List<String> {
        if (s.active || m.catalogId.isBlank() || m.selected !in m.strategyNames ||
            !PocketProtocol.safeName(m.selected)) return emptyList()
        val known = listOf(m.selected, confirmed, previous) + winners(history).map { it.name }
        val rated = if (reusable(s,m)) s.ranked.filter { it.ok > 0 && eligible(it,m) }.map { it.name } else emptyList()
        return (known + rated).asSequence().filter { it in m.strategyNames && PocketProtocol.safeName(it) }
            .distinct().take(5).toList()
    }

    fun recoveryDecision(rows: List<VideoMark>, count: Int): VideoDecision {
        val working = rows.firstOrNull { it.passed }
        return when {
            working != null -> VideoDecision.Apply(working)
            rows.size >= count -> VideoDecision.KeepOriginal(0)
            else -> VideoDecision.Continue
        }
    }

    // Rows follow the saved network ranking. Stable sorting retains that order on a tie.
    fun winners(rows: List<VideoMark>) = rows.filter { it.passed }.distinctBy { it.name }.sortedBy { it.startMs }

    fun decide(rows: List<VideoMark>, count: Int): VideoDecision {
        val exhausted = rows.size >= count
        if (!exhausted && (rows.isEmpty() || rows.size % GROUP != 0)) return VideoDecision.Continue
        val passed = winners(rows)
        return when {
            passed.size >= MIN_PASSES -> VideoDecision.Apply(passed.first())
            exhausted -> VideoDecision.KeepOriginal(passed.size)
            else -> VideoDecision.Continue
        }
    }
}

// Wall time AND the media playhead must both advance. A first frame, a seek,
// a buffering state, cached metadata or a frozen PLAYING state is not a pass.
internal class VideoMeter(val began: Long) {
    private var positionAt = -1L
    private var lastPosition = -1.0
    private var first = -1L
    private var moved = -1L
    private var mediaSeconds = 0.0
    var startup = 0L; private set
    val seconds: Int get() = mediaSeconds.toInt().coerceIn(0, 20)
    private var interruptionsAtStart = 0
    fun sample(now: Long, state: Int, pos: Double, interruptions: Int = 0): String? {
        // Check these BEFORE a late callback can credit a jump or erase a freeze.
        if (first < 0 && now - began > 35_000) return "timeout"
        if (first >= 0 && (now - moved >= 2500 || state != 1 || interruptions != interruptionsAtStart)) return "stall"
        if (!pos.isFinite() || pos < 0) return null
        // Some WebViews report the same timestamp on multiple polls, then deliver
        // a one-second jump. Compare with wall time since the last *change*, not
        // since the last poll. A real seek still cannot earn playback credit.
        if (positionAt < 0) { positionAt = now; lastPosition = pos }
        val dt = now - positionAt
        val delta = pos - lastPosition
        if (delta > 0.001 || delta < -0.001) {
            if (state == 1 && dt > 0 && delta > 0 && delta <= dt / 1000.0 + 0.75) {
                if (first < 0) { first = now; startup = now - began; interruptionsAtStart = interruptions }
                else mediaSeconds += delta
                moved = now
            } else if (first >= 0 && (delta < -0.25 || delta > dt.coerceAtLeast(0) / 1000.0 + 0.75)) {
                return "stall"
            }
            lastPosition = pos; positionAt = now
        }
        if (first >= 0 && now - first >= 20_000 && mediaSeconds >= 20.0) return "pass"
        if (first < 0 && now - began >= 35_000) return "timeout"
        return if (now - began >= 65_000) "stall" else null
    }
}
