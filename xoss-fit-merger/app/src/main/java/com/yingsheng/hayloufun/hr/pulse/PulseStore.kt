package com.yingsheng.hayloufun.hr.pulse

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lean built-in SQLiteOpenHelper store for Pulse daily rollups (<=180 days) and Journal tags.
 * Zero Room / KSP compile overhead; Health Connect remains the raw sample store.
 */
class PulseStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION
) {
    companion object {
        private const val DB_NAME = "pulse_vitals_v1.db"
        private const val DB_VERSION = 3
        private const val PREFS = "pulse_meta_v1"
        private const val KEY_LAST_SYNC_MS = "last_hc_sync_ms"
        private const val KEY_LAST_SYNC_STATUS = "last_hc_sync_status"
        private const val KEY_MAX_HR = "user_max_hr"
        private const val KEY_SLEEP_NEED_MIN = "user_sleep_need_min"
        private const val KEY_BACKFILL_DONE = "hc_backfill_180_done"
        private const val KEY_LATEST_SUMMARY = "latest_widget_summary"
        private const val KEY_BRIEFING_ENABLED = "morning_briefing_enabled"
        private const val KEY_LAST_BRIEFING_DATE = "last_briefing_date_iso"

        @JvmStatic
        fun readLatestWidgetSummary(context: Context): String {
            return context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LATEST_SUMMARY, "") ?: ""
        }
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_inputs (
                date_iso TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                updated_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS journal_entries (
                date_iso TEXT NOT NULL,
                tag_id TEXT NOT NULL,
                updated_ms INTEGER NOT NULL,
                PRIMARY KEY (date_iso, tag_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS journal_notes (
                date_iso TEXT PRIMARY KEY,
                note_text TEXT NOT NULL,
                updated_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS custom_journal_tags (
                tag_id TEXT PRIMARY KEY,
                label TEXT NOT NULL,
                created_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS journal_notes (
                    date_iso TEXT PRIMARY KEY,
                    note_text TEXT NOT NULL,
                    updated_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
        if (oldVersion < 3) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS custom_journal_tags (
                    tag_id TEXT PRIMARY KEY,
                    label TEXT NOT NULL,
                    created_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
    }

    fun getLastSyncMs(): Long = prefs.getLong(KEY_LAST_SYNC_MS, 0L)
    fun getLastSyncStatus(): String = prefs.getString(KEY_LAST_SYNC_STATUS, "Not synced yet") ?: "Not synced yet"
    fun getUserMaxHr(): Int = prefs.getInt(KEY_MAX_HR, 190).coerceIn(140, 220)
    fun setUserMaxHr(maxHr: Int) { prefs.edit().putInt(KEY_MAX_HR, maxHr.coerceIn(140, 220)).apply() }
    fun getSleepNeedMin(): Int = prefs.getInt(KEY_SLEEP_NEED_MIN, 480).coerceIn(360, 600)
    fun setSleepNeedMin(mins: Int) { prefs.edit().putInt(KEY_SLEEP_NEED_MIN, mins.coerceIn(360, 600)).apply() }
    fun isInitialBackfillDone(): Boolean = prefs.getBoolean(KEY_BACKFILL_DONE, false)
    fun markInitialBackfillDone() { prefs.edit().putBoolean(KEY_BACKFILL_DONE, true).apply() }
    fun setLatestWidgetSummary(text: String) { prefs.edit().putString(KEY_LATEST_SUMMARY, text).apply() }
    fun getLatestWidgetSummary(): String = prefs.getString(KEY_LATEST_SUMMARY, "") ?: ""
    fun isMorningBriefingEnabled(): Boolean = prefs.getBoolean(KEY_BRIEFING_ENABLED, true)
    fun setMorningBriefingEnabled(enabled: Boolean) { prefs.edit().putBoolean(KEY_BRIEFING_ENABLED, enabled).apply() }
    fun getLastBriefingDate(): String = prefs.getString(KEY_LAST_BRIEFING_DATE, "") ?: ""
    fun setLastBriefingDate(dateIso: String) { prefs.edit().putString(KEY_LAST_BRIEFING_DATE, dateIso).apply() }

    fun setSyncStatus(status: String, nowMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putLong(KEY_LAST_SYNC_MS, nowMs)
            .putString(KEY_LAST_SYNC_STATUS, status)
            .apply()
    }

    fun saveDailyInputs(inputs: List<DailyBioInput>) {
        if (inputs.isEmpty()) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (d in inputs) {
                val cv = ContentValues().apply {
                    put("date_iso", d.dateIso)
                    put("payload_json", serializeInput(d))
                    put("updated_ms", now)
                }
                db.insertWithOnConflict("daily_inputs", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            // Keep rolling 180-day window of daily rollups
            db.execSQL(
                "DELETE FROM daily_inputs WHERE date_iso NOT IN (SELECT date_iso FROM daily_inputs ORDER BY date_iso DESC LIMIT 180)"
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadAllDailyInputs(): List<DailyBioInput> {
        val db = readableDatabase
        val list = ArrayList<DailyBioInput>()
        db.rawQuery("SELECT payload_json FROM daily_inputs ORDER BY date_iso ASC", null).use { c ->
            while (c.moveToNext()) {
                try {
                    list.add(deserializeInput(c.getString(0)))
                } catch (_: Exception) {
                }
            }
        }
        return list
    }

    fun toggleJournalTag(dateIso: String, tagId: String): Boolean {
        val db = writableDatabase
        val exists = db.rawQuery(
            "SELECT 1 FROM journal_entries WHERE date_iso=? AND tag_id=?",
            arrayOf(dateIso, tagId)
        ).use { it.moveToFirst() }
        if (exists) {
            db.delete("journal_entries", "date_iso=? AND tag_id=?", arrayOf(dateIso, tagId))
            return false
        } else {
            val cv = ContentValues().apply {
                put("date_iso", dateIso)
                put("tag_id", tagId)
                put("updated_ms", System.currentTimeMillis())
            }
            db.insertWithOnConflict("journal_entries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            return true
        }
    }

    fun loadJournalTagsByDate(): Map<String, Set<String>> {
        val db = readableDatabase
        val map = LinkedHashMap<String, MutableSet<String>>()
        db.rawQuery("SELECT date_iso, tag_id FROM journal_entries", null).use { c ->
            while (c.moveToNext()) {
                val date = c.getString(0)
                val tag = c.getString(1)
                map.getOrPut(date) { LinkedHashSet() }.add(tag)
            }
        }
        return map
    }

    fun saveJournalNote(dateIso: String, note: String) {
        val db = writableDatabase
        val trimmed = note.trim()
        if (trimmed.isEmpty()) {
            db.delete("journal_notes", "date_iso=?", arrayOf(dateIso))
        } else {
            val cv = ContentValues().apply {
                put("date_iso", dateIso)
                put("note_text", trimmed)
                put("updated_ms", System.currentTimeMillis())
            }
            db.insertWithOnConflict("journal_notes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun loadJournalNote(dateIso: String): String {
        return readableDatabase.rawQuery(
            "SELECT note_text FROM journal_notes WHERE date_iso=?",
            arrayOf(dateIso)
        ).use { c -> if (c.moveToFirst()) c.getString(0) else "" }
    }

    fun loadRecentNotes(limit: Int = 8): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery(
            "SELECT date_iso, note_text FROM journal_notes ORDER BY date_iso DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getString(1))
        }
        return out
    }

    fun addCustomJournalTag(label: String): JournalTagDef? {
        val clean = label.trim()
        if (clean.isEmpty()) return null
        val slug = "custom_" + clean.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(28)
        val cv = ContentValues().apply {
            put("tag_id", slug)
            put("label", clean.take(24))
            put("created_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("custom_journal_tags", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return JournalTagDef(slug, clean.take(24), "Custom")
    }

    fun deleteCustomJournalTag(tagId: String) {
        writableDatabase.delete("custom_journal_tags", "tag_id=?", arrayOf(tagId))
        writableDatabase.delete("journal_entries", "tag_id=?", arrayOf(tagId))
    }

    fun loadAllJournalTagDefs(): List<JournalTagDef> {
        val out = ArrayList<JournalTagDef>(DefaultJournalTags.ALL)
        readableDatabase.rawQuery(
            "SELECT tag_id, label FROM custom_journal_tags ORDER BY created_ms ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(JournalTagDef(c.getString(0), c.getString(1), "Custom"))
            }
        }
        return out
    }

    private fun serializeInput(d: DailyBioInput): String {
        val o = JSONObject()
        o.put("dateIso", d.dateIso)
        o.put("hrSamples", JSONArray(d.hrSamples))
        if (d.sleepTotalMin != null) o.put("sleepTotalMin", d.sleepTotalMin)
        if (d.sleepDeepMin != null) o.put("sleepDeepMin", d.sleepDeepMin)
        if (d.sleepRemMin != null) o.put("sleepRemMin", d.sleepRemMin)
        if (d.sleepAwakeMin != null) o.put("sleepAwakeMin", d.sleepAwakeMin)
        if (d.sleepTimeInBedMin != null) o.put("sleepTimeInBedMin", d.sleepTimeInBedMin)
        if (d.rhrBpm != null) o.put("rhrBpm", d.rhrBpm)
        if (d.hrvRmssdMs != null) o.put("hrvRmssdMs", d.hrvRmssdMs)
        o.put("hrvIsEstimated", d.hrvIsEstimated)
        if (d.spo2Pct != null) o.put("spo2Pct", d.spo2Pct)
        if (d.respiratoryRate != null) o.put("respiratoryRate", d.respiratoryRate)
        if (d.skinTempDeltaC != null) o.put("skinTempDeltaC", d.skinTempDeltaC)
        o.put("steps", d.steps)
        o.put("workoutMinutes", d.workoutMinutes)
        o.put("workoutsCount", d.workoutsCount)
        if (d.latestHrBpm != null) o.put("latestHrBpm", d.latestHrBpm)
        val ha = JSONArray()
        for (v in d.hourlyHrAvg) ha.put(v ?: JSONObject.NULL)
        o.put("hourlyHrAvg", ha)
        return o.toString()
    }

    private fun deserializeInput(json: String): DailyBioInput {
        val o = JSONObject(json)
        val hrArr = o.optJSONArray("hrSamples")
        val hrs = ArrayList<Int>()
        if (hrArr != null) {
            for (i in 0 until hrArr.length()) hrs.add(hrArr.getInt(i))
        }
        val haArr = o.optJSONArray("hourlyHrAvg")
        val hourly = ArrayList<Int?>(24)
        for (i in 0 until 24) {
            if (haArr != null && i < haArr.length() && !haArr.isNull(i)) {
                hourly.add(haArr.getInt(i))
            } else {
                hourly.add(null)
            }
        }
        return DailyBioInput(
            dateIso = o.getString("dateIso"),
            hrSamples = hrs,
            sleepTotalMin = if (o.has("sleepTotalMin")) o.getInt("sleepTotalMin") else null,
            sleepDeepMin = if (o.has("sleepDeepMin")) o.getInt("sleepDeepMin") else null,
            sleepRemMin = if (o.has("sleepRemMin")) o.getInt("sleepRemMin") else null,
            sleepAwakeMin = if (o.has("sleepAwakeMin")) o.getInt("sleepAwakeMin") else null,
            sleepTimeInBedMin = if (o.has("sleepTimeInBedMin")) o.getInt("sleepTimeInBedMin") else null,
            rhrBpm = if (o.has("rhrBpm")) o.getDouble("rhrBpm") else null,
            hrvRmssdMs = if (o.has("hrvRmssdMs")) o.getDouble("hrvRmssdMs") else null,
            hrvIsEstimated = o.optBoolean("hrvIsEstimated", false),
            spo2Pct = if (o.has("spo2Pct")) o.getDouble("spo2Pct") else null,
            respiratoryRate = if (o.has("respiratoryRate")) o.getDouble("respiratoryRate") else null,
            skinTempDeltaC = if (o.has("skinTempDeltaC")) o.getDouble("skinTempDeltaC") else null,
            steps = o.optInt("steps", 0),
            workoutMinutes = o.optInt("workoutMinutes", 0),
            workoutsCount = o.optInt("workoutsCount", 0),
            latestHrBpm = if (o.has("latestHrBpm")) o.getInt("latestHrBpm") else null,
            hourlyHrAvg = hourly
        )
    }
}
