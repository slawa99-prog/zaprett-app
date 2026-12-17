package com.slawa99.pockettv

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * One fixed read-only command per clip. The only possible input is a request
 * for another sample. No shell text, activity names or player data are sent
 * through stdin. EOF, timeout or cancellation ends the reader.
 */
internal class TvPoller(
    private val open: (String) -> Process = {
        ProcessBuilder("su", "-c", it).redirectErrorStream(true).start()
    },
    private val once: () -> TvSample = { TvSensor.sample() },
    private val timeoutMs: Long = 6200
) : Closeable {
    companion object {
        private const val MARK = "@@SV_TV_SAMPLE_END"
        internal val script get() = """
            n=0
            while [ "§n" -lt 160 ] && IFS= read -r request; do
                [ "§request" = "sample" ] || break
                n=§((n+1))
                (
                __PROBE__
                ) </dev/null
                printf '\n__END__\n'
            done
        """.trimIndent().replace('§','$').replace("__PROBE__",TvSensor.sampleCommand).replace("__END__",MARK)
    }

    private val replies = ArrayBlockingQueue<String>(2)
    @Volatile private var closed = false
    @Volatile private var process: Process? = null
    private var fallback = false

    private fun connect(): Process {
        val p = open(script)
        process = p
        if (closed) {
            p.destroy()
            throw IllegalStateException()
        }
        Thread({
            try {
                p.inputStream.bufferedReader().use { input ->
                    val packet = StringBuilder()
                    while (!closed) {
                        val line = input.readLine() ?: break
                        if (line == MARK) {
                            if (!replies.offer(packet.toString().trim())) break
                            packet.setLength(0)
                        } else {
                            if (line.length + packet.length > 32768) break
                            packet.append(line).append('\n')
                        }
                    }
                }
            } catch (_: Exception) {
                // A failed pipe is retried in single-read mode, without logging its output.
            } finally {
                replies.offer("")
                p.destroy()
            }
        }, "sv-tv-read").apply { isDaemon = true; start() }
        return p
    }

    // Only the serial observer worker calls read(). Closing may race from the UI.
    fun read(): TvSample {
        if (closed) return TvSample("")
        if (fallback) return once()
        try {
            val p = process ?: connect()
            p.outputStream.apply { write("sample\n".toByteArray()); flush() }
            val raw = replies.poll(timeoutMs, TimeUnit.MILLISECONDS)
            if (closed) return TvSample("")
            if (raw != null && (raw == "F" || raw.startsWith("F "))) return TvSensor.parse(raw)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            close()
            return TvSample("")
        } catch (_: Exception) { /* stdin may be disabled by this su implementation */ }
        fallback = true
        process?.destroy()
        process = null
        return if (closed) TvSample("") else once()
    }

    override fun close() {
        closed = true
        replies.offer("")
        process?.destroy()
        process = null
    }
}
