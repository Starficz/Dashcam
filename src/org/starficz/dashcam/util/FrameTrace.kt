package org.starficz.dashcam.util

import com.fs.starfarer.api.Global

/**
 * Debug trace: one CSV line per rendered frame, written to saves/common through SettingsAPI.writeTextFileToCommon
 * (max 1 MB per file). Lines go into numbered 10-second segments (dashcam_trace_<n>), each rewritten once a second
 * while it fills; segment numbers cycle after [SEGMENTS], so the last few minutes are kept. Development only.
 */
object FrameTrace {
    /** Development switch: off in releases. */
    const val ENABLED = false

    private const val SEGMENT_NANOS = 10_000_000_000L
    private const val FLUSH_NANOS = 1_000_000_000L
    private const val SEGMENTS = 30
    private const val HEADER = "t,frame,mode,vCursor,rotation,facing,angVel,shipScrX,shipScrY,rawDx,rawDy," +
        "vScrX,vScrY,aimOffX,aimOffY,vWorldX,vWorldY," +
        "lookAheadX,lookAheadY,aimX,aimY,shipX,shipY," +
        "drawnShipX,drawnShipY,drawnCamX,drawnCamY,lookCurX,lookCurY,lookTgtX,lookTgtY"

    private val buffer = StringBuilder()
    private var segment = 0
    private var segmentStart = 0L
    private var lastFlush = 0L
    private var startNanos = 0L

    /** Seconds since the first traced frame. */
    fun time(now: Long): Float {
        if (startNanos == 0L) startNanos = now
        return (now - startNanos) / 1e9f
    }

    fun line(now: Long, values: List<Any?>) {
        if (!ENABLED) return
        if (segmentStart == 0L) { segmentStart = now; buffer.append(HEADER).append('\n') }
        values.joinTo(buffer, ",") { value ->
            when (value) {
                null -> ""
                is Float -> if (value.isNaN()) "" else "%.3f".format(value)
                else -> value.toString()
            }
        }
        buffer.append('\n')
        if (now - lastFlush >= FLUSH_NANOS) { flush(); lastFlush = now }
        if (now - segmentStart >= SEGMENT_NANOS) {
            flush()
            segment = (segment + 1) % SEGMENTS
            segmentStart = now
            buffer.setLength(0)
            buffer.append(HEADER).append('\n')
        }
    }

    private fun flush() {
        try {
            Global.getSettings().writeTextFileToCommon("dashcam_trace_$segment", buffer.toString())
        } catch (error: Throwable) {
            Global.getLogger(FrameTrace::class.java).warn("Dashcam: trace write failed", error)
        }
    }
}
