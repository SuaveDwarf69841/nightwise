package com.nightwise.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Reads sleep from Health Connect (Samsung Health, Fitbit, Pixel Watch...) and writes tracked nights back. */
object Health {
    val READ = HealthPermission.getReadPermission(SleepSessionRecord::class)
    val WRITE = HealthPermission.getWritePermission(SleepSessionRecord::class)
    private val HR = HealthPermission.getReadPermission(HeartRateRecord::class)
    private val HRV = HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class)
    private val SPO2 = HealthPermission.getReadPermission(OxygenSaturationRecord::class)
    private val RR = HealthPermission.getReadPermission(RespiratoryRateRecord::class)
    /** Overnight heart rate, HRV, blood oxygen and breathing rate from a watch: they sharpen stages and show recovery. */
    val VITALS = setOf(HR, HRV, SPO2, RR)

    fun available(ctx: Context): Boolean =
        HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE

    fun client(ctx: Context): HealthConnectClient = HealthConnectClient.getOrCreate(ctx)

    fun historySupported(client: HealthConnectClient): Boolean =
        try {
            client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) ==
                HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        } catch (_: Exception) { false }

    fun wanted(client: HealthConnectClient): Set<String> {
        val s = mutableSetOf(READ, WRITE)
        s.addAll(VITALS)
        if (historySupported(client)) s.add(HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY)
        return s
    }

    /** All sleep sessions from the last 10 years (as far back as Health Connect allows). */
    suspend fun readAll(client: HealthConnectClient, granted: Set<String>, days: Long = 3650): String {
        val out = JSONArray()
        val since = Instant.now().minus(Duration.ofDays(days))
        var token: String? = null
        do {
            val resp = client.readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.after(since),
                    pageSize = 1000,
                    pageToken = token
                )
            )
            for (r in resp.records) {
                val o = JSONObject()
                o.put("start", r.startTime.toEpochMilli())
                o.put("end", r.endTime.toEpochMilli())
                o.put("origin", r.metadata.dataOrigin.packageName)
                // UTC offset (minutes) where the night was slept, so travel nights keep their own clock times.
                r.endZoneOffset?.let { o.put("tzo", it.totalSeconds / 60) }
                val st = JSONArray()
                for (s in r.stages) {
                    st.put(JSONArray().put(s.startTime.toEpochMilli()).put(s.endTime.toEpochMilli()).put(s.stage))
                }
                o.put("stages", st)
                out.put(o)
            }
            token = resp.pageToken
        } while (!token.isNullOrEmpty() && out.length() < 20000)
        return JSONObject()
            .put("ok", true)
            .put("history", granted.contains(HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY))
            .put("sessions", out)
            .toString()
    }

    /** Sleep sessions touching [from, to], from every app that Nightwise may read. */
    private suspend fun sessions(client: HealthConnectClient, from: Instant, to: Instant): List<SleepSessionRecord> {
        val out = ArrayList<SleepSessionRecord>()
        var token: String? = null
        do {
            val resp = client.readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(from, to),
                    pageSize = 1000,
                    pageToken = token
                )
            )
            out.addAll(resp.records)
            token = resp.pageToken
        } while (!token.isNullOrEmpty() && out.size < 5000)
        return out
    }

    /**
     * Stops nights showing twice in Samsung Health: when the watch's own session (synced later through Health
     * Connect) covers a night Nightwise saved, Nightwise's copy is removed. Needs read and write access.
     * Returns how many of Nightwise's records were removed.
     */
    suspend fun reconcile(client: HealthConnectClient, pkg: String, days: Long = 14): Int {
        val granted = client.permissionController.getGrantedPermissions()
        if (!granted.contains(READ) || !granted.contains(WRITE)) return 0
        val now = Instant.now()
        val all = sessions(client, now.minus(Duration.ofDays(days)), now.plus(Duration.ofDays(1)))
        val (own, other) = all.partition { it.metadata.dataOrigin.packageName == pkg }
        val stale = own.filter { o ->
            other.any { Logic.coveredByOther(o.startTime.toEpochMilli(), o.endTime.toEpochMilli(), it.startTime.toEpochMilli(), it.endTime.toEpochMilli()) }
        }.map { it.metadata.id }.filter { it.isNotEmpty() }
        if (stale.isNotEmpty()) client.deleteRecords(SleepSessionRecord::class, stale, emptyList())
        return stale.size
    }

    /** True if another app (the watch) has already saved this night, so Nightwise shouldn't add a second one. */
    private suspend fun alreadyCovered(client: HealthConnectClient, pkg: String, start: Long, end: Long): Boolean {
        if (!client.permissionController.getGrantedPermissions().contains(READ)) return false
        val s = Instant.ofEpochMilli(start).minus(Duration.ofHours(18))
        val e = Instant.ofEpochMilli(end).plus(Duration.ofHours(18))
        return sessions(client, s, e).any {
            it.metadata.dataOrigin.packageName != pkg &&
                Logic.coveredByOther(start, end, it.startTime.toEpochMilli(), it.endTime.toEpochMilli())
        }
    }

    /** Saves a tracked night, unless the watch already has it. Returns false when it was skipped. */
    suspend fun write(client: HealthConnectClient, pkg: String, start: Long, end: Long, id: String, stagesJson: String = "[]"): Boolean {
        if (alreadyCovered(client, pkg, start, end)) return false
        val s = Instant.ofEpochMilli(start)
        val e = Instant.ofEpochMilli(end)
        val rules = ZoneId.systemDefault().rules
        val rec = SleepSessionRecord(
            startTime = s,
            startZoneOffset = rules.getOffset(s),
            endTime = e,
            endZoneOffset = rules.getOffset(e),
            metadata = Metadata.manualEntry(clientRecordId = "nightwise-$id"),
            title = "Nightwise",
            stages = stages(stagesJson, start, end)
        )
        client.insertRecords(listOf(rec))
        return true
    }

    /** [[startMs, endMs, stage], …] from the web app, kept only if inside the night, in order and not overlapping. */
    fun stages(json: String, start: Long, end: Long): List<SleepSessionRecord.Stage> {
        val out = ArrayList<SleepSessionRecord.Stage>()
        try {
            val a = JSONArray(json)
            var last = start
            for (i in 0 until minOf(a.length(), 400)) {
                val s = a.getJSONArray(i)
                val from = s.getLong(0); val to = s.getLong(1); val kind = s.getInt(2)
                if (from < last || to <= from || to > end || kind !in setOf(1, 4, 5, 6)) continue
                out.add(SleepSessionRecord.Stage(Instant.ofEpochMilli(from), Instant.ofEpochMilli(to), kind))
                last = to
            }
        } catch (_: Exception) { return emptyList() }
        return out
    }

    /**
     * Overnight vitals for each night in [windowsJson] ([[id, startMs, endMs], …], at most 40): heart rate as 5-minute
     * averages ("hr", 0 = no reading) and the HRV (ms), SpO2 (%) and breathing rate (per minute) readings as [timeMs, value].
     * Only the kinds the person allowed are read.
     */
    suspend fun readVitals(client: HealthConnectClient, granted: Set<String>, windowsJson: String): String {
        val out = JSONArray()
        val a = try { JSONArray(windowsJson) } catch (_: Exception) { JSONArray() }
        for (i in 0 until minOf(a.length(), 40)) {
            val w = a.optJSONArray(i) ?: continue
            val id = w.optString(0); val start = w.optLong(1); val end = w.optLong(2)
            if (id.isEmpty() || end <= start || end - start > 20 * 3_600_000L) continue
            val range = TimeRangeFilter.between(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end))
            val o = JSONObject().put("id", id).put("t0", start)
            if (granted.contains(HR)) {
                val samples = readRange<HeartRateRecord>(client, range)
                    .flatMap { r -> r.samples.map { it.time.toEpochMilli() to it.beatsPerMinute.toDouble() } }
                val bins = Logic.binMeans(samples, start, end)
                if (bins.any { it > 0 }) o.put("hr", JSONArray(bins.toList()))
            }
            if (granted.contains(HRV)) o.put("hrv", points(readRange<HeartRateVariabilityRmssdRecord>(client, range).map { it.time.toEpochMilli() to it.heartRateVariabilityMillis }))
            if (granted.contains(SPO2)) o.put("spo2", points(readRange<OxygenSaturationRecord>(client, range).map { it.time.toEpochMilli() to it.percentage.value }))
            if (granted.contains(RR)) o.put("rr", points(readRange<RespiratoryRateRecord>(client, range).map { it.time.toEpochMilli() to it.rate }))
            out.put(o)
        }
        return JSONObject().put("ok", true).put("granted", true).put("nights", out).toString()
    }

    private fun points(p: List<Pair<Long, Double>>): JSONArray {
        val a = JSONArray()
        for ((t, v) in p.sortedBy { it.first }.take(400)) if (!v.isNaN()) a.put(JSONArray().put(t).put(Math.round(v * 10) / 10.0))
        return a
    }

    private suspend inline fun <reified T : Record> readRange(client: HealthConnectClient, range: TimeRangeFilter): List<T> {
        val out = ArrayList<T>()
        var token: String? = null
        do {
            val resp = client.readRecords(ReadRecordsRequest(recordType = T::class, timeRangeFilter = range, pageSize = 1000, pageToken = token))
            out.addAll(resp.records)
            token = resp.pageToken
        } while (!token.isNullOrEmpty() && out.size < 5000)
        return out
    }

    fun error(msg: String): String = JSONObject().put("ok", false).put("error", msg).toString()
}
