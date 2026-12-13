package com.kyeyune.jarvis

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MayMemoryStore(private val context: Context) {

    private val prefs = context.getSharedPreferences("may_memory_store", Context.MODE_PRIVATE)

    fun saveFact(fact: String) {
        val clean = fact.trim()
        if (clean.isBlank()) return
        val existing = prefs.getStringSet("facts", emptySet())?.toMutableSet() ?: mutableSetOf()
        existing.add(clean)
        prefs.edit().putStringSet("facts", existing).apply()
    }

    fun getAllFacts(): String {
        val facts = prefs.getStringSet("facts", emptySet()).orEmpty()
        if (facts.isEmpty()) return "No saved memories yet."
        return facts.joinToString("\n") { "- $it" }
    }

    fun getBatteryLevel(): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }

    fun getTodayCalendarSummary(): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "Calendar permission not granted."
        }
        val now = System.currentTimeMillis()
        val endOfDay = now + 24L * 60 * 60 * 1000
        val events = mutableListOf<String>()
        val projection = arrayOf(
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART
        )
        val selection = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
        val args = arrayOf(now.toString(), endOfDay.toString())

        context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            args,
            "${CalendarContract.Events.DTSTART} ASC"
        )?.use { cursor ->
            val titleIdx = cursor.getColumnIndex(CalendarContract.Events.TITLE)
            val startIdx = cursor.getColumnIndex(CalendarContract.Events.DTSTART)
            val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            while (cursor.moveToNext() && events.size < 5) {
                val title = cursor.getString(titleIdx) ?: "Event"
                val time = fmt.format(Date(cursor.getLong(startIdx)))
                events.add("$title at $time")
            }
        }
        return if (events.isEmpty()) "No upcoming calendar events today." else events.joinToString(", ")
    }

    fun buildMorningBrief(recentUpdates: String = ""): String {
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        val date = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())
        val battery = getBatteryLevel()
        val calendar = getTodayCalendarSummary()
        val updatesNote = if (recentUpdates.isBlank() || recentUpdates.startsWith("No recent")) {
            "No unread app notifications."
        } else {
            "You have recent background updates."
        }
        return "Good day. It is $time on $date. Battery is at $battery percent. Calendar: $calendar. $updatesNote"
    }
}
