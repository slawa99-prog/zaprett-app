package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class TvSensorTest {
    private val yt = "com.google.android.youtube.tv"
    private val surface = "SurfaceView[$yt/.ShellActivity](BLAST)#109"
    private val label = "Big Buck Bunny 60fps 4K"
    private val active = """
        S package=$yt
        S active=true
        S state=PlaybackState {state=PLAYING(3), position=333, buffered position=12345, speed=1.0, updated=284477, actions=2, custom actions=[], active item id=-1, error=null}
        S metadata: size=3, description=$label, Blender, null
    """.trimIndent()
    private val delays = """
        16666666
        0 0 0
        200 300 400
        210 310 420
        211 310 422
        220    9223372036854775807   423
        230 -1 424
    """.trimIndent()
    private fun sample(session: String = active, layer: String = surface, times: String = delays) =
        TvSensor.parse("F $yt\n$session\nL $layer\n$times\nE $yt")

    @Test fun activeSessionWithPresentationFences() {
        val s = sample()
        assertTrue(s.session && s.playing && !s.buffering && !s.ad && !s.error)
        assertEquals(333L,s.position)
        assertEquals(284477L,s.updated)
        assertEquals(label,s.title)
        assertEquals(listOf(300L,310L),s.frames)
        assertEquals(listOf(400L,420L,422L,423L,424L),s.readyFrames)
        assertEquals("",s.mediaId)
        assertFalse(s.toString().contains(label))
        assertEquals(s,sample(active.replace("PLAYING(3)", "3").replace("metadata: ", "metadata:")))
        assertTrue(sample(active.replace("PLAYING(3)","BUFFERING(6)")).buffering)
        assertTrue(sample(active.replace("PLAYING(3)","7")).error)
        assertFalse(sample(active.replace("PLAYING(3)","13")).playing)
        assertTrue(sample(active.replace(label,"Реклама")).ad)
        assertTrue(sample(active + "\nS isAdvertisement=1").ad)
        assertEquals("aqz-KE-bpKQ",sample(active + "\nS mediaId=aqz-KE-bpKQ").mediaId)
        assertEquals(-1L,sample(active.replace("position=333, ","")).position)
        assertEquals(-1L,sample(active.replace("updated=284477","updated=1234567890123456789012")).updated)
    }

    @Test fun onlyAUniqueActiveSessionInTheForegroundIsAccepted() {
        val inactive = active.replace("active=true","active=false")
        assertFalse(sample(inactive).session)
        assertFalse(sample("$active\n$active").session)
        assertTrue(sample("$inactive\n$active").playing)
        assertFalse(sample(active.replace(yt, "$yt.other")).session)
        assertFalse(sample(active.replace("S active=true", "S active=true\nS active=false")).session)
        assertFalse(sample(active.replace("S active=true", "S active=true\nS package=other")).session)
        assertFalse(sample(active.replace("S state=", "S state=null\nS state=")).playing)
        assertTrue(sample("$active\nS metadata: description=duplicate").title.isEmpty())
        assertFalse(TvSensor.parse("F $yt\n$active\nL $surface\n$delays").session)
        assertEquals(TvSample("launcher"), TvSensor.parse("F $yt\n$active\nL $surface\n$delays\nE launcher"))
        assertEquals(TvSample("launcher"), TvSensor.parse("F launcher"))
        assertEquals(TvSample(""), TvSensor.parse(""))
        assertEquals(TvSample(""), TvSensor.parse("Permission Denial"))
        assertEquals(TvSample(""), TvSensor.parse("F $yt\n" + "0".repeat(33000) + "\nE $yt"))
    }

    @Test fun requireExactSurfaceAndRealTimestamps() {
        for (invalid in listOf(
            "SurfaceView[$yt.fake/.Fake](BLAST)#2", "$yt/.ShellActivity#77", "Background for $surface",
            "$surface (Mirror)", "$surface\nL $surface", "SurfaceView[other/.ShellActivity](BLAST)#109"
        )) assertTrue(sample(layer=invalid).frames.isEmpty())
        for (valid in listOf("7afd37 $surface",surface,"SurfaceView - $yt/.ShellActivity#0",
            "SurfaceView[$yt/.ShellActivity]#1(BLAST)#123"))
            assertEquals(valid, sample(layer=valid).layer)
        assertTrue(sample(times="16666666\n2 500 2\n2 100 2").frames.isEmpty())
        assertTrue(sample(times="0 0 0\n0 -1 0\n0 9223372036854775807 1\n3 4\ninvalid 321 111").frames.isEmpty())
    }

    @Test fun readOnlyScriptScopesByPackageAndSelectsBlastChild() {
        val fake = """
            dumpsys() {
                case "§3 §4" in
                    'activity activities') echo '   topResumedActivity=ActivityRecord{ee40fa u0 $yt/.ShellActivity t63}';;
                    'media_session ') printf '%s\n' 'MEDIA SESSION SERVICE' '  package=other.tv' '  active=true' '  metadata: description=hidden1' '  package=$yt' '  active=true' '  state=PlaybackState {state=PLAYING(3), position=0, updated=45}' '  metadata: size=3, description=$label, Artist, null' '  ownerPid=199' '  package=$yt.fake' '  metadata: description=hidden2';;
                    'SurfaceFlinger --list') printf '%s\n' 'SurfaceView[$yt/.ShellActivity]#155' '$surface' 'SurfaceView[$yt.fake/.ShellActivity](BLAST)#157';;
                    'SurfaceFlinger --latency') [ "§5" = '$surface' ] && printf '%s\n' 1666666 '200 300 400' '210 310 420';;
                esac
            }
        """.trimIndent().replace('§','$')
        fun shell(cmd: String, prefix: String = fake): String =
            RootCommand { ProcessBuilder("sh", "-c", prefix + "\n" + it).redirectErrorStream(true).start() }
                .run(cmd, "tv-sensor-test", 5)
        assertEquals("ready",shell(TvSensor.availableCommand))
        assertEquals(yt,shell(TvSensor.foregroundCommand))
        val wire = shell(TvSensor.sampleCommand)
        assertFalse(wire.contains("hidden"))
        val s = TvSensor.parse(wire)
        assertTrue(s.playing)
        assertEquals(label,s.title)
        assertEquals(listOf(300L,310L),s.frames)
        val ambiguous = fake.replace("'$surface'", "'$surface' 'SurfaceView[$yt/.Player](BLAST)#110'")
        assertTrue(TvSensor.parse(shell(TvSensor.sampleCommand,ambiguous)).frames.isEmpty())
    }

    @Test fun hardwareIsStrictlyScopedAndMalformedCountersAreIgnored() {
        val valid=sample(times=delays + "\nT 177.25\nH 123 - 15 711 0")
        assertEquals(177250L,valid.capturedMs)
        assertEquals(TvHardware(123,-1,15,711,0),valid.hardware)
        for (row in listOf("H 10 5 1 multi 7","H - - - - -","H 123 12 0 0 -\nH 2 3 4 5 6",
                "H -2 1 - 2 0","H 99 10","H 0 0 4294967296 0 -"))
            assertNull(sample(times=row).hardware)
        assertNull(sample(layer="other.client/.activity",times="H 3 4 5 6 7").hardware)
        assertEquals(-1L,sample(times="T NaN").capturedMs)
    }

    @Test fun driverFormatIsReadWithoutWritingAndMultipleChannelsAreExcluded() {
        val root=kotlin.io.path.createTempDirectory("tvdriver").toFile()
        try {
            fun sys(path: String, data: String) {
                val file=java.io.File(root,path)
                file.parentFile.mkdirs()
                file.writeText(data+"\n")
            }
            sys("class/video_composer/receive_new_count","432")
            sys("module/aml_media/parameters/display_frame_count","431")
            sys("module/aml_media/parameters/new_frame_count","434")
            val channel="vdec channel 0 statistics:\n  frame width : 1920\n frame height : 1080\n  frame count : 511"
            val status="class/vdec/vdec_status"
            sys(status,channel)
            val mock="""
                dumpsys() {
                    case "§3 §4" in
                        'activity activities') echo ' topResumedActivity=ActivityRecord{ee40fa u0 $yt/.ShellActivity t63}';;
                        'media_session ') printf '%s\n' 'package=$yt' 'active=true' 'state=PlaybackState {state=3, position=4, updated=45}' 'metadata: description=$label, Artist';;
                        'SurfaceFlinger --list') echo '$surface';;
                        'SurfaceFlinger --latency') echo '0 0 0';;
                    esac
                }
            """.trimIndent().replace('§','$')
            fun measure(): TvSample {
                val cmd=TvSensor.sampleCommand.replace("/sys/",root.absolutePath+"/")
                val wire=RootCommand { ProcessBuilder("sh","-c",mock+"\n"+it).redirectErrorStream(true).start() }
                    .run(cmd,"tv-test",5)
                return TvSensor.parse(wire)
            }
            val result=measure()
            assertTrue(result.session && result.playing)
            assertTrue(result.capturedMs>0)
            assertEquals(TvHardware(432,431,434,511),result.hardware)
            assertEquals(channel+"\n",java.io.File(root,status).readText())
            sys(status,channel+"\n"+channel.replace("channel 0","channel 1"))
            assertNull(measure().hardware)
        } finally { root.deleteRecursively() }
    }
}
