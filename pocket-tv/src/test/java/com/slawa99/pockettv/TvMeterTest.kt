package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class TvMeterTest {
    private val began = 160_000L
    // Include a simulated sleep offset between elapsedRealtime and nanoTime.
    private fun clock(ms: Long) = (70_000L + ms) * 1_000_000L
    private fun video(ms: Long) = TvSample("com.google.android.youtube.tv", true, true,
        title="Big Buck Bunny 60fps 4K - Official Blender Foundation Short Film, Blender, null",
        position=0, updated=began + 35, layer="video#2",
        frames=(0..49).map { clock(ms - it*40) } + listOf(0L, Long.MAX_VALUE, clock(ms)))
    private fun TvMeter.at(ms: Long, sample: TvSample = video(ms)) =
        tick(sample, began + ms, clock(ms))

    @Test fun onlyTwentyFullSecondsOfVerifiedMovingFramesCanPass() {
        val meter = TvMeter(began,0)
        for (i in 1..20) assertNull(meter.at(i*1000L))
        assertEquals(19,meter.seconds)
        assertNull(meter.at(20_999))
        assertEquals("pass",meter.at(21_100))
        assertEquals(1000L,meter.startup)
        assertEquals(1000L,meter.stableMs)
        assertEquals(20,meter.seconds)
        assertFalse(meter.unsupported)
    }

    @Test fun reserveTitleOrExactIdWorksWithoutPublishingAProgressClock() {
        val title = "YouTube Developers Live: Embedded Web Player Customization"
        for (byId in listOf(false,true)) {
            val meter = TvMeter(began,1)
            for (i in 1..21) {
                val t = i*1000L
                val sample = video(t).copy(title=if (byId) "" else title,
                    mediaId=if (byId) "M7lc1UVf-VE" else "", position=-1,updated=-1,
                    duration=if (byId) 1_343_000L else -1L)
                assertEquals(if (i==21) "pass" else null, meter.at(t,sample))
            }
        }
    }

    @Test fun noAnswersForOtherMediaStaleSessionsErrorsOrAds() {
        for (bad in listOf(
            video(0).copy(title="other user's private title"),
            video(0).copy(mediaId="M7lc1UVf-VE"),
            video(0).copy(duration=30_000),
            video(0).copy(updated=began - 1),
            video(0).copy(session=false),
            video(0).copy(error=true),
            video(0).copy(ad=true))) {
            val meter=TvMeter(began,0)
            for (i in 1..36) {
                val t=i*1000L
                val result=meter.at(t,bad.copy(frames=video(t).frames))
                assertTrue(result==null || result=="unknown")
            }
            assertEquals("unknown",meter.at(37_000))
            assertEquals(0,meter.seconds)
            assertFalse(meter.unsupported)
            assertFalse(meter.report().contains("private"))
        }
    }

    @Test fun supportIsUnknownOnlyForTheRightPlayerWithoutFrameData() {
        for (blocked in listOf("unsupported","ad","error","prior","noSession","unrelated")) {
            val meter=TvMeter(began,0)
            for (i in 1..17) {
                val t=i*1000L
                val empty=video(t).copy(layer="",frames=emptyList(),position=t,updated=began+t)
                val sample=when {
                    blocked=="noSession" -> empty.copy(session=false)
                    blocked=="unrelated" -> empty.copy(title="Home")
                    i!=1 -> empty
                    blocked=="ad" -> empty.copy(ad=true)
                    blocked=="error" -> empty.copy(error=true)
                    blocked=="prior" -> video(t)
                    else -> empty
                }
                meter.at(t,sample)
            }
            if (blocked=="noSession") {
                val missing = TvSample("com.google.android.youtube.tv")
                for(i in 18..35) assertNull(meter.at(i*1000L,missing))
                assertEquals("unknown",meter.at(36_000,missing))
                assertTrue(meter.noLaunch)
            } else assertEquals(blocked,"unknown",meter.at(18_000))
            assertEquals(blocked,blocked=="unsupported",meter.unsupported)
        }
    }

    @Test fun repeatedFramesAndExtrapolatedTimeAreNotPlayback() {
        val meter=TvMeter(began,0)
        for (i in 1..30) {
            val t=i*1000L
            val result=meter.at(t,video(1000).copy(position=t,updated=began+t))
            assertTrue(result==null || result=="unknown")
        }
        assertEquals(0,meter.seconds)
        assertFalse(meter.unsupported)
    }

    @Test fun stalledClockAndSparseRepaintsCannotFollowAnOtherwiseCleanStart() {
        for (frozenClock in listOf(false,true)) {
            val meter=TvMeter(began,0)
            for (i in 1..30) {
                val t=i*1000L
                val sample=when {
                    i<16 -> video(t).copy(position=t,updated=began+t)
                    frozenClock -> video(t).copy(position=15_000,updated=began+t)
                    else -> video(t).copy(position=t, updated=began+t,
                        frames=(0..4).map { clock(t - it*200) })
                }
                assertNull(meter.at(t,sample))
            }
            assertTrue(meter.resets>0)
            assertTrue(meter.seconds<20)
        }
    }

    @Test fun adRebufferSeekLayerChangeAndHiddenFrameGapRestartTheClock() {
        for (interrupt in listOf("ad","buffer","seek","layer","gap","pause")) {
            val meter=TvMeter(began,0)
            for (i in 1..10) assertNull(meter.at(i*1000L))
            val current=video(11_000)
            val sample=when(interrupt) {
                "ad" -> current.copy(ad=true)
                "buffer" -> current.copy(buffering=true,playing=false)
                "seek" -> current.copy(position=70_000,updated=began+11_000)
                "layer" -> current.copy(layer="newvideo#9")
                "gap" -> current.copy(frames=listOf(clock(10_920),clock(10_960),clock(11_000)))
                else -> current.copy(playing=false)
            }
            assertNull(meter.at(11_000,sample))
            assertEquals(interrupt,0,meter.seconds)
            assertEquals(1,meter.resets)
            for (i in 12..30) assertNull(meter.at(i*1000L))
            meter.at(31_000)
            assertEquals(interrupt,"pass",meter.at(32_000))
            assertTrue(meter.stableMs>=11_000)
        }
    }

    @Test fun sustainedKnownBufferingIsDistinguishedFromMissingTelemetry() {
        val before=TvMeter(began,0)
        val after=TvMeter(began,0)
        after.at(1000)
        val loading=video(1000).copy(buffering=true,playing=false,frames=emptyList())
        for (i in 2..35) {
            assertNull(before.at(i*1000L,loading))
            assertEquals(if(i<12)null else "stall",after.at(i*1000L,loading))
        }
        assertEquals("timeout",before.at(36_000,loading))
        assertFalse(before.unsupported)
        assertFalse(after.unsupported)
    }

    @Test fun leavingThePlayerOrChoosingAnotherVideoCancelsTheTrial() {
        for (sample in listOf(video(2000).copy(front="launcher"),video(2000).copy(mediaId="M7lc1UVf-VE"))) {
            val meter=TvMeter(began,0)
            meter.at(1000)
            assertEquals("pause",meter.at(2000,sample))
        }
    }

    @Test fun delayedForegroundReplyIsNotAGapInTheVideo() {
        val meter = TvMeter(began,0)
        // The extra 800 ms in su used to trigger "нет свежих кадров" at ~16 s.
        for (i in 1..18) {
            val t = 1300L*i
            val sample = video(t).copy(capturedMs=began+t)
            val outcome = meter.at(t+800,sample)
            assertEquals(if(i==17 || i==18) "pass" else null,outcome)
        }
        assertEquals(20,meter.seconds)
        assertTrue(meter.report().contains("ответ 800 мс"))
        val frozen=TvMeter(began,0)
        for (i in 1..30) {
            val sample = video(1000).copy(capturedMs=began+i*1000L)
            assertNotEquals("pass",frozen.at(i*1000L+800,sample))
        }
    }

    @Test fun realVideoCounterCanAdvanceWhenPresentationFencesAreStale() {
        for (kind in listOf("AM-VC","AM-out","AM-new","AM-dec","буферы")) {
            val meter=TvMeter(began,0)
            for(i in 1..22) {
                val t=i*1000L
                val count=12500L+24*i
                val stale=video(0)
                val sample=when(kind) {
                    "буферы" -> stale.copy(readyFrames=video(t).frames)
                    "AM-VC" -> stale.copy(hardware=TvHardware(composer=count))
                    "AM-out" -> stale.copy(hardware=TvHardware(display=count))
                    "AM-new" -> stale.copy(hardware=TvHardware(newFrames=count))
                    else -> stale.copy(hardware=TvHardware(decoded=count))
                }
                val result=meter.at(t,sample)
                if(i<=20) assertNull(result)
            }
            assertEquals(kind,20,meter.seconds)
            assertTrue(meter.report(),meter.report().contains(kind))
        }
    }

    @Test fun clockSourcesCannotAddTogetherOrDisguiseAFreeze() {
        for (kind in listOf("pip","seek","jump","same","mixed","freeze","adhoc","lag","missing")) {
            val meter=TvMeter(began,0)
            for(i in 1..29) {
                val t=i*1000L
                val count=i*25L
                val s=video(0).copy(position=t,updated=began+t,hardware=TvHardware(composer=count))
                val sample=when(kind) {
                    "pip" -> s.copy(hardware=TvHardware(composer=count,pip=count))
                    "seek" -> s.copy(position=if(i<14)t else t+45000)
                    "jump" -> s.copy(hardware=TvHardware(composer=count*10))
                    "same" -> s.copy(hardware=TvHardware(composer=350,decoded=350))
                    "mixed" -> if(i<14)s else s.copy(hardware=TvHardware(decoded=count))
                    "freeze" -> s.copy(frames=video(minOf(t,6000L)).frames,readyFrames=video(t).frames)
                    "adhoc" -> s.copy(ad=i==14)
                    "lag" -> s.copy(capturedMs=began+t-3200)
                    else -> s.copy(layer="")
                }
                assertNotEquals(kind,"pass",meter.at(t,sample))
            }
        }
    }

    @Test fun sparseUpdatesAndLongSampleGapsNeverBuyTime() {
        val meter=TvMeter(began,0)
        for (i in listOf(1,2,3,7,8,9,10,11,15,16,17,18,19,20,21,22,23,24)) {
            val t=i*1000L
            val sample=video(0).copy(hardware=TvHardware(display=23L*i))
            assertNull(meter.at(t,sample))
        }
        assertTrue(meter.seconds<10)
        assertTrue(meter.resets>=2)
    }

    @Test fun startupWaitsForYoutubeEvenWhenNoMediaSessionAppearsForSixteenSeconds() {
        for (start in listOf(18000L,27000L,34000L)) {
            val m=TvMeter(began,0)
            val missing=TvSample("com.google.android.youtube.tv")
            for(t in 1000L until start step 1000L) assertNull(m.at(t,missing))
            for(t in start until start+20000L step 1000L) assertNull(m.at(t))
            assertEquals("pass",m.at(start+20000L))
            assertFalse(m.noLaunch)
            assertFalse(m.unsupported)
        }
    }

    @Test fun timedSamplesSurviveSlowReadsOnBothThirtyAndSixtyFpsTvs() {
        // Delayed launch, a 3294 ms measurement interval and a 1417 ms
        // reply. A 60 fps ring only contains ~2.1 s, so an independent
        // moving output counter is required when the ring rolls over.
        for (fps in listOf(30,60)) {
            val m=TvMeter(began,0)
            for(i in 1..6) assertNull(m.at(2000L*i,TvSample("com.google.android.youtube.tv")))
            var t=12000L
            for(i in 1..15) {
                t+=if(i%4==0)3294L else 1640L
                val lag=if(i%3==0)1417L else 390L
                val frames=(0..126).map { clock(t) - it*1_000_000_000L/fps }
                val sample=video(t).copy(frames=frames, capturedMs=began+t,
                    hardware=if(fps==60) TvHardware(composer=t*fps/1000) else null)
                val result=m.at(t+lag,sample)
                if(t<33640L) assertNull(result)
            }
            assertEquals(m.report(),20,m.seconds)
            assertTrue(m.report().contains("ответ 1417 мс"))
            assertTrue(m.report().contains(if(fps==60)"AM-VC" else "SF"))
        }
    }

    @Test fun aCounterCannotConcealFrozenOrMissingPresentationHistory() {
        for(kind in listOf("stall","single","sparse","truncated","long","late")) {
            val m=TvMeter(began,0)
            var t=0L
            for(i in 1..16) {
                t+=if(i!=8) 1500L else if(kind=="long")4600L else 3294L
                val frames=(0..126).map { clock(t) - it*1_000_000_000L/60 }
                val visible=if(i!=8)frames else when(kind) {
                    "stall"-> emptyList()
                    "single"-> frames.take(1)
                    "sparse"-> (0..5).map{clock(t-it*200L)}
                    "truncated"->frames.take(52)
                    else->frames
                }
                val count=t*60/1000
                val sample=video(t).copy(frames=visible,
                    capturedMs=began+t-(if(kind=="late" && i==8)2600L else 0L),
                    hardware=TvHardware(composer=count,decoded=count))
                assertNotEquals(kind,"pass",m.at(t,sample))
            }
        }
    }

    @Test fun aPartialAttemptNeverScoresOnElapsedTimeAlone() {
        val m=TvMeter(began,0)
        for(i in 1..18) assertNull(m.at(i*1000L))
        for(i in 19..37) assertNotEquals("pass",m.at(i*1000L,video(18000L)))
        assertEquals(17,m.observedSeconds)
        assertFalse(m.noLaunch)
    }

    @Test fun oneMissedSessionNeedsTheEntireIntervalOnTheSameSurface() {
        for (whole in listOf(true,false)){
            val m=TvMeter(began,0)
            for (i in 1..21) {
                val t=i*1000L
                val live=video(t)
                val sample=when {
                    i==10 -> live.copy(session=false)
                    !whole && i==11 -> live.copy(frames=live.frames.take(4))
                    else -> live
                }
                m.at(t,sample)
            }
            assertEquals(whole,m.seconds==20)
        }
    }

    @Test fun rollingEveryReadStillCannotTurnAFrozenOutputIntoAPass() {
        for(frozen in listOf(false,true)) {
            val m=TvMeter(began,0)
            for(i in 1..13) {
                val t=3294L*i
                val output=if (frozen && i>4)3294L*4 else t
                val frames=(0..126).map { clock(output) - it*1_000_000_000L/60 }
                m.at(t+900,video(t).copy(frames=frames,capturedMs=began+t,
                    hardware=TvHardware(composer=t*60/1000,decoded=t*60/1000)))
            }
            assertEquals(m.report(),!frozen,m.seconds==20)
        }
    }

    @Test fun timedBufferingDoesNotResetItsOwnDeadline() {
        val m=TvMeter(began,0)
        m.at(1000,video(1000).copy(capturedMs=began+1000))
        for(i in 2..12) {
            val t=i*1000L
            val loading=video(t).copy(playing=false, buffering=true, frames=emptyList(),capturedMs=began+t)
            assertEquals(if(i==12)"stall" else null,m.at(t+180,loading))
        }
    }
}
