package com.slawa99.pockettv

import android.content.Context
import java.io.File
import java.util.UUID

interface PocketBackend {
    fun ensureAutomaticFastStart(): FastStartResult
    fun inspect(): ModuleInfo
    fun poll(): TestSnapshot
    fun command(command: String, argument: String = ""): String
    fun launch(profile: String): String
    fun launchWithId(profile: String, id: String): String = launch(profile)
    fun videoTransition(action: String, session: String, catalog: String, original: String, target: String, direct: Boolean = false): String =
        error("Видеотест недоступен")
    fun log(): String
    fun updateStatus(): ModuleUpdateState = ModuleUpdateState()
    fun readState(includeModule: Boolean = true): BackendState {
        val update = updateStatus()
        return BackendState(if (includeModule && !update.installing) inspect() else null, poll(), update)
    }
    fun cancelTest(): TestSnapshot { command("cancel-test"); return poll() }
    fun installUpdate(file: File, release: ModuleRelease): String = error("Обновление недоступно")
    fun tvEvidence(start: Long): String = ""
    fun applyForTv(name: String, expected: ModuleInfo): String = error("Переключение недоступно")
    fun closeYoutubeTv() { error("Перезапуск YouTube недоступен") }
    fun reboot(): String = error("Перезагрузка недоступна")
}

class RootBackend(private val context: Context, private val timings: (String) -> Unit = {}) : PocketBackend {
    private val rootCommand = RootCommand()
    private val fastSource by lazy {
        File(context.filesDir, "fast_network_wait.sh").also { target ->
            context.assets.open("fast_network_wait.sh").use { source -> target.outputStream().use { source.copyTo(it) } }
        }
    }
    private val bridge by lazy {
        File(context.filesDir, "pocket_bridge.sh").also { target ->
            context.assets.open("pocket_bridge.sh").use { source ->
                target.outputStream().use { source.copyTo(it) }
            }
        }
    }
    override fun ensureAutomaticFastStart(): FastStartResult {
        val output = run("auto-fast-start", timeout = 25)
        return FastStartResult.entries.singleOrNull { result ->
            output.lineSequence().any { it == "@@FAST_AUTO ${result.wire}" }
        } ?: error("Не удалось подтвердить режим запуска.")
    }
    // Explicit remote action only. Do not clear YouTube data or other profiles.
    override fun closeYoutubeTv() {
        rootCommand.run("/system/bin/am force-stop --user current com.google.android.youtube.tv","youtube-tv",12)
    }
    override fun tvEvidence(start: Long): String {
        require(start in 1_000_000_000_000L..9_999_999_999_999L)
        return run("tv-evidence",start.toString(),timeout=38)
    }
    override fun applyForTv(name: String, expected: ModuleInfo): String {
        require(name in expected.strategyNames && PocketProtocol.safeName(name) &&
            PocketProtocol.safeName(expected.selected) && expected.catalogId.matches(Regex("[0-9a-f]{64}")) &&
            expected.tvTcp in setOf("on","off","external","unknown"))
        return run("tv-apply", name, expected.selected, expected.tvTcp, expected.catalogId,timeout=300)
    }
    override fun inspect(): ModuleInfo = PocketProtocol.module(run("inspect", timeout = 25))
    override fun poll(): TestSnapshot = PocketProtocol.test(run("poll", timeout = 25))
    override fun command(command: String, argument: String): String {
        require(command in setOf("start", "stop", "restart", "apply", "reapply", "tv-tcp-on", "tv-tcp-off", "cancel-test", "fast-start"))
        if (command in setOf("apply", "reapply", "tv-tcp-on", "tv-tcp-off")) require(PocketProtocol.safeName(argument))
        if (command == "fast-start") {
            require(argument == "on" || argument == "off")
            return run(command, argument, timeout = 25)
        }
        return run(command, *if (argument.isEmpty()) emptyArray() else arrayOf(argument), timeout = 300)
    }
    override fun videoTransition(action: String, session: String, catalog: String, original: String, target: String, direct: Boolean): String {
        require(action in setOf("try", "commit", "restore-on", "restore-off") &&
            (session.matches(Regex("[A-Za-z0-9-]{1,100}")) || direct && session.isEmpty()))
        require(catalog.matches(Regex("[0-9a-f]{64}")) && PocketProtocol.safeName(original) && PocketProtocol.safeName(target))
        // Preserve the full restore budget even if the previous worker needs
        // the bounded 30-second grace period to return its lock.
        val timeout = if (action.startsWith("restore-")) 280L else 240L
        val out = run("video-transition", action, session, catalog, original, target,
            if (direct) "direct" else "ranked", "timings", timeout = timeout)
        if (out.lineSequence().any { it == "@@VIDEO_STOP_RETRY processes" })
            timings("$target · Остановка процессов заняла более 60 с. Повторная остановка завершена.")
        videoWaitDetails(out)?.let { timings("$target · $it") }
        videoTimings(out)?.let { timings("$target · $it") }
        return videoReply(action, target, out)
    }
    override fun launch(profile: String) = launchWithId(profile, UUID.randomUUID().toString())
    override fun launchWithId(profile: String, id: String): String {
        require(profile in setOf("youtube", "all"))
        return run("launch-test", profile, id, timeout = 45, native = NativeRuntime.prepare(context))
    }
    override fun log(): String = run("log", timeout = 55)
    override fun updateStatus() = ModuleUpdateState.parse(run("update-status", timeout = 25))
    override fun readState(includeModule: Boolean) = PocketProtocol.state(run("state", if (includeModule) "full" else "quick", timeout = 25))
    override fun cancelTest() = PocketProtocol.test(run("cancel-test", timeout = 15))
    override fun installUpdate(file: File, release: ModuleRelease): String = run(
        "install-update", file.absolutePath, release.versionCode.toString(), release.sha256, timeout = 65)
    override fun reboot(): String = run("reboot-after-update", timeout = 15)

    private fun run(vararg args: String, timeout: Long, native: NativeInputs? = null): String {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "Root operation on UI thread" }
        val environment = native?.let {
            "POCKET_TV_CURL_SOURCE=${PocketProtocol.shellQuote(it.curl.absolutePath)} " +
                "POCKET_TV_CA_SOURCE=${PocketProtocol.shellQuote(it.certificates.absolutePath)} "
        }.orEmpty()
        val fastEnv = if (args.firstOrNull() == "auto-fast-start" || args.firstOrNull() == "fast-start" && args.getOrNull(1) == "on")
            "POCKET_TV_FAST_SOURCE=${PocketProtocol.shellQuote(fastSource.absolutePath)} " else ""
        val cmd = environment + fastEnv + "/system/bin/sh ${PocketProtocol.shellQuote(bridge.absolutePath)} " + args.joinToString(" ") { PocketProtocol.shellQuote(it) }
        return rootCommand.run(cmd, args.firstOrNull().orEmpty(), timeout)
    }
}
