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
