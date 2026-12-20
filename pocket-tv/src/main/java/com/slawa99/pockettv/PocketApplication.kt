package com.slawa99.pockettv

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

data class HelpReport(val title: String = "Помощь с YouTube", val detail: String =
    "Если видео не запускается, выберите «Исправить YouTube». Проверим подключение и воспроизведение.", val ready: Boolean = false, val offline: Boolean = false,
    val phase: String = "check")

open class PocketApplication : Application() {
    companion object {
        internal var backendFactory: ((Application) -> PocketBackend)? = null
        private const val STATE_CHECK = "Проверяем состояние обхода…"
    }
    val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    // Cancellation must not queue behind a slow read-only status request.
    private val cancelWorker = Executors.newSingleThreadExecutor()
    private val updateChecker = Executors.newSingleThreadExecutor()
    private lateinit var history: HistoryStore
    private val prefs by lazy { getSharedPreferences("friendly", MODE_PRIVATE) }
    private val backend by lazy { backendFactory?.invoke(this) ?: RootBackend(this) { detail -> main.post { appendLog(detail) } } }
    internal val video: VideoTournament by lazy {
        VideoTournament(this,worker,main,{ action, run, target ->
            val began = android.os.SystemClock.elapsedRealtime()
            fun logStep(result: String) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - began
                main.post { appendLog("Команда модуля: $action · $target · ${elapsed} мс · $result") }
            }
            try {
                val result = when {
                    action == "verify" -> {
                        val observed = backend.readState()
                        val checked = observed.module
                        when {
                            observed.test.active || observed.test.id != (run.directSession ?: run.id) || observed.update.blocksChanges ||
                                checked == null || checked.catalogId != run.catalog || checked.selected != target -> "changed"
                            checked.service != "running" -> "error: Сервис не запущен. Повторите проверку."
                            videoNetwork() != run.network -> "error: Подключение изменилось. Повторите проверку."
                            else -> "committed"
                        }
                    }
                    (action == "try" || action == "commit") && videoNetwork() != run.network ->
                        "error: Подключение изменилось. Повторите проверку."
                    else -> backend.videoTransition(action,run.directSession ?: run.id,run.catalog,run.original,target,
                        direct = run.directSession != null)
                }
                result.also(::logStep)
            }
            catch (e: Exception) { logStep(failureDetails(e)); throw e }
        },{ refreshState ->
            if (refreshState) {
                val result = video.lastEvent
                if (result?.phase == "done" && result.wasOn && result.original != result.winner)
                    rememberSwitch(result.original,result.winner,result.catalog)
                if (result?.repair == true) {
                    finishRepair(result)
                } else if (result?.phase == "done" && video.matches(snapshot, module)) {
                    module = module.copy(selected = result.winner)
                }
            }
            notifyChanged()
            if (refreshState) refresh()
        },{ reason ->
            notice = reason
            appendLog(reason)
            notifyChanged()
        })
    }
    private var retiringPlayer: android.os.IBinder? = null
    internal fun acceptVideoReply(b: android.os.Bundle) {
        val token=b.getString("token").orEmpty()
        if (video.run?.token!=token || video.run?.phase!="playing") return
        val life=b.getBinder("player_process")
        if (life!=null && life.isBinderAlive) {
            retiringPlayer=life
            try { life.linkToDeath({ main.post {
                if (retiringPlayer===life) { retiringPlayer=null; notifyChanged() }
            } },0) } catch (_:android.os.RemoteException) { retiringPlayer=null }
            main.postDelayed({
                if (retiringPlayer===life) {
                    retiringPlayer=null
                    video.stop("Предыдущий плеер не закрылся. Можно продолжить видеотест.",true)
                    notifyChanged()
                }
            },6000)
        }
        video.result(token,b.getString("code").orEmpty(),b.getLong("ms"),b.getString("reason").orEmpty(),
            b.getInt("covers",0),b.getLong("stable",0),b.getInt("resets",-1),
            b.getBoolean("nativeTv"),b.getString("tvNote").orEmpty())
    }
    internal val canTickVideo get() = retiringPlayer==null && busy.isEmpty() && !polling && !cancelInFlight && !updateRequested &&
        connected && !snapshot.active && !update.blocksChanges
    private val updater by lazy { ModuleUpdates(this) }
    var module = ModuleInfo(); private set
    var snapshot = TestSnapshot(); private set
    var busy = ""; private set
    var error = ""; private set
    var notice = ""; private set
    var operationLog = ""; private set
    var fullLog = ""; private set
    var connected = false; private set
    var help = HelpReport(); private set
    var helpAlternatives = false; private set
    var update = ModuleUpdateState(); private set
    var release: ModuleRelease? = null; private set
    var checkingUpdates = false; private set
    var updateMessage = "Каталог, включённый в эту версию приложения"; private set
    var updateProgress = -1; private set
    var updateRequested = false; private set
    private var requestedRelease: ModuleRelease? = null
    private var polling = false
    @Volatile private var stateEpoch = 0
    var cancelInFlight = false; private set
    private val tried = linkedSetOf<String>()
    private val listeners = mutableSetOf<() -> Unit>()
    val changesAllowed get() = !video.locksControls && busy.isEmpty() && !cancelInFlight && !updateRequested && !update.blocksChanges && connected && !snapshot.active
    val canCancel get() = snapshot.active && !snapshot.cancelRequested && !cancelInFlight &&
        snapshot.status !in setOf("restoring", "cancelling") && !updateRequested && !update.installing &&
        (busy.isEmpty() || busy == STATE_CHECK)
    val awaitingVideo get() = prefs.getBoolean("awaiting_video", false) &&
        feedbackState.readTrial()?.let(::validFeedback)==true

    internal fun expireFeedback() {
        if (connected && busy.isEmpty() && prefs.getBoolean("awaiting_video",false) && !awaitingVideo) {
            prefs.edit().remove("awaiting_video").apply()
            notifyChanged()
        }
    }
    val automaticFastStart get() = prefs.getBoolean("automatic_fast_start", true)
    private var foregroundFastCheck = false
    var automaticUpdateCheck: Boolean
        get() = prefs.getBoolean("check_updates", true)
        set(value) { prefs.edit().putBoolean("check_updates", value).apply(); notifyChanged() }
    val confirmedName get() = prefs.getString("tv_working_name", "").orEmpty()
    val confirmedAt get() = prefs.getLong("tv_working_at", 0)
    private val savedWorkingHere get() = confirmedName in module.strategyNames && module.catalogId.isNotEmpty() &&
        prefs.getString("tv_working_catalog", "") == module.catalogId && prefs.getString("tv_working_mode","")==tvTcp
    val canRestore get() = savedWorkingHere && !prefs.getBoolean("tv_working_suspended",false)
    val selectedConfirmed get() = canRestore && confirmedName == module.selected
    // Keep the setting from before the first change in a sequence. Trying
    // five alternatives should not destroy the easy way back to that setting.
    private fun rememberSwitch(from: String, to: String, catalog: String) {
        val pinned = prefs.getString("before_switch","").orEmpty().takeIf {
            it.isNotBlank() && prefs.getString("switch_catalog","") == catalog &&
                prefs.getString("switch_to","") == from
        } ?: from
        prefs.edit().putString("before_switch",pinned).putString("switch_to",to)
            .putString("switch_catalog",catalog).putBoolean("offer_check",to != pinned)
            .putBoolean("awaiting_video",false).apply()
    }
    val previousStrategy: String? get() = prefs.getString("before_switch",null)?.takeIf {
        it != module.selected && it in module.strategyNames &&
            prefs.getString("switch_catalog","") == module.catalogId &&
            prefs.getString("switch_to","") == module.selected
    }
    val offerYoutubeCheck get() = previousStrategy != null && prefs.getBoolean("offer_check",false)
    fun checkOffered() { prefs.edit().putBoolean("offer_check",false).apply() }
    // User-requested recovery of the *same* live setting. No catalog scan,
    // playback tournament, data reset or choice of another strategy.
    val tvTcp: String get() = module.tvTcp
    fun reopenYoutubeTv(open: () -> Unit) = startTvSession(null, open)
    fun toggleTvTcp(enabled: Boolean, open: () -> Unit) {
        if (tvTcp != (if (enabled) "off" else "on")) return
        startTvSession(if (enabled) "on" else "off", open)
    }

    private fun startTvSession(mode: String?, open: () -> Unit) {
        if (!changesAllowed) return
        val selection = module.selected
        val catalog = module.catalogId
        if (selection !in module.strategyNames || catalog.isBlank()) return
        var succeeded = false
        operation("Перезапускаем $selection и YouTube…",finished={
            if (succeeded && changesAllowed && error.isEmpty() && module.selected == selection && module.service == "running") open()
            else if (!succeeded) refreshAfterFailure()
        }) {
            val result = backend.command(if (mode == null) "reapply" else "tv-tcp-$mode",selection)
            val state = backend.readState()
            val m = state.module ?: error("Не удалось прочитать состояние Pocket.")
            val keepStopped = mode == "off" && m.service == "stopped"
            check(!state.test.active && !state.update.blocksChanges && (m.service == "running" || keepStopped) &&
                m.selected == selection && m.catalogId == catalog && (mode == null || m.tvTcp == mode)) {
                "Не удалось подтвердить запуск $selection. Проверьте состояние в диагностике."
            }
            if (!keepStopped) backend.closeYoutubeTv()
            main.post {
                module=m; update=state.update; accept(state.test); connected=true
                if (help.phase=="tv-failed" || help.phase=="done") help=HelpReport()
                notice=when (mode) {
                    "on" -> "YouTube через TCP · $selection"
                    "off" -> "Возвращён прежний режим YouTube · $selection"
                    else -> "Перезапуск завершён · $selection"
                }
                appendLog(result.takeLast(800) + "\n$notice · YouTube TV")
                succeeded=true
            }
        }
    }

    private fun refreshAfterFailure() {
        val message = error
        worker.execute {
            val observed = runCatching { backend.readState() }.getOrNull()
            main.post {
                if (busy.isEmpty() && error == message && !video.locksControls) {
                    connected = observed?.module != null
                    observed?.let { state ->
                        state.module?.let { module=it }
                        update=state.update
                        accept(state.test)
                    }
                    notifyChanged()
                }
            }
        }
    }
    val nextStrategy: String? get() {
        val ranked = if (snapshot.matches(module)) snapshot.ranked.filter { it.fraction > 0 }.map { it.name } else emptyList()
        val verified = video.run?.takeIf { video.matches(snapshot,module) }?.let { VideoRank.winners(it.rows).map { row -> row.name } }.orEmpty()
        val rejected = video.run?.takeIf { it.catalog==module.catalogId }?.rows.orEmpty()
            .filter { it.status in setOf("rejected","post_failed","no_cover") }.mapTo(hashSetOf()) { it.name }
        return (verified + ranked + module.strategies).distinct().firstOrNull { it != module.selected && it !in tried && it !in rejected && it in module.strategyNames }
    }
    internal open fun checkCovers(network: android.net.Network, clip: Int, finalCheck: Boolean): String? =
        CoverProbe.check(network, clip)
    internal open fun videoProviderAsset() = "video_provider.js"
    // A task ID supplied by Android for our own still-live Activity, never
    // taken from an Intent, shell output or the external client's metadata.
    internal open fun returnFromTv(taskId: Int): Boolean {
        if (taskId <= 0) return false
        return runCatching {
            val result = RootCommand().run("am task focus $taskId","tv-return",4)
            result.contains("Setting focus to task $taskId")
        }.getOrDefault(false)
    }
    override fun onCreate() {
        super.onCreate()
        if (Application.getProcessName() == packageName + ":codecprobe") return
        if (Application.getProcessName() == packageName + ":videoprobe") return
        // Earlier builds requested a questionnaire on return. Discard its
        // pending tickets without altering the selected strategy or rollback.
        if (prefs.contains("awaiting_video") || prefs.contains("offer_check"))
            prefs.edit().remove("awaiting_video").remove("offer_check").apply()
        if (tvState.contains("started")) tvState.edit().remove("started").apply()
        if (profileState.all.isNotEmpty()) profileState.edit().clear().apply()
        if (feedbackState.all.isNotEmpty()) feedbackState.edit().clear().apply()
        history = HistoryStore(this); snapshot = history.load(); release = updater.cached()
        if (video.damagedCheckpoint) appendLog("Повреждённые данные видеотеста отброшены. Запустите видеотест ещё раз.")
    }
    fun observe(listener: () -> Unit) { listeners.add(listener); listener() }
    fun remove(listener: () -> Unit) { listeners.remove(listener) }
    private fun notifyChanged() { listeners.toList().forEach { it() } }
    private fun appendLog(text: String) { operationLog = (operationLog + "\n" + text).takeLast(50000) }
    private fun failureDetails(e: Exception) = (e as? RootCommandFailure)?.diagnostic ?: e.message.orEmpty()
    fun clearError() { error = ""; notifyChanged() }
    @Synchronized private fun persist(s: TestSnapshot, epoch: Int = stateEpoch) {
        if (epoch == stateEpoch && s.id.isNotEmpty()) history.save(s)
    }
    private fun accept(s: TestSnapshot) {
        val current = snapshot.reconcile(s)
        if ((snapshot.active && !current.active) || current.cancelRequested || current.status in setOf("cancelling", "restoring"))
            notice = current.headline()
        snapshot = current
    }
    internal fun discardVideoRecovery(expected: VideoRun): Boolean {
        if (!video.discardRecovery(expected)) return false
        appendLog("Прерванная проверка отменена без возврата настроек · " + expected.diagnosticText())
        if (expected.repair) {
            helpAlternatives = false
            help = HelpReport("Проверка отменена", "Возврат настроек отменён.")
        }
        // A timed-out transition may have left another strategy selected.
        // Re-read it before allowing a new test, without changing startup options.
        refresh(allowFastStart = false)
        notifyChanged()
        return true
    }
    fun refresh(allowFastStart: Boolean = true) {
        val epoch = stateEpoch
        operation(STATE_CHECK, finished = {
            if (epoch != stateEpoch && !connected && !cancelInFlight) refresh()
        }) {
            val started = System.nanoTime()
            try {
                val state = backend.readState(); persist(state.test, epoch)
                main.post {
                    if (epoch != stateEpoch) return@post
                    update = state.update; state.module?.let { module = it; connected = true }; accept(state.test)
                    if (allowFastStart && !video.locksControls) state.module?.let { reconcileFastStart(it, snapshot, update) }
                    appendLog("Состояние: ${(System.nanoTime() - started) / 1_000_000} мс")
                    if (update.phase == "completed" && prefs.getInt("update_seen", -1) != update.version) {
                        prefs.edit().putInt("update_seen", update.version).apply()
                        if (!snapshot.active) notice = "Обновление завершено. Каталог стратегий обновлён."
                    }
                }
            } catch (e: Exception) {
                main.post { if (epoch == stateEpoch) { connected = false; error = e.message.orEmpty(); appendLog(failureDetails(e)) } }
            }
        }
    }
    fun stopSelection(session: String) {
        if (session != snapshot.id) return
        if (video.locksControls) {
            video.stop("Видеотест остановлен.", false)
            return
        }
        // While a confirmation is open the network worker can finish. Prevent a
        // queued video stage from starting as soon as the dialog loses focus.
        val removed = video.cancelPending(session)
        if (canCancel) cancelTest()
        else if (removed) {
            notice = "Видеотест отменён. Результаты сетевой проверки сохранены."
            notifyChanged()
        }
    }
    private fun cancelTest() {
        if (!canCancel) return
        val epoch = ++stateEpoch
        cancelInFlight = true; error = ""; notice = "Отправляем команду остановки…"; notifyChanged()
        cancelWorker.execute {
            val started = System.nanoTime()
            try {
                val s = backend.cancelTest(); persist(s, epoch)
                main.post {
                    if (epoch == stateEpoch) {
                        accept(s); notice = s.headline()
                        appendLog("Команда остановки принята: ${(System.nanoTime() - started) / 1_000_000} мс")
                    }
                }
            } catch (e: Exception) {
                main.post { error = e.message ?: "Не удалось остановить подбор"; notice = ""; appendLog(failureDetails(e)) }
            } finally { main.post {
                cancelInFlight = false; notifyChanged()
                if (!connected && busy.isEmpty()) refresh()
            } }
        }
    }
    fun control(command: String, argument: String = "", helpAfter: Boolean = false) {
        if (command == "cancel-test") { stopSelection(snapshot.id); return }
        if (!changesAllowed) return
        val prior = module
        operation(when (command) {
            "apply" -> "Включаем стратегию $argument…"
            "start" -> "Включаем обход…"
            "stop" -> "Выключаем обход…"
            else -> "Перезапускаем обход…"
        }) {
            val output = try { backend.command(command, argument) }
            catch (e: Exception) {
                // A failed command can still have changed the running service.
                // Preserve the original diagnostic while reconciling the display.
                val observed = runCatching { backend.readState() }.getOrNull()
                main.post {
                    connected = observed?.module != null
                    observed?.let { state ->
                        state.module?.let { module = it }
                        update = state.update
                        accept(state.test)
                    }
                }
                throw e
            }
            val state = backend.readState(); val m = state.module ?: error("Не удалось прочитать состояние модуля")
            val s = state.test; persist(s)
            main.post {
                appendLog(output); module = m; update = state.update; accept(s); connected = true
                val expected = if (command == "stop") "stopped" else "running"
                if (m.service != expected || command == "apply" && m.selected != argument) {
                    error = "Не удалось подтвердить выполнение команды. Проверьте состояние обхода в разделе «Диагностика»."
                    appendLog(error)
                    return@post
                }
                if (command == "apply" && prior.service == "running" && prior.catalogId == m.catalogId &&
                    prior.selected != m.selected && prior.selected in m.strategyNames) {
                    rememberSwitch(prior.selected, m.selected, m.catalogId)
                }
                notice = "Обход: ${serviceLabel(m.service)}. Стратегия: ${m.selected}"
                if (helpAfter) {
                    helpAlternatives = false
                    help = HelpReport("Теперь проверьте видео", "Откройте YouTube или SmartTube, включите ролик и вернитесь сюда. Сообщите, получилось ли посмотреть видео.", true, phase = "video")
                }
            }
        }
    }
    private fun ensureFastStart(source: String): FastStartResult {
        if (!automaticFastStart) return FastStartResult.OPTED_OUT
        var detail = ""
        val result = try { backend.ensureAutomaticFastStart() }
            catch (e: Exception) { detail = ": " + (e.message ?: "нет ответа"); FastStartResult.FAILED }
        prefs.edit().putString("fast_start_foreground", "$source — ${result.label}$detail").commit()
        if (result == FastStartResult.APPLIED || result == FastStartResult.ALREADY_ON) main.post {
            if (connected && automaticFastStart && module.fastStart == "off") {
                module = module.copy(fastStart = "on"); notifyChanged()
            }
        }
        return result
    }

    private fun reconcileFastStart(m: ModuleInfo, test: TestSnapshot, u: ModuleUpdateState) {
        if (listeners.isEmpty() || !automaticFastStart || foregroundFastCheck || !m.bootEnabled || m.fastStart != "off" ||
            test.active || u.blocksChanges || updateRequested) return
        foregroundFastCheck = true
        // Publish the ordinary status immediately; migration never blocks initial screen rendering.
        worker.execute {
            try {
                // Busy modules are retried on the next foreground refresh only.
                ensureFastStart("При открытом SV Pocket")
            } finally { main.post { foregroundFastCheck = false } }
        }
    }
    fun setFastStart(enabled: Boolean) {
        if (!changesAllowed || module.fastStart !in setOf("on", "off")) return
        val mode = if (enabled) "on" else "off"
        operation("Сохраняем режим запуска…") {
            // Save an explicit opt-out before touching Pocket. A later APK must respect it.
            check(prefs.edit().putBoolean("automatic_fast_start", enabled).commit()) { "Не удалось сохранить выбор режима запуска." }
            backend.command("fast-start", mode)
            val m = backend.inspect()
            check(m.fastStart == mode) { "Не удалось подтвердить режим. Проверьте состояние модуля." }
            main.post {
                module = m
                notice = if (enabled) "Быстрый запуск включён. Он подействует со следующего запуска обхода."
                         else "Обычный запуск восстановлен."
            }
        }
    }
    fun launch(profile: String) = operation("Готовим подбор стратегий…") {
        val id = java.util.UUID.randomUUID().toString()
        video.armed = if (profile == "youtube") id else ""
        val output = backend.launchWithId(profile,id)
        val state = backend.poll(); persist(state)
        main.post {
            tried.clear(); appendLog(output); accept(state)
            notice = if (state.active) "Сетевая проверка продолжится в фоне." else state.headline()
        }
    }
    // Keep an explicit, short-lived ticket across activity/process recreation.
    // Opening the ordinary launcher never creates this ticket or reads logcat.
    @Suppress("DEPRECATION")
    private fun tvVersion() = runCatching {
        packageManager.getPackageInfo("com.google.android.youtube.tv",0).versionName
            ?.takeIf { it.matches(Regex("[0-9.]{1,32}")) }
    }.getOrNull() ?: "?"
    // A user report, never a guess about a Google account. No account data is read.
    private val profileState by lazy { getSharedPreferences("tv_profile",MODE_PRIVATE) }
    private val feedbackState by lazy { getSharedPreferences("player_feedback",MODE_PRIVATE) }
    private var installedTv = "?"
    internal fun refreshTvVersion() { installedTv=tvVersion() }
    internal fun feedbackTicket() = TvTrial(module.selected,module.catalogId,tvTcp,videoNetwork(),video.bootStamp,
        System.currentTimeMillis(),android.os.SystemClock.elapsedRealtime(),installedTv)
    internal fun validFeedback(v: TvTrial) = v.current(module,videoNetwork(),video.bootStamp,System.currentTimeMillis(),
        android.os.SystemClock.elapsedRealtime(),installedTv)
    internal val profileHere get() = connected && profileState.readTrial()?.let {
        it.sameSetup(module,videoNetwork(),video.bootStamp,installedTv)
    }==true
    internal fun recordPlayerComparison() {
        if (awaitingVideo && !checkingSmart) feedbackState.readTrial()?.let(::recordProfile)
        else expireFeedback()
    }
    internal fun recordProfile(v: TvTrial) {
        if (!changesAllowed || !validFeedback(v) || pendingTv || checkingSmart) {
            notice="Условия изменились. Сравните видео ещё раз."
            notifyChanged()
            return
        }
        profileState.edit().clear().saveTrial(v).apply()
        // Do not lose the rollback point, an earlier confirmed choice or the
        // SmartTube result. A comparison supersedes a failure in this setup.
        val edit=prefs.edit().remove("awaiting_video").remove("offer_check")
        if (tvFailedHere) edit.remove("tv_failed_name")
        if (savedWorkingHere && confirmedName==v.name) edit.remove("tv_working_suspended")
        edit.apply()
        shortState.edit().clear().apply()
        testedTv.remove(v.name)
        tried.remove(v.name)
        tvChoices=emptyList()
        choiceFor=null
        helpAlternatives=false
        help=HelpReport()
        notice=""
        appendLog("Сравнение в YouTube · ${v.name} · по вашему ответу видео работает только с аккаунтом")
        notifyChanged()
    }
    internal fun forgetProfile(v: TvTrial) {
        if (!changesAllowed || !profileHere || !validFeedback(v)) return
        profileState.edit().clear().apply()
        help=HelpReport()
        notice="Отметка снята. Настройки не изменились."
        notifyChanged()
    }
    internal fun skipFeedback() {
        prefs.edit().remove("awaiting_video").apply()
        notifyChanged()
    }
    internal val tvAvailable get() = connected && (module.version=="v74-sv1" || module.version=="v74-sv2") &&
        module.versionCode==74 && module.service=="running" && module.selected in module.strategyNames &&
        module.catalogId.isNotBlank() && !snapshot.active && !update.blocksChanges && !video.locksControls
    private val tvState by lazy { getSharedPreferences("tv_trial",MODE_PRIVATE) }
    internal val pendingTv get() = tvState.contains("started")
    internal val tvReport get() = TvEvidence.displayReport(tvState.getString("report","").orEmpty())
    internal var tvChoices: List<String> = emptyList()
        private set
    private var choiceFor: TvTrial? = null
    private val testedTv = linkedSetOf<String>()
    private fun matchesTrial(v: TvTrial) = v.current(module,videoNetwork(),video.bootStamp,System.currentTimeMillis(),
        android.os.SystemClock.elapsedRealtime(),tvVersion())
    internal fun trialReady(v: TvTrial) = changesAllowed && tvAvailable && matchesTrial(v)
    internal fun tvChoiceValid() = tvAvailable && choiceFor?.let {
        it.name==module.selected && it.catalog==module.catalogId && it.mode==tvTcp && it.network==videoNetwork()
    } == true

    internal fun launchTvCheck(target: String, open: () -> Unit) {
        val prior=module
        val network=videoNetwork()
        if (!changesAllowed || !tvAvailable || network==0L || pendingTv) {
            notice="Для проверки нужен работающий обход и подключение к сети."
            notifyChanged()
            return
        }
        val replace=target!=prior.selected
        if (replace && (!tvChoiceValid() || target !in tvChoices || choiceFor?.version!=tvVersion())) return
        var opened=false
        operation(if (replace) "Включаем $target для проверки YouTube…" else "Открываем YouTube TV…",finished={
            if (opened && changesAllowed && tvAvailable && module.selected==target && videoNetwork()==network) open()
            else if (!opened) refreshAfterFailure()
            else { notice="Подключение изменилось. Повторите проверку."; notifyChanged() }
        }) {
            if (replace) backend.applyForTv(target,prior)
            val state=backend.readState()
            val m=state.module ?: error("Не удалось прочитать состояние Pocket.")
            main.post {
                module=m; update=state.update; accept(state.test); connected=true
                if (replace && m.selected==target && m.catalogId==prior.catalogId && m.service=="running") {
                    rememberSwitch(prior.selected,target,m.catalogId)
                    help=HelpReport("Проверка YouTube TV · $target","Если результат не устроит, верните прежнюю стратегию в этом разделе.",true,phase="video")
                    appendLog("YouTube TV · включена $target · прежняя ${prior.selected}")
                }
            }
            check(m.catalogId==prior.catalogId && m.tvTcp==prior.tvTcp && m.selected==target &&
                m.service=="running" && !state.test.active && !state.update.blocksChanges && videoNetwork()==network) {
                "Состояние изменилось. YouTube не запущен. Проверьте текущую стратегию."
            }
            backend.closeYoutubeTv()
            main.post { busy="Проверяем декодеры без сети…"; notifyChanged() }
            val probe=CodecProbes.run(this)
            tvState.edit().putString("probe",probe).apply()
            main.post { opened=true }
        }
    }

    internal fun tvLaunched(at: Long, elapsed: Long) {
        val network=videoNetwork()
        if (choiceFor?.let { it.network!=network || it.catalog!=module.catalogId || it.mode!=tvTcp || it.version!=tvVersion() }==true) testedTv.clear()
        prefs.edit().putBoolean("awaiting_video",false).apply()
        tvState.edit().saveTrial(TvTrial(module.selected,module.catalogId,tvTcp,network,video.bootStamp,at,elapsed,tvVersion())).apply()
    }
    private val shortState by lazy { getSharedPreferences("tv_short",MODE_PRIVATE) }
    private fun android.content.SharedPreferences.Editor.saveTrial(v: TvTrial) =
        putLong("started",v.started).putLong("elapsed",v.elapsed).putLong("net",v.network)
            .putLong("boot",v.boot).putString("name",v.name).putString("catalog",v.catalog)
            .putString("mode",v.mode).putString("version",v.version)
    private fun android.content.SharedPreferences.readTrial(): TvTrial? {
        if (!contains("started")) return null
        return TvTrial(getString("name","").orEmpty(),getString("catalog","").orEmpty(),getString("mode","").orEmpty(),
            getLong("net",0L),getLong("boot",0L),getLong("started",0L),getLong("elapsed",0L),getString("version","").orEmpty())
    }
    internal fun trial(): TvTrial? = tvState.readTrial()
    internal fun closeTrial(v: TvTrial, outcome: TvOutcome?) {
        if (trial()!=v) return
        tvState.edit().remove("started").apply()
        if (outcome==null) { notifyChanged(); return }
        if (!trialReady(v)) {
            notice="Условия проверки изменились или прошло больше 5 минут. Ответ не засчитан."
            notifyChanged()
            return
        }
        if (outcome==TvOutcome.PROFILE) {
            recordProfile(v)
            return
        }
        if (outcome!=TvOutcome.SHORT) checkOffered()
        val checked=module
        val played=outcome==TvOutcome.OK
        operation("Проверяем сообщения YouTube TV…") {
            val evidence=TvEvidence.parse(runCatching { backend.tvEvidence(v.started) }.getOrDefault(""),checked)
            val probe=tvState.getString("probe","").orEmpty()
            val reference=if (outcome!=TvOutcome.SHORT && shortState.readTrial()?.let(v::follows)==true)
                TvEvidence.parse(shortState.getString("counts","").orEmpty(),checked) else null
            val summary=evidence.report(v,outcome,probe,reference)
            main.post {
                if (!matchesTrial(v)) {
                    notice="Условия проверки изменились. Ответ не засчитан."
                    return@post
                }
                val record="SV Pocket ${BuildConfig.VERSION_NAME} · ${module.version}\n$summary"
                tvState.edit().putString("report",record).apply()
                appendLog(record)
                if (outcome==TvOutcome.SHORT) {
                    // A working Short is only a comparison sample. It cannot
                    // confirm normal videos or clear a previous failure/rollback.
                    shortState.edit().clear().saveTrial(v).putString("counts",evidence.referenceWire()).apply()
                    help=HelpReport("Shorts работает · сравните с обычным роликом",evidence.advice(outcome),true,phase="tv-short")
                    notice="Сохранили проверку Shorts · "+v.name
                    return@post
                }
                shortState.edit().clear().apply()
                val oldTests=video.run?.takeIf { it.catalog==v.catalog }?.rows.orEmpty().mapTo(mutableSetOf()) { it.name }
                if (played) testedTv.clear() else testedTv.add(v.name)
                choiceFor=v
                tvChoices=if (evidence.allowAlternatives(outcome,reference))
                    evidence.alternatives(checked,snapshot,testedTv,oldTests) else emptyList()
                storeFeedback(false,played)
                helpAlternatives=false
                help=HelpReport("YouTube TV · ${outcome.label}",evidence.advice(outcome,probe,reference),true,phase=if (played) "done" else "tv-failed")
                notice="Проверено в YouTube TV · ${v.name}" + if(v.mode=="on") " · TCP" else ""
            }
        }
    }

    fun videoOpened(smart: Boolean = false) {
        feedbackState.edit().clear().saveTrial(feedbackTicket()).apply()
        prefs.edit().putBoolean("awaiting_video",true).putBoolean("checking_smart",smart).apply()
        notifyChanged()
    }
    val checkingSmart get() = prefs.getBoolean("checking_smart",false) && awaitingVideo
    val smartConfirmed get() = prefs.getString("smart_name","")==module.selected &&
        prefs.getString("smart_catalog","")==module.catalogId && module.catalogId.isNotBlank()
    val tvFailedHere get() = prefs.getString("tv_failed_name","")==module.selected &&
        prefs.getString("tv_failed_catalog","")==module.catalogId && prefs.getString("tv_failed_mode","")==tvTcp &&
        prefs.getLong("tv_failed_boot",0)==video.bootStamp && prefs.getLong("tv_failed_net",0)==videoNetwork()
    private fun storeFeedback(smart: Boolean, ok: Boolean) {
        val edit=prefs.edit().remove("awaiting_video")
        if (!smart && profileHere) {
            if (ok) {
                // A signed-in success is consistent with the earlier comparison.
                edit.remove("offer_check").apply()
                appendLog("Отзыв · YouTube · ${module.selected} · с аккаунтом работает")
                return
            }
            // In this state both feedback dialogs explicitly ask about
            // playback after signing in. Guest-only is a separate answer.
            profileState.edit().clear().apply()
        }
        if (smart) {
            if (ok) edit.putString("smart_name",module.selected).putString("smart_catalog",module.catalogId)
            else if (smartConfirmed) edit.remove("smart_name").remove("smart_catalog")
        } else if (ok) {
            edit.remove("before_switch").remove("switch_to").remove("switch_catalog").remove("offer_check")
                .remove("tv_working_suspended")
                .putString("tv_working_name",module.selected).putString("tv_working_catalog",module.catalogId)
                .putString("tv_working_mode",tvTcp).putLong("tv_working_at",System.currentTimeMillis()).remove("tv_failed_name")
            tried.clear()
        } else {
            // Suppress a failed choice immediately. A subsequent comparison
            // may establish that the failure was limited to guest playback.
            if (selectedConfirmed) edit.putBoolean("tv_working_suspended",true)
            edit.putString("tv_failed_name",module.selected).putString("tv_failed_catalog",module.catalogId)
                .putString("tv_failed_mode",tvTcp).putLong("tv_failed_boot",video.bootStamp).putLong("tv_failed_net",videoNetwork())
            tried.add(module.selected)
        }
        edit.apply()
        appendLog("Отзыв · " + (if(smart) "SmartTube" else "YouTube") + " · ${module.selected} · " +
            if(ok) "работает" else "сбой")
    }
    fun videoWorks(smart: Boolean = checkingSmart) {
        if (!changesAllowed || module.service!="running" || module.selected.isEmpty()) return
        storeFeedback(smart,true)
        val client=if (smart) "SmartTube" else "YouTube"
        helpAlternatives=false
        help=HelpReport("$client · видео работает","Вы подтвердили просмотр в $client. После смены сети проверьте ещё раз.",true,phase="done")
        notice="${module.selected} · подтверждено в $client"
        notifyChanged()
    }
    fun videoFailed(smart: Boolean = checkingSmart) {
        if (!changesAllowed) return
        storeFeedback(smart,false)
        helpAlternatives=!smart && !profileHere
        val client=if (smart) "SmartTube" else "YouTube"
        help=HelpReport("$client · сбой",when {
            smart -> "Результат YouTube сохранён. Другую стратегию можно выбрать в подборе."
            tvAvailable -> "Сравните этот ролик с аккаунтом и без входа. Если он не идёт в обоих случаях, проверьте YouTube TV."
            else -> "Попробуйте другую стратегию или верните прежнюю."
        },true,phase="alternatives")
        notice="Вы сообщили о сбое в $client · ${module.selected}"
        notifyChanged()
    }
    var checkingRepair = false
        private set
    fun cancelRepairCheck() {
        if (!checkingRepair) return
        checkingRepair = false
        help = HelpReport("Проверка отменена", "Настройки не изменялись.")
        notifyChanged()
    }

    private fun finishRepair(v: VideoRun) {
        helpAlternatives = false
        val success = v.phase == "done"
        if (success) {
            module = module.copy(selected=v.winner,service="running")
            val start = java.lang.String.format(java.util.Locale.forLanguageTag("ru"), "%.1f",
                v.rows.first { it.name == v.winner }.stableMs / 1000.0)
            val action = when {
                v.observeOnly -> "Перезапуск не понадобился."
                v.winner != v.original -> "Включена запасная стратегия ${v.winner}."
                v.wasOn -> "Помог перезапуск обхода."
                else -> "Обход включён."
            }
            help = HelpReport(if(v.nativeTv) "Проверка YouTube пройдена" else "Встроенный тест пройден",
                "$action\n20 с подряд  ·  Обложки 2/2  ·  Старт за $start с", true, phase="restored")
        } else {
            help = HelpReport(when {
                v.exhausted -> "Нужен полный подбор"
                v.phase == "paused" -> "Восстановление прервано"
                else -> "Восстановление остановлено"
            }, v.message, true, phase=if (v.exhausted) "exhausted" else "inconclusive")
        }
        appendLog("Восстановление YouTube · " + v.diagnosticText())
    }

    // One foreground request. No selection change until a real player has been observed.
    fun repairYoutube() {
        if (checkingRepair || busy.isNotEmpty() || updateRequested || update.blocksChanges || cancelInFlight ||
            video.locksControls || snapshot.active || polling) return
        val epoch = stateEpoch
        checkingRepair = true
        helpAlternatives = false
        prefs.edit().remove("awaiting_video").apply()
        help = HelpReport("Проверяем интернет", "Проверим подключение, затем запустим контрольный ролик.", phase="checking")
        operation("Проверяем интернет…", finished = {
            if (checkingRepair) {
                checkingRepair = false
                if (!video.locksControls && help.phase == "checking") {
                    help = HelpReport("Проверка прервана", error.ifEmpty { "Повторите попытку." })
                }
                notifyChanged()
            }
        }) {
            val cm = getSystemService(ConnectivityManager::class.java)
            val active = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(active)
            val verified = active != null && caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) &&
                (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) || probeInternet())
            if (!verified) {
                main.post { if (checkingRepair) help = HelpReport("Нет доступа к интернету",
                    "Проверьте Wi-Fi или кабель. Настройки обхода не изменялись.", offline=true) }
                return@operation
            }
            main.post {
                if (checkingRepair) {
                    help = HelpReport("Проверяем модуль", "Интернет доступен. Читаем состояние обхода и сохранённые результаты.", phase="checking")
                    notifyChanged()
                }
            }
            val state = backend.readState()
            persist(state.test, epoch)
            main.post {
                if (!checkingRepair || epoch != stateEpoch) return@post
                update = state.update
                val m = state.module
                if (m != null) { module = m; connected = true }
                accept(state.test)
                val issue = when {
                    cm.activeNetwork != active -> "Сеть изменилась. Повторите проверку."
                    update.blocksChanges -> "Сначала завершите обновление модуля."
                    snapshot.active -> "Дождитесь окончания подбора."
                    m == null -> "Проверьте доступ к модулю в Magisk."
                    else -> video.startRepair(snapshot, m, active.networkHandle, if (canRestore) confirmedName else "")
                }
                if (issue != null) help = HelpReport("Восстановление недоступно", issue)
                else help = HelpReport("Проверяем видео", "Ролик откроется автоматически. Дождитесь результата.", phase="checking")
            }
        }
    }

    fun diagnose() = operation("Проверяем интернет…") {
        val epoch = stateEpoch
        val network = getSystemService(ConnectivityManager::class.java)
        val caps = network.getNetworkCapabilities(network.activeNetwork)
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            main.post { helpAlternatives = false; help = HelpReport("Нет подключения к интернету", "Подключите Wi-Fi или сетевой кабель, затем нажмите «Проверить ещё раз».", offline = true) }
            return@operation
        }
        val verified = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) || probeInternet()
        main.post { busy = "Проверяем состояние обхода…"; notifyChanged() }
        try {
            val state = backend.readState(); val u = state.update
            if (u.blocksChanges) {
                main.post { update = u; help = HelpReport("Сначала завершите обновление", "Откройте «Обновление обхода». После установки потребуется перезагрузка.") }
                return@operation
            }
            val m = state.module ?: error("Не удалось прочитать состояние модуля")
            val s = state.test; persist(s, epoch)
            main.post {
                if (epoch != stateEpoch) return@post
                update = u; module = m; connected = true; accept(s); helpAlternatives = false
                help = if (s.active) HelpReport("Сейчас идёт подбор", "Дождитесь его окончания или остановите подбор. Во время проверки видео может не работать.")
                    else HelpReport(if (m.service == "running") "Обход включён" else "Обход нужно включить",
                        (if (verified) "Подключение к интернету подтверждено.\n" else "Сеть подключена, но проверочные сайты не ответили. Проверьте, открываются ли другие сервисы.\n") +
                        (if (m.service == "running") "Попробуйте перезапустить обход, затем откройте видео." else "Нажмите «Включить обход», затем проверьте видео."), true, phase = "repair")
            }
        } catch (e: Exception) {
            main.post { if (epoch == stateEpoch) { connected = false; help = HelpReport("Не удалось проверить состояние обхода", e.message ?: "Проверьте разрешение суперпользователя для SV Pocket."); appendLog(failureDetails(e)) } }
        }
    }
    private fun probeInternet(): Boolean {
        for (url in listOf("https://connectivitycheck.gstatic.com/generate_204", "https://ya.ru/")) {
            var c: HttpsURLConnection? = null
            try {
                c = URL(url).openConnection() as HttpsURLConnection
                c.requestMethod = "HEAD"; c.connectTimeout = 4000; c.readTimeout = 4000; c.instanceFollowRedirects = false
                if (c.responseCode in 200..399) return true
            } catch (_: Exception) { } finally { c?.disconnect() }
        }
        return false
    }
    fun checkUpdates(automatic: Boolean = false) {
        if (checkingUpdates || updateRequested || (automatic && (!automaticUpdateCheck || backendFactory != null))) return
        val now = System.currentTimeMillis(); val previous = prefs.getLong("check_attempt", 0)
        if (automatic && now >= previous && now - previous < 24 * 60 * 60 * 1000) return
        prefs.edit().putLong("check_attempt", now).apply()
        checkingUpdates = true; updateMessage = "Проверяем обновления…"; notifyChanged()
        updateChecker.execute {
            try { val r = updater.check(); main.post { release = r; updateMessage = "Каталог обновлений проверен" } }
            catch (e: Exception) { main.post { updateMessage = "Не удалось проверить новые версии. ${e.message ?: "Проверьте интернет."}\nМожно повторить позже; доступен сохранённый каталог." } }
            finally { main.post { checkingUpdates = false; notifyChanged() } }
        }
    }
    fun startModuleUpdate(expectedVersion: Int) {
        val r = release ?: return
        if (r.versionCode != expectedVersion) { error = "Каталог обновился. Проверьте новую версию и подтвердите установку ещё раз."; notifyChanged(); return }
        if (!changesAllowed || r.versionCode <= module.versionCode || r.minAppVersion > BuildConfig.VERSION_CODE) return
        requestedRelease = r; updateRequested = true; updateProgress = -1; error = ""; notice = ""; notifyChanged()
        try { startForegroundService(Intent(this, ModuleUpdateService::class.java)) }
        catch (e: Exception) { updateRequested = false; error = "Не удалось начать обновление: ${e.message}"; notifyChanged() }
    }
    fun performModuleUpdate(done: () -> Unit) {
        if (!updateRequested || busy.isNotEmpty()) { done(); return }
        operation("Подготовка обновления…", updateOperation = true, finished = done) {
            val r = requestedRelease ?: error("Нет данных подтверждённого обновления")
            val current = backend.updateStatus()
            check(!current.blocksChanges && !backend.poll().active) { "Сначала завершите текущую операцию." }
            check(r.versionCode > backend.inspect().versionCode) { "Эта версия уже установлена." }
            val file = updater.download(r) { percent -> main.post {
                updateProgress = percent; busy = "Скачиваем обновление: $percent%"; notifyChanged()
            } }
            main.post { updateProgress = -1; busy = "Сохраняем настройки и устанавливаем обновление…"; notifyChanged() }
            val output = backend.installUpdate(file, r); main.post { appendLog(output) }
            val deadline = System.nanoTime() + 10L * 60 * 1_000_000_000
            var state = backend.updateStatus()
            while (state.installing && System.nanoTime() < deadline) {
                val copy = state; main.post { update = copy; notifyChanged() }
                Thread.sleep(1500); state = backend.updateStatus()
            }
            val final = state
            main.post {
                update = final
                notice = when {
                    final.pending -> "Обновление установлено. Перезагрузите приставку для завершения."
                    final.installing -> "Установка продолжается. Её состояние доступно на экране обновлений."
                    else -> "Обновление не завершено. Откройте подробности на экране обновлений."
                }
            }
        }
    }
    fun rebootAfterUpdate() = operation("Перезагружаем приставку…") { backend.reboot() }
    fun readLog() = operation("Читаем журнал…") { val text = backend.log(); main.post { fullLog = text; notice = "Журнал обновлён" } }
    fun poll() {
        if (busy.isNotEmpty() || cancelInFlight || updateRequested || polling || !connected && !snapshot.active && !update.installing) return
        polling = true
        val epoch = stateEpoch
        val wasActive = snapshot.active
        val wasInstalling = update.installing
        worker.execute {
            try {
                val state = backend.readState(includeModule = false)
                val u = state.update; val s = state.test; persist(s, epoch)
                val inspectAfter = epoch == stateEpoch && (wasActive && !s.active || wasInstalling && !u.installing) && !u.installing
                // Normal progress needs one UI update. For the final result
                // keep the early notification before the slower catalog inspection.
                if (!inspectAfter) {
                    main.post {
                        polling = false
                        if (epoch == stateEpoch) { update = u; accept(s) }
                        notifyChanged()
                    }
                    return@execute
                }
                main.post {
                    if (epoch == stateEpoch) { update = u; accept(s); notifyChanged() }
                }
                val m = if (epoch == stateEpoch) backend.inspect() else null
                main.post { if (epoch == stateEpoch && m != null) { module = m; connected = true; reconcileFastStart(m, snapshot, update) }; polling = false; notifyChanged() }
            } catch (e: Exception) { main.post { polling = false; if (epoch == stateEpoch) { error = "Не удалось обновить состояние: ${e.message}"; appendLog(failureDetails(e)) }; notifyChanged() } }
        }
    }
    private fun operation(label: String, updateOperation: Boolean = false, finished: () -> Unit = {}, block: () -> Unit) {
        if (busy.isNotEmpty() || cancelInFlight || updateRequested && !updateOperation || video.locksControls && label != STATE_CHECK) return
        busy = label; error = ""; notice = ""; notifyChanged()
        worker.execute {
            try { block() }
            catch (e: Exception) { main.post { error = e.message ?: e.javaClass.simpleName; appendLog("$label\n${failureDetails(e)}") } }
            finally { main.post { busy = ""; if (updateOperation) updateRequested = false; notifyChanged(); finished() } }
        }
    }
    fun diagnosticText(): String = buildString {
        val s = snapshot
        appendLine("SV Pocket ${BuildConfig.VERSION_NAME}")
        appendLine("Pocket ${module.version}")
        appendLine("Сервис: ${module.service}")
        appendLine("Стратегия: ${module.selected}")
        appendLine("YouTube TV · режим TCP: $tvTcp")
        appendLine("Версия YouTube TV · ${tvVersion()}")
        appendLine("Сохранённая сессия: ${s.id}")
        appendLine(s.headline())
        appendLine("${s.completed}/${s.total}")
        appendLine("Сеть: ${s.status} · отмена: ${s.cancelRequested} · возврат настроек: ${s.restore.ifBlank { "—" }} · код выхода: ${s.exitCode.ifBlank { "—" }}")
        val run = video.run
        appendLine(videoDiagnostic(run, video.lastRepair, video.matches(s, module),
            run?.currentFor(video.bootStamp, videoNetwork()) == true))
        appendLine("Обновление: ${update.phase} v${update.version}")
        appendLine("Быстрый запуск: ${if (automaticFastStart) "автоматически" else "обычный"} · модуль ${module.fastStart} · ${prefs.getString("fast_start_foreground", "после замены APK фонового запуска нет")}")
        append("\n$error\n\n$operationLog\n\n${update.detail}\n\n${fullLog.ifEmpty { s.tail }}")
    }
    fun serviceLabel(status: String) = when (status) { "running" -> "включён"; "stopped" -> "выключен"; "degraded" -> "нужен перезапуск"; else -> "состояние неизвестно" }
}

// A network scan does not erase the previous video run. Only attribute its
// rows to a matching receipt, even when both scans used the same network.
internal fun videoDiagnostic(run: VideoRun?, repair: VideoRun?, matches: Boolean, current: Boolean) = buildString {
    when {
        run == null -> appendLine("Видеотест: не запускался")
        run.repair -> appendLine("Видеотест: идёт отдельное восстановление YouTube")
        !matches && !run.inProgress -> appendLine("Видеотест: нет результатов для текущего подбора")
        else -> {
            if (!matches) appendLine("Активная видеопроверка не связана с текущим сетевым подбором.")
            else if (!current) appendLine("Сохранённый видеотест. Совпадение сети и загрузки приставки не подтверждено.")
            appendLine("Сессия видеотеста: ${run.id}")
            appendLine("Результат относится к этой загрузке и сети: $current")
            appendLine("Видеотест: ${run.diagnosticText()}")
        }
    }
    append("Последнее отдельное восстановление YouTube: ${repair?.diagnosticText() ?: "не запускалось"}")
}
