package com.slawa99.pockettv

internal data class VideoMark(val name: String, val status: String, val startMs: Long = 0, val detail: String = "",
    val stableMs: Long = startMs, val resets: Int = 0) {
    val passed get() = status == "pass" && startMs in 1..VideoMeter.START_MS &&
        stableMs in startMs..(VideoMeter.LIMIT_MS - 20_000) && resets >= 0
    // Older builds stored all three outcomes as "unmeasured". Only
    // relabel them for display. Do not change the stored score or queue.
    val missingStart get() = status == "no_start" || (status == "unmeasured" &&
        detail.startsWith("YouTube · нет данных плеера") && "замеры 0/" in detail)
    val noScore get() = status in setOf("unmeasured","no_start","partial")
    private fun incomplete(): String {
        if (missingStart) return "YouTube не подтвердил запуск ролика"
        val best = detail.substringAfter("лучший отрезок ","").substringBefore(' ').toIntOrNull()
        return when {
            best != null && best in 1..19 -> "Подтверждено $best из 20 с подряд · без оценки"
            status == "partial" -> "Видео началось · 20 с подряд не подтверждены"
            else -> "Пропущено · нет точного замера YouTube"
        }
    }
    fun description() = when (status) {
        "pass" -> "Обложки 2/2 · видео 20 с подряд · устойчивый старт за " + java.lang.String.format(java.util.Locale.forLanguageTag("ru"), "%.1f", stableMs / 1000.0) + " с"
        "no_cover" -> "Видео запустилось, но обложки не загрузились"
        "no_start", "partial", "unmeasured" -> incomplete()
        "post_failed" -> "Повторная проверка не пройдена"
        "rejected" -> "Вы отметили сбой в YouTube"
        "stall" -> "Видео не прошло 20 секунд подряд"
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
    private fun eligible(r: ProbeResult) = r.status == "OK" && r.total > 0
    fun hasCandidates(s: TestSnapshot, m: ModuleInfo) =
        !s.archiveOnly && s.completeForVideo && reusable(s, m)
    fun candidates(s: TestSnapshot, m: ModuleInfo): List<String> =
        if (hasCandidates(s, m)) s.ranked.filter(::eligible).map { it.name } else emptyList()

    // A cached rating must satisfy the same checks as a live one. Never rank
    // a subset of a damaged receipt. Manual launch can use the live catalog.
    fun reusable(s: TestSnapshot, m: ModuleInfo): Boolean {
        if (s.id.isBlank() || s.profile != "youtube" || s.total <= 0 ||
            s.completed != s.total || !s.matches(m)) return false
        // Stop may arrive during teardown after the final row. Only a manual
        // video launch can reuse this ranking, after a confirmed rollback.
        when (s.status) {
            "completed", "interrupted" -> if (s.cancelRequested || s.restore == "failed") return false
            "cancelled" -> if (s.restore != "ok" || s.failure.isNotBlank() || s.total != m.strategyNames.size) return false
            else -> return false
        }
        val seen = HashSet<String>(s.total)
        var found = false
        for (r in s.results) {
            if (r.name !in m.strategyNames || !PocketProtocol.safeName(r.name) || !seen.add(r.name) ||
                (r.status != "OK" && r.status != "SKIP") ||
                r.httpTotal !in 0..100_000 || r.httpOk !in 0..r.httpTotal ||
                r.tls12Total !in 0..100_000 || r.tls12Ok !in 0..r.tls12Total ||
                r.tls13Total !in 0..100_000 || r.tls13Ok !in 0..r.tls13Total) return false
            if (eligible(r)) found = true
        }
        return found
    }

    fun manualCandidates(s: TestSnapshot, m: ModuleInfo): List<String> {
        if (s.active || m.catalogId.isBlank() || m.selected !in m.strategyNames) return emptyList()
        if (reusable(s, m)) return s.ranked.filter(::eligible).map { it.name }
        // No trusted ranking. Test the selected strategy first, then the live catalog.
        return (listOf(m.selected) + m.strategies).filter { PocketProtocol.safeName(it) }.distinct()
    }
    // History is a scheduling hint only. Preserve every network tier and
    // require fresh video, covers and the post-apply check on every run.
    fun order(base: List<String>, s: TestSnapshot, m: ModuleInfo, last: VideoRun?): List<String> {
        if (base.isEmpty() || !hasCandidates(s,m)) return base
        val prev = last?.takeIf { !it.needsFreshVideo && it.phase == "done" && !it.repair &&
            it.catalog == s.catalogId && it.rows.any { row -> row.name == it.winner && row.passed } }
        val tried = prev?.rows?.mapTo(hashSetOf()) { it.name }.orEmpty()
        val previousIndex = prev?.queue?.withIndex()?.associate { it.value to it.index }.orEmpty()
        val scores = s.results.associateBy { it.name }
        val buckets = base.groupBy { name -> scores.getValue(name).let { it.fraction to it.ok } }
        return buckets.values.flatMap { group ->
            val priority = listOfNotNull(m.selected, prev?.winner).distinct().filter { it in group }
            fun family(name: String): String {
                val id = scores.getValue(name).videoFamily
                return if (id in 1..1000) "profile/$id" else "name/" + name.removeSuffix("_z2")
            }
            val families = priority.mapTo(hashSetOf(), ::family)
            val rest = group.filterNot { it in priority }.sortedWith(
                compareBy<String> { it in tried }.thenBy { previousIndex[it] ?: Int.MAX_VALUE })
            val (unique, siblings) = rest.partition { families.add(family(it)) }
            priority + unique + siblings
        }
    }

    // A paused run must keep its exact queue, even when it replaced
    // the previous winner in storage. Reject changed membership or tiers.
    fun validQueue(queue: List<String>, s: TestSnapshot, m: ModuleInfo): Boolean {
        val base = manualCandidates(s,m)
        if (base == queue) return true
        if (!hasCandidates(s,m) || queue.size != base.size || queue.toSet() != base.toSet()) return false
        val scores = s.results.associateBy { it.name }
        return base.indices.all { i ->
            val a = scores.getValue(base[i])
            val b = scores.getValue(queue[i])
            a.ok == b.ok && a.fraction == b.fraction
        }
    }

    // Recovery is a short health check. It never replaces a five-pass comparison.
    fun recoveryCandidates(s: TestSnapshot, m: ModuleInfo, confirmed: String,
        history: List<VideoMark>, previous: String): List<String> {
        if (s.active || m.catalogId.isBlank() || m.selected !in m.strategyNames ||
            !PocketProtocol.safeName(m.selected)) return emptyList()
        val known = listOf(m.selected, confirmed, previous) + winners(history).map { it.name }
        val rated = if (s.status != "cancelled" && reusable(s,m)) s.ranked.filter { it.ok > 0 && eligible(it) }.map { it.name } else emptyList()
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

    // Prefer a clean start, then the time to the start of the actual
    // uninterrupted interval. A fast first frame before a stall cannot win.
    fun winners(rows: List<VideoMark>) = rows.filter { it.passed }.distinctBy { it.name }
        .sortedWith(compareBy<VideoMark> { it.resets > 0 }.thenBy { it.stableMs }.thenBy { it.resets })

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

// Keep the initial startup time for ranking, but qualify only one continuous
// playback window. The player's first few seconds often trigger a rebuffer.
internal class VideoMeter(val began: Long) {
    companion object {
        const val START_MS = 35_000L
        const val RECOVERY_MS = 10_000L
        const val LIMIT_MS = 65_000L
        private const val GAP_MS = 2_500L
    }

    private var positionAt = -1L
    private var lastPosition = 0.0
    private var motionAt = -1L
    private var windowAt = -1L
    private var windowPosition = 0.0
    private var lastInterruptions = 0
    private var lastBreak = ""
    var startup = 0L; private set
    var seconds = 0; private set
    val stableMs get() = if (windowAt >= 0) windowAt - began else 0L
    var best = 0; private set
    var resets = 0; private set
    val recovering get() = motionAt >= 0 && windowAt < 0

    private fun resetWindow(why: String) {
        if (windowAt < 0) return
        windowAt = -1
        seconds = 0
        resets++
        lastBreak = why
    }

    fun deadline(now: Long): String? = when {
        motionAt < 0 && now - began > START_MS -> "timeout"
        motionAt >= 0 && (now - motionAt >= RECOVERY_MS || now - began > LIMIT_MS) -> "stall"
        else -> null
    }

    fun sample(now: Long, state: Int, pos: Double, interruptions: Int = 0): String? {
        // Check before accepting a late sample so an expired freeze can't be erased.
        deadline(now)?.let { return it }
        val valid = pos.isFinite() && pos >= 0
        when {
            state != 1 -> resetWindow(if (state == 3) "буферизация" else "состояние $state")
            !valid -> resetWindow("нет позиции")
            interruptions != lastInterruptions -> resetWindow("пауза между замерами")
            motionAt >= 0 && now - motionAt >= GAP_MS -> resetWindow("позиция не двигалась")
        }
        lastInterruptions = interruptions
        if (!valid) {
            positionAt = -1
            return null
        }
        // Some TV WebViews report time in whole seconds. Measure the jump
        // since the last changed reading, not since the last poll.
        val elapsed = now - positionAt
        val delta = pos - lastPosition
        val baseline = positionAt < 0 || state != 1
        if (!baseline && elapsed > 0) {
            if (delta < -0.25 || delta > elapsed / 1000.0 + 0.75) {
                resetWindow("скачок позиции")
            } else if (delta > 0.001) {
                if (motionAt < 0) startup = now - began
                motionAt = now
                // Some players keep reporting PLAYING during short freezes.
                // Several small freezes or repeated seeks must not add up to
                // a pass. Allow coarse timestamps and normal polling jitter.
                if (windowAt >= 0 && kotlin.math.abs((now - windowAt) - (pos - windowPosition) * 1000.0) > GAP_MS)
                    resetWindow("расхождение времени и позиции видео")
                if (windowAt < 0) {
                    // A resumed clock establishes a new baseline. Never credit
                    // the buffered interval or add the two fragments together.
                    windowAt = now
                    windowPosition = pos
                }
                val wall = now - windowAt
                val media = pos - windowPosition
                seconds = minOf(wall / 1000.0, media).toInt().coerceIn(0, 20)
                best = maxOf(best, seconds)
                if (seconds == 20 && startup in 1..START_MS) return "pass"
            }
        }
        if (baseline || delta > 0.001 || delta < -0.25) {
            lastPosition = pos
            positionAt = now
        }
        return null
    }

    fun report(now: Long, state: Int, ready: Boolean): String = buildString {
        if (motionAt < 0) {
            append(if (!ready) "Плеер не загрузился" else if (state == 3) "Буферизация до старта" else "Нет движения видео")
        } else {
            append("Лучший отрезок $best с, сбросов $resets")
            if (lastBreak.isNotEmpty()) append(", $lastBreak")
            if (recovering) append(", ожидание ${(now - motionAt) / 1000} с")
        }
        append(". Состояние $state, попытка ${(now - began) / 1000} с.")
    }
}
