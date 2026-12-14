package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class VideoScoreTest {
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
        assertTrue(report.contains("3/5 · воспроизвели видео: 1"))
        assertTrue(report.contains("1. A — Сервис не запустился"))
        assertTrue(report.contains("2. B — Видео не начало"))
        assertTrue(report.contains("0 с видео"))
        assertTrue(report.contains("3. C — 20 с без остановок; время до старта видео: 1613 мс"))
        assertFalse(report.contains("4. D"))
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
    @Test fun lateProgressCannotEraseAFreezeOrAnInterruption() {
        val frozen = VideoMeter(0)
        frozen.sample(0,1,0.0)
        frozen.sample(400,1,0.4)
        assertEquals("stall", frozen.sample(3000,1,3.0))
        val interrupted = VideoMeter(0)
        interrupted.sample(0,1,0.0,2)
        assertNull(interrupted.sample(400,1,0.4,2))
        assertEquals("stall", interrupted.sample(800,1,0.8,3))
        val late = VideoMeter(0)
        late.sample(34950,1,0.0)
        assertEquals("timeout",late.sample(35100,1,0.15))
        assertFalse(VideoMark("bad","pass",0).passed)
        assertFalse(VideoMark("bad","pass",35001).passed)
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
        assertEquals("stall",frozen.sample(3510,1,.5))
        val buffering=VideoMeter(0);buffering.sample(100,1,.1);buffering.sample(600,1,.6)
        assertEquals("stall",buffering.sample(1100,3,.6))
        val jumped=VideoMeter(0);jumped.sample(100,1,.1);jumped.sample(600,1,.6)
        assertEquals("stall",jumped.sample(1100,1,24.0))
        assertEquals("timeout",VideoMeter(0).sample(35001,1,0.0))
    }
}
