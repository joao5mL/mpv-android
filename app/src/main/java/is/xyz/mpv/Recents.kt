package `is`.xyz.mpv

import android.content.Context
import android.preference.PreferenceManager

/** Real recently-played items only; empty until the user plays something. */
object Recents {
    data class Entry(val path: String, val title: String, val time: Long)
    private const val KEY = "recents_v1"

    fun save(ctx: Context, path: String, title: String) {
        val list = load(ctx).filter { it.path != path }.toMutableList()
        list.add(0, Entry(path, title, System.currentTimeMillis()))
        val raw = list.take(10).joinToString("\n") {
            listOf(it.path, it.title.replace("\t", " ").replace("\n", " "), it.time.toString())
                .joinToString("\t")
        }
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString(KEY, raw).apply()
    }

    fun remove(ctx: Context, path: String) {
        val list = load(ctx).filter { it.path != path }
        val raw = list.joinToString("\n") {
            listOf(it.path, it.title.replace("\t", " ").replace("\n", " "), it.time.toString())
                .joinToString("\t")
        }
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString(KEY, raw).apply()
    }

    fun load(ctx: Context): List<Entry> {
        val raw = PreferenceManager.getDefaultSharedPreferences(ctx).getString(KEY, "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val p = line.split("\t")
            if (p.size < 3) null else Entry(p[0], p[1], p[2].toLongOrNull() ?: 0)
        }
    }
}
