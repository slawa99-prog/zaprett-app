package com.slawa99.pockettv

import java.io.File

// Only present in upgradeQa. Package replacement and process lifecycle are real.
class UpgradeQaApplication : PocketApplication() {
    // The test emulator has no Magisk. Only a fresh CI fixture with a private
    // nonce can use the runner's fixed, hash-matched diagnostic commands.
    private fun qaRead(request: String): String {
        val nonce = File(filesDir, "qa-native").readText().trim()
        return java.net.Socket().use { socket ->
            socket.soTimeout = 7000
            socket.connect(java.net.InetSocketAddress("127.0.0.1", 38651), 1500)
            socket.getOutputStream().write("$nonce $request\n".toByteArray())
            socket.getInputStream().bufferedReader().readText().trim()
        }
    }

    internal override fun returnFromTv(taskId: Int): Boolean {
        if (!File(filesDir, "qa-native").exists()) return false
        return runCatching { qaRead("focus-$taskId") == "OK" }.getOrDefault(false)
    }

    override fun checkCovers(network: android.net.Network, clip: Int, finalCheck: Boolean): String? {
        if (File(filesDir,"qa-real-player").exists()) return super.checkCovers(network,clip,finalCheck)
        val invalid = File(filesDir,"qa-no-cover").exists() ||
            finalCheck && File(filesDir,"qa-final-no-cover").exists()
        File(filesDir,"qa-covers").appendText("clip=$clip final=$finalCheck invalid=$invalid\n")
        val bitmap=android.graphics.Bitmap.createBitmap(320,180,android.graphics.Bitmap.Config.ARGB_8888)
        val jpeg = java.io.ByteArrayOutputStream().also {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,80,it))
        }.toByteArray()
        bitmap.recycle()
        var i=0
        return CoverProbe.checkPair(clip) {
            val payload = if (invalid && ++i==2) jpeg.copyOf(64) else jpeg
            CoverProbe.decode("image/jpeg",payload.inputStream(),payload.size.toLong())
        }
    }
    override fun videoProviderAsset(): String {
        val live = File(filesDir,"qa-live")
        return when {
            File(filesDir,"qa-real-player").exists() -> super.videoProviderAsset()
            File(filesDir,"qa-refused").exists() -> "qa_refused.js"
            File(filesDir,"qa-fail-initial").exists() && (!live.exists() || live.readText()=="BASE") -> "qa_failure.js"
            else -> "qa_video_provider.js"
        }
    }
    override fun onCreate() {
        if (File(filesDir, "qa-native").exists()) {
            TvSensor.testRunner = { command ->
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(command.trim().toByteArray())
                qaRead(java.math.BigInteger(1, digest).toString(16).padStart(64, '0'))
            }
        }
        val mode = File(filesDir, "qa-mode")
        val events = File(filesDir, "qa-upgrade-events")
        if (mode.exists()) events.appendText("process\n")
        backendFactory = { ctx ->
            if (File(ctx.filesDir,"qa-video-fixture").exists()) QaVideoBackend(ctx.filesDir)
            else object : PocketBackend {
                override fun inspect(): ModuleInfo {
                    val selected = File(ctx.filesDir, "qa-selected").readText().trim()
                    val start = mode.readText().trim()
                    events.appendText("inspect $start\n")
                    return ModuleInfo("v74-sv1","running",selected,listOf(selected),true,
                        bootEnabled=true,versionCode=74,catalogId="qa-upgrade",fastStart=start)
                }
                override fun poll() = TestSnapshot()
                override fun command(command: String, argument: String): String {
                    events.appendText("unexpected $command\n")
                    error("Unexpected mutation during upgrade")
                }
                override fun launch(profile: String) = error("Unexpected network test")
                override fun log() = ""
                override fun ensureAutomaticFastStart(): FastStartResult {
                    events.appendText("fast\n")
                    return when (mode.readText().trim()) {
                        "on" -> FastStartResult.ALREADY_ON
                        "off" -> { mode.writeText("on"); FastStartResult.APPLIED }
                        else -> error("Unknown fixture")
                    }
                }
            }
        }
        super.onCreate()
    }
}

// Test boundaries for the native module, confined to this non-delivery build type.
private class QaVideoBackend(private val dir: File) : PocketBackend {
    private val names = listOf("A-network-first","B-slow","C-mid","D","E","F-late","G-reserve","H-last")
    private val selected=File(dir,"qa-selection")
    private val live=File(dir,"qa-live")
    private val sid=File(dir,"qa-session")
    private val tv=File(dir,"qa-tv")
    private val tcp=File(dir,"qa-tv-tcp")
    private fun trace(s:String){File(dir,"qa-events").appendText(s+"\n")}
    private val series = File(dir,"qa-native-series").exists()
    private val seriesNames = listOf("alt1", "2alt2", "2alt3", "2alt4", "2alt5") + (6..300).map { "ALT" + it.toString().padStart(3,'0') }
    private val photo get() = File(dir, "qa-interrupted").exists()
    private val photoNames = listOf("2025_01_06", "2alt2", "2alt3", "2alt4", "2alt5") + (6..300).map { "ALT$it" }
    override fun inspect(): ModuleInfo {
        // Hold one foreground refresh while the TV still remembers a running service.
        val hold=File(dir,"qa-hold-refresh")
        if (tv.exists() && hold.exists()) {
            val marker=File(dir,"qa-reading")
            val deadline=android.os.SystemClock.elapsedRealtime()+60_000
            marker.writeText("waiting")
            try {
                while (hold.exists()) {
                    check(android.os.SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for refresh release" }
                    Thread.sleep(100)
                }
            } finally { marker.delete() }
        }
        if (series) return ModuleInfo("v74-sv1","running",selected.readText(),seriesNames,true,
            bootEnabled=true,versionCode=74,catalogId="qa-video",fastStart="on",tvTcp="off")
        if (photo) return ModuleInfo("v74-sv1","running","2alt4",photoNames,true,
            bootEnabled=true,versionCode=74,catalogId="qa-video",fastStart="on")
        val mode=when { !tv.exists() -> "unknown"; tcp.exists() -> "on"; else -> "off" }
        return ModuleInfo("v74-sv1",if(live.exists() && live.readText()=="off") "stopped" else "running",
            if(selected.exists()) selected.readText() else "BASE",names+"BASE"+(if(tv.exists()) listOf("2alt4") else emptyList()),
            true,bootEnabled=true,versionCode=74,catalogId="qa-video",fastStart="on",tvTcp=mode)
    }
    override fun poll()=if(series) TestSnapshot("qa-saved-300","completed",300,profile="youtube",restore="ok",
        results=seriesNames.map { ProbeResult(it,"OK",if (it=="alt1") 4 else 3,4,3,4,3,4) },catalogId="qa-video")
        else if(photo) TestSnapshot("interrupted-300","interrupted",300,profile="youtube",
        results=photoNames.map { ProbeResult(it,"OK",4,4,4,4,4,4) },catalogId="qa-video")
        else if(!sid.exists()) TestSnapshot() else TestSnapshot(sid.readText(),"completed",names.size,profile="youtube",
        results=names.mapIndexed { i,n -> ProbeResult(n,"OK",10-i,10,0,0,0,0) },restore="ok",catalogId="qa-video")
    override fun launchWithId(profile:String,id:String):String {sid.writeText(id);trace("network");return "@@ID $id"}
    override fun launch(profile:String)=error("use explicit session")
    override fun ensureAutomaticFastStart()=FastStartResult.ALREADY_ON
    override fun closeYoutubeTv() { trace("close-youtube") }
    override fun tvEvidence(start: Long): String {
        check(tv.exists() && start>0)
        trace("evidence")
        if (File(dir,"qa-short").exists()) return "@@TV_LOG read\n@@TV_SIGNAL MC_OTHER 40\n@@TV_SIGNAL OPENED_AVC 1"
        return "@@TV_LOG read\n@@TV_SIGNAL TIMEOUT 2\n@@TV_SIGNAL OPENED_VP9 1\n@@TV_SIGNAL MC_OTHER 40\n@@PROFILE 1 2alt4\n@@PROFILE 1 BASE\n@@PROFILE 2 B-slow\n@@PROFILE_END ok"
    }
    override fun applyForTv(name:String,expected:ModuleInfo):String {
        check(inspect()==expected && name=="B-slow")
        return command("apply",name)
    }
    override fun command(command:String,argument:String): String {
        if (command=="tv-tcp-on" || command=="tv-tcp-off") {
            check(tv.exists() && selected.readText()==argument && live.readText()==argument)
            if (command=="tv-tcp-on") check(tcp.createNewFile()) else check(tcp.delete())
            trace("$command $argument")
        }
        if (command=="reapply" || command=="apply") {
            if(command=="reapply") check(argument==inspect().selected)
            trace("$command $argument")
            selected.writeText(argument);live.writeText(argument)
        }
        return ""
    }
    override fun log()=""
    override fun videoTransition(action:String,session:String,catalog:String,original:String,target:String,direct:Boolean):String {
        if (action == "try" && File(dir,"qa-stop-failed").delete()) {
            trace("stop-failed $action $target")
            throw RootCommandFailure("Не удалось остановить службу.",
                "Root command: video-transition; exit: 76\n@@VIDEO_STOP_FAILURE serial processes deadline", 76)
        }
        if (action == "try" && File(dir,"qa-module-timeout").delete()) {
            trace("timeout $action $target")
            throw RootCommandFailure("Нет ответа модуля.",
                "Root command: video-transition; timeout: 240 s", timedOut = true)
        }
        if (File(dir,"qa-module-busy").exists()) {
            trace("busy $action $target")
            throw RootCommandFailure("Предыдущая операция ещё выполняется. Дождитесь её завершения.",
                "Root command: video-transition; exit: 75", 75)
        }
        check(catalog=="qa-video")
        when {
            series -> check(direct && session=="qa-saved-300")
            photo -> check(direct && session=="interrupted-300")
            !sid.exists() -> check(direct && session=="")
            else -> check(session==sid.readText())
        }
        trace("$action $target")
        return when(action){
            "try" -> {
                // Hold only the fixture worker, with four actual passes in the series.
                if (series && target == "ALT008") {
                    val hold = File(dir, "qa-wait-banner")
                    val deadline = android.os.SystemClock.elapsedRealtime() + 65_000
                    while (hold.exists() && android.os.SystemClock.elapsedRealtime() < deadline)
                        Thread.sleep(100)
                }
                val available = when {
                    File(dir,"qa-exhaust").exists() -> emptyList()
                    series -> seriesNames.take(8)
                    photo -> listOf(photoNames.first())
                    !sid.exists() -> listOf("BASE")
                    File(dir,"qa-real-player").exists() -> listOf("B-slow")
                    File(dir,"qa-second-group").exists() -> listOf("G-reserve")
                    else -> listOf("B-slow","C-mid","D","E","F-late","G-reserve")
                }
                if (target in available) { live.writeText(target); "ready" } else "no_service"
            }
            "commit" -> {
                // The remote-navigation test scrolls the old list before the module acknowledges the winner.
                val hold = File(dir,"qa-hold-commit")
                val deadline = android.os.SystemClock.elapsedRealtime() + 90_000
                while (hold.exists()) {
                    check(android.os.SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for the test remote" }
                    Thread.sleep(100)
                }
                selected.writeText(target); live.writeText(target); "committed"
            }
            else -> {selected.writeText(original);live.writeText(if(action=="restore-off") "off" else original);"restored"}
        }
    }
}
