package com.earguard.app.data

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class DailyStat(
    val dateKey: String,
    val label: String,
    val seconds: Int,
    val isToday: Boolean
)

data class StoredDeviceMeta(
    val key: String,
    val name: String,
    val typeLabel: String
)

class EarGuardPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    var reminderMinutes: Int
        get() = prefs.getInt(KEY_REMINDER_MINUTES, 45).coerceIn(15, 90)
        set(value) = prefs.edit().putInt(KEY_REMINDER_MINUTES, value.coerceIn(15, 90)).apply()

    var resetMinutes: Int
        get() = prefs.getInt(KEY_RESET_MINUTES, 5).coerceIn(1, 15)
        set(value) = prefs.edit().putInt(KEY_RESET_MINUTES, value.coerceIn(1, 15)).apply()

    var repeatMinutes: Int
        get() = prefs.getInt(KEY_REPEAT_MINUTES, 10).coerceIn(0, 30)
        set(value) = prefs.edit().putInt(KEY_REPEAT_MINUTES, value.coerceIn(0, 30)).apply()

    var onlyCountWhenPlaying: Boolean
        get() = prefs.getBoolean(KEY_ONLY_PLAYING, true)
        set(value) = prefs.edit().putBoolean(KEY_ONLY_PLAYING, value).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BOOT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BOOT, value).apply()

    var monitoringEnabled: Boolean
        get() = prefs.getBoolean(KEY_MONITORING_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MONITORING_ENABLED, value).apply()

    /**
     * Returns true if user forced IN_EAR, false if user forced IGNORE, null if automatic.
     */
    fun getDeviceOverride(deviceKey: String): Boolean? {
        val raw = prefs.getString("$PREFIX_OVERRIDE$deviceKey", null) ?: return null
        return when (raw) {
            "in_ear" -> true
            "ignore" -> false
            else -> null
        }
    }

    fun setDeviceOverride(deviceKey: String, isInEar: Boolean) {
        prefs.edit().putString("$PREFIX_OVERRIDE$deviceKey", if (isInEar) "in_ear" else "ignore").apply()
    }

    fun rememberSeenDevice(key: String, name: String, typeLabel: String) {
        val current = prefs.getStringSet(KEY_SEEN_DEVICES, emptySet())?.toMutableSet() ?: mutableSetOf()
        val sanitizedName = name.replace("|", " ").trim()
        val sanitizedType = typeLabel.replace("|", " ").trim()
        current.removeAll { it.startsWith("$key|") }
        current.add("$key|$sanitizedName|$sanitizedType")
        prefs.edit().putStringSet(KEY_SEEN_DEVICES, current).apply()
    }

    fun getSeenDevices(): List<StoredDeviceMeta> {
        val rawSet = prefs.getStringSet(KEY_SEEN_DEVICES, emptySet()) ?: return emptyList()
        return rawSet.mapNotNull { entry ->
            val parts = entry.split("|")
            if (parts.size >= 3) {
                StoredDeviceMeta(key = parts[0], name = parts[1], typeLabel = parts[2])
            } else {
                null
            }
        }
    }

    fun addListeningSeconds(deltaSeconds: Int) {
        if (deltaSeconds <= 0) return
        val today = todayKey()
        val prev = prefs.getInt("$PREFIX_DAILY_SEC$today", 0)
        prefs.edit().putInt("$PREFIX_DAILY_SEC$today", prev + deltaSeconds).apply()
    }

    fun getTodayListeningSeconds(): Int {
        return prefs.getInt("$PREFIX_DAILY_SEC${todayKey()}", 0)
    }

    fun incrementTodayReminders() {
        val today = todayKey()
        val prev = prefs.getInt("$PREFIX_DAILY_REM$today", 0)
        prefs.edit().putInt("$PREFIX_DAILY_REM$today", prev + 1).apply()
    }

    fun getTodayReminderCount(): Int {
        return prefs.getInt("$PREFIX_DAILY_REM${todayKey()}", 0)
    }

    fun getLast7DaysStats(): List<DailyStat> {
        val today = LocalDate.now()
        val formatter = DateTimeFormatter.ISO_LOCAL_DATE
        val shortFmt = DateTimeFormatter.ofPattern("MM/dd")
        return (6 downTo 0).map { offset ->
            val date = today.minusDays(offset.toLong())
            val key = date.format(formatter)
            val label = if (offset == 0) "今天" else date.format(shortFmt)
            DailyStat(
                dateKey = key,
                label = label,
                seconds = prefs.getInt("$PREFIX_DAILY_SEC$key", 0),
                isToday = offset == 0
            )
        }
    }

    private fun todayKey(): String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    companion object {
        private const val PREF_NAME = "earguard_prefs"
        private const val KEY_REMINDER_MINUTES = "reminder_minutes"
        private const val KEY_RESET_MINUTES = "reset_minutes"
        private const val KEY_REPEAT_MINUTES = "repeat_minutes"
        private const val KEY_ONLY_PLAYING = "only_count_when_playing"
        private const val KEY_AUTO_BOOT = "auto_start_on_boot"
        private const val KEY_MONITORING_ENABLED = "monitoring_enabled"
        private const val KEY_SEEN_DEVICES = "seen_devices"
        private const val PREFIX_OVERRIDE = "dev_override_"
        private const val PREFIX_DAILY_SEC = "daily_sec_"
        private const val PREFIX_DAILY_REM = "daily_rem_"
    }
}
