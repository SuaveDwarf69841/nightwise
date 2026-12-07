package com.nightwise.app

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns the night's sound into sleep data, on the phone. No audio leaves the device.
 *
 * Audio arrives in 50 ms frames (800 samples at 16 kHz). For each frame we measure loudness and how the
 * energy splits between low (60–500 Hz), mid (500–3000 Hz) and high (3–8 kHz) bands. A slowly rising,
 * quickly falling noise floor tracks the room. Anything 8 dB above the floor is an "event"; when it ends
 * it is classified:
 *  - snore:  0.4–3.5 s, mostly low band, builds up over 0.15 s or more; three or more 2.5–8 s apart make an episode
 *  - talk:   0.8–15 s, mostly mid band, loudness rising and falling 2–9 times a second (syllables)
 *  - cough:  under 0.8 s (or a cluster of short bursts), near-instant onset, broadband, not bass-heavy
 *  - move:   quiet broadband rustle (bedding), counted as movement for sleep detection
 *  - noise:  anything else; loud ones are kept as clips ("what woke me?")
 *  - steady: a sound that stays loud and level for 15 s (an air conditioner or fan starting, rain, traffic hum)
 *            is the room, not you: the floor jumps up to it and nothing is counted
 *
 * The same logic is mirrored in tools/sound-sim.js and tested there on synthetic sounds.
 */
class SoundAnalyzer(private val listener: Listener) {
    interface Listener {
        /** A finished event. [clip] holds its audio (8 kHz, with up to 2 s before it) when worth keeping. */
        fun onEvent(type: String, startMs: Long, durMs: Long, loudDb: Double, clip: ShortArray?)
    }

    companion object {
        const val RATE = 16000
        const val FRAME = 800 // 50 ms
        private const val FFT = 512
        private const val PRE_FRAMES = 40 // 2 s of audio kept before an event
        private const val MAX_EVENT_FRAMES = 300 // 15 s
    }

    // Per-minute totals, read and reset by the service once a minute.
    var minuteMove = 0.0
        private set
    var minuteSnoreSec = 0.0
        private set

    private var floor = -1.0
    // Loudness of the room noise last taken as background (0 = none); while it lasts, sounds rise out of it more gently.
    private var steadyLevel = 0.0
    private var frameMs = 0L

    // Current event
    private var inEvent = false
    private var evStart = 0L
    private var evFrames = 0
    private var loudFrames = 0
    private var quietFrames = 0
    private var evPeak = -200.0
    private var evLow = 0.0
    private var evMid = 0.0
    private var evHigh = 0.0
    private val evEnv = ArrayList<Double>()
    private val evAudio = ArrayList<ShortArray>()

    // Audio from just before the event, for clips
    private val pre = ArrayDeque<ShortArray>()

    // Snore episode tracking: onsets of recent snore-like events
    private val snoreOnsets = ArrayDeque<Long>()
    private val snoreDurs = ArrayDeque<Double>()
    private var snoring = false
    private var lastSnoreClip = 0L

    // Cough clusters: short loud bursts close together become one cough event
    private var coughUntil = 0L

    private val re = DoubleArray(FFT)
    private val im = DoubleArray(FFT)
    private val win = DoubleArray(FFT) { 0.5 - 0.5 * cos(2 * PI * it / (FFT - 1)) }

    /** Forget the room's noise level and any half-heard event (after sleep sounds stop, the room changes). */
    fun reset() {
        floor = -1.0
        steadyLevel = 0.0
        inEvent = false
        pre.clear()
        evAudio.clear()
        evEnv.clear()
    }

    fun takeMinute(): Pair<Double, Double> {
        val r = Pair(minuteMove, minuteSnoreSec)
        minuteMove = 0.0
        minuteSnoreSec = 0.0
        return r
    }

    /** Feed one 50 ms frame recorded at [t] (ms). */
    fun frame(buf: ShortArray, t: Long) {
        frameMs = t
        var sum = 0.0
        for (s in buf) sum += s.toDouble() * s
        val rms = sqrt(sum / buf.size)
        val db = 20 * log10(max(rms, 1.0) / 32768.0) + 96 // ~0–96 dB scale
        if (floor < 0) floor = db
        if (steadyLevel > 0 && floor < steadyLevel - 4) steadyLevel = 0.0 // the machine went off
        // Floor follows quiet quickly, loudness slowly (about 1.2 dB a minute), so events don't raise it.
        floor = if (db < floor) floor + (db - floor) * 0.3 else floor + min(0.002, (db - floor) * 0.001)

        val (lo, mid, hi) = bands(buf)
        val above = db - floor
        val copy = buf.copyOf()

        if (!inEvent) {
            if (above >= 8.0) {
                inEvent = true
                evStart = t
                evFrames = 0; loudFrames = 0; quietFrames = 0; evPeak = db
                evLow = 0.0; evMid = 0.0; evHigh = 0.0; evEnv.clear(); evAudio.clear()
                evAudio.addAll(pre)
            } else {
                pre.addLast(copy)
                while (pre.size > PRE_FRAMES) pre.removeFirst()
            }
        }
        if (inEvent) {
            evFrames++
            evPeak = max(evPeak, db)
            if (above >= 5.0) { // band shares only from the loud part, not the quiet tail
                val tot = lo + mid + hi + 1e-9
                evLow += lo / tot; evMid += mid / tot; evHigh += hi / tot; loudFrames++
            }
            evEnv.add(db)
            if (evAudio.size < PRE_FRAMES + MAX_EVENT_FRAMES) evAudio.add(copy)
            quietFrames = if (above < 5.0) quietFrames + 1 else 0
            if (quietFrames >= 12 || evFrames >= MAX_EVENT_FRAMES) finishEvent(t)
        }
    }

    private fun finishEvent(t: Long) {
        inEvent = false
        val n = max(1, evFrames - quietFrames)
        val durMs = n * 50L
        val dur = durMs / 1000.0
        val lf = max(1, loudFrames)
        val lowR = evLow / lf
        val midR = evMid / lf
        val highR = evHigh / lf
        val loud = evPeak - floor
        val rate = syllableRate(evEnv.subList(0, min(evEnv.size, n)))
        // Attack: time to get within 3 dB of the peak. Thumps and coughs are near-instant; snores build up.
        val attack = max(0, evEnv.indexOfFirst { it >= evPeak - 3 }) * 0.05

        // Room noise: 15 s of continuous, level sound (under 2.5 dB of wobble) is a machine or the weather, not a sleeper.
        if (evFrames >= MAX_EVENT_FRAMES && quietFrames == 0 && steadiness(evEnv) < 2.5) {
            val tail = evEnv.takeLast(20)
            floor = tail.sum() / tail.size - 1.0
            steadyLevel = floor
            evAudio.clear(); pre.clear()
            listener.onEvent("steady", evStart, durMs, loud, null)
            return
        }
        val type = when {
            // Over steady room noise only a snore's crest clears the floor, so its build-up can't be measured.
            dur in 0.4..3.5 && lowR >= 0.55 && highR < 0.2 && (attack >= 0.15 || steadyLevel > 0) -> "snore"
            dur in 0.8..15.0 && midR >= 0.40 && rate in 2.0..9.0 && loud >= 10 -> "talk"
            dur <= 0.8 && attack <= 0.1 && highR >= 0.12 && lowR < 0.4 && loud >= 14 -> "cough"
            loud < 18 && highR >= 0.25 && dur <= 6.0 -> "move"
            else -> "noise"
        }
        val audio = evAudio.toList()
        evAudio.clear()
        pre.clear()

        when (type) {
            "snore" -> {
                snoreOnsets.addLast(evStart); snoreDurs.addLast(dur)
                while (snoreOnsets.isNotEmpty() && evStart - snoreOnsets.first() > 60_000L) { snoreOnsets.removeFirst(); snoreDurs.removeFirst() }
                val regular = snoreRegular()
                if (regular) {
                    // When an episode is first confirmed, its earlier snores count too.
                    minuteSnoreSec += if (snoring) dur else snoreDurs.sum()
                    val keep = !snoring || evStart - lastSnoreClip > 10 * 60_000L // first of an episode, then every 10 min
                    snoring = true
                    if (keep) lastSnoreClip = evStart
                    listener.onEvent("snore", evStart, durMs, loud, if (keep) downsample(audio) else null)
                }
            }
            "cough" -> {
                // Coughs often come in bursts: report the first of a cluster with its clip.
                if (evStart > coughUntil) listener.onEvent("cough", evStart, durMs, loud, downsample(audio))
                coughUntil = evStart + 4000L
                minuteMove += 1.0
            }
            "talk" -> {
                listener.onEvent("talk", evStart, durMs, loud, downsample(audio))
                minuteMove += 2.0
            }
            "move" -> minuteMove += min(3.0, 0.5 + dur)
            else -> {
                minuteMove += 0.5
                if (loud >= 20) listener.onEvent("noise", evStart, durMs, loud, downsample(audio)) else listener.onEvent("noise", evStart, durMs, loud, null)
            }
        }
        if (type != "snore" && snoring && snoreOnsets.isNotEmpty() && evStart - snoreOnsets.last() > 20_000L) snoring = false
    }

    /** Standard deviation (dB) of the loudness envelope, ignoring the first half second while a sound starts up. */
    private fun steadiness(e: List<Double>): Double {
        val v = if (e.size > 30) e.subList(10, e.size) else e
        if (v.size < 2) return 99.0
        val m = v.sum() / v.size
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
    }

    /** Three or more snore-like sounds in the last minute with steady gaps (2.5–8 s) count as snoring. */
    private fun snoreRegular(): Boolean {
        if (snoreOnsets.size < 3) return false
        val l = snoreOnsets.toList().takeLast(4)
        var ok = 0
        for (i in 1 until l.size) {
            val g = (l[i] - l[i - 1]) / 1000.0
            if (g in 2.5..8.0) ok++
        }
        return ok >= 2
    }

    /** Loudness peaks per second inside the event (speech has 2–8 syllable-like peaks a second). */
    private fun syllableRate(env: List<Double>): Double {
        if (env.size < 8) return 0.0
        var peaks = 0
        for (i in 1 until env.size - 1) {
            if (env[i] > env[i - 1] && env[i] >= env[i + 1]) {
                val lo = min(env[max(0, i - 3)], env[min(env.size - 1, i + 3)])
                if (env[i] - lo >= 3.0) peaks++
            }
        }
        return peaks / (env.size * 0.05)
    }

    /** Energy in the low, mid and high bands from a 512-point FFT of the frame's start. */
    private fun bands(buf: ShortArray): Triple<Double, Double, Double> {
        for (i in 0 until FFT) { re[i] = (if (i < buf.size) buf[i].toDouble() else 0.0) * win[i]; im[i] = 0.0 }
        fft(re, im)
        val hz = RATE.toDouble() / FFT
        var lo = 0.0; var mid = 0.0; var hi = 0.0
        for (k in 1 until FFT / 2) {
            val f = k * hz
            val p = re[k] * re[k] + im[k] * im[k]
            when {
                f < 60 -> {}
                f < 500 -> lo += p
                f < 3000 -> mid += p
                else -> hi += p
            }
        }
        return Triple(lo, mid, hi)
    }

    private fun fft(x: DoubleArray, y: DoubleArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = x[i]; x[i] = x[j]; x[j] = t; t = y[i]; y[i] = y[j]; y[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** 16 kHz frames → one 8 kHz clip (pairs averaged), to halve storage. */
    private fun downsample(frames: List<ShortArray>): ShortArray {
        val total = frames.sumOf { it.size } / 2
        val out = ShortArray(total)
        var o = 0
        for (f in frames) {
            var i = 0
            while (i + 1 < f.size && o < total) { out[o++] = ((f[i] + f[i + 1]) / 2).toShort(); i += 2 }
        }
        return out
    }
}
