package com.sree.habit

import android.content.Context
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

class Store(private val c: Context) {
    val p = c.getSharedPreferences("data", Context.MODE_PRIVATE)
    private val log = File(c.filesDir, "log.txt")

    fun add(type: String, name: String, n: Int = 1) {
        val k = "${LocalDate.now()}|$type|$name"
        p.edit().putInt(k, p.getInt(k, 0) + n).apply()
    }

    fun today(type: String, name: String) = p.getInt("${LocalDate.now()}|$type|$name", 0)

    fun event(text: String) =
        log.appendText("${LocalDate.now()} ${LocalTime.now().withNano(0)} $text\n")

    fun label(pkg: String) = try {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    fun report(): String {
        val out = StringBuilder(
            "You are my habit coach. From this phone log, tell me what I did well, " +
            "what I did badly, and 3 changes for next week. Be honest and specific.\n")
        val since = LocalDate.now().minusDays(6).toString()
        val rows = p.all.filterKeys { it.contains('|') && it.substringBefore('|') >= since }
            .map { it.key.split('|') to it.value as Int }
        rows.groupBy { it.first[0] }.toSortedMap().forEach { (day, list) ->
            out.append("\n== $day ==\n")
            list.sortedByDescending { it.second }.forEach { (k, v) ->
                val name = if (k[2].contains('.')) label(k[2]) else k[2]
                out.append(when (k[1]) {
                    "time" -> "$name: ${v / 60} min ${v % 60} s\n"
                    "open" -> "$name: opened $v times\n"
                    "swipe" -> "$name: about $v videos watched\n"
                    else -> "$name: blocked $v times\n"
                })
            }
        }
        out.append("\n== Sites and events (last 1000) ==\n")
        if (log.exists()) log.readLines().takeLast(1000).forEach { out.appendLine(it) }
        return out.toString()
    }

    fun clear() {
        log.delete()
        val e = p.edit()
        p.all.keys.filter { it.contains('|') }.forEach { e.remove(it) }
        e.apply()
    }
}
