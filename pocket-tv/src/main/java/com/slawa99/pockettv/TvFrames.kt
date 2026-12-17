package com.slawa99.pockettv

/** One sample from the primary Amlogic video path, never framebuffer content.
 * These are device-wide counters, so only consider them alongside an identified,
 * playing YouTube session and an unambiguous YouTube SurfaceView. */
internal data class TvHardware(
    val composer: Long = -1, val display: Long = -1, val newFrames: Long = -1,
    val decoded: Long = -1, val pip: Long = -1
) {
    companion object {
        fun parse(row: String?): TvHardware? {
            val tokens = row?.split(" ") ?: return null
            if (tokens.size != 6 || tokens.first() != "H") return null
            val v = tokens.drop(1).map {
                if (it == "-") -1L
                else it.toLongOrNull()?.takeIf { value -> value in 0..0xffffffffL } ?: return null
            }
            if (v.take(4).none { it >= 0 }) return null
            return TvHardware(v[0],v[1],v[2],v[3],v[4])
        }
    }
}

/** A run belongs to one source. Never combine partial intervals from
 * presentation fences, a different layer, a codec or another player. */
internal sealed class TvFrames(val label: String) {
    var start = 0L
        protected set
    var duration = 0L
        protected set
    val moving get() = start > 0
    open fun reset() {
        start = 0
        duration = 0
    }

    class Timeline(label: String) : TvFrames(label) {
        private var first = 0L
        private var last = 0L
        private var cadenceAt = 0L
        private var count = 0
        private var total = 0
        private val ms = 1_000_000L
        private val gap = 500 * ms
        var outputMoving = false
            private set
        var sampledSecond = false
            private set

        fun newLayer() {
            reset()
            last = 0
        }

        // The second foreground check and closing su can take longer than the
        // actual frame gap. Freshness refers to the instant the ring was read.
        // Never loosen the limit for gaps *between* frames or count a replay.
        fun sample(stamps: List<Long>, elapsed: Long, nano: Long, deliveryMs: Long) {
            outputMoving = false
            sampledSecond = false
            val captured = nano - deliveryMs * ms
            val fresh = stamps.asSequence().filter {
                it > last && it <= nano && nano - it <= minOf(elapsed, 4100L + deliveryMs) * ms
            }.distinct().sorted().toList()
            if (fresh.isEmpty() || captured - fresh.last() > gap) {
                if (moving && captured - last > gap) reset()
                return
            }
            // A 127-entry presentation ring can roll over between reads
            // on a 60 fps TV. A full ring is not proof of the missing time.
            // Only let a separate hardware counter keep its own window if the
            // visible part has continuous output and fills the entire ring.
            val startOfBatch = fresh.first()
            val continued = moving && startOfBatch - last <= gap
            val span = fresh.last() - startOfBatch
            val dense = fresh.size >= 3 && (fresh.size - 1) * 1000L * ms >= 10 * span &&
                (1 until fresh.size).all { fresh[it] - fresh[it-1] <= gap }
            sampledSecond = dense && span >= 1000 * ms
            outputMoving = dense && (continued || fresh.size >= 126 && sampledSecond)
            for (frame in fresh) {
                if (moving && frame - last > gap) reset()
                last = frame
                count++
                total++
                if (moving && frame - cadenceAt >= 1000 * ms) {
                    if (count < 10) reset()
                    cadenceAt = frame
                    count = 0
                }
            }
            if (!moving) {
                if (elapsed <= deliveryMs || fresh.size < 3) return
                start = elapsed - deliveryMs
                first = last
                total = 0
                cadenceAt = last
                count = 0
            }
            duration = minOf(elapsed - deliveryMs - start,(last - first) / ms)
            if (duration >= 20_000 && total < 200) reset()
        }
    }

    class Counter(label: String) : TvFrames(label) {
        private var previous = -1L
        private var at = -1L
        private var first = 0L
        private var initial = 0L
        override fun reset() {
            super.reset()
            previous = -1
            at = -1
        }

        fun sample(value: Long, captured: Long, elapsed: Long, timed: Boolean = false) {
            val dt = captured - at
            val delta = value - previous
            // A single large burst, decoder reset, repeated sample or long
            // sampling outage cannot buy playback time. Both clips exceed 10 fps.
            val maxSpan = if (timed) 4000L else 2500L
            if (previous < 0 || value < 0 || dt !in 180L..maxSpan ||
                delta < 3 || delta * 1000 !in (10 * dt)..(100 * dt)) {
                reset()
            } else {
                if (!moving) {
                    start = elapsed
                    first = captured
                    initial = value
                }
                duration = minOf(elapsed - start, captured - first)
                if (duration >= 20_000 && value - initial < 200) reset()
            }
            previous = value
            at = captured
        }
    }
}
