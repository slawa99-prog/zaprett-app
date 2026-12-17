package com.slawa99.pockettv

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * One user-initiated test. The launch, cancellation and result state machine
 * lives on the main thread. All privileged reads and the return to this task
 * run on a serial worker. Do not send keys to, sign into or clear YouTube.
 */
internal class YoutubeTrial(
    private val host: Activity,
    private val clip: Int,
    private val attempt: Int,
    private val expectedNetwork: Long,
    private val caption: (String) -> Unit,
    private val fallback: (String) -> Unit,
    private val finish: (String, String, TvMeter?) -> Unit
) {
    companion object {
        const val TV = "com.google.android.youtube.tv"
        fun link(clip: Int, index: Int): Intent {
            val id = CoverProbe.ids[clip]
            // Different starting segments reduce reuse of a previous candidate's buffer.
            val start = ((index.coerceAtLeast(1) - 1) % 12) * 43
            val uri = Uri.parse("https://www.youtube.com/watch").buildUpon()
                .appendQueryParameter("v", id).appendQueryParameter("t","${start}s").build()
            return Intent(Intent.ACTION_VIEW, uri).setPackage(TV)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val poller = TvPoller()
    private val clock get() = SystemClock.elapsedRealtime()
    private val app = host.application as PocketApplication
    private val service = Intent(host,TvObserverService::class.java)
    private val link = link(clip,attempt)
    private val task = host.taskId
    private var meter: TvMeter? = null
    private var sawClient = false
    private var unreadable = 0
    private var left = false
    private var returning = false
    private var done = false
    private var pendingResult = ""
    private var pendingReason = ""
    @Volatile private var closed = false
    val inClient get() = !closed && meter != null

    fun start() {
        val supported = try {
            link.resolveActivity(host.packageManager)?.packageName == TV
        } catch (_: RuntimeException) { false }
        if (!supported) { useWeb("Нет обработчика ссылки YouTube TV"); return }
        caption("Готовим проверку в YouTube…")
        worker.execute {
            val canObserve = TvSensor.available()
            ui.post {
                if (closed) return@post
                if (!canObserve) { useWeb("Приставка не передаёт состояние плеера"); return@post }
                if (!valid()) { cancel(); return@post }
                try {
                    TvObserverService.ready = {
                        caption("Сейчас откроется YouTube. Возврат автоматический.")
                        ui.postDelayed({ launch() }, 1100)
                    }
                    TvObserverService.expired = { if (!closed) cancel() }
                    host.startForegroundService(service)
                    ui.postDelayed({ if (!closed && meter == null) useWeb("Не запущено наблюдение за видео") }, 6500)
                } catch (_: RuntimeException) { useWeb("Система ограничила фоновую проверку") }
            }
        }
    }

    private fun valid() = !host.isFinishing && !host.isDestroyed && expectedNetwork != 0L &&
        host.videoNetwork() == expectedNetwork &&
        host.getSystemService(PowerManager::class.java).isInteractive

    private fun launch() {
        if (closed) return
        if (!valid() || !host.hasWindowFocus()) { cancel(); return }
        meter = TvMeter(clock,clip)
        try { host.startActivity(link) }
        catch (_: RuntimeException) { meter = null; useWeb("YouTube не принял ссылку на ролик"); return }
        ui.postDelayed({ poll() }, 550)
        ui.postDelayed({ if (!closed && !returning) cancel() }, 78_000)
    }

    private fun poll() {
        if (closed || returning) return
        if (!valid()) { cancel(); return }
        worker.execute {
            val before = clock
            val sample = if (BuildConfig.BUILD_TYPE == "upgradeQa" && TvSensor.testRunner != null)
                TvSensor.sample() else poller.read()
            val now = clock
            val mono = System.nanoTime()
            ui.post {
                if (closed || returning) return@post
                if (!valid()) { cancel(); return@post }
                val m = meter ?: return@post
                when {
                    sample.front == TV -> {
                        sawClient = true
                        unreadable = 0
                        val result = m.tick(sample,now,mono)
                        if (result != null) {
                            val code = when {
                                result == "unknown" && m.unsupported &&
                                    !host.intent.getBooleanExtra("nativeOnly",false) -> "web"
                                result == "unknown" && m.noLaunch -> "no_start"
                                result == "unknown" && m.observedSeconds > 0 -> "partial"
                                result == "unknown" -> "uncertain"
                                else -> result
                            }
                            returnHere(code,m.report())
                            return@post
                        }
                    }
                    // During cold start Android may briefly report no resumed activity.
                    !sawClient && (sample.front.isEmpty() || sample.front == host.packageName) &&
                        now - m.began < 8000 -> Unit
                    // A missing dumpsys sample is not a transition to Home.
                    // Discard the uncertain interval, allow two retries. An
                    // identified different foreground app still cancels at once.
                    sawClient && sample.front.isBlank() && ++unreadable <= 2 -> {
                        if (m.tick(sample,now,mono) != null) { cancel(); return@post }
                    }
                    else -> { cancel(); return@post }
                }
                // On slow TVs a probe can itself take seconds. Do not add a
                // fixed half second to that latency and lose the next SF ring.
                ui.postDelayed({ poll() }, (680L - (clock - before)).coerceIn(100L,530L))
            }
        }
    }

    fun paused() { left = true }
    fun resumed() {
        if (closed || !left) return
        if (!returning) { cancel(); return }
        // Wait for this activity, not just for 'am task focus' to exit.
        if (returning && !done) {
            done = true
            if (!valid()) { cancel(); return }
            if (pendingResult=="web") useWeb(pendingReason)
            else complete(pendingResult,pendingReason)
        }
    }

    private fun stillWatching(): Boolean {
        repeat(3) { attempt ->
            if (closed) return false
            val front = TvSensor.foreground()
            if (front.isNotBlank()) return !closed && front == TV
            if (attempt < 2) SystemClock.sleep(300)
        }
        return false
    }

    private fun returnHere(code:String, why:String) {
        if (closed || returning) return
        returning = true
        poller.close()
        pendingResult = code
        pendingReason = why
        caption("Возвращаемся в SV Pocket…")
        worker.execute {
            // Do not steal focus after the user opened Home, settings or another app.
            if (!stillWatching()) {
                ui.post { if (!closed) cancel() }; return@execute
            }
            val ours = runCatching {
                host.getSystemService(ActivityManager::class.java).appTasks.firstOrNull {
                    @Suppress("DEPRECATION")
                    it.taskInfo.id == task
                }
            }.getOrNull()
            if (closed) return@execute
            if (ours == null || !app.returnFromTv(task)) {
                if (!closed && ours != null && TvSensor.foreground() == TV && !closed)
                    runCatching { ours.moveToFront() }
            }
        }
        ui.postDelayed({ if (!closed && !done) cancel() }, 14_000)
    }

    private fun cancel() = complete("pause","Проверка YouTube прервана. Стратегия не оценена.")
    private fun complete(code:String,why:String) {
        if (closed) return
        close()
        finish(code, why, meter)
    }
    private fun useWeb(why:String) {
        if (closed) return
        close()
        fallback(why)
    }
    fun close() {
        if (closed) return
        closed = true
        ui.removeCallbacksAndMessages(null)
        poller.close()
        worker.shutdownNow()
        TvObserverService.ready = null
        TvObserverService.expired = null
        runCatching { host.stopService(service) }
    }
}
