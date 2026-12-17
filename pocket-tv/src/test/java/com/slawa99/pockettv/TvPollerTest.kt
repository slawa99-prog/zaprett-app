package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class TvPollerTest {
    private val yt="com.google.android.youtube.tv"

    @Test fun oneReaderDeliversSeparateSamplesEvenWhenForegroundChanges() {
        var opens=0
        var live:Process?=null
        val folder=java.nio.file.Files.createTempDirectory("sv-observe").toFile()
        val active=java.io.File(folder,"front")
        active.writeText(yt)
        val fake="""
            dumpsys() {
              case "§3 §4" in
                'activity activities') echo " topResumedActivity=ActivityRecord{ee40fa u0 §(cat front)/.ShellActivity t63}";;
                'media_session ') printf '%s\n' 'package=$yt' 'active=true' 'state=PlaybackState {state=3, position=4, updated=45}' 'metadata: description=Big Buck Bunny 60fps 4K, Artist';;
                'SurfaceFlinger --list') echo 'SurfaceView[$yt/.ShellActivity](BLAST)#109';;
                'SurfaceFlinger --latency') echo '0 300 299';;
              esac
            }
        """.trimIndent().replace('§','$')
        try {
            TvPoller(open={cmd->
                opens++
                ProcessBuilder("sh","-c",fake+"\n"+cmd).directory(folder)
                    .redirectErrorStream(true).start().also { live=it }
            },once={error("unexpected fallback")}).use { reader ->
                val first=reader.read()
                assertTrue(first.playing)
                assertEquals(listOf(300L),first.frames)
                assertEquals(yt,reader.read().front)
                active.writeText("launcher")
                assertEquals(TvSample("launcher"),reader.read())
                active.writeText(yt)
                assertTrue(reader.read().playing)
            }
            assertEquals(1,opens)
            assertTrue(live!!.waitFor(3,TimeUnit.SECONDS))
        } finally { live?.destroyForcibly();folder.deleteRecursively() }
    }

    @Test fun unsupportedPipesAndTimeoutsFallBackWithoutReopeningOrReusingAReply() {
        for (command in listOf("exit 1","echo invalid","read a; read b")) {
            var opens = 0
            var reads = 0
            val reader=TvPoller(open={
                opens++
                ProcessBuilder("sh","-c",command).start()
            },once={ reads++;TvSample("fallback$reads") },timeoutMs=140)
            reader.use {
                assertEquals(TvSample("fallback1"),it.read())
                assertEquals(TvSample("fallback2"),it.read())
                assertEquals(1,opens)
            }
            assertEquals(TvSample(""),reader.read())
            assertEquals(2,reads)
        }
    }
}
