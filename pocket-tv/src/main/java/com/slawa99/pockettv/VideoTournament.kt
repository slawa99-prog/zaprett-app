package com.slawa99.pockettv

import android.content.Context
import android.os.Handler
import java.util.UUID
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject

internal data class VideoWaitStep(val title: String, val hint: String)

internal data class VideoRun(val id: String, val catalog: String, val original: String, val wasOn: Boolean,
    val queue: List<String>, val network: Long, val rows: List<VideoMark> = emptyList(), val phase: String = "ready",
    val owned: String = "", val token: String = "", val message: String = "", val winner: String = "", val clip: Int = 0, val firstClipError: String = "",
    // null = automatic (requires a completed network session), "" = no live session
    val directSession: String? = null, val catalogOnly: Boolean = false,
    val repair: Boolean = false, val observeOnly: Boolean = false, val exhausted: Boolean = false,
    val meterRevision: Int = 3, val confirmClip: Int = -1, val startedBoot: Long = 0L,
    val nativeTv: Boolean = false, val webOnly: Boolean = false, val tvNote: String = "",
    val recheckStartMs: Long = -1L) {
    // A ranking never mixes time measurements from two different clients.
    val playerLabel get() = when {
        nativeTv -> "YouTube"
        webOnly || rows.isNotEmpty() || !inProgress -> "Встроенный тест"
        else -> "Автопроверка"
    }
    // Android network handles may be reused after a reboot.
    fun currentFor(boot: Long, activeNetwork: Long) =
        startedBoot != 0L && startedBoot == boot && activeNetwork != 0L && network == activeNetwork
    fun waitStep(stopping: Boolean): VideoWaitStep? {
        if (!inProgress || phase == "recover") return null
        val title = if (repair) "Восстанавливаем YouTube" else "Идёт видеотест"
        val target = owned.ifBlank { original }
        return when {
            phase == "restore" -> VideoWaitStep("Возвращаем прежние настройки", "Ждём завершения операции модуля. Подождите.")
            stopping -> VideoWaitStep("Останавливаем видеотест", "Завершаем текущий шаг. Подождите.")
            phase == "commit" && (confirming || observeOnly) ->
                VideoWaitStep("Завершаем проверку", "Проверяем, что $target включена.")
            phase == "commit" -> VideoWaitStep("Включаем $target", "Подождите, видео откроется ещё раз для проверки.")
            confirming || phase == "recheck" -> VideoWaitStep("Проверяем $target ещё раз", "Подождите, проверяем видео после включения.")
            phase == "switch" -> VideoWaitStep("$title  ·  Включаем $target", when {
                clip == 1 && rows.isEmpty() -> "Подождите, резервный ролик откроется сам."
                nativeTv -> "Подождите, YouTube откроется автоматически."
                else -> "Подождите, ролик откроется автоматически."
            })
            phase == "playing" -> VideoWaitStep("$title  ·  $target", "Подождите, проверяем воспроизведение и обложки.")
            passCount >= VideoRank.MIN_PASSES -> VideoWaitStep(title, "Сравниваем результаты. Подождите.")
            else -> VideoWaitStep(title, "Готовим следующую проверку. Подождите.")
        }
    }
    val confirming get() = confirmClip >= 0
    // Older builds stored a generic Magisk error even for a busy module.
    val recoveryHint get() = when {
        message.contains("Предыдущая операция") || message.contains("Модуль занят") ->
            "Модуль занят. Если это повторяется, перезагрузите приставку."
        message.startsWith("Возврат настроек не завершён.") -> message
        else -> "Не удалось вернуть прежние настройки. Можно отменить проверку или повторить возврат."
    }
    val inProgress get() = phase in setOf("ready","switch","playing","commit","recheck","restore","recover")
    // 1.6.0 saved a sign-in hint even for a missing frame clock.
    // Present the actionable reason without rewriting the saved queue.
    val legacyFrameGap get() = phase == "stopped" && rows.isEmpty() && !nativeTv && !webOnly &&
        tvNote.startsWith("YouTube · нет свежих кадров") && message.contains("Проверьте вход в профиль")
    val summaryMessage get() = when {
        legacyFrameGap -> "В прошлой проверке не удалось измерить видео. Запустите «Только видеотест»."
        phase == "stopped" && rows.any { it.missingStart } &&
            message.startsWith("Приставка не передаёт стабильные данные") ->
            "Прошлая проверка не завершена. Повторите только видеотест."
        else -> message
    }
    val passCount by lazy { rows.count { it.passed } }
    val unmeasured by lazy { rows.count { it.noScore } }
    val noStarts by lazy { rows.count { it.missingStart } }
    // A missing measurement belongs to the player, not to the strategy.
    // Skip isolated gaps but never run the whole catalog blind.
    val lostMeasurements get() = nativeTv && !repair && (
        rows.takeLast(3).count { it.status == "unmeasured" && !it.missingStart } == 3 ||
        rows.takeLast(VideoRank.GROUP).count { it.noScore } == VideoRank.GROUP ||
        (passCount == 0 && unmeasured >= VideoRank.GROUP))

    // A prior app may have counted a player-only run with broken thumbnails.
    // The full network snapshot remains reusable, but these marks cannot win.
    val needsFreshVideo get() = meterRevision < 3

    // If the primary clip worked, test an independent clip after the restart.
    // If it already failed a whole group or was blocked, stay on the backup.
    fun recheckAfterCommit() = copy(phase="recheck", confirmClip=1, token="",
        message="Проверяем видео и обложки после включения $owned…")

    fun withResult(mark: VideoMark): VideoRun {
        val updated = rows + mark
        // Only a whole first group with playback failures can trigger this retry.
        // Never mix successful measurements from two clips in the same ranking.
        if (!repair && clip == 0 && updated.size == VideoRank.GROUP &&
            updated.all { it.status in setOf("stall","timeout","player_error","no_start") }) {
            return copy(phase="ready", token="", clip=1, rows=emptyList(),
                message="Пять неудачных попыток. Проверим эту группу на резервном ролике.")
        }
        return copy(phase="ready", token="", rows=updated)
    }

    fun diagnosticText() = buildString {
        val outcome = when {
            nativeTv -> "в YouTube проверку прошли"
            !webOnly && rows.isEmpty() -> "без оценки · прошли"
            else -> "встроенный тест прошли"
        }
        append("$phase · проверено ${rows.size}/${queue.size} · $outcome $passCount")
        if (unmeasured > 0) append(" · без замера $unmeasured")
        if (noStarts > 0) append(" (из них без подтверждения запуска $noStarts)")
        // Old runs kept the last unsuccessful attempt here even after a win.
        // Its diagnostic belongs on that row. Keep genuine fallback notes.
        if (tvNote.isNotEmpty() && !(nativeTv && phase == "done") &&
            rows.none { it.detail.startsWith(tvNote) }) append(" · $tvNote")
        if (phase == "done" && !observeOnly && recheckStartMs >= 0)
            append(" · повторная проверка $winner: 20 с подряд, обложки 2/2, старт за $recheckStartMs мс")
        if (needsFreshVideo) append(" · старый тест без проверки обложек")
        if (clip == 1) append(if (firstClipError.isEmpty()) " · резервный ролик после пяти неудачных попыток" else " · резервный ролик после отказа плеера")
        if (summaryMessage.isNotBlank()) append(" · ").append(summaryMessage)
        if (rows.isNotEmpty()) {
            append("\nРезультаты плеера по порядку проверки:")
            rows.forEachIndexed { i, row ->
                append("\n").append(i + 1).append(". ").append(row.name).append(" — ")
                if (row.passed) {
                    append("20 с без остановок · старт видео за ${row.startMs} мс")
                    if (!needsFreshVideo) append(" · обложки 2/2 · устойчивый старт ${row.stableMs} мс · пауз ${row.resets}")
                }
                else append(row.description())
                if (row.detail.isNotBlank()) append(" · ").append(row.detail)
            }
        }
    }

    fun encode() = JSONObject().put("id", id).put("cat", catalog).put("orig", original).put("on", wasOn)
        .put("nativeTv",nativeTv).put("webOnly",webOnly).put("tvNote",tvNote).put("recheckStartMs",recheckStartMs)
        .put("startedBoot",startedBoot).put("confirmClip",confirmClip).put("meterRevision", meterRevision).put("repair", repair).put("observeOnly", observeOnly).put("exhausted", exhausted)
        .put("direct", directSession).put("catalogOnly", catalogOnly)
        .put("q", JSONArray(queue)).put("net", network).put("p", phase).put("o", owned).put("t", token)
        .put("clip", clip).put("firstClipError", firstClipError).put("msg", message).put("win", winner).put("rows", JSONArray().also { arr -> rows.forEach {
            arr.put(JSONArray().put(it.name).put(it.status).put(it.startMs).put(it.detail).put(it.stableMs).put(it.resets)) } }).toString()
    companion object {
        fun decode(s: String?): VideoRun? {
            if (s.isNullOrEmpty()) return null
            return try { parse(s) } catch (_: org.json.JSONException) { null }
        }
        private fun parse(s: String): VideoRun? {
            val o = JSONObject(s); val q = o.getJSONArray("q"); val a = o.getJSONArray("rows")
            val decoded = VideoRun(o.getString("id"), o.getString("cat"), o.getString("orig"), o.getBoolean("on"),
                (0 until q.length()).map(q::getString), o.getLong("net"), (0 until a.length()).map { i ->
                    val row = a.getJSONArray(i)
                    if (o.optInt("meterRevision",1) >= 3 && row.length() != 6) return null
                    VideoMark(row.getString(0),row.getString(1),row.getLong(2),row.optString(3),
                        row.optLong(4,row.getLong(2)),row.optInt(5,0))
                }, o.getString("p"), o.optString("o"), o.optString("t"), o.optString("msg"), o.optString("win"),o.optInt("clip",0),o.optString("firstClipError"),
                if (o.has("direct")) o.getString("direct") else null, o.optBoolean("catalogOnly"),
                o.optBoolean("repair"), o.optBoolean("observeOnly"), o.optBoolean("exhausted"), o.optInt("meterRevision",1),o.optInt("confirmClip",-1),o.optLong("startedBoot",0L),
                o.optBoolean("nativeTv",false),o.optBoolean("webOnly",a.length() > 0),
                o.optString("tvNote").take(160),o.optLong("recheckStartMs",-1L))
            // A torn checkpoint must never select a strategy or crash startup.
            if (decoded.id.isBlank() || decoded.queue.isEmpty() || (decoded.nativeTv && decoded.webOnly) ||
                (!decoded.nativeTv && !decoded.webOnly && decoded.rows.any { it.passed }) ||
                (decoded.repair && (decoded.queue.first() != decoded.original || !decoded.catalogOnly ||
                    decoded.queue.size > 5 || decoded.network == 0L)) ||
                (decoded.observeOnly && (!decoded.repair || !decoded.wasOn || decoded.owned.isNotEmpty())) ||
                decoded.directSession?.let { it.isNotEmpty() && it != decoded.id } == true ||
                (decoded.catalogOnly && decoded.directSession == null) || decoded.catalog.isBlank() || decoded.clip !in 0..1 ||
                decoded.confirmClip !in -1..1 || decoded.meterRevision !in 1..3 ||
                (decoded.phase == "recheck" && !decoded.confirming) ||
                (decoded.confirming && (decoded.observeOnly || decoded.rows.none { it.passed && it.name == decoded.owned })) ||
                decoded.phase !in setOf("recheck","ready","switch","playing","restore","commit","recover","done","paused","stopped") ||
                decoded.rows.size > decoded.queue.size || decoded.queue.any { !PocketProtocol.safeName(it) } ||
                decoded.queue.distinct().size != decoded.queue.size ||
                decoded.rows.withIndex().any { (index, row) ->
                    row.name != decoded.queue[index] || when (row.status) {
                        "unmeasured","no_start","partial" -> !decoded.nativeTv || decoded.repair || row.startMs != 0L
                        else -> !row.passed &&
                            row.status !in setOf("no_service","timeout","stall","player_error","no_cover","post_failed","rejected")
                    }
                } || (decoded.phase == "done" && decoded.rows.none { it.passed && it.name == decoded.winner })) return null
            return decoded
        }
    }
}

internal data class VideoTicket(val token: String, val name: String, val index: Int, val total: Int, val network: Long, val clip: Int, val passes: Int,
    val repair: Boolean = false, val observeOnly: Boolean = false, val leader: String = "", val finalCheck: Boolean = false)

internal class VideoTournament(context: Context, private val worker: Executor, private val main: Handler,
    private val command: (String, VideoRun, String) -> String, private val changed: (Boolean) -> Unit,
    private val rejected: (String) -> Unit) {
    private val pref = context.getSharedPreferences("video_tournament", Context.MODE_PRIVATE)
    private companion object { val processStamp = -System.currentTimeMillis() }
    // If a vendor hides the boot counter, only trust this process lifetime.
    val bootStamp = runCatching {
        android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT)
    }.getOrNull()?.takeIf { it >= 0 }?.let { it.toLong()+1 } ?: processStamp
    private var ranking = VideoRun.decode(pref.getString("run", null))?.takeUnless { it.repair }
    var lastRepair = VideoRun.decode(pref.getString("repair", null))?.takeIf { it.repair }
        private set
    val run get() = lastRepair?.takeIf { it.inProgress } ?: ranking
    // The full ranking and the quick check coexist. Remember which one ran last,
    // so reopening Home won't hide a recent repair or override a newer comparison.
    var lastEvent: VideoRun? = lastRepair?.takeIf { pref.all["last_repair"] == true }
        private set
    val damagedCheckpoint = (ranking == null && pref.contains("run")) || (lastRepair == null && pref.contains("repair"))
    private var pending = false
    private var stopping = ""
    private var paused = false
    private var restoreRequested = false
    private var host: ((VideoTicket) -> Boolean)? = null
    val isStopping get() = stopping.isNotEmpty()
    // Step clocks are transient. A status refresh or returning from the menu
    // must not restart the timer and no uptime is carried across a reboot.
    var stepStartedAt = android.os.SystemClock.elapsedRealtime()
        private set
    val locksControls get() = run?.inProgress == true
    var armed: String
        get() = pref.getString("armed", "").orEmpty()
        set(value) {
            check(pref.edit().putString("armed", value).putInt("armed_version", BuildConfig.VERSION_CODE)
                .putLong("armed_boot",bootStamp).commit())
        }
    init {
        // Never start applying candidates from a previous installation or boot
        // just because a saved network scan is complete. Keep the results and
        // the independent recovery of any strategy we actually took over.
        if (armed.isNotEmpty() && (pref.getInt("armed_version",0) != BuildConfig.VERSION_CODE ||
                pref.getLong("armed_boot",0L) != bootStamp)) armed = ""
        if (damagedCheckpoint) {
            val edit = pref.edit().remove("armed")
            if (ranking == null) edit.remove("run")
            if (lastRepair == null) edit.remove("repair")
            edit.apply()
        }
        run?.takeIf { locksControls }?.let {
            // Recover a crashed trial once. A failed/interrupted rollback already
            // has an owner and must remain dismissible across process restarts.
            if (it.phase == "recover") return@let
            restoreRequested = it.owned.isNotEmpty() && it.phase != "restore"
            val msg = if (it.repair) "Восстановление прервано. Запустите проверку повторно."
                else "Видеотест прервался. Можно продолжить с сохранёнными результатами."
            store(it.copy(phase = if (it.owned.isEmpty()) "paused" else "recover", message = msg, token = ""))
        }
    }
    private fun store(v: VideoRun, begin: Boolean = false) {
        val edit = pref.edit().putString(if (v.repair) "repair" else "run", v.encode())
        edit.putBoolean("last_repair", v.repair)
        if (begin) edit.remove("armed")
        check(edit.commit()) { "Не удалось сохранить ход видеотеста" }
        if (begin || run?.phase != v.phase || run?.token != v.token) {
            stepStartedAt = android.os.SystemClock.elapsedRealtime()
        }
        if (v.repair) lastRepair = v else ranking = v
        lastEvent = v
    }
    fun attach(h: (VideoTicket) -> Boolean) { host = h }
    fun detach() {
        host = null
        if (locksControls && run?.phase in setOf("ready","switch","recheck")) stop("Проверка видео приостановлена: экран закрыт.", true)
    }
    private fun receipt(s: TestSnapshot) = s.id.ifEmpty { "video-only" }

    fun matches(s: TestSnapshot, m: ModuleInfo) = run?.let { v ->
        !v.needsFreshVideo && !s.active && v.id == receipt(s) && v.catalog == m.catalogId &&
            (v.catalogOnly || s.completeForVideo && s.matches(m) ||
                (s.status == "interrupted" || s.status == "cancelled" && v.directSession != null) &&
                    VideoRank.reusable(s, m))
    } == true
    fun canResume(s: TestSnapshot, m: ModuleInfo, network: Long): Boolean {
        val v = run ?: return false
        return !v.repair && v.phase == "paused" && !v.needsFreshVideo && matches(s,m) && v.currentFor(bootStamp,network) &&
            m.selected == v.original && m.service in setOf("running","stopped") &&
            v.catalogOnly == !VideoRank.reusable(s,m) && VideoRank.validQueue(v.queue,s,m)
    }
    private fun unavailable(m: ModuleInfo, candidates: List<String>, network: Long) = when {
        m.versionCode !in 71..74 -> "Для видеотеста нужен проверенный Pocket 71–74."
        !PocketProtocol.safeName(m.selected) || m.selected !in m.strategyNames ->
            "Не удалось определить текущую стратегию. Обновите состояние модуля в настройках."
        m.service !in setOf("running","stopped","degraded") ->
            "Не удалось проверить состояние обхода. Обновите состояние модуля в настройках."
        candidates.isEmpty() -> "Нет доступных стратегий для видеотеста."
        network == 0L -> "Нет активной сети для проверки видео."
        else -> ""
    }
    private fun begin(v: VideoRun) {
        restoreRequested = false
        stopping = ""
        paused = false
        store(v.copy(startedBoot=bootStamp), begin = true)
        changed(false)
    }

    fun startRepair(s: TestSnapshot, m: ModuleInfo, network: Long, confirmed: String): String? {
        if (locksControls || s.active || (armed.isNotEmpty() && armed == s.id && s.completeForVideo)) return "Дождитесь окончания подбора."
        if (host == null) return "Откройте SV Pocket и запустите восстановление снова."
        if (!m.compatible || m.error.isNotBlank()) return m.error.ifBlank { "Проверьте версию модуля Pocket." }
        val history = ranking?.takeIf { !it.needsFreshVideo && it.catalog == m.catalogId }?.rows.orEmpty()
        val previous = lastRepair?.takeIf { !it.needsFreshVideo && it.catalog == m.catalogId && it.phase == "done" }?.winner.orEmpty()
        val queue = VideoRank.recoveryCandidates(s, m, confirmed, history, previous)
        val why = unavailable(m, queue, network)
        if (why.isNotEmpty()) return why
        begin(VideoRun(receipt(s), m.catalogId, m.selected, m.service != "stopped", queue, network,
            directSession = s.liveSession, catalogOnly = true, repair = true, observeOnly = m.service == "running"))
        return null
    }
    fun armSaved(s: TestSnapshot, m: ModuleInfo, network: Long, fresh: Boolean = false) {
        if (locksControls || s.active) return
        val candidates = VideoRank.order(VideoRank.manualCandidates(s,m),s,m,ranking)
        val why = unavailable(m,candidates,network)
        if (why.isNotEmpty()) { rejected(why); return }
        val v = run
        if (!fresh && v != null && canResume(s,m,network)) {
            begin(v.copy(phase="ready", owned="", message="", token="", wasOn=m.service=="running",
                directSession=s.liveSession))
        } else {
            begin(VideoRun(receipt(s),m.catalogId,m.selected,m.service!="stopped",candidates,network,
                directSession=s.liveSession, catalogOnly=!VideoRank.reusable(s,m)))
        }
    }
    fun cancelPending(session: String): Boolean {
        if (session.isEmpty() || session != armed) return false
        armed = ""
        return true
    }
    // An explicit report from the actual TV app supersedes the embedded test.
    fun rejectPlayback(name: String, catalog: String) {
        if (locksControls) return
        val lastWasRepair = lastEvent?.repair == true
        fun rejected(v: VideoRun?): VideoRun? {
            if (v == null || v.catalog != catalog || v.rows.none { it.name == name && it.passed }) return v
            val winnerFailed = v.winner == name
            return v.copy(rows = v.rows.map { if(it.name == name) VideoMark(name,"rejected") else it },
                phase = if (winnerFailed) "stopped" else v.phase,
                winner = if (winnerFailed) "" else v.winner,
                message = if (winnerFailed) "В YouTube не работают обложки или видео на $name." else v.message)
        }
        val rank = rejected(ranking)
        val repair = rejected(lastRepair)
        val edit = pref.edit()
        if (rank != null && rank !== ranking) edit.putString("run",rank.encode())
        if (repair != null && repair !== lastRepair) edit.putString("repair",repair.encode())
        edit.apply()
        ranking = rank
        lastRepair = repair
        lastEvent = if (lastWasRepair) repair else rank
    }
    fun retryRestore(expected: VideoRun) {
        if (pending || run !== expected || expected.phase != "recover") return
        restoreRequested = true
        changed(false)
    }

    // Only the failed local checkpoint is ours to discard. Do not clear the
    // network history, apply a strategy, release a module lock or stop a worker.
    fun discardRecovery(expected: VideoRun): Boolean {
        if (pending || run !== expected || expected.phase != "recover") return false
        val edit = pref.edit().remove(if (expected.repair) "repair" else "run")
            .remove("armed").remove("armed_version").remove("armed_boot").remove("last_repair")
        if (!edit.commit()) return false
        if (expected.repair) lastRepair = null else ranking = null
        lastEvent = null
        restoreRequested = false
        stopping = ""
        paused = false
        changed(false)
        return true
    }
    fun tick(s: TestSnapshot, m: ModuleInfo, available: Boolean, visible: Boolean, network: Long) {
        if (pending) return
        var v = run
        if (v?.phase == "recover") {
            if (available && restoreRequested) {
                restoreRequested = false
                startRestore(v, true, if (v.repair) "Восстановление прервано." else "Видеотест прерван.")
            }
            return
        }
        if (!available || !visible || host == null) return
        if (!locksControls && armed.isNotEmpty() && armed == s.id && !s.active) {
            val candidates = VideoRank.order(VideoRank.candidates(s,m),s,m,ranking)
            val why = when {
                !s.completeForVideo -> { armed = ""; return }
                !s.matches(m) -> "Каталог изменился. Нужен новый подбор."
                else -> unavailable(m,candidates,network)
            }
            if (why.isNotEmpty()) {
                // Starting a retest without connectivity must not erase the last valid ranking.
                armed = ""
                rejected(why)
                return
            }
            begin(VideoRun(s.id,m.catalogId,m.selected,m.service!="stopped",candidates,network))
        }
        v = run ?: return
        if (v.phase != "ready" && v.phase != "recheck") return
        if (!matches(s,m) || (v.directSession == null && !s.completeForVideo) ||
            (v.directSession != null && v.directSession != s.liveSession) || network == 0L || network != v.network) {
            stop("Сеть или каталог изменились. Запустите подбор для этого подключения.", false); return
        }
        if (v.phase == "recheck") {
            val check = v.copy(phase="playing",token=UUID.randomUUID().toString())
            store(check)
            val index = check.queue.indexOf(check.owned) + 1
            val ticket = VideoTicket(check.token,check.owned,index,check.queue.size,check.network,
                check.confirmClip,check.passCount,check.repair,finalCheck=true)
            if (host?.invoke(ticket) != true) stop("Повторная проверка не открылась.", true)
            else changed(false)
            return
        }
        if (v.lostMeasurements && v.passCount < VideoRank.MIN_PASSES) {
            val why = when {
                v.noStarts == v.unmeasured -> "YouTube не подтвердил запуск роликов."
                v.noStarts > 0 || v.rows.any { it.status=="partial" } ->
                    "Не удалось подтвердить 20 секунд видео подряд."
                else -> "Приставка не передаёт стабильные данные о кадрах YouTube."
            }
            stop(why,false)
            return
        }
        // A common image failure should not consume the entire catalog.
        if (!v.repair && v.passCount == 0 && v.rows.count { it.status == "no_cover" } >= VideoRank.GROUP) {
            stop("На пяти стратегиях видео шло, но обложки не загрузились. Проверьте YouTube на приставке.",false)
            return
        }
        val decision = if (v.repair) VideoRank.recoveryDecision(v.rows, v.queue.size)
            else VideoRank.decide(v.rows, v.queue.size)
        when (decision) {
            is VideoDecision.KeepOriginal -> {
                if (v.repair) {
                    store(v.copy(exhausted = true))
                    stop("Сохранённые варианты не прошли проверку. Попробуйте полный подбор.", false)
                    return
                }
                val why = if (decision.passes == 0) "Не удалось подтвердить видео и обложки."
                    else "${v.playerLabel} · прошли ${decision.passes} из ${v.queue.size}. Для автовыбора нужно ${VideoRank.MIN_PASSES}. Можно выбрать стратегию вручную."
                stop(why, false)
                return
            }
            is VideoDecision.Apply -> {
                val winner = decision.winner.name
                // A restart creates new connections. The saved setting is not a
                // winner until the player and images work again after that restart.
                if (v.repair && winner == v.original) {
                    verifySelection(v,winner)
                } else {
                    change("commit",v.copy(phase="commit",owned=winner),winner) { outcome ->
                        when {
                            outcome == "changed" -> handleFailure(outcome)
                            stopping.isNotEmpty() -> finishStop()
                            outcome != "committed" -> handleFailure(outcome)
                            host == null -> stop("Проверка прервана после включения.",true)
                            else -> {
                                store(run!!.recheckAfterCommit())
                                changed(false)
                            }
                        }
                    }
                }
                return
            }
            VideoDecision.Continue -> Unit
        }
        val name = v.queue[v.rows.size]
        val trial = v.copy(phase="switch", owned=if (v.observeOnly) "" else name, token=UUID.randomUUID().toString())
        fun play() {
            store(trial.copy(phase="playing"))
            val ticket = VideoTicket(trial.token,name,trial.rows.size+1,trial.queue.size,trial.network,
                trial.clip,trial.passCount,trial.repair,trial.observeOnly,
                VideoRank.winners(trial.rows).firstOrNull()?.name.orEmpty())
            if (host?.invoke(ticket) != true) stop("Видеоплеер не открыт. Вернитесь к видеотесту.", true)
            else changed(false)
        }
        if (trial.observeOnly) { play(); return }
        change("try", trial, name) { outcome ->
            if (outcome == "changed") handleFailure(outcome)
            else if (stopping.isNotEmpty()) finishStop()
            else if (outcome == "no_service") record(VideoMark(name,"no_service"))
            else if (outcome != "ready") handleFailure(outcome)
            else play()
        }
    }
    private fun change(action: String, v: VideoRun, name: String, done: (String) -> Unit) {
        val previous = run
        store(v); pending = true; changed(false)
        worker.execute {
            var timedOut = false
            var stopFailed = false
            val outcome = try { command(action,v,name) } catch(e:Exception) {
                timedOut = e is RootCommandFailure && e.timedOut
                stopFailed = e is RootCommandFailure && e.exitCode == 76
                val detail = (e.message ?: "Нет ответа модуля.").take(260)
                if (e is RootCommandFailure && e.exitCode == 75) "busy: $detail" else "error: $detail"
            }
            main.post {
                pending = false
                // A missing switch reply is neither a failed clip nor a confirmed
                // winner. Roll back, keep completed rows and retry this step on
                // resume. An explicit Stop while pending still takes precedence.
                if ((timedOut || stopFailed) && action in setOf("try","commit") && stopping.isEmpty()) {
                    val reason = if (stopFailed) "Не удалось остановить прежнюю службу перед включением $name."
                        else "Не дождались ответа модуля для $name."
                    stop("$reason Видеотест приостановлен.", true)
                    return@post
                }
                // The bridge refuses a busy try/commit before changing anything.
                // Keep the last actual trial as the rollback target, never the
                // rejected target. With no trial yet there is nothing to undo.
                if (previous != null && action in setOf("try","commit") && outcome.startsWith("busy: ")) {
                    stopping = ""
                    val owned = previous.owned.isNotEmpty()
                    store(previous.copy(phase=if (owned) "recover" else "stopped", token="", confirmClip=-1,
                        message=busyMessage(outcome)))
                    changed(!owned)
                } else done(outcome)
            }
        }
    }
    private fun record(mark: VideoMark) {
        val v=run ?: return
        store(v.withResult(mark))
        changed(false)
        pauseIfHidden()
    }
    private fun pauseIfHidden() {
        // A fast failure can already have started another clip in this session.
        // Only pause the specific result that is still waiting for the host.
        val waiting = run ?: return
        main.postDelayed({
            if (host == null && run === waiting && waiting.phase in setOf("ready","recheck")) {
                stop("Видеотест приостановлен при выходе из приложения.", true)
            }
        }, 2500)
    }
    private fun verifySelection(v: VideoRun, winner: String) {
        change("verify",v.copy(phase="commit",token=""), winner) { outcome ->
            when {
                outcome == "changed" -> handleFailure(outcome)
                stopping.isNotEmpty() -> finishStop()
                outcome != "committed" -> handleFailure(outcome)
                else -> {
                    store(run!!.copy(phase="done",winner=winner,owned="",token="",confirmClip=-1,
                        tvNote=if (v.nativeTv) "" else v.tvNote,
                        message=if(v.nativeTv) "Проверка YouTube пройдена. Включена $winner." else "Встроенный тест пройден. Включена $winner."))
                    changed(true)
                }
            }
        }
    }

    fun result(token: String, status: String, start: Long, reason: String, covers: Int = 0,
               stableMs: Long = 0, resets: Int = -1, nativeTv: Boolean = false, note: String = "") {
        val active=run ?: return
        if (active.phase!="playing" || token.isEmpty() || token!=active.token) return
        if (status=="pause" || status=="stop" || status=="invalid") {
            stop(reason.ifBlank { "Проверка прервана." },status=="pause")
            return
        }
        if (active.nativeTv && !nativeTv || active.webOnly && nativeTv) {
            store(active.copy(tvNote=reason.take(155)))
            stop("Плеер изменился. Для сравнения нужен один и тот же плеер.",false)
            return
        }
        if (status=="uncertain" || status=="no_start" || status=="partial") {
            val outcome = if (status=="uncertain") "unmeasured" else status
            val attempt=active.copy(nativeTv=nativeTv,tvNote=reason.take(160))
            when {
                // A missing second clip is not a reason to commit or reject the winner.
                nativeTv && active.confirming && active.confirmClip != active.clip -> {
                    store(attempt.copy(phase="recheck",confirmClip=active.clip,token="",
                        message="Повторяем проверку на первом ролике."))
                    changed(false); pauseIfHidden()
                }
                nativeTv && !active.repair && !active.confirming && active.owned.isNotBlank() -> {
                    store(attempt)
                    record(VideoMark(active.owned,outcome,detail=reason.take(260)))
                }
                else -> {
                    store(attempt)
                    val why = VideoMark(active.owned,outcome,detail=reason).description()
                    stop("$why.",false)
                }
            }
            return
        }
        val v=active.copy(nativeTv=nativeTv,webOnly=!nativeTv,tvNote=active.tvNote.ifBlank { note.take(155) })
        if (v != active) store(v)
        val name = if (v.observeOnly) v.original else v.owned
        val mark = VideoMark(name,status,start,reason.take(260),stableMs,resets)
        if (status=="pass" && (!mark.passed || covers != 2)) {
            stop("Неполный результат проверки видео и обложек.",false)
            return
        }
        if (v.confirming) {
            when {
                mark.passed -> verifySelection(v.copy(recheckStartMs=mark.startMs),name)
                status=="clip_unavailable" && v.confirmClip != v.clip -> {
                    // One blocked embed is not evidence that a working strategy failed.
                    store(v.copy(phase="recheck",confirmClip=v.clip,token="",
                        message="Второй ролик недоступен. Повторяем первый."))
                    changed(false); pauseIfHidden()
                }
                status in setOf("stall","timeout","player_error","no_cover") -> {
                    val failed=VideoMark(name,"post_failed",detail=mark.description() + ". " + reason.take(120))
                    store(v.copy(rows=v.rows.map { if(it.name==name) failed else it },confirmClip=-1))
                    stop("После включения $name проверка не пройдена. " + mark.description() + ".",false)
                }
                else -> stop(reason.ifBlank { "Повторная проверка прервана." },status=="pause")
            }
            return
        }
        when {
            status=="clip_unavailable" && v.clip==0 && v.rows.none { it.passed } -> {
                // Retry the SAME candidate from a fresh process; the rejected clip is not
                // a negative score and its startup latency must not affect the comparison.
                store(v.copy(phase="ready",clip=1,firstClipError=reason,token="",message="Пробуем резервный ролик YouTube."))
                changed(false);pauseIfHidden()
            }
            status=="clip_unavailable" -> {
                val detail=if(v.firstClipError.isBlank()) reason else "${v.firstClipError} и $reason"
                stop("Встроенный плеер не открыл видео ($detail). Стратегия не оценена. Проверьте ролик в YouTube.",false)
            }
            mark.passed -> record(mark)
            v.observeOnly && status in setOf("stall","timeout","player_error","no_cover") -> {
                // A failed observation permits one restart on the same strategy.
                store(v.copy(observeOnly=false, phase="ready",token="",message="Перезапускаем обход…"))
                changed(false); pauseIfHidden()
            }
            status in setOf("stall","timeout","player_error","no_cover") -> record(VideoMark(v.owned,status,detail=reason.take(180)))
            else -> stop(reason.ifBlank { "Видеотест остановлен." },status=="pause")
        }
    }
    private fun handleFailure(s: String) {
        if (s=="changed") {
            stopping=""; store(run!!.copy(phase="stopped",confirmClip=-1,owned="",token="",message="Настройки модуля изменились вне видеотеста. Сохранён внешний выбор.")); changed(true)
        } else stop(if (s.startsWith("error: ")) s.removePrefix("error: ") else "Не удалось подтвердить переключение стратегии.", false)
    }
    fun stop(reason: String, pause: Boolean) {
        if (!locksControls || run?.phase in setOf("restore","recover")) return
        // Closing the screen while the module is switching cannot turn an
        // explicit cancellation into a resumable pause.
        if (stopping.isNotEmpty() && (!paused || pause)) return
        stopping=reason; paused=pause
        if (!pending) finishStop() else changed(false)
    }
    private fun finishStop() {
        val v=run ?: return
        val msg=stopping; stopping=""
        startRestore(v.copy(confirmClip=-1),paused,msg)
    }
    private fun busyMessage(result: String): String {
        val detail = result.removePrefix("busy: ")
        return if (detail.isBlank() || detail.startsWith("Предыдущая операция") || detail.startsWith("Каталог управления занят"))
            "Модуль занят. Если это повторяется, перезагрузите приставку." else detail
    }
    private fun startRestore(input: VideoRun, pause: Boolean, why: String) {
        val v = input.copy(confirmClip=-1)
        fun terminal() {
            store(run!!.copy(phase=if (pause) "paused" else "stopped", confirmClip=-1, owned="",token="",message=why + if (v.observeOnly) " Настройки не изменялись." else " Сохранена прежняя настройка."))
            changed(true)
        }
        if (v.owned.isEmpty()) { terminal(); return }
        change(if (v.wasOn) "restore-on" else "restore-off",v.copy(phase="restore",token="",message=why),v.owned) { result ->
            when (result) {
                "restored" -> terminal()
                "changed" -> handleFailure(result)
                else -> {
                    val hint = if (result.startsWith("busy: ")) busyMessage(result) else result.removePrefix("error: ")
                    store(run!!.copy(phase="recover",message="Возврат настроек не завершён. $hint"))
                    changed(false)
                }
            }
        }
    }
}
