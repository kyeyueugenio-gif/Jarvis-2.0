package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MayMemoryStore(private val context: Context) {

    private val prefs = context.getSharedPreferences("may_memory_prefs", Context.MODE_PRIVATE)

    fun saveFact(fact: String) {
        val clean = fact.trim()
        if (clean.isBlank()) return
        val arr = JSONArray(prefs.getString("facts_json", "[]"))
        arr.put(clean)
        // Keep last 40 facts
        val trimmed = JSONArray()
        val start = (arr.length() - 40).coerceAtLeast(0)
        for (i in start until arr.length()) {
            trimmed.put(arr.getString(i))
        }
        prefs.edit().putString("facts_json", trimmed.toString()).apply()
    }

    fun getAllFacts(): String {
        val arr = JSONArray(prefs.getString("facts_json", "[]"))
        if (arr.length() == 0) return "None saved yet."
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            list.add("- ${arr.getString(i)}")
        }
        return list.joinToString("\n")
    }

    fun getBatteryPercent(): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }

    fun getTodayCalendarEvents(): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "Calendar permission not granted."
        }
        val startOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
        }.timeInMillis
        val endOfDay = startOfDay + 24L * 60 * 60 * 1000

        val events = mutableListOf<String>()
        val projection = arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART)
        val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
        val args = arrayOf(startOfDay.toString(), endOfDay.toString())

        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            args,
            "${CalendarContract.Events.DTSTART} ASC"
        )?.use { cursor ->
            val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            while (cursor.moveToNext() && events.size < 5) {
                val title = cursor.getString(0) ?: "Untitled"
                val time = fmt.format(Date(cursor.getLong(1)))
                events.add("$time: $title")
            }
        }
        return if (events.isEmpty()) "No calendar events scheduled today." else events.joinToString("; ")
    }

    fun buildMorningBrief(): String {
        val now = SimpleDateFormat("EEEE, MMM d, h:mm a", Locale.getDefault()).format(Date())
        val battery = getBatteryPercent()
        val cal = getTodayCalendarEvents()
        val whatsapp = JarvisNotificationService.getLatestSummary()
        val waSummary = if (whatsapp.startsWith("No unread")) "no new WhatsApp messages" else "unread WhatsApp messages waiting"
        val batText = if (battery >= 0) "Battery is at $battery percent." else ""
        return "Good morning. It is $now. $batText Today's schedule: $cal. You have $waSummary."
    }
}
