package com.slawa99.pockettv

import android.app.Activity
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.KeyEvent
import android.view.View
import android.widget.ListView
import android.widget.Button
import android.app.AlertDialog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TvNavigationTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    @Test fun failedRetestAndDelayedStopDoNotOverwriteVideoHistory() {
        val ctx = instrument.targetContext
        val pref = ctx.getSharedPreferences("isolated-video-qa", android.content.Context.MODE_PRIVATE)
        val isolated = object : android.content.ContextWrapper(ctx) {
            override fun getSharedPreferences(name: String, mode: Int) = pref
        }
        val names = (1..5).map { "s" + it }
        val success = VideoRun("r", "catalog", "s1", true, names, 123L,
            rows=names.mapIndexed { i, name -> VideoMark(name,"pass",1000L+i) }, phase="done", winner="s1", webOnly=true)
        val s = TestSnapshot("r","completed",5,catalogId="catalog",
            results=names.map { ProbeResult(it,"OK",1,1,1,1,1,1) })
        val m = ModuleInfo("v74","running","s1",names,true,versionCode=74,catalogId="catalog")
        val errors = mutableListOf<String>()
        fun tournament() = VideoTournament(isolated, java.util.concurrent.Executor { it.run() },
            android.os.Handler(android.os.Looper.getMainLooper()), { _,_,_ -> error("unexpected module operation") },
            {}, { errors.add(it) }).also { it.attach { error("unexpected player") } }
        try {
            assertTrue(pref.edit().clear().putString("run",success.encode()).commit())
            val t = tournament()
            t.armSaved(s,m,0)
            t.tick(s,m,true,true,0)
            assertEquals(success,t.run)
            assertTrue(errors.single().contains("сети"))
            assertTrue(t.armed.isEmpty())
            t.armed = s.id // simulate a pending automatic start after network completion
            assertFalse(t.cancelPending("stale"))
            assertTrue(t.cancelPending("r"))
            t.tick(s,m,true,true,123L)
            assertEquals(success,tournament().run)
            val paused = success.copy(phase="paused",winner="")
            assertTrue(pref.edit().putString("run",paused.encode()).commit())
            assertFalse("Unknown boot: keep scores for display only", tournament().canResume(s,m,123L))
            val earlier = paused.copy(startedBoot=t.bootStamp+1)
            assertTrue(pref.edit().putString("run",earlier.encode()).commit())
            val historical = tournament()
            assertEquals(earlier, historical.run)
            assertFalse("Matching network handle after reboot", historical.canResume(s,m,123L))
            assertTrue(pref.edit().putString("run",paused.copy(startedBoot=t.bootStamp).encode()).commit())
            val resume = tournament()
            assertFalse(resume.canResume(s,m,456L))
            assertFalse(resume.canResume(s,m.copy(selected="s2"),123L))
            assertTrue(resume.canResume(s,m,123L))
            val legacySuccess = success.copy(meterRevision=2)
            assertTrue(pref.edit().putString("run",legacySuccess.encode()).commit())
            val beforeUpgrade=tournament()
            assertFalse(beforeUpgrade.matches(s,m))
            assertFalse(beforeUpgrade.canResume(s,m,123L))
            val old = success.copy(phase="paused",winner="",rows=listOf(VideoMark("s1","stall")))
            val legacyJson = org.json.JSONObject(old.encode()).apply { remove("meterRevision") }.toString()
            assertTrue(pref.edit().putString("run",legacyJson).commit())
            val migration=tournament()
            assertFalse(migration.canResume(s,m,123L))
            migration.armSaved(s,m,123L)
            assertTrue(migration.run!!.rows.isEmpty())
            assertEquals(names,migration.run!!.queue)
            assertEquals("r",migration.run!!.directSession)
            resume.armSaved(s,m.copy(service="stopped"),123L)
            assertFalse(resume.run!!.wasOn)
            assertTrue(pref.edit().putString("run",success.encode()).commit())
            val manual=tournament()
            manual.rejectPlayback("s1","catalog")
            val saved=tournament().run!!
            assertEquals("stopped",saved.phase)
            assertTrue(saved.winner.isEmpty())
            assertEquals(4,saved.passCount)
            assertEquals("rejected",saved.rows.first().status)
        } finally { pref.edit().clear().commit() }
    }

    @Test fun recoveryIsLocalAndCannotDiscardANewerRunOrTheNetworkReceipt() {
        val ctx = instrument.targetContext
        val prefs = ctx.getSharedPreferences("isolated-discard-qa", android.content.Context.MODE_PRIVATE)
        val isolated = object : android.content.ContextWrapper(ctx) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        val names = listOf("2alt4", "2alt2", "2alt3", "alt1", "ALT")
        val m = ModuleInfo("v74-sv2","running",names[0],names,true,versionCode=74,catalogId="new")
        val s = TestSnapshot("test","completed",names.size,profile="youtube",restore="ok",catalogId="new",
            results=names.mapIndexed { i,n -> ProbeResult(n,"OK",5-i,5,0,0,0,0) })
        val calls = mutableListOf<String>()
        fun tournament() = VideoTournament(isolated, java.util.concurrent.Executor { it.run() },
            android.os.Handler(android.os.Looper.getMainLooper()), { action,_,_ ->
                calls.add(action)
                throw RootCommandFailure("Предыдущая операция ещё выполняется.", "busy", 75)
            }, {}, { fail(it) }).also { it.attach { error("unexpected player") } }
        try {
            val old = VideoRun("test","old","2alt2",true,names,17L,phase="recover",owned="2alt4",
                message="Проверьте Magisk. Предыдущая операция ещё выполняется.")
            assertTrue(prefs.edit().clear().putString("run",old.encode()).putString("network","retained").commit())
            val stuck = tournament()
            stuck.armed = s.id
            val expected = stuck.run!!
            assertFalse(stuck.matches(s,m))
            assertTrue(expected.recoveryHint.contains("Модуль занят"))
            assertFalse(expected.recoveryHint.contains("Magisk"))
            stuck.tick(s,m,true,true,17L)
            assertTrue(calls.isEmpty())
            assertFalse(stuck.discardRecovery(expected.copy()))
            assertTrue(stuck.discardRecovery(expected))
            assertFalse(stuck.locksControls)
            assertNull(tournament().run)
            assertEquals("retained",prefs.getString("network",null))
            assertTrue(tournament().armed.isEmpty())
            stuck.tick(s,m,true,true,17L)
            assertTrue(calls.isEmpty())
            stuck.armSaved(s,m.copy(service="degraded"),17L)
            assertTrue(stuck.run!!.wasOn)
            assertEquals("2alt4",stuck.run!!.original)
            assertFalse(stuck.discardRecovery(expected))
            assertFalse(stuck.discardRecovery(stuck.run!!))
            assertEquals("ready",stuck.run!!.phase)

            val paused = old.copy(phase="paused",owned="",original="2alt4",catalog="new",startedBoot=stuck.bootStamp,
                rows=listOf(VideoMark(names.first(),"stall")))
            assertTrue(prefs.edit().putString("run",paused.encode()).commit())
            val recheck = tournament()
            assertTrue(recheck.canResume(s,m,17L))
            recheck.armSaved(s,m,17L,fresh=true)
            assertEquals(names,recheck.run!!.queue)
            assertTrue(recheck.run!!.rows.isEmpty())
            assertFalse(recheck.run!!.catalogOnly)
            val repair = old.copy(original=names.first(),repair=true,catalogOnly=true,directSession=s.id)
            assertTrue(prefs.edit().putString("run",paused.encode()).putString("repair",repair.encode()).commit())
            val pendingRepair = tournament()
            assertTrue(pendingRepair.run!!.repair)
            assertTrue(pendingRepair.discardRecovery(pendingRepair.run!!))
            assertNull(tournament().lastRepair)
            assertEquals(paused,tournament().run)
            assertTrue(calls.isEmpty())
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun corruptVideoCheckpointsDoNotCrashOrAutoApply() {
        val run = VideoRun("session","catalog","A",true,listOf("A","B"),123L,
            rows=listOf(VideoMark("A","pass",2300)),phase="paused",webOnly=true)
        assertEquals(run,VideoRun.decode(run.encode()))
        val native = run.copy(nativeTv=true,webOnly=false)
        assertEquals(native, VideoRun.decode(native.encode()))
        assertNull(VideoRun.decode(run.copy(nativeTv=true).encode()))
        assertNull(VideoRun.decode(run.copy(webOnly=false).encode()))
        // A pre-1.6 pass was measured by the embedded player. It must not be
        // relabelled as a YouTube TV pass or mixed with a native run.
        val legacy = org.json.JSONObject(run.encode()).apply {
            remove("nativeTv"); remove("webOnly"); remove("tvNote")
        }
        assertEquals(run, VideoRun.decode(legacy.toString()))
        for (id in listOf("",run.id)) {
            val manual = run.copy(directSession=id, catalogOnly=id.isEmpty())
            assertEquals(manual,VideoRun.decode(manual.encode()))
        }
        assertEquals(run.copy(phase="recheck",owned="A",confirmClip=1),
            VideoRun.decode(run.copy(phase="recheck",owned="A",confirmClip=1).encode()))
        assertNull(VideoRun.decode(run.copy(phase="recheck",owned="B",confirmClip=1).encode()))
        assertNull(VideoRun.decode("{"))
        assertNull(VideoRun.decode("{}"))
        assertNull(VideoRun.decode(run.copy(queue=listOf("B","A")).encode()))
        assertNull(VideoRun.decode(run.copy(queue=listOf("A","A")).encode()))
        assertNull(VideoRun.decode(run.copy(rows=listOf(VideoMark("A","pass",0))).encode()))
        assertNull(VideoRun.decode(run.copy(phase="done",winner="B").encode()))
    }

    @Test fun localCodecProbesRunIndependentlyOfPlaybackFeedback() {
        val result = CodecProbes.run(instrument.targetContext)
        for (name in listOf("AVC", "VP9", "AAC", "OPUS")) assertTrue(result, "$name=OK" in result)
        assertTrue(result, "AV1=" in result)
    }

    @Test fun identicalProgressAvoidsWritesButChangedOrDamagedHistoryIsSaved() {
        val dir = File(instrument.targetContext.cacheDir, "history-qa-" + System.nanoTime())
        assertTrue(dir.mkdir())
        val context = object : android.content.ContextWrapper(instrument.targetContext) {
            override fun getFilesDir(): File = dir
        }
        try {
            val store = HistoryStore(context)
            val file = File(dir, "last-test.json")
            val snapshot = TestSnapshot("same-run", "running", 300, current = "ALT12",
                results = (1..300).map { ProbeResult("ALT" + it, "OK", 4,4,3,4,2,4) }, tail = "waiting")
            store.save(snapshot)
            assertTrue(file.setLastModified(1_600_000_000_000L))
            val stamp = file.lastModified()
            repeat(20) { store.save(snapshot.copy(results = snapshot.results.toList())) }
            assertEquals(stamp, file.lastModified())
            val updated = snapshot.copy(tail = "new line", cancelRequested = true)
            store.save(updated)
            assertEquals(updated, HistoryStore(context).load())
            val correct = file.readBytes()
            file.writeBytes(ByteArray(correct.size))
            store.save(updated)
            assertArrayEquals(correct, file.readBytes())
            assertTrue(file.delete())
            store.save(updated)
            assertEquals(updated, HistoryStore(context).load())
        } finally { dir.deleteRecursively() }
    }
    private class FakeBackend : PocketBackend {
        val names = (1..297).map { if (it == 11) "general (ALT11)" else "strategy-${it.toString().padStart(3, '0')}" }
        var snapshot = TestSnapshot("persistent-test", "completed", 2, started = 1791072000,
            results = listOf(ProbeResult(names[0], "OK", 1, 4, 1, 4, 1, 4), ProbeResult(names[10], "OK", 4, 4, 3, 4, 3, 4)), moduleVersion = "v71", catalogId = "fixture-v71")
        @Volatile var calls = 0
        var selected = names[10]
        var moduleVersion = 71
        @Volatile var fastStart = "off"
        val automaticCalls = AtomicInteger()
        override fun ensureAutomaticFastStart(): FastStartResult {
            automaticCalls.incrementAndGet()
            fastStart = "on"
            return FastStartResult.APPLIED
        }
        var updateState = ModuleUpdateState()
        var installs = 0
        val inspections = AtomicInteger()
        @Volatile var blockedRead: CountDownLatch? = null
        val readEntered = CountDownLatch(1)
        val cancelReceived = CountDownLatch(1)
        override fun inspect(): ModuleInfo {
            inspections.incrementAndGet()
            return ModuleInfo("v$moduleVersion", "running", selected, names, true, bootEnabled = true, versionCode = moduleVersion, catalogId = "fixture-v$moduleVersion", fastStart = fastStart)
        }
        override fun readState(includeModule: Boolean): BackendState {
            val state = super.readState(includeModule)
            blockedRead?.let { readEntered.countDown(); check(it.await(15, TimeUnit.SECONDS)) }
            return state
        }
        override fun cancelTest(): TestSnapshot {
            snapshot = snapshot.copy(cancelRequested = true)
            cancelReceived.countDown()
            return snapshot
        }
        override fun updateStatus() = updateState
        override fun installUpdate(file: File, release: ModuleRelease): String {
            UpdateSecurity.validateZip(file, release)
            installs++; updateState = ModuleUpdateState("pending_reboot", release.versionCode, "Fake installer: archive verified; no device changes")
            return "staged"
        }
        override fun poll() = snapshot
        override fun command(command: String, argument: String): String {
            calls++; if (command == "apply") selected = argument
            if (command == "fast-start") fastStart = argument
            return "ok"
        }
        override fun launch(profile: String): String {
            snapshot = TestSnapshot("failed-test", "failed", 297, failure = "Не удалось запустить curl")
            return "started"
        }
        override fun log() = "QA-DIAG-FIRST\n" + "Строка журнала\n".repeat(50000) + "QA-DIAG-LAST"
    }
    private fun tagged(activity: Activity, tag: String): View = activity.window.decorView.findViewWithTag(tag)
    private fun key(code: Int) {
        instrument.sendKeyDownUpSync(code)
        // The main queue can be idle before the next layout/accessibility frame.
        // Wait for the visible response before injecting another remote press.
        instrument.uiAutomation.waitForIdle(100, 5000)
        instrument.waitForIdleSync()
    }
    private fun waitForIdle(app: PocketApplication) {
        repeat(60) { if (app.busy.isEmpty() && app.connected) { instrument.waitForIdleSync(); return }; Thread.sleep(100) }
        fail("Application did not connect: ${app.error}")
    }
    private fun waitForWindow(activity: Activity) {
        repeat(60) {
            var ready = false
            instrument.runOnMainSync { ready = activity.hasWindowFocus() && activity.window.decorView.isLaidOut }
            if (ready) { instrument.waitForIdleSync(); return }
            Thread.sleep(100)
        }
        shell("mkdir -p /sdcard/Download/pocket-tv-qa")
        shell("screencap -p /sdcard/Download/pocket-tv-qa/window-failure.png")
        println(String(shell("dumpsys window")).lineSequence().filter { "mCurrentFocus" in it || "mFocusedApp" in it }.joinToString("\n"))
        fail("Activity did not receive input focus; destroyed=${activity.isDestroyed}, finishing=${activity.isFinishing}, changing=${activity.isChangingConfigurations}")
    }
    private fun waitForList(list: ListView) {
        repeat(60) {
            var ready = false
            instrument.runOnMainSync { ready = list.hasFocus() && list.childCount > 0 && !list.isLayoutRequested }
            if (ready) return
            Thread.sleep(50)
        }
        fail("Strategy list did not settle before remote input")
    }
    private fun moveDownTo(list: ListView, position: Int) {
        // Native ListView can use one press to reveal a clipped card before
        // changing selection. The tablet taskbar changes the available height.
        // Verify reaching the requested row, with a finite limit on key presses.
        repeat(100) {
            var selected = -1
            instrument.runOnMainSync {
                assertTrue("Remote focus left the strategy list", list.hasFocus())
                selected = list.selectedItemPosition
            }
            if (selected >= position) return
            key(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        fail("Remote could not reach strategy row $position")
    }
    private fun shell(command: String): ByteArray =
        ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    private fun screenshot(activity: Activity, name: String) {
        waitForWindow(activity)
        // Gradle uninstalls the target APK after instrumentation; app-private files disappear.
        shell("mkdir -p /sdcard/Download/pocket-tv-qa")
        shell("screencap -p /sdcard/Download/pocket-tv-qa/$name.png")
    }
    @Test fun remoteNavigationAndHistorySurviveActivityRestart() {
        val fake = FakeBackend()
        PocketApplication.backendFactory = { fake }
        instrument.setInTouchMode(false)
        val context = instrument.targetContext
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        var scenario = ActivityScenario.launch<MainActivity>(intent)
        lateinit var activity: MainActivity
        scenario.onActivity { activity = it }
        val app = activity.application as PocketApplication
        waitForIdle(app)
        screenshot(activity, "00-launch")

        fun click(tag: String) {
            instrument.runOnMainSync { assertTrue("Focus $tag", tagged(activity, tag).requestFocus()) }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        fun expectFocus(tag: String) {
            instrument.runOnMainSync { assertEquals("Remote focus", tag, activity.currentFocus?.tag) }
        }
        expectFocus("home_primary")
        screenshot(activity, "00-home-primary")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("home_smarttube")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("home_test")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("home_help")
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("home_primary")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("home_help")
        screenshot(activity, "00-after-down")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("home_test")
        key(KeyEvent.KEYCODE_DPAD_CENTER); expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("video_only")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(instrument.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("сохранённому рейтингу").isNotEmpty())
        key(KeyEvent.KEYCODE_BACK); waitForWindow(activity); expectFocus("video_only")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_BACK); expectFocus("home_test")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("home_help")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("nav_0")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("nav_2")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("nav_2")

        click("nav_6"); key(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrument.runOnMainSync {
            assertEquals("open_updates", activity.currentFocus?.tag)
            assertTrue(tagged(activity, "nav_6").isSelected)
            assertFalse(tagged(activity, "nav_0").isSelected)
        }
        screenshot(activity, "01-settings")
        key(KeyEvent.KEYCODE_DPAD_DOWN); key(KeyEvent.KEYCODE_DPAD_DOWN)
        expectFocus("open_advanced")
        assertEquals("on", fake.fastStart)
        assertEquals(1, fake.automaticCalls.get())
        instrument.runOnMainSync { assertNull(activity.window.decorView.findViewWithTag<View>("fast_start")) }
        click("open_advanced")
        click("fast_start"); key(KeyEvent.KEYCODE_BACK); waitForWindow(activity)
        assertEquals(0, fake.calls)
        instrument.runOnMainSync { app.setFastStart(false) }; waitForIdle(app)
        instrument.runOnMainSync { app.refresh() }; waitForIdle(app)
        assertFalse(app.automaticFastStart)
        assertEquals("off", fake.fastStart)
        assertEquals(1, fake.automaticCalls.get())
        instrument.runOnMainSync {
            assertTrue((tagged(activity, "fast_start") as Button).text.startsWith("Обычный запуск"))
            app.setFastStart(true)
        }; waitForIdle(app)
        assertTrue(app.automaticFastStart)
        assertEquals("on", fake.fastStart)
        click("restart"); waitForIdle(app)
        assertEquals(3, fake.calls)
        key(KeyEvent.KEYCODE_BACK)
        instrument.runOnMainSync { assertEquals("open_advanced", activity.currentFocus?.tag) }
        click("open_about"); screenshot(activity, "01-about")
        repeat(8) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        screenshot(activity, "01-about-bottom")
        key(KeyEvent.KEYCODE_BACK)
        click("open_advanced"); click("open_log"); waitForIdle(app)
        click("share_log")
        val shareName = "SV QA: получить журнал"
        val match = instrument.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText(shareName).first()
        val box = android.graphics.Rect().also { match.getBoundsInScreen(it) }
        shell("input tap ${box.centerX()} ${box.centerY()}")
        instrument.uiAutomation.waitForIdle(200, 4000)
        if (instrument.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(shareName)?.isNotEmpty() == true)
            key(KeyEvent.KEYCODE_DPAD_CENTER)
        var log = ""
        for (i in 1..30) {
            log = String(shell("logcat -d -s SVPocketShareQA:I"))
            if ("FULL_READ_ONLY_FILE" in log) break
            Thread.sleep(150)
        }
        assertTrue("Receiver did not read the full log: $log", "FULL_READ_ONLY_FILE" in log)
        waitForWindow(activity)
        val copied = CountDownLatch(1)
        instrument.runOnMainSync {
            assertTrue(tagged(activity, "share_log").isShown)
            val none = DiagnosticShare.choose(activity, emptyList(), { copied.countDown() }, { fail("No receiver expected") })
            none.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        }
        assertTrue("The dialog must deliver its posted Copy callback", copied.await(4, TimeUnit.SECONDS))
        waitForWindow(activity)
        key(KeyEvent.KEYCODE_BACK); click("open_strategies")
        click("video_only")
        assertTrue(instrument.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("сохранённому рейтингу").isNotEmpty())
        key(KeyEvent.KEYCODE_BACK); waitForWindow(activity)
        val list = tagged(activity, "strategy_list") as ListView
        instrument.runOnMainSync { list.requestFocus(); list.setSelection(0) }
        waitForList(list)
        moveDownTo(list, 25)
        screenshot(activity, "01-strategies-scrolled")
        instrument.runOnMainSync {
            assertTrue("Selected=${list.selectedItemPosition}, first=${list.firstVisiblePosition}, focus=${activity.currentFocus?.tag}", list.selectedItemPosition >= 25)
            assertTrue("Strategy list did not scroll", list.firstVisiblePosition > 0)
        }
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        instrument.runOnMainSync { assertEquals("nav_6", activity.currentFocus?.tag) }
        key(KeyEvent.KEYCODE_BACK)
        click("open_tests")
        // Regression: from All services, Left used to skip YouTube and jump to
        // Settings. Use real D-pad events, not requestFocus(), for these routes.
        expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("video_only")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(instrument.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("сохранённому рейтингу").isNotEmpty())
        key(KeyEvent.KEYCODE_BACK); waitForWindow(activity)
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("test_youtube")
        screenshot(activity, "02-youtube-focused")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("YouTube test confirmation must open", instrument.uiAutomation.rootInActiveWindow
            .findAccessibilityNodeInfosByText("адреса YouTube").isNotEmpty())
        shell("screencap -p /sdcard/Download/pocket-tv-qa/02-youtube-confirm.png")
        key(KeyEvent.KEYCODE_BACK)
        // Dialog dismissal can leave the activity without window focus even
        // after the event queue is idle; the next D-pad event would be lost.
        waitForWindow(activity)
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("nav_2")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("strategy_list")
        waitForList(tagged(activity, "strategy_list") as ListView)
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("strategy_list")
        waitForList(tagged(activity, "strategy_list") as ListView)
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("test_youtube")
        screenshot(activity, "02-results")
        assertEquals("general (ALT11)", HistoryStore(context).load().ranked.first().name)
        assertEquals(10, HistoryStore(context).load().ranked.first().ok)
        val results = tagged(activity, "strategy_list") as ListView
        instrument.runOnMainSync { results.requestFocus(); results.setSelection(0) }
        waitForList(results)
        moveDownTo(results, 20)
        instrument.runOnMainSync { assertTrue(results.firstVisiblePosition > 0) }
        var selectedResult = 0
        instrument.runOnMainSync { selectedResult = results.selectedItemPosition }
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("nav_2")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("strategy_list")
        waitForList(results)
        instrument.runOnMainSync { assertEquals(selectedResult, results.selectedItemPosition) }

        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForList(results)
        instrument.runOnMainSync {
            assertEquals(0, results.firstVisiblePosition)
            assertEquals(0, results.selectedItemPosition)
        }

        val completed = fake.snapshot
        instrument.runOnMainSync { fake.snapshot = completed.copy(id = "empty-test", status = "idle", results = emptyList()); app.refresh() }
        waitForIdle(app)
        instrument.runOnMainSync { results.setSelection(0) }
        waitForList(results)
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("test_youtube")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("test_all")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("test_youtube")

        // While a test runs, only Stop is enabled. Disabled start buttons must
        // be skipped, and Up from results must still return to a usable action.
        instrument.runOnMainSync { fake.snapshot = completed.copy(status = "running"); app.refresh() }
        waitForIdle(app)
        instrument.runOnMainSync { results.requestFocus(); results.setSelection(0) }
        waitForList(results)
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("cancel")
        key(KeyEvent.KEYCODE_DPAD_LEFT); expectFocus("nav_2")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expectFocus("cancel")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("strategy_list")
        waitForList(results)
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("cancel")
        screenshot(activity, "02-running-stop-focused")
        // Reproduce a status read that has not returned. Cancellation must be
        // acknowledged independently, without another catalog inspection, and
        // the late read must not overwrite the acknowledged cancellation.
        val releaseRead = CountDownLatch(1)
        fake.blockedRead = releaseRead
        instrument.runOnMainSync { app.refresh() }
        assertTrue(fake.readEntered.await(5, TimeUnit.SECONDS))
        val inspectionsBeforeCancel = fake.inspections.get()
        try {
            instrument.runOnMainSync {
                assertTrue(tagged(activity, "cancel").isEnabled)
                app.control("cancel-test")
            }
            assertTrue("Cancel queued behind a status read", fake.cancelReceived.await(2, TimeUnit.SECONDS))
            repeat(40) { if (!app.snapshot.cancelRequested || app.cancelInFlight) Thread.sleep(50) }
            assertTrue(app.snapshot.cancelRequested)
            assertFalse(app.cancelInFlight)
            assertEquals(inspectionsBeforeCancel, fake.inspections.get())
        } finally { fake.blockedRead = null; releaseRead.countDown() }
        waitForIdle(app)
        assertTrue("Late status read replaced cancellation", app.snapshot.cancelRequested)
        instrument.runOnMainSync { fake.snapshot = completed.copy(status = "cancelled", cancelRequested = true); app.poll() }
        repeat(60) { if (app.snapshot.status != "cancelled") Thread.sleep(100) }
        assertEquals("cancelled", app.snapshot.status)
        assertTrue(app.notice.contains("Готовые результаты сохранены"))
        assertFalse(app.notice.contains("Дождитесь"))
        assertEquals(2, HistoryStore(context).load().results.size)
        screenshot(activity, "02-cancelled")
        instrument.runOnMainSync { fake.snapshot = completed; app.refresh() }
        waitForIdle(app)
        instrument.runOnMainSync { results.requestFocus(); results.setSelection(0) }
        waitForList(results)
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("test_youtube")

        val callsBefore = fake.calls
        val selectionBefore = fake.selected
        click("nav_5"); expectFocus("smart_repair")
        instrument.runOnMainSync {
            for (tag in listOf("video_yes", "video_profile", "video_no", "video_skip", "tv_check",
                    "tv_profile", "restart_youtube", "youtube_tcp", "next_strategy")) {
                assertFalse("Unexpected action $tag", activity.window.decorView.findViewWithTag<View>(tag)?.isShown == true)
            }
        }
        screenshot(activity, "03-diagnostics")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("help_youtube")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("help_smarttube")
        key(KeyEvent.KEYCODE_DPAD_DOWN); expectFocus("diagnose")
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("help_smarttube")
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("help_youtube")
        key(KeyEvent.KEYCODE_DPAD_UP); expectFocus("smart_repair")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(instrument.uiAutomation.rootInActiveWindow.findAccessibilityNodeInfosByText("Проверить сеть и видео?").isNotEmpty())
        shell("screencap -p /sdcard/Download/pocket-tv-qa/04-repair-confirm.png")
        key(KeyEvent.KEYCODE_BACK); waitForWindow(activity); expectFocus("smart_repair")
        instrument.runOnMainSync {
            assertFalse(app.checkingRepair)
            assertEquals(selectionBefore, fake.selected)
            assertEquals(callsBefore, fake.calls)
        }

        click("nav_6"); click("open_updates")
        assertNotNull(app.release)
        assertEquals(72, app.release!!.versionCode)
        instrument.runOnMainSync { assertTrue(tagged(activity, "install_update").isEnabled) }
        screenshot(activity, "05-update-available")
        click("install_update")
        shell("screencap -p /sdcard/Download/pocket-tv-qa/05-update-confirm.png")
        key(KeyEvent.KEYCODE_BACK)
        assertEquals(0, fake.installs)

        // Exercise foreground download/validation/install orchestration with the actual reviewed ZIP.
        // Only the Magisk boundary is fake: the test never modifies the device module or firewall.
        val dir = File(context.cacheDir, "module-updates").apply { mkdirs() }
        File(dir, "pocket-72.zip").writeBytes(shell("cat /data/local/tmp/pocket72-test.zip"))
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        instrument.runOnMainSync { app.startModuleUpdate(72) }
        repeat(200) {
            if (!app.update.pending) Thread.sleep(100)
        }
        waitForIdle(app)
        assertEquals(1, fake.installs)
        assertTrue(app.update.pending)
        instrument.runOnMainSync { assertTrue(tagged(activity, "reboot_update").isEnabled) }
        screenshot(activity, "06-update-reboot")
        scenario.close()
        scenario = ActivityScenario.launch(intent)
        scenario.onActivity { activity = it }
        waitForIdle(app); waitForWindow(activity)
        assertTrue(app.update.pending)
        assertEquals("general (ALT11)", app.snapshot.ranked.first().name)
        assertEquals(297, app.module.strategies.size)
        instrument.runOnMainSync { fake.moduleVersion = 72; fake.updateState = ModuleUpdateState("completed", 72); app.refresh() }
        waitForIdle(app)
        assertFalse(app.snapshot.matches(app.module))
        click("nav_6"); click("open_advanced"); click("open_tests")
        screenshot(activity, "07-old-rating")
        instrument.runOnMainSync { app.launch("youtube") }
        waitForIdle(app)
        assertFalse(app.notice.contains("продолжится"))
        assertTrue(app.notice.contains("Не удалось запустить curl"))
        screenshot(activity, "08-failed-test")
        scenario.close()
    }
}
