package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class VideoScoreTest {
    @Test fun networkReceiptOnlyProvidesAnOrderingHint() {
        val s=PocketProtocol.test("""@@ID t
@@STATE completed
@@PROFILE youtube
@@CATALOG_ID same
@@TOTAL 3
@@FAMILY 7 A
@@FAMILY 7 B
@@FAMILY 1001 C
@@RESULT OK 4 4 4 4 4 4 A
@@RESULT OK 4 4 4 4 4 4 B
@@RESULT OK 4 4 4 4 4 4 C
@@LOGTAIL
@@FAMILY 7 C
""")
        val m=ModuleInfo("v74-sv1","running","A",listOf("A","B","C"),true,versionCode=74,catalogId="same")
        assertEquals(listOf(7,7,0),s.results.map { it.videoFamily })
        assertEquals(listOf("A","C","B"),VideoRank.order(VideoRank.candidates(s,m),s,m,null))
        assertEquals(listOf("A","B","C"),s.ranked.map { it.name })
    }

    @Test fun scheduleRotatesOnlyWithinTrustedTiersAndRetestsTheWinner() {
        val names = listOf("A","A_z2","B","C","D","E","F","ALT13","zero","skip")
        val m=ModuleInfo("v74-sv2","running","F",names,true,versionCode=74,catalogId="new")
        val results=names.map { when(it) {
            "ALT13" -> ProbeResult(it,"OK",3,4,4,4,4,4)
            "zero" -> ProbeResult(it,"OK",0,4,0,4,0,4)
            "skip" -> ProbeResult(it,"SKIP",0,0,0,0,0,0)
            else -> ProbeResult(it,"OK",4,4,4,4,4,4)
        } }
        val s=TestSnapshot("next","completed",names.size,results=results,catalogId="new")
        val base=VideoRank.candidates(s,m)
        val old=VideoRun("last","new","F",true,base,99L,
            rows=base.take(5).map { VideoMark(it,"pass",1200L) }, phase="done",winner="C")
        val next=VideoRank.order(base,s,m,old)
        assertEquals(listOf("F","C","E","A","B","D","A_z2","ALT13","zero"),next)
        assertTrue(VideoRank.validQueue(next,s,m))
        assertFalse(VideoRank.validQueue(next.reversed(),s,m))
        assertFalse(VideoRank.validQueue(next.dropLast(1)+"skip",s,m))
        assertFalse(VideoRank.validQueue(next.dropLast(1)+"A",s,m))
        assertEquals(listOf("F","A","B"),VideoRank.order(base,s,m,old.copy(catalog="old")).take(3))
        assertEquals(VideoDecision.Continue,VideoRank.decide(emptyList(),next.size))
        assertEquals(base,VideoRank.order(base,s.copy(status="interrupted"),m,old))
    }
    @Test fun historyCannotCountAsALiveCheckOnAnotherBootOrConnection() {
        val old = VideoRun("r","cat","s",true,listOf("s"),103L)
        assertFalse(old.currentFor(4,103))
        val current = old.copy(startedBoot=4)
        assertTrue(current.currentFor(4,103))
        assertFalse(current.currentFor(5,103))
        assertFalse(current.currentFor(4,104))
        assertFalse(current.currentFor(4,0))
        assertFalse(current.copy(network=0).currentFor(4,0))
    }
    private fun rows(size: Int, vararg passes: Pair<Int,Long>): List<VideoMark> {
        val times = passes.toMap()
        return (1..size).map { i -> times[i]?.let { VideoMark("n$i","pass",it) } ?: VideoMark("n$i","timeout") }
    }
    @Test fun sparseSuccessesSpanGroupsAndTheLastCandidateCanStillWin() {
        val run = rows(15, 3 to 4100L, 8 to 3700L, 10 to 3300L, 11 to 2800L, 12 to 2200L, 15 to 900L)
        for (n in 0 until run.size) assertEquals("after $n",VideoDecision.Continue,VideoRank.decide(run.take(n),300))
        assertEquals(VideoDecision.Apply(run.last()),VideoRank.decide(run,300))
    }
    @Test fun firstFiveCanBeEnoughAndTiesRetainNetworkOrderAcrossGroups() {
        val first = rows(5, 1 to 1500L, 2 to 1300L, 3 to 2200L, 4 to 1800L, 5 to 1300L)
        assertEquals(VideoDecision.Continue,VideoRank.decide(first.take(4),300))
        assertEquals(VideoDecision.Apply(first[1]),VideoRank.decide(first,300))
        val across = rows(7, 1 to 1000L, 2 to 1500L, 3 to 1700L, 6 to 1300L, 7 to 1000L)
        assertEquals(VideoDecision.Continue,VideoRank.decide(across.take(5),7))
        assertEquals(VideoDecision.Apply(across.first()),VideoRank.decide(across,7))
    }
    @Test fun exhaustingTheQueueWithFewerThanFiveDistinctPassesKeepsOriginal() {
        for (n in 0..4) {
            val short = rows(8, *(1..n).map { it to 1300L }.toTypedArray())
            assertEquals(VideoDecision.KeepOriginal(n),VideoRank.decide(short,8))
            assertEquals(n,VideoRank.winners(short).size) // retained for manual selection
        }
        val four = rows(4, 1 to 300L, 2 to 400L, 3 to 500L, 4 to 700L)
        val repeated = four + four.first()
        assertEquals(VideoDecision.Continue,VideoRank.decide(repeated,10))
        assertEquals(VideoDecision.KeepOriginal(4),VideoRank.decide(repeated,5))
    }
    @Test fun exportedReportSeparatesPlayerEvidenceFromModuleTimings() {
        val marks=listOf(VideoMark("A","no_service"),VideoMark("B","timeout",detail="0 с видео"),VideoMark("C","pass",1613))
        val v=VideoRun("id","cat","A",true,marks.map { it.name } + listOf("D","E"),12L,rows=marks,phase="done",winner="C")
        val report=v.diagnosticText()
        assertTrue(report.contains("3/5 · встроенный тест прошли 1"))
        val direct = v.copy(nativeTv=true).diagnosticText()
        assertTrue(direct.contains("3/5 · в YouTube проверку прошли 1"))
        assertFalse(direct.contains("встроенный тест"))
        assertTrue(report.contains("1. A — Сервис не запустился"))
        assertTrue(report.contains("2. B — Видео не начало"))
        assertTrue(report.contains("0 с видео"))
        assertTrue(report.contains("3. C — 20 с без остановок · старт видео за 1613 мс"))
        assertFalse(report.contains("4. D"))
        val missing = v.copy(rows=marks + VideoMark("D","no_cover")).diagnosticText()
        assertTrue(missing.contains("4/5 · встроенный тест прошли 1"))
        assertTrue(missing.contains("4. D — Видео запустилось, но обложки не загрузились"))
    }
    @Test fun zeroScoreStillGetsAnAttemptButSkippedAndForeignCatalogDoNot() {
        val s=TestSnapshot("a","completed",3,catalogId="c",results=listOf(
            ProbeResult("best","OK",1,1,0,0,0,0),ProbeResult("zero","OK",0,1,0,0,0,0),
            ProbeResult("skip","SKIP",0,0,0,0,0,0)))
        val m=ModuleInfo(strategies=listOf("skip","zero","best"),catalogId="c")
        assertEquals(listOf("best","zero"),VideoRank.candidates(s,m))
        for(bad in listOf(s.copy(profile="all"),s.copy(status="cancelled"),s.copy(catalogId="old"),s.copy(restore="failed")))
            assertTrue(VideoRank.candidates(bad,m).isEmpty())
    }
    @Test fun damagedRatingsNeverSilentlyBecomeSmallerAutomaticQueues() {
        val a = ProbeResult("a","OK",1,1,1,1,1,1)
        val b = a.copy(name="b")
        val m = ModuleInfo(strategies=listOf("a","b"), selected="b", catalogId="c")
        val s = TestSnapshot("x","completed",2,catalogId="c",results=listOf(a,b))
        assertEquals(listOf("a","b"), VideoRank.candidates(s,m))
        assertTrue(VideoRank.candidates(s.copy(archiveOnly=true),m).isEmpty())
        assertEquals(listOf("a","b"), VideoRank.manualCandidates(s.copy(archiveOnly=true),m))
        for (invalid in listOf(a, b.copy(name="foreign"), b.copy(status="broken"),
            b.copy(httpOk=2), b.copy(tls12Total=-1), b.copy(tls13Total=Int.MAX_VALUE))) {
            val bad = s.copy(results=listOf(a,invalid))
            assertFalse(VideoRank.hasCandidates(bad,m))
            assertTrue(VideoRank.candidates(bad,m).isEmpty())
            assertEquals(listOf("b","a"), VideoRank.manualCandidates(bad,m))
        }
    }

    @Test fun stopAfterFinalNetworkRowAllowsOnlyAnExplicitVideoRunWithConfirmedRestore() {
        val names = (1..300).map { "strategy-$it" }
        val m = ModuleInfo(strategies=names, selected=names.first(), catalogId="v74")
        val s = TestSnapshot("prior","cancelled",300,catalogId="v74",restore="ok",cancelRequested=true,
            results=names.mapIndexed { i,name -> ProbeResult(name,"OK",i,300,0,0,0,0) })
        for (rating in listOf(s, s.reconcile(TestSnapshot()))) {
            assertFalse(rating.completeForVideo)
            assertFalse(VideoRank.hasCandidates(rating,m))
            assertTrue(VideoRank.candidates(rating,m).isEmpty())
            assertEquals(names.reversed(),VideoRank.manualCandidates(rating,m))
            assertTrue(VideoRank.validQueue(names.reversed(),rating,m))
            assertEquals(listOf(m.selected),VideoRank.recoveryCandidates(rating,m,"",emptyList(),""))
        }
        for (invalid in listOf(s.copy(restore=""),s.copy(restore="failed"),s.copy(failure="failed"),
            s.copy(profile="all"),s.copy(catalogId="old"),s.copy(results=s.results.dropLast(1)),
            s.copy(total=299,results=s.results.dropLast(1)),s.copy(results=s.results.dropLast(1)+s.results.first()))) {
            assertFalse(VideoRank.reusable(invalid,m))
            assertEquals(names, VideoRank.manualCandidates(invalid,m))
        }
    }

    @Test fun interruptedRatingIsAvailableOnlyForManualLaunchAndSurvivesSessionRemoval() {
        val names = (1..300).map { "strategy-$it" }
        val m = ModuleInfo(strategies=names, selected=names[3], catalogId="v74")
        val s = TestSnapshot("prior","interrupted",300,catalogId="v74",
            results=names.mapIndexed { i,name -> ProbeResult(name,"OK",i,300,0,0,0,0) })
        assertTrue(VideoRank.candidates(s,m).isEmpty())
        assertEquals(names.reversed(),VideoRank.manualCandidates(s,m))
        val archived = s.reconcile(TestSnapshot())
        assertEquals("",archived.liveSession)
        assertSame(archived,archived.reconcile(TestSnapshot()))
        assertEquals(names.reversed(),VideoRank.manualCandidates(archived,m))
        assertEquals("prior",archived.reconcile(s).liveSession)
        assertTrue(VideoRank.manualCandidates(s.copy(status="running"),m).isEmpty())
        for (invalid in listOf(TestSnapshot(),s.copy(catalogId="old"),s.copy(profile="all"),
            s.copy(restore="failed"),s.copy(cancelRequested=true),s.copy(total=301),
            s.copy(results=s.results.dropLast(1)+s.results.first()))) {
            assertFalse(VideoRank.reusable(invalid,m))
            val queue = VideoRank.manualCandidates(invalid,m)
            assertEquals(names[3],queue.first())
            assertEquals(names.toSet(),queue.toSet())
            assertEquals(300,queue.size)
        }
    }

    @Test fun recoveryPrefersTestedStrategiesAndNeverTurnsIntoFullScan() {
        val names = (1..300).map { "s$it" }
        val s = TestSnapshot("r","completed",300,catalogId="now",
            results=names.mapIndexed { i,name -> ProbeResult(name,"OK",300-i,300,0,0,0,0) })
        val m = ModuleInfo(strategies=names,selected="s77",catalogId="now")
        val past = listOf(VideoMark("s13","pass",1400),VideoMark("s18","pass",1030),
            VideoMark("bad","pass",700),VideoMark("s19","stall"))
        assertEquals(listOf("s77","s99","s18","s13","s1"),VideoRank.recoveryCandidates(s,m,"s99",past,"s99"))
        assertEquals(listOf("s77","s18","s13"),VideoRank.recoveryCandidates(s.copy(catalogId="old"),m,"",past,""))
        assertEquals(listOf("s77"),VideoRank.recoveryCandidates(TestSnapshot(),m,"",emptyList(),""))
        assertTrue(VideoRank.recoveryCandidates(s.copy(status="running"),m,"",past,"").isEmpty())
        assertTrue(VideoRank.recoveryCandidates(s,m.copy(selected="removed"),"",past,"").isEmpty())
    }
    @Test fun repairStopsAtFirstVerifiedPlaybackWithoutChangingComparisonRules() {
        val marks=listOf(VideoMark("A","stall"),VideoMark("B","no_service"),VideoMark("C","pass",1900))
        assertEquals(VideoDecision.Apply(marks.last()),VideoRank.recoveryDecision(marks,5))
        assertEquals(VideoDecision.Continue,VideoRank.decide(marks,5))
        assertEquals(VideoDecision.KeepOriginal(0),VideoRank.recoveryDecision(marks.take(2),2))
        assertEquals(VideoDecision.Continue,VideoRank.recoveryDecision(marks.take(2),3))
    }
    @Test fun twoSecondsThenBufferingRequiresAFreshFullTwentySecondsOnTheSameAttempt() {
        for (start in listOf(1,2)) {
            val m = VideoMeter(0)
            for (s in 0..start+1) assertNull(m.sample(s*1000L,1,s.toDouble()))
            assertEquals(start,m.seconds)
            val pos = start+1.0
            val pauseAt = (start+1)*1000L
            for (i in 1..5) assertNull(m.sample(pauseAt+i*1000L,3,pos,1))
            assertTrue(m.recovering)
            assertEquals(0,m.seconds)
            assertEquals(1,m.resets)
            for (i in 1..20) assertNull(m.sample(pauseAt+(5+i)*1000L,1,pos+i,1))
            assertEquals(19,m.seconds)
            assertFalse(m.recovering)
            assertEquals("pass",m.sample(pauseAt+26000L,1,pos+21,1))
            assertEquals(1000L,m.startup)
            assertEquals(pauseAt+6000L,m.stableMs)
            assertEquals(20,m.seconds)
        }
    }

    @Test fun hiddenInterruptionsAndCoarseOrMissingSamplesNeverEarnCombinedCredit() {
        val m=VideoMeter(0)
        for(i in 0..20) assertNull(m.sample(i*1000L,1,i.toDouble(),2))
        assertEquals(19,m.seconds)
        assertNull(m.sample(21000,1,21.0,3))
        assertEquals(0,m.seconds)
        assertNull(m.sample(22000,1,22.0,3))
        assertNull(m.sample(25000,1,25.0,3))
        assertEquals(0,m.seconds)
        assertNull(m.sample(26000,1,Double.NaN,3))
        assertNull(m.sample(27000,1,27.0,3))
        for (i in 28..47) assertNull(m.sample(i*1000L,1,i.toDouble(),3))
        assertEquals("pass",m.sample(48000,1,48.0,3))
        assertEquals(3,m.resets)
    }

    @Test fun repeatedShortFreezesWhileStillPlayingRequireANewFullWindow() {
        val meter = VideoMeter(0)
        for (i in 0..10) assertNull(meter.sample(i*1000L,1,i.toDouble()))
        // No individual freeze reaches the gap threshold. Three seconds
        // of playback have gone missing even though the state never changed.
        for (i in 1..6) assertNull(meter.sample((10+i)*1000L,1,10.0 + i/2))
        assertEquals(1,meter.resets)
        assertEquals(0,meter.seconds)
        for (i in 1..19) assertNull(meter.sample((16+i)*1000L,1,13.0+i))
        assertEquals("pass",meter.sample(36000L,1,33.0))
        assertEquals(16000L,meter.stableMs)

        val fast = VideoMeter(0)
        for (i in 0..45) assertNull(fast.sample(i*500L,1,i*0.9))
        assertTrue(fast.resets > 0)
    }

    @Test fun deadlinesRemainBoundedEvenIfPlayerOscillatesOrDeliversLateProgress() {
        val frozen=VideoMeter(0)
        frozen.sample(0,1,0.0)
        frozen.sample(400,1,0.4)
        assertNull(frozen.sample(3000,1,0.4))
        assertTrue(frozen.recovering)
        assertEquals("stall",frozen.sample(10400,1,10.4))
        val alternating=VideoMeter(0)
        for(i in 0..130) assertNull(alternating.sample(i*500L, if(i%4==3) 3 else 1,i*.5))
        assertEquals("stall",alternating.sample(65500,1,65.5))
        val late = VideoMeter(0)
        late.sample(34950,1,0.0)
        assertEquals("timeout",late.sample(35100,1,0.15))
        assertEquals("timeout",VideoMeter(0).sample(35001,3,Double.NaN))
        assertFalse(VideoMark("bad","pass",0).passed)
        assertFalse(VideoMark("bad","pass",35001).passed)
    }

    @Test fun firstGroupOfPlaybackFailuresRetestsWithOneBackupAndDoesNotMixPasses() {
        val names = (1..300).map { "s$it" }
        val run = VideoRun("r","cat","s4",true,names,1234)
        val failures=names.take(5).mapIndexed { i,n -> VideoMark(n, if(i==0||i==3) "stall" else "timeout") }
        val backup=failures.fold(run) { v,mark -> v.withResult(mark) }
        assertEquals(1,backup.clip)
        assertTrue(backup.rows.isEmpty())
        assertEquals(names,backup.queue)
        val triedAgain=failures.fold(backup) { v,mark -> v.withResult(mark) }
        assertEquals(failures,triedAgain.rows)
        assertEquals(1,triedAgain.clip)
        val partial=run.copy(rows=failures.take(4)).withResult(VideoMark("s5","pass",1200))
        assertEquals(0,partial.clip)
        assertEquals(1,partial.passCount)
        assertEquals(0,run.copy(repair=true,rows=failures.take(4)).withResult(failures.last()).clip)
        assertFalse(triedAgain.needsFreshVideo)
        assertTrue(triedAgain.copy(meterRevision=1).needsFreshVideo)
        assertTrue(partial.copy(meterRevision=1).needsFreshVideo)
        assertTrue(partial.copy(meterRevision=2).needsFreshVideo)
        assertFalse(partial.needsFreshVideo)
    }

    @Test fun restartNeverGoesBackToAClipThatFailedTheEntireFirstGroup() {
        val names = (1..5).map { "s$it" }
        val run = VideoRun("r","cat","s4",true,names,1234)
        val first = names.fold(run) { v,name -> v.withResult(VideoMark(name,"player_error")) }
        assertEquals(1,first.clip)
        assertTrue(first.rows.isEmpty())
        for (base in listOf(run, first, first.copy(firstClipError="код 150"))) {
            val passed = names.fold(base) { v,name -> v.withResult(VideoMark(name,"pass",1200)) }
            val saved = passed.copy(phase="commit", owned=names.first(), token="old")
            val check = saved.recheckAfterCommit()
            assertEquals("recheck",check.phase)
            assertEquals(1,check.confirmClip)
            assertEquals("",check.token)
            assertEquals(5,check.passCount)
            assertEquals(saved.owned,check.owned)
        }
    }

    @Test fun failedCoversAndRestartsNeverWinAndCleanPlaybackBeatsAnEarlyStall() {
        val bad = listOf("no_cover","rejected","post_failed").map { VideoMark(it,it,1200) }
        val clean = VideoMark("2alt4","pass",8254)
        val delayed = VideoMark("ALT13","pass",7459,stableMs=28000,resets=3)
        val earlier = VideoMark("ALT12","pass",8306,stableMs=24400,resets=2)
        assertEquals(listOf(clean,earlier,delayed),VideoRank.winners(bad+listOf(delayed,earlier,clean)))
        assertEquals(VideoDecision.KeepOriginal(0),VideoRank.recoveryDecision(bad,bad.size))
        assertFalse(delayed.copy(stableMs=2000).passed)
        assertFalse(clean.copy(resets=-1).passed)
    }

    @Test fun neverAcceptHtmlOrMissingCoverAndUseAlternateImageOnlyForRemovedClips() {
        var calls = 0
        val error = CoverProbe.checkPair(1) { if(++calls==2) "HTTP 403" else null }
        assertTrue(error!!.contains("2/2") && error.contains("403"))
        assertEquals(2,calls)
        assertNotNull(CoverProbe.checkPair(0) { throw java.net.SocketTimeoutException() })
        assertNotNull(CoverProbe.decode("text/html",byteArrayOf(1,2).inputStream(),2L))
        assertNotNull(CoverProbe.decode("image/jpeg",byteArrayOf(1,2).inputStream(),6L))
        val log=mutableListOf<String>()
        assertNull(CoverProbe.checkPair(0) { log+=it; if(log.size==2) "HTTP 404" else null })
        assertEquals(3,log.size)
        assertEquals(3,log.distinct().size)
    }

    @Test fun removedThumbnailSizeCanFallBackButTwoDifferentImagesMustLoad() {
        for (clip in 0..1) {
            val attempted = mutableListOf<String>()
            assertNull(CoverProbe.checkPair(clip) {
                attempted += it
                if (it.endsWith("mqdefault.jpg")) "HTTP 410" else null
            })
            assertEquals(4,attempted.distinct().size)
            assertNotNull(CoverProbe.checkPair(clip) { "HTTP 404" })
            var calls = 0
            assertNotNull(CoverProbe.checkPair(clip) { if (++calls == 1) "HTTP 500" else null })
            assertEquals(1,calls)
        }
    }

    @Test fun moduleTimingDiagnosticsAreOptionalAndCannotReplaceTheActualReply() {
        val line="@@VIDEO_TIMES 150.00 150.08 155.10 161.10 165.20"
        assertTrue(videoTimings("@@VIDEO_SELECTOR atomic\n$line")!!.endsWith("быстрый выбор"))
        assertTrue(videoTimings(line)!!.contains("запуск и проверка 6000 мс"))
        assertNull(videoTimings("@@VIDEO_TIMES 1 4 2 6 8"))
        assertNull(videoTimings("@@VIDEO_TIMES 1 2 NaN 3 4"))
        assertNull(videoTimings("@@VIDEO ready"))
        val restart = "@@VIDEO_RESTART 155.2 156 156.5 156.9 157.0 160.7"
        val detail = videoTimings("$restart\n$line")!!
        assertTrue(detail.contains("остановка 800 мс"))
        assertTrue(detail.endsWith("готовность 3700 мс"))
        val stop = "@@VIDEO_STOP 155.2 155.7 155.8 156.0"
        assertTrue(videoTimings("$stop\n$restart\n$line")!!.contains("процессы 500, правила 100, настройки 200 мс"))
        for (invalid in listOf("$stop\n$stop", "$stop 0", "@@VIDEO_STOP 2 4 3 6",
            "@@VIDEO_STOP 0 NaN 1 2", "@@VIDEO_STOP 1 2 3 4")) {
            assertEquals(detail, videoTimings("$invalid\n$restart\n$line"))
        }
        assertEquals(videoTimings(line), videoTimings("$stop\n$line"))
        assertEquals("no_service", videoReply("try", "A", "$stop\n$restart\n@@VIDEO no_service"))
        for (invalid in listOf("$restart\n$restart", "$restart 9", "@@VIDEO_RESTART 2 4 3 6 8 9",
            "@@VIDEO_RESTART 0 1 2 NaN 4 5", "@@VIDEO_RESTART 0 1 2 3 4 999")) {
            assertEquals(videoTimings(line), videoTimings("$line\n$invalid"))
        }
        assertEquals("ready",videoReply("try","A","$line\n@@VIDEO ready"))
    }

    @Test fun truncatedOrGoneRootSessionKeepsDataWithoutAutomaticReplay() {
        val s = TestSnapshot("x", "completed", 2, catalogId="c",
            results=listOf(ProbeResult("a","OK",1,1,0,0,0,0)))
        val m = ModuleInfo(strategies=listOf("a","b"),catalogId="c")
        assertFalse(VideoRank.hasCandidates(s,m))
        assertTrue(VideoRank.candidates(s,m).isEmpty())
        val done = s.copy(total=1)
        assertFalse(VideoRank.hasCandidates(done.copy(cancelRequested=true),m))
        assertTrue(VideoRank.hasCandidates(done,m))
        assertSame(done,done.reconcile(done.copy()))
        for (old in listOf(done, done.copy(status="running"))) {
            val gone = old.reconcile(TestSnapshot())
            assertEquals("interrupted",gone.status)
            assertFalse(gone.active)
            assertEquals(s.results,gone.results)
            assertFalse(VideoRank.hasCandidates(gone,m))
        }
    }

    @Test fun repeatedRankingKeepsOrderAndAvoidsRepeatedCatalogScans() {
        val names = (1..300).map { "name" + it }
        val rows = names.mapIndexed { i,name -> ProbeResult(name,"OK",i%5,4,i%4,4,i%3,4) }
        val m = ModuleInfo(strategies=names,catalogId="c")
        val s = TestSnapshot("x","completed",300,catalogId="c",results=rows)
        fun oldRank() = rows.sortedWith(compareByDescending<ProbeResult> { it.fraction }
            .thenByDescending { it.ok }.thenBy { it.name.lowercase() })
        fun before() = oldRank().filter { it.status=="OK" && it.total>0 && it.name in m.strategies && PocketProtocol.safeName(it.name) }
            .map { it.name }.distinct().isNotEmpty() to oldRank()
        fun after() = VideoRank.hasCandidates(s,m) to s.ranked
        assertEquals(before(), after())
        assertEquals(oldRank().map { it.name }, VideoRank.candidates(s,m))
        assertSame(s.ranked,s.ranked)
        assertNotSame(s.ranked,s.copy(results=rows.drop(1)).ranked)
        var checksum = 0
        fun measure(block: () -> Pair<Boolean,List<ProbeResult>>): Long {
            val start = System.nanoTime()
            repeat(50) { val r = block(); if(r.first) checksum += r.second.size }
            return (System.nanoTime() - start) / 1000
        }
        measure(::before); measure(::after)
        val a = List(5) { measure(::before) }.sorted()[2]
        val b = List(5) { measure(::after) }.sorted()[2]
        assertEquals(12*50*300,checksum)
        println("SV_BENCH 50 repeated ranking lookups, 300 rows, median of 5 batches, JVM microseconds: old=$a current=$b")
    }

    @Test fun coarsePlayerTimestampEverySecondIsNotASeek() {
        val meter=VideoMeter(0);var outcome:String?=null
        for(i in 0..57){outcome=meter.sample(i*400L,1,((i*400L)/1000).toDouble());if(outcome!=null) break}
        assertEquals("pass",outcome)
    }
    @Test fun requiresTwentyRealSecondsAndProgressWithoutAStall() {
        val good=VideoMeter(0); var result:String?=null
        for (i in 0..41) result=good.sample(i*500L,1,i*.5)
        assertEquals("pass",result);assertEquals(500L,good.startup)
        val frozen=VideoMeter(0);frozen.sample(10,1,0.0);frozen.sample(510,1,.5)
        assertNull(frozen.sample(3510,1,.5))
        assertEquals("stall",frozen.sample(10510,1,.5))
        val buffering=VideoMeter(0);buffering.sample(100,1,.1);buffering.sample(600,1,.6)
        assertNull(buffering.sample(1100,3,.6))
        assertEquals("stall",buffering.sample(10600,3,.6))
        val jumped=VideoMeter(0);jumped.sample(100,1,.1);jumped.sample(600,1,.6)
        assertNull(jumped.sample(1100,1,24.0))
        assertEquals(0,jumped.seconds)
        assertEquals("stall",jumped.sample(10600,1,24.0))
        assertEquals("timeout",VideoMeter(0).sample(35001,1,0.0))
    }

    @Test fun waitCardFollowsRealPhasesAndNeverSpinsOnTerminalOrBlockedScreens() {
        val v=VideoRun("id","cat","2alt2",true,listOf("ALT"),12L,phase="switch",owned="ALT",nativeTv=true)
        assertTrue(v.waitStep(false)!!.title.contains("Включаем ALT"))
        assertTrue(v.waitStep(false)!!.hint.contains("YouTube"))
        assertTrue(v.waitStep(true)!!.title.contains("Останавливаем"))
        assertTrue(v.copy(phase="restore").waitStep(true)!!.title.contains("Возвращаем"))
        assertTrue(v.copy(phase="commit",confirmClip=1).waitStep(false)!!.title.contains("Завершаем"))
        assertTrue(v.copy(phase="recheck",confirmClip=1).waitStep(false)!!.title.contains("ещё раз"))
        for (phase in listOf("done","stopped","paused","recover","unknown"))
            assertNull(v.copy(phase=phase).waitStep(false))
    }

    @Test fun staleTimeoutIsOnlyOnItsOwnRowEvenForAnOldSuccessfulRun() {
        val why="YouTube · запуск не подтверждён за 35 с"
        val v=VideoRun("id","cat","2alt2",true,listOf("ALT","2alt2"),12L,
            rows=listOf(VideoMark("ALT","no_start",detail=why),VideoMark("2alt2","pass",8849)),
            phase="done",nativeTv=true,winner="2alt2",tvNote=why)
        val old=v.diagnosticText()
        assertFalse(old.lineSequence().first().contains(why))
        assertTrue(old.lineSequence().first().contains("без замера 1 (из них без подтверждения запуска 1)"))
        assertFalse(old.contains("повторная проверка"))
        assertTrue(old.lines().single { it.contains(why) }.contains("ALT"))
        val verified=v.copy(recheckStartMs=9210L)
        val report=verified.diagnosticText()
        assertTrue(report.contains("повторная проверка 2alt2: 20 с подряд, обложки 2/2, старт за 9210 мс"))
        assertTrue(report.contains("старт видео за 8849 мс"))
        assertTrue(v.copy(nativeTv=false,webOnly=true,tvNote="Причина перехода").diagnosticText().contains("Причина перехода"))
    }

    @Test fun missingVideoDataDoesNotRejectOrElectAStrategy() {
        val names=(1..300).map { "s$it" }
        var run=VideoRun("id","cat","2alt4",true,names,12L,nativeTv=true)
        fun missed(i:Int)=VideoMark("s$i","unmeasured",detail="YouTube · нет свежих кадров")
        run=run.withResult(missed(1))
        assertEquals(VideoDecision.Continue,VideoRank.decide(run.rows,300))
        assertEquals(0,run.passCount)
        assertEquals(1,run.unmeasured)
        assertFalse(run.lostMeasurements)
        assertEquals("s2",run.queue[run.rows.size])
        assertTrue(run.withResult(missed(2)).withResult(missed(3)).lostMeasurements)
        for(i in 2..6)run=run.withResult(VideoMark("s$i","pass",1200L+i))
        assertFalse(run.lostMeasurements)
        assertEquals(5,run.passCount)
        assertEquals("s2", (VideoRank.decide(run.rows,6) as VideoDecision.Apply).winner.name)
        assertTrue(run.diagnosticText().contains("без замера 1"))
        assertFalse(run.diagnosticText().contains("встроенный тест"))
    }

    @Test fun twoUnconfirmedLaunchesAndSeventeenSecondsAreNotThreeBrokenClocks() {
        val names=listOf("alt1","2alt2","2alt3","2alt4","2alt5")+(6..300).map{"ALT$it"}
        val start=VideoRun("id","cat","2alt2",true,names,12L,nativeTv=true)
        val two=start.withResult(VideoMark("alt1","no_start")).withResult(VideoMark("2alt2","no_start"))
        val three=two.withResult(VideoMark("2alt3","partial",detail="YouTube · лучший отрезок 17 с · сбросов 4"))
        assertFalse(three.lostMeasurements)
        assertFalse(two.withResult(VideoMark("2alt3","unmeasured")).lostMeasurements)
        assertTrue(three.rows.last().description().contains("17 из 20"))
        assertEquals("2alt4",three.queue[three.rows.size])
        assertEquals(0,three.passCount)
        assertEquals(2,three.noStarts)
        assertEquals(3,three.unmeasured)
        assertTrue(VideoRank.winners(three.rows).isEmpty())
        var failed=start
        for(i in 0..4) failed=failed.withResult(VideoMark(names[i],"no_start"))
        assertEquals(1,failed.clip)
        assertTrue(failed.rows.isEmpty())
        for(i in 0..4) failed=failed.withResult(VideoMark(names[i],"no_start"))
        assertTrue(failed.lostMeasurements)
        assertEquals(0,failed.passCount)
    }
}
