package com.kyeyune.jarvis

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MayMemoryStore(context: Context) {

    private val prefs = context.getSharedPreferences("may_memory_store", Context.MODE_PRIVATE)

    fun saveFact(fact: String) {
        val clean = fact.trim()
        if (clean.isBlank()) return

        val existing = getFactList().toMutableList()
        if (existing.none { it.equals(clean, ignoreCase = true) }) {
            val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date())
            existing.add(0, "[$stamp] $clean")
        }

        val arr = JSONArray()
        existing.take(50).forEach { arr.put(it) }
        prefs.edit().putString("facts_json", arr.toString()).apply()
    }

    fun getFactList(): List<String> {
        val raw = prefs.getString("facts_json", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> arr.getString(i) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getAllFacts(): String {
        return getFactList().joinToString("\n")
    }
}
