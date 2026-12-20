package com.asish.scribdsaver

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class HistoryItem(
    val id: String,
    val name: String,
    val site: String,
    val pages: Int,
    val locked: Int,
    val dateMs: Long,
    val sizeBytes: Long,
    val uri: String
)

/**
 * The library "micro database": every download as a JSON file in the app's
 * private storage. Simple on purpose; upgradeable to Room when AI search lands.
 */
class HistoryStore(private val context: Context) {

    private val file: File get() = File(context.filesDir, "history.json")

    fun load(): MutableList<HistoryItem> {
        val items = mutableListOf<HistoryItem>()
        if (!file.exists()) return items
        return try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                items.add(
                    HistoryItem(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        site = o.optString("site"),
                        pages = o.optInt("pages"),
                        locked = o.optInt("locked"),
                        dateMs = o.optLong("date"),
                        sizeBytes = o.optLong("size"),
                        uri = o.optString("uri")
                    )
                )
            }
            items
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun add(item: HistoryItem) {
        val items = load()
        items.removeAll { it.uri == item.uri }
        items.add(0, item)
        save(items)
    }

    fun remove(id: String) = save(load().filter { it.id != id })

    fun find(id: String): HistoryItem? = load().firstOrNull { it.id == id }

    fun update(item: HistoryItem) = save(load().map { if (it.id == item.id) item else it })

    private fun save(items: List<HistoryItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("name", item.name)
                    .put("site", item.site)
                    .put("pages", item.pages)
                    .put("locked", item.locked)
                    .put("date", item.dateMs)
                    .put("size", item.sizeBytes)
                    .put("uri", item.uri)
            )
        }
        file.writeText(arr.toString())
    }
}
