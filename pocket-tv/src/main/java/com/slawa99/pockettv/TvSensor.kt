package com.slawa99.pockettv

/** Ephemeral observation of the foreground TV app. Never persisted or sent to diagnostics. */
internal data class TvSample(
    val front: String,
    val session: Boolean = false,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val position: Long = -1,
    val updated: Long = -1,
    val title: String = "",
    val duration: Long = -1,
    val mediaId: String = "",
    val ad: Boolean = false,
    val frames: List<Long> = emptyList(),
    val layer: String = "",
    val error: Boolean = false,
    val capturedMs: Long = -1,
    val readyFrames: List<Long> = emptyList(),
    val hardware: TvHardware? = null
) {
    override fun toString() = "TvSample(session=$session,playing=$playing,frames=" + frames.size + ")"
}

/**
 * Blocking read-only probes. Run on a worker, never the main thread.
 * One su per sample. Filter at source, keeping other sessions' metadata out of the
 * app. No screenshots, logcat, media controls, changes to SF counters or file I/O.
 * § escapes shell $ in raw Kotlin strings. No app data is interpolated into a command.
 */
internal object TvSensor {
    private const val YOUTUBE = "com.google.android.youtube.tv"

    private val common = """
        export LC_ALL=C
        top() {
            dumpsys -t 1 activity activities 2>/dev/null | awk '
                /^[ \t]*(topResumedActivity|mResumedActivity|ResumedActivity)[ \t]*[=:][ \t]*ActivityRecord\{/ {
                    part=§0
                    sub(/^.*ActivityRecord\{[^ \t]+[ \t]+u[0-9]+[ \t]+/, "", part)
                    if (part !~ /^[A-Za-z0-9_.]+\//) next
                    sub(/\/.*/, "", part)
                    if (pkg != "" && pkg != part) ambiguous=1
                    pkg=part
                }
                END { if (!ambiguous && pkg != "") print pkg }'
        }
    """.trimIndent().replace('§', '$')

    private val focus = """
        top
    """.trimIndent().replace('§', '$')

    private val check = """
        [ -n "§(top)" ] || exit 1
        dumpsys -t 1 media_session 2>/dev/null | grep -Eq 'MEDIA SESSION SERVICE|Sessions Stack' || exit 1
        dumpsys -t 1 SurfaceFlinger --list 2>/dev/null | awk '
            /Permission Denial|DUMP TIMEOUT|Can.t find service/ { bad=1 }
            /#[0-9]+/ { found=1 }
            END { exit (bad || !found) }' || exit 1
        echo ready
    """.trimIndent().replace('§', '$')

    private val probe = """
        app=§(top)
        printf 'F %s\n' "§app"
        [ "§app" = com.google.android.youtube.tv ] || exit 0
        dumpsys -t 1 media_session 2>/dev/null | awk '
            { sub(/^[ \t]+/, "") }
            /^ownerPid=|^queueTitle=/ { keep=0 }
            /^package=/ { keep=(§0=="package=com.google.android.youtube.tv") }
            keep && /^(package=|active=|state=|metadata[:=]|duration=|mediaId=|isAdvertisement=|android.media.metadata.ADVERTISEMENT=)/ {
                print "S " substr(§0,1,1024)
            }'
        layer=§(dumpsys -t 1 SurfaceFlinger --list 2>/dev/null | awk '
            /^([0-9a-fA-F]+ +)?SurfaceView(\[|[ ]+-[ ]+|[ ]+)com[.]google[.]android[.]youtube[.]tv\// {
                if (length(§0)>400 || /Mirror|[[:cntrl:]]/) next
                if (/\(BLAST\)/) { blast=§0; blasts++ }
                plain=§0; count++
            }
            END {
                if (blasts==1) print blast
                else if (count==1) print plain
            }')
        if [ -n "§layer" ]; then
            printf 'L %s\n' "§layer"
            dumpsys -t 1 SurfaceFlinger --latency "§layer" 2>/dev/null | head -n 160
            # Boot time at the read, before the second foreground check and su exit.
            if read -r up unused < /proc/uptime; then printf '\nT %s\n' "§up"; fi
            # Android TV can send hardware video around the app's BufferQueue.
            # Only fixed, read-only media driver counters on this TV. No frame pixels.
            num() {
                for file in "§@"; do
                    if [ -r "§file" ] && read -r value < "§file"; then
                        case "§value" in ''|*[!0-9]*) continue;; esac
                        printf '%s' "§value"
                        return
                    fi
                done
                printf '%s' '-'
            }
            if [ -d /sys/class/video_composer ] || [ -r /sys/class/vdec/vdec_status ] ||
                [ -d /sys/module/aml_media ] || [ -d /sys/module/amvideo ]; then
                vc=§(num /sys/class/video_composer/receive_new_count)
                pip=§(num /sys/class/video_composer/receive_new_count_pip)
                primary=§(num /sys/module/aml_media/parameters/display_frame_count /sys/module/amvideo/parameters/display_frame_count /sys/module/video/parameters/display_frame_count)
                new=§(num /sys/module/aml_media/parameters/new_frame_count /sys/module/amvideo/parameters/new_frame_count /sys/module/video/parameters/new_frame_count)
                decoded=-
                if [ -r /sys/class/vdec/vdec_status ]; then
                    decoded=§(awk -F: '
                        /^[ \t]*vdec channel [0-9]+ statistics:/ { ch++ }
                        /^[ \t]*frame count[ \t]*:/ && §2 ~ /^[ \t]*[0-9]+[ \t]*§/ { n++; count=§2 }
                        /^[ \t]*frame width[ \t]*:/ { w=§2+0 }
                        /^[ \t]*frame height[ \t]*:/ { h=§2+0 }
                        END {
                            if (ch > 1 || n > 1) print "multi"
                            else if (ch == 1 && n == 1 && w >= 144 && h >= 90) printf "%.0f", count+0
                            else print "-"
                        }' /sys/class/vdec/vdec_status 2>/dev/null)
                fi
                printf 'H %s %s %s %s %s\n' "§vc" "§primary" "§new" "§decoded" "§pip"
            fi
        fi
        printf '\nE %s\n' "§(top)"
    """.trimIndent().replace('§', '$')

    internal val sampleCommand = common + "\n" + probe
    internal val foregroundCommand = common + "\n" + focus
    internal val availableCommand = common + "\n" + check

    // Only the separate upgradeQa application can replace su with a fixture.
    @Volatile internal var testRunner: ((String) -> String)? = null

    private fun read(command: String): String = try {
        val qa = if (BuildConfig.BUILD_TYPE == "upgradeQa") testRunner else null
        (qa?.invoke(command) ?: RootCommand().run(command, "tv-sensor", 6)).trim()
    } catch (_: Exception) {
        // Do not surface exceptions containing raw system output to logs or UI.
        ""
    }

    private val appName = Regex("""[a-zA-Z0-9_.]{1,255}""")
    fun foreground(): String = read(foregroundCommand).takeIf(appName::matches).orEmpty()
    fun available(): Boolean = read(availableCommand) == "ready"
    fun sample(): TvSample = parse(read(sampleCommand))

    private val surface = Regex(
        """(?:[0-9a-fA-F]{1,8} +)?SurfaceView(?:\[| +- +| +)com\.google\.android\.youtube\.tv/[A-Za-z0-9_.$]+\]?(?:#\d+)?(?:\s*\(BLAST\))?(?:#\d+)?"""
    )
    private val numbers = Regex("""\s+""")
    private val statePrefix = Regex("""^state=PlaybackState\s*\{\s*state=([^,}]+)""")
    private val position = Regex("""(?:^|,)\s*position=(-?\d+)\b""")
    private val updated = Regex("""(?:^|,)\s*updated=(\d+)\b""")
    private val mediaId = Regex("""mediaId=([A-Za-z0-9_-]{11})""")
    private val adTitle = Regex(
        """^(?:ad|ads|advertisement|реклама|рекламное объявление)(?:$|[\s·:.,—-])""",
        RegexOption.IGNORE_CASE
    )

    // SF columns are desired, actual presentation and buffer-ready times.
    // Never use the desired presentation time. Reject unfilled/pending fences.
    private fun times(lines: List<String>, column: Int): List<Long> {
        val times = mutableListOf<Long>()
        for (line in lines) {
            val fields = line.trim().split(numbers)
            if (fields.size != 3 || fields.any { it.toLongOrNull() == null }) continue
            val actual = fields[column].toLong()
            if (actual <= 0L || actual == Long.MAX_VALUE) continue
            if (times.isNotEmpty() && actual < times.last()) return emptyList()
            if (times.lastOrNull() != actual) times.add(actual)
        }
        return times
    }

    internal fun parse(raw: String): TvSample {
        if (raw.length !in 3..32768) return TvSample("")
        val lines = raw.lines()
        val front = lines.first().removePrefix("F ")
        if (!lines.first().startsWith("F ") || !appName.matches(front)) return TvSample("")
        if (front != YOUTUBE) return TvSample(front)
        val end = lines.last().removePrefix("E ")
        if (!lines.last().startsWith("E ") || !appName.matches(end)) return TvSample("")
        if (end != front) return TvSample(end)

        val layerLine = lines.indexOfFirst { it.startsWith("L ") }
        if (layerLine >= 0 && lines.count { it.startsWith("L ") } != 1) return TvSample(front)
        val layer = lines.getOrNull(layerLine)?.removePrefix("L ")?.takeIf(surface::matches).orEmpty()
        val stats = if (layer.isEmpty()) emptyList() else lines.subList(layerLine + 1, lines.lastIndex)
        val captured = stats.singleOrNull { it.startsWith("T ") }?.drop(2)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 && it < 1e10 }?.let { (it * 1000).toLong() } ?: -1L
        val current = TvSample(front, layer = layer, frames = times(stats,1),
            readyFrames = times(stats,2), capturedMs = captured,
            hardware = TvHardware.parse(stats.singleOrNull { it.startsWith("H ") }))

        val sessions = mutableListOf<MutableList<String>>()
        for (i in 1 until (if (layerLine < 0) lines.lastIndex else layerLine)) {
            val field = lines[i].removePrefix("S ")
            if (!lines[i].startsWith("S ")) return TvSample(front)
            if (field.startsWith("package=")) sessions.add(mutableListOf())
            sessions.lastOrNull()?.add(field) ?: return current
        }
        val fields = sessions.singleOrNull { record ->
            record.first() == "package=$YOUTUBE" &&
                record.filter { it.startsWith("active=") }.singleOrNull() == "active=true"
        } ?: return current
        val playback = fields.singleOrNull { it.startsWith("state=") } ?: return current
        val state = statePrefix.find(playback)?.groupValues?.get(1)?.trim() ?: return current
        val metadata = fields.singleOrNull { it.startsWith("metadata:") || it.startsWith("metadata=") }.orEmpty()
        val title = metadata.substringAfter("description=", "").substringBefore(", ")
            .trim().take(240).takeUnless { it.equals("null", true) }.orEmpty()
        val ad = adTitle.containsMatchIn(title) || fields.any {
            it == "isAdvertisement=true" || it == "isAdvertisement=1" ||
                it == "android.media.metadata.ADVERTISEMENT=1"
        }
        fun time(key: Regex) = key.find(playback)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
        return current.copy(
            session = true,
            playing = state in setOf("3", "PLAYING", "PLAYING(3)"),
            buffering = state in setOf("6", "BUFFERING", "BUFFERING(6)", "8", "CONNECTING", "CONNECTING(8)"),
            error = state in setOf("7", "ERROR", "ERROR(7)"),
            position = time(position),
            updated = time(updated),
            title = title,
            duration = fields.singleOrNull { it.startsWith("duration=") }?.substringAfter('=')?.toLongOrNull() ?: -1,
            mediaId = fields.singleOrNull(mediaId::matches)?.substringAfter('=').orEmpty(),
            ad = ad
        )
    }
}
