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
}
