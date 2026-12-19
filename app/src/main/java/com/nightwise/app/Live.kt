package com.nightwise.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * What the tracker is sensing right now, for the sleep screen's live picture: the loudness of the last ~12 seconds
 * of sound (one value per 50 ms frame), movement over the last ~12 seconds (per 200 ms), and the latest sounds it
 * recognised. Kept in memory only; nothing here is saved.
 */
object Live {
    private const val SND = 240
    private const val MOV = 60
    private val snd = FloatArray(SND)
    private var sn = 0
    private val mov = FloatArray(MOV)
    private var mn = 0
    private var movAcc = 0f
    private var movFrom = 0L
    private val events = ArrayDeque<Pair<Long, String>>()
    @Volatile var listening = false

    @Synchronized fun reset() { sn = 0; mn = 0; movAcc = 0f; movFrom = 0L; events.clear(); listening = false }

    /** One audio frame: its loudness in dB (relative to full scale + 90). */
    @Synchronized fun frame(pcm: ShortArray) {
        var e = 0.0
        for (v in pcm) e += v.toDouble() * v
        val rms = sqrt(e / pcm.size.coerceAtLeast(1))
        snd[sn % SND] = (20 * log10(rms + 1.0)).toFloat()
        sn++
    }

    /** Accelerometer change since the last reading; summed into 200 ms steps. */
    @Synchronized fun move(delta: Float, now: Long) {
        if (movFrom == 0L) movFrom = now
        movAcc += delta
        if (now - movFrom >= 200L) {
            mov[mn % MOV] = movAcc
            mn++
            movAcc = 0f
            movFrom = now
        }
    }

    @Synchronized fun event(type: String, at: Long) {
        if (type == "steady") return
        events.addLast(at to type)
        while (events.size > 8) events.removeFirst()
    }

    @Synchronized fun json(): String {
        val o = JSONObject()
        o.put("listening", listening)
        o.put("now", System.currentTimeMillis())
        val s = JSONArray()
        val ns = minOf(sn, SND)
        for (i in sn - ns until sn) s.put(Math.round(snd[i % SND] * 10) / 10.0)
        o.put("snd", s)
        val m = JSONArray()
        val nm = minOf(mn, MOV)
        for (i in mn - nm until mn) m.put(Math.round(mov[i % MOV] * 1000) / 1000.0)
        o.put("mv", m)
        val ev = JSONArray()
        for ((t, k) in events) ev.put(JSONArray().put(t).put(k))
        o.put("ev", ev)
        return o.toString()
    }
}
