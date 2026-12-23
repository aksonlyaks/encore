package dev.abhi.riff

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Recent searches shown on the empty Search page (kept on the phone only, newest first, max 20). */
object SearchHistory {
    data class Entry(val query: String, val label: String, val subtitle: String, val thumb: String?)

    private const val MAX = 20
    private lateinit var prefs: SharedPreferences
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("search_history", Context.MODE_PRIVATE)
        _entries.value = runCatching {
            val a = JSONArray(prefs.getString("entries", "[]"))
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let { o ->
                    Entry(o.optString("q"), o.optString("l"), o.optString("s"), o.optString("t").ifBlank { null })
                }
            }
        }.getOrDefault(emptyList())
    }

    /** Records what the user picked for [query]; the same query replaces its older entry. */
    fun add(query: String, label: String = query, subtitle: String = "Search", thumb: String? = null) {
        if (!::prefs.isInitialized || query.isBlank()) return
        val q = query.trim()
        val e = Entry(q, label, subtitle, thumb)
        save(listOf(e) + _entries.value.filterNot { it.query.equals(q, true) || (it.label == label && it.subtitle == subtitle) })
    }

    fun remove(e: Entry) = save(_entries.value - e)
    fun clear() = save(emptyList())

    private fun save(list: List<Entry>) {
        val trimmed = list.take(MAX)
        _entries.value = trimmed
        prefs.edit().putString("entries", JSONArray(trimmed.map {
            JSONObject().put("q", it.query).put("l", it.label).put("s", it.subtitle).put("t", it.thumb ?: "")
        }).toString()).apply()
    }
}
