package com.yingsheng.hayloufun.hr.watch

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local zero-cloud persistence for Haylou Watch 4S settings, battery drain log,
 * alarms, contacts, SOS, QR E-cards, notification app rules, weather config, and
 * synced watch workouts.
 */
class Watch4sStore(context: Context) {

    companion object {
        private const val PREFS = "velopulse_watch4s_store"

        val DEFAULT_NOTIFY_PACKAGES = linkedMapOf(
            "com.whatsapp" to ("WhatsApp" to Watch4sProtocol.MSG_TYPE_WHATSAPP),
            "com.whatsapp.w4b" to ("WhatsApp Business" to Watch4sProtocol.MSG_TYPE_WHATSAPP),
            "com.facebook.orca" to ("Messenger" to Watch4sProtocol.MSG_TYPE_MESSENGER),
            "org.telegram.messenger" to ("Telegram" to Watch4sProtocol.MSG_TYPE_TELEGRAM),
            "com.instagram.android" to ("Instagram" to Watch4sProtocol.MSG_TYPE_INSTAGRAM),
            "com.discord" to ("Discord" to Watch4sProtocol.MSG_TYPE_OTHER),
            "com.viber.voip" to ("Viber" to Watch4sProtocol.MSG_TYPE_VIBER),
            "com.google.android.apps.messaging" to ("Messages (SMS)" to Watch4sProtocol.MSG_TYPE_SMS),
            "com.samsung.android.messaging" to ("Samsung Messages" to Watch4sProtocol.MSG_TYPE_SMS),
            "com.google.android.gm" to ("Gmail" to Watch4sProtocol.MSG_TYPE_GMAIL),
            "com.facebook.katana" to ("Facebook" to Watch4sProtocol.MSG_TYPE_FACEBOOK),
            "com.twitter.android" to ("X / Twitter" to Watch4sProtocol.MSG_TYPE_TWITTER),
            "com.google.android.calendar" to ("Calendar" to Watch4sProtocol.MSG_TYPE_OTHER)
        )

        val VOIP_CALL_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.facebook.orca",
            "org.telegram.messenger",
            "com.instagram.android",
            "com.discord",
            "com.viber.voip"
        )
    }

    data class BatteryPoint(val epochMs: Long, val pct: Int)
    data class WatchAlarm(val id: Int, val hour: Int, val minute: Int, val repeatMask: Int, val enabled: Boolean, val label: String)
    data class WatchContact(val id: Int, val name: String, val phone: String)
    data class WatchQrCard(val id: Int, val title: String, val payload: String)
    data class StoredWorkout(
        val id: String,
        val sportType: Int,
        val startEpochMs: Long,
        val endEpochMs: Long,
        val durationSec: Int,
        val steps: Int,
        val distanceMeters: Int,
        val caloriesKcal: Int,
        val avgHr: Int,
        val maxHr: Int,
        val aeroTe: Double,
        val epocLoad: Int
    )

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ── Paired Watch Identity & Connection State ──
    var watchMac: String
        get() = prefs.getString("watch_mac", "") ?: ""
        set(v) = prefs.edit().putString("watch_mac", v).apply()

    var watchName: String
        get() = prefs.getString("watch_name", "HAYLOU Watch 4S") ?: "HAYLOU Watch 4S"
        set(v) = prefs.edit().putString("watch_name", v).apply()

    var firmwareRev: String
        get() = prefs.getString("watch_fw", "") ?: ""
        set(v) = prefs.edit().putString("watch_fw", v).apply()

    var lastBatteryPct: Int
        get() = prefs.getInt("watch_batt", -1)
        set(v) = prefs.edit().putInt("watch_batt", v).apply()

    var lastSyncEpochMs: Long
        get() = prefs.getLong("watch_last_sync", 0L)
        set(v) = prefs.edit().putLong("watch_last_sync", v).apply()

    /** Last face the watch confirmed showing after VeloPulse sent it; empty when there is none. */
    var activeDialTitle: String
        get() = prefs.getString("active_dial_title", "") ?: ""
        set(v) = prefs.edit().putString("active_dial_title", v).apply()

    var autoReconnect: Boolean
        get() = prefs.getBoolean("watch_bg_link_v2", false)
        set(v) = prefs.edit().putBoolean("watch_bg_link_v2", v).apply()

    // ── Display, Gestures & Hidden Watch 4S Hardware Settings ──
    var brightness: Int
        get() = prefs.getInt("brightness", 3)
        set(v) = prefs.edit().putInt("brightness", v.coerceIn(1, 5)).apply()

    var screenTimeoutSec: Int
        get() = prefs.getInt("screen_timeout", 10)
        set(v) = prefs.edit().putInt("screen_timeout", v.coerceIn(5, 30)).apply()

    var vibrationLevel: Int
        get() = prefs.getInt("vibration", 2)
        set(v) = prefs.edit().putInt("vibration", v.coerceIn(0, 3)).apply()

    var rightWrist: Boolean
        get() = prefs.getBoolean("right_wrist", false)
        set(v) = prefs.edit().putBoolean("right_wrist", v).apply()

    var raiseToWake: Boolean
        get() = prefs.getBoolean("raise_to_wake", true)
        set(v) = prefs.edit().putBoolean("raise_to_wake", v).apply()

    var nightWakeOffEnabled: Boolean
        get() = prefs.getBoolean("night_wake_off", true)
        set(v) = prefs.edit().putBoolean("night_wake_off", v).apply()

    // Night window where wrist-wake is OFF (Watch 4S receives the ACTIVE window: wakeEnd..wakeStart!)
    var nightOffStartH: Int
        get() = prefs.getInt("night_off_sh", 23)
        set(v) = prefs.edit().putInt("night_off_sh", v.coerceIn(0, 23)).apply()

    var nightOffStartM: Int
        get() = prefs.getInt("night_off_sm", 0)
        set(v) = prefs.edit().putInt("night_off_sm", v.coerceIn(0, 59)).apply()

    var nightOffEndH: Int
        get() = prefs.getInt("night_off_eh", 7)
        set(v) = prefs.edit().putInt("night_off_eh", v.coerceIn(0, 23)).apply()

    var nightOffEndM: Int
        get() = prefs.getInt("night_off_em", 0)
        set(v) = prefs.edit().putInt("night_off_em", v.coerceIn(0, 59)).apply()

    var dndEnabled: Boolean
        get() = prefs.getBoolean("dnd_enabled", false)
        set(v) = prefs.edit().putBoolean("dnd_enabled", v).apply()

    var dndStartH: Int
        get() = prefs.getInt("dnd_sh", 23)
        set(v) = prefs.edit().putInt("dnd_sh", v.coerceIn(0, 23)).apply()

    var dndEndH: Int
        get() = prefs.getInt("dnd_eh", 7)
        set(v) = prefs.edit().putInt("dnd_eh", v.coerceIn(0, 23)).apply()

    var is24Hour: Boolean
        get() = prefs.getBoolean("is_24h", true)
        set(v) = prefs.edit().putBoolean("is_24h", v).apply()

    var imperialUnits: Boolean
        get() = prefs.getBoolean("imperial", false)
        set(v) = prefs.edit().putBoolean("imperial", v).apply()

    // ── Health & Alerts Settings ──
    var timingHrIntervalMin: Int
        get() = prefs.getInt("timing_hr_min", 5)
        set(v) = prefs.edit().putInt("timing_hr_min", v).apply()

    var autoStressEnabled: Boolean
        get() = prefs.getBoolean("auto_stress", true)
        set(v) = prefs.edit().putBoolean("auto_stress", v).apply()

    var hrAlertEnabled: Boolean
        get() = prefs.getBoolean("hr_alert_on", true)
        set(v) = prefs.edit().putBoolean("hr_alert_on", v).apply()

    var hrAlertHighBpm: Int
        get() = prefs.getInt("hr_alert_hi", 175)
        set(v) = prefs.edit().putInt("hr_alert_hi", v.coerceIn(110, 210)).apply()

    var hrAlertLowBpm: Int
        get() = prefs.getInt("hr_alert_lo", 45)
        set(v) = prefs.edit().putInt("hr_alert_lo", v.coerceIn(35, 75)).apply()

    var sedentaryEnabled: Boolean
        get() = prefs.getBoolean("sedentary_on", false)
        set(v) = prefs.edit().putBoolean("sedentary_on", v).apply()

    var drinkWaterEnabled: Boolean
        get() = prefs.getBoolean("water_on", false)
        set(v) = prefs.edit().putBoolean("water_on", v).apply()

    var goalSteps: Int
        get() = prefs.getInt("goal_steps", 10000)
        set(v) = prefs.edit().putInt("goal_steps", v.coerceIn(1000, 50000)).apply()

    // ── Notifications & VoIP Calls (off by default so Haylou Fun can coexist without duplicate alerts) ──
    var notificationsMasterEnabled: Boolean
        get() = prefs.getBoolean("notif_master", false)
        set(v) = prefs.edit().putBoolean("notif_master", v).apply()

    var suppressWhenScreenOn: Boolean
        get() = prefs.getBoolean("notif_screen_guard", true)
        set(v) = prefs.edit().putBoolean("notif_screen_guard", v).apply()

    var voipCallsEnabled: Boolean
        get() = prefs.getBoolean("voip_calls_on", false)
        set(v) = prefs.edit().putBoolean("voip_calls_on", v).apply()

    fun isAppNotificationEnabled(pkg: String): Boolean {
        val defaultOn = pkg in setOf(
            "com.whatsapp", "com.whatsapp.w4b", "com.facebook.orca",
            "org.telegram.messenger", "com.instagram.android",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.google.android.gm"
        )
        return prefs.getBoolean("notif_pkg_$pkg", defaultOn)
    }

    fun setAppNotificationEnabled(pkg: String, enabled: Boolean) {
        prefs.edit().putBoolean("notif_pkg_$pkg", enabled).apply()
    }

    // ── Auto Weather Sync (off by default when coexisting with Haylou Fun) ──
    var weatherAutoSync: Boolean
        get() = prefs.getBoolean("weather_auto", false)
        set(v) = prefs.edit().putBoolean("weather_auto", v).apply()

    var weatherCity: String
        get() = prefs.getString("weather_city", "Dhaka") ?: "Dhaka"
        set(v) = prefs.edit().putString("weather_city", v).apply()

    var weatherLat: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong("weather_lat", java.lang.Double.doubleToRawLongBits(23.8103)))
        set(v) = prefs.edit().putLong("weather_lat", java.lang.Double.doubleToRawLongBits(v)).apply()

    var weatherLon: Double
        get() = java.lang.Double.longBitsToDouble(prefs.getLong("weather_lon", java.lang.Double.doubleToRawLongBits(90.4125)))
        set(v) = prefs.edit().putLong("weather_lon", java.lang.Double.doubleToRawLongBits(v)).apply()

    var lastWeatherSummary: String
        get() = prefs.getString("weather_last_summary", "Not synced yet") ?: "Not synced yet"
        set(v) = prefs.edit().putString("weather_last_summary", v).apply()

    // ── SOS Contact ──
    var sosEnabled: Boolean
        get() = prefs.getBoolean("sos_enabled", false)
        set(v) = prefs.edit().putBoolean("sos_enabled", v).apply()

    var sosName: String
        get() = prefs.getString("sos_name", "") ?: ""
        set(v) = prefs.edit().putString("sos_name", v).apply()

    var sosPhone: String
        get() = prefs.getString("sos_phone", "") ?: ""
        set(v) = prefs.edit().putString("sos_phone", v).apply()

    // ── Battery Drain History (7-day rolling curve) ──
    fun recordBatterySample(pct: Int, nowMs: Long = System.currentTimeMillis()) {
        if (pct !in 0..100) return
        lastBatteryPct = pct
        val list = getBatteryHistory().toMutableList()
        val last = list.lastOrNull()
        if (last != null && last.pct == pct && (nowMs - last.epochMs) < 30 * 60_000L) return
        list.add(BatteryPoint(nowMs, pct))
        val cutoff = nowMs - 14L * 86_400_000L
        val trimmed = list.filter { it.epochMs >= cutoff }.takeLast(300)
        val arr = JSONArray()
        for (p in trimmed) {
            arr.put(JSONObject().put("t", p.epochMs).put("p", p.pct))
        }
        prefs.edit().putString("batt_history", arr.toString()).apply()
    }

    fun getBatteryHistory(): List<BatteryPoint> {
        val raw = prefs.getString("batt_history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                BatteryPoint(o.getLong("t"), o.getInt("p"))
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Compute Watch 4S hourly drain rate (%/hr) & estimated days remaining from recent discharge segment. */
    fun estimateBatteryStats(): Pair<Double?, Double?> {
        val hist = getBatteryHistory()
        if (hist.size < 2) return null to null
        // Find most recent discharge segment (ignoring charging jumps)
        var startIdx = hist.size - 1
        while (startIdx > 0 && hist[startIdx - 1].pct >= hist[startIdx].pct) {
            startIdx--
        }
        val first = hist[startIdx]
        val last = hist.last()
        val dtHours = (last.epochMs - first.epochMs) / 3_600_000.0
        val drop = (first.pct - last.pct).toDouble()
        if (dtHours < 0.5 || drop <= 0.0) return null to null
        val pctPerHr = drop / dtHours
        val daysLeft = if (pctPerHr > 0.05) (last.pct / pctPerHr) / 24.0 else null
        return pctPerHr to daysLeft
    }

    // ── Alarms ──
    fun getAlarms(): List<WatchAlarm> {
        val raw = prefs.getString("alarms_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                WatchAlarm(o.getInt("id"), o.getInt("h"), o.getInt("m"), o.getInt("r"), o.getBoolean("on"), o.optString("l", "Alarm"))
            }
        } catch (_: Throwable) { emptyList() }
    }

    fun saveAlarms(alarms: List<WatchAlarm>) {
        val arr = JSONArray()
        for (a in alarms) {
            arr.put(JSONObject().put("id", a.id).put("h", a.hour).put("m", a.minute).put("r", a.repeatMask).put("on", a.enabled).put("l", a.label))
        }
        prefs.edit().putString("alarms_json", arr.toString()).apply()
    }

    // ── Favorite Contacts ──
    fun getContacts(): List<WatchContact> {
        val raw = prefs.getString("contacts_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                WatchContact(o.getInt("id"), o.getString("n"), o.getString("p"))
            }
        } catch (_: Throwable) { emptyList() }
    }

    fun saveContacts(contacts: List<WatchContact>) {
        val arr = JSONArray()
        for (c in contacts) {
            arr.put(JSONObject().put("id", c.id).put("n", c.name).put("p", c.phone))
        }
        prefs.edit().putString("contacts_json", arr.toString()).apply()
    }

    // ── QR E-Cards ──
    fun getQrCards(): List<WatchQrCard> {
        val raw = prefs.getString("qrcards_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                WatchQrCard(o.getInt("id"), o.getString("t"), o.getString("p"))
            }
        } catch (_: Throwable) { emptyList() }
    }

    fun saveQrCards(cards: List<WatchQrCard>) {
        val arr = JSONArray()
        for (c in cards) {
            arr.put(JSONObject().put("id", c.id).put("t", c.title).put("p", c.payload))
        }
        prefs.edit().putString("qrcards_json", arr.toString()).apply()
    }

    // ── Synced Watch 4S Workouts ──
    fun getWorkouts(): List<StoredWorkout> {
        val raw = prefs.getString("workouts_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                StoredWorkout(
                    id = o.getString("id"),
                    sportType = o.getInt("type"),
                    startEpochMs = o.getLong("s"),
                    endEpochMs = o.getLong("e"),
                    durationSec = o.getInt("d"),
                    steps = o.getInt("st"),
                    distanceMeters = o.getInt("dist"),
                    caloriesKcal = o.getInt("cal"),
                    avgHr = o.optInt("ahr", 0),
                    maxHr = o.optInt("mhr", 0),
                    aeroTe = o.optDouble("te", 0.0),
                    epocLoad = o.optInt("epoc", 0)
                )
            }.sortedByDescending { it.startEpochMs }
        } catch (_: Throwable) { emptyList() }
    }

    fun upsertWorkouts(incoming: List<StoredWorkout>) {
        if (incoming.isEmpty()) return
        val map = LinkedHashMap<String, StoredWorkout>()
        for (w in getWorkouts()) map[w.id] = w
        for (w in incoming) map[w.id] = w
        val kept = map.values.sortedByDescending { it.startEpochMs }.take(80)
        val arr = JSONArray()
        for (w in kept) {
            arr.put(
                JSONObject()
                    .put("id", w.id).put("type", w.sportType)
                    .put("s", w.startEpochMs).put("e", w.endEpochMs).put("d", w.durationSec)
                    .put("st", w.steps).put("dist", w.distanceMeters).put("cal", w.caloriesKcal)
                    .put("ahr", w.avgHr).put("mhr", w.maxHr)
                    .put("te", w.aeroTe).put("epoc", w.epocLoad)
            )
        }
        prefs.edit().putString("workouts_json", arr.toString()).apply()
    }

    /** Export entire local Watch 4S settings & workout store as portable JSON backup. */
    fun exportBackupJson(): String {
        val root = JSONObject()
        for ((k, v) in prefs.all) {
            root.put(k, v)
        }
        return root.toString(2)
    }

    fun importBackupJson(jsonStr: String): Boolean {
        return try {
            val root = JSONObject(jsonStr)
            val ed = prefs.edit()
            val it = root.keys()
            while (it.hasNext()) {
                val k = it.next()
                when (val v = root.get(k)) {
                    is Boolean -> ed.putBoolean(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Double -> ed.putFloat(k, v.toFloat())
                    is String -> ed.putString(k, v)
                }
            }
            ed.apply()
            true
        } catch (_: Throwable) {
            false
        }
    }
}
