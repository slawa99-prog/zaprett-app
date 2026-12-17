package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class TvPlaybackTest {
    private val names=listOf("2alt4","alt1","2alt2","B slow","C","D","E","F","G","H","skip")
    private val m=ModuleInfo("v74-sv1","running","2alt4",names,true,versionCode=74,catalogId="a",tvTcp="on")
    private val v=TvTrial("2alt4","a","on",42L,7L,2000000L,1000L,"8.08.300")
    private val s=TestSnapshot("a","completed",names.size,catalogId="a",results=names.map {
        ProbeResult(it,if(it=="skip") "SKIP" else "OK",if(it=="D") 1 else 3,4,3,4,3,4)
    })
    private val wire=names.mapIndexed { i,name -> "@@PROFILE "+listOf(1,1,1,2,2,3,4,5,6,7,8)[i]+" "+name }
        .joinToString("\n")+"\n@@PROFILE_END ok"
    @Test fun profileFeedbackIsLocalAndNeverSwitchesStrategies() {
        assertTrue(v.sameSetup(m,42,7,"8.08.300"))
        for (different in listOf(v.copy(name="alt1"),v.copy(mode="off"),v.copy(catalog=""),v.copy(boot=8),
            v.copy(version="other"),v.copy(network=0),v.copy(network=88))) {
            assertFalse(different.sameSetup(m,42,7,"8.08.300"))
        }
        assertFalse(v.sameSetup(m.copy(service="stopped"),42,7,"8.08.300"))
        assertFalse(v.current(m,42,7,v.started+300001,v.elapsed+300001,"8.08.300"))
        val e=TvEvidence.parse(wire+"\n@@TV_LOG read\n@@TV_SIGNAL TIMEOUT 5",m)
        assertFalse(e.allowAlternatives(TvOutcome.PROFILE))
        assertTrue(e.advice(TvOutcome.PROFILE).contains("аккаунтом"))
        assertTrue(e.allowAlternatives(TvOutcome.ERROR))
        assertFalse(e.allowAlternatives(TvOutcome.ERROR,e))
        assertFalse(TvEvidence.parse("",m).allowAlternatives(TvOutcome.ERROR))
    }

    @Test fun differentProfilesOnly() {
        val e=TvEvidence.parse(wire,m)
        assertEquals(5,e.alternatives(m,s,emptySet(),emptySet()).size)
        assertEquals(listOf("C","E","F","G","H"),e.alternatives(m,s,emptySet(),setOf("B slow")))
        assertEquals(listOf("E","F","G","H","D"),e.alternatives(m,s,setOf("B slow"),emptySet()))
        assertEquals("B slow",e.alternatives(m,TestSnapshot(),emptySet(),emptySet()).first())
        assertTrue(e.alternatives(m,s.copy(status="running"),emptySet(),emptySet()).isEmpty())
        assertTrue(TvEvidence.parse(wire.substringBefore("@@PROFILE_END"),m).groups.isEmpty())
        assertTrue(TvEvidence.parse(wire.replace(" 2alt4"," unavailable"),m).alternatives(m,s,emptySet(),emptySet()).isEmpty())
    }
    @Test fun onlyValidatedAggregateValuesReachReport() {
        val e=TvEvidence.parse(wire+"\n@@TV_LOG read\n@@TV_RULE ok\n@@TV_UDP 19/?\n@@TV_SIGNAL TIMEOUT 2\n"+
            "@@TV_SIGNAL TLS 0\n@@TV_SIGNAL private 88\n@@TV_SIGNAL DNS https://private\n@@PROFILE 4 private\nuid=10341 private",m)
        assertEquals(mapOf("TIMEOUT" to 2),e.signals)
        assertFalse("private" in e.groups)
        val report=e.report(v,TvOutcome.ERROR)
        assertTrue(report.contains("19/?") && report.contains("TIMEOUT=2") && report.contains("Ошибка плеера"))
        assertFalse(report.contains("10341") || report.contains("private") || report.contains("https"))
        assertTrue(report.contains("включая текущую · 3"))
        for(log in listOf("empty","unavailable","broken","read\n@@TV_LOG read")) {
            val unknown=TvEvidence.parse("@@TV_LOG $log\n@@TV_UDP private\n@@TV_SIGNAL DECODE 6",m)
            assertTrue(unknown.signals.isEmpty())
            assertEquals("?/?",unknown.udp)
            assertFalse(unknown.advice(TvOutcome.ERROR).contains("подтвердили"))
        }
        assertTrue(TvEvidence.parse("@@TV_LOG read\n@@TV_SIGNAL HTTP429 1",m).advice(TvOutcome.ERROR).contains("429"))
    }
    @Test fun warningsAloneAreNeitherDecoderFailuresNorNetworkErrors() {
        val e=TvEvidence.parse(wire+"\n@@TV_LOG read\n@@TV_SIGNAL MC_SURFACE 40\n@@TV_SIGNAL MC_RETRY 3",m)
        assertFalse(e.allowAlternatives(TvOutcome.ERROR))
        assertFalse(e.allowAlternatives(TvOutcome.OK))
        val r=e.report(v,TvOutcome.ERROR,"AVC=OK_HW  VP9=OK_SW  AV1=NO_DECODER")
        assertTrue(r.contains("MC_SURFACE=40") && r.contains("AV1=NO_DECODER"))
        assertFalse(r.contains("480p") || r.contains("DECODE=") || r.contains("сетевые ошибки"))
        val old="SV Pocket 1.4.4 · v74-sv1\nЖурнал YouTube · прочитан · DECODE=40\nПроверьте вывод изображения. Выберите качество 480p"
        assertFalse(TvEvidence.displayReport(old).contains("480p"))
        assertTrue(TvEvidence.displayReport(old).contains("предупреждения"))
        assertEquals(r,TvEvidence.displayReport(r))
    }

    @Test fun explicitDecoderFailuresDoNotOverrideServerRefusalsOrConfirmLocalPlayback() {
        val raw="@@TV_LOG read\n@@TV_SIGNAL DECODE 2\n@@TV_SIGNAL MC_CONFIG 2\n@@TV_SIGNAL MC_VIDEO 1\n@@TV_SIGNAL VP9 1"
        val e=TvEvidence.parse(raw,m)
        assertFalse(e.allowAlternatives(TvOutcome.ERROR))
        assertTrue(e.advice(TvOutcome.ERROR,"AVC=OK  VP9=CONFIG").contains("образец VP9",true))
        assertFalse(e.advice(TvOutcome.ERROR,"AVC=OK  VP9=OK  AV1=NO_DECODER").contains("образец",true))
        val mixed=TvEvidence.parse(raw+"\n@@TV_SIGNAL HTTP403 1",m)
        assertTrue(mixed.advice(TvOutcome.ERROR).contains("403"))
        assertFalse(mixed.allowAlternatives(TvOutcome.ERROR))
        assertTrue(TvEvidence.parse(raw+"\n@@TV_SIGNAL RESET 1",m).allowAlternatives(TvOutcome.ERROR))
        val audio=TvEvidence.parse("@@TV_LOG read\n@@TV_SIGNAL DECODE 1\n@@TV_SIGNAL MC_AUDIO 1",m)
        assertTrue(audio.advice(TvOutcome.ERROR).contains("аудио"))
        assertFalse(audio.advice(TvOutcome.ERROR).contains("480p"))
        assertTrue(e.advice(TvOutcome.OK).contains("подтвердили"))
    }
    @Test fun compareOnlyMatchingTrialsWithinFifteenMinutes() {
        val next=v.copy(started=v.started+90_000,elapsed=v.elapsed+90_000)
        assertTrue(next.follows(v))
        assertFalse(v.follows(next))
        for (different in listOf(next.copy(name="alt1"), next.copy(catalog="b"), next.copy(mode="off"),
            next.copy(network=0),next.copy(network=10),next.copy(boot=8),next.copy(version="other"),
            next.copy(started=next.started+4000),v.copy(started=v.started+900001,elapsed=v.elapsed+900001))) {
            assertFalse(different.follows(v))
        }
    }

    @Test fun shortIsOnlyAReferenceAndNeverCertifiesNormalPlayback() {
        val working=TvEvidence.parse(wire+"\n@@TV_LOG read\n@@TV_SIGNAL MC_SURFACE 40\n@@TV_SIGNAL OPENED_AVC 1\n@@TV_SIGNAL token 32",m)
        val restored=TvEvidence.parse(working.referenceWire(),m)
        assertEquals(working.signals,restored.signals)
        assertTrue(restored.groups.isEmpty())
        assertFalse(restored.allowAlternatives(TvOutcome.SHORT))
        assertFalse(restored.referenceWire().contains("token"))
        assertTrue(restored.advice(TvOutcome.SHORT).contains("обычный ролик"))
        val failed=TvEvidence.parse("@@TV_LOG read\n@@TV_SIGNAL MC_SURFACE 39\n@@TV_SIGNAL OPENED_AV1 1\n@@TV_SIGNAL TIMEOUT 1",m)
        val combined=failed.report(v,TvOutcome.ERROR,"",restored)
        assertTrue(combined.contains("Рабочий Shorts · прочитан · MC_SURFACE=40, OPENED_AVC=1"))
        assertTrue(combined.contains("Созданы декодеры · AV1"))
        assertTrue(combined.contains("Новые коды относительно Shorts · TIMEOUT"))
        assertFalse(combined.contains("480p"))
        assertTrue(failed.report(v,TvOutcome.ERROR,"",failed).contains("новых кодов ошибки нет"))
        val noLog=TvEvidence.parse("",m)
        assertTrue(noLog.report(v,TvOutcome.ERROR,"",restored).contains("Недостаточно данных"))
        assertFalse(failed.report(v,TvOutcome.ERROR,"",noLog).contains("новых кодов ошибки нет"))
    }
    @Test fun reportIsBoundToOneLaunch() {
        fun valid(a:ModuleInfo=m,net:Long=42,boot:Long=7,now:Long=2030000L,up:Long=31000L,ver:String=v.version)=
            v.current(a,net,boot,now,up,ver)
        assertTrue(valid())
        assertFalse(valid(net=0))
        assertFalse(valid(net=43))
        assertFalse(valid(boot=8))
        assertFalse(valid(ver="8.08.301"))
        assertFalse(valid(now=2100000L))
        assertFalse(valid(up=800L))
        assertFalse(valid(now=2300001L,up=301001L))
        assertFalse(valid(m.copy(tvTcp="off")))
        assertFalse(valid(m.copy(selected="alt1")))
        assertFalse(valid(m.copy(catalogId="b")))
        assertFalse(valid(m.copy(service="stopped")))
    }
}
