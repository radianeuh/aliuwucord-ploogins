package com.aliuwucord.callstats

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object CallStatsCache {
    data class Cached(val cursor: String, val calls: List<CallRecord>)

    fun load(context: Context, channelId: Long): Cached? {
        val target = file(context, channelId)
        if (!target.exists()) return null

        return try {
            val root = JSONObject(target.readText())
            val cursor = root.optString("cursor", "0").ifBlank { "0" }
            val array = root.optJSONArray("calls") ?: JSONArray()
            val calls = ArrayList<CallRecord>(array.length())
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isEmpty()) continue
                val end = if (item.isNull("e")) null else item.optLong("e", 0L)
                calls.add(
                    CallRecord(
                        id = id,
                        start = item.optLong("s", 0L),
                        end = end,
                        people = item.optInt("p", 0),
                    ),
                )
            }
            Cached(cursor, calls)
        } catch (throwable: Throwable) {
            null
        }
    }

    fun save(context: Context, channelId: Long, cursor: String, calls: Collection<CallRecord>) {
        try {
            val array = JSONArray()
            for (call in calls) {
                array.put(
                    JSONObject().apply {
                        put("id", call.id)
                        put("s", call.start)
                        put("e", call.end ?: JSONObject.NULL)
                        put("p", call.people)
                    },
                )
            }
            val root = JSONObject().apply {
                put("cursor", cursor)
                put("calls", array)
                put("updated", System.currentTimeMillis())
            }
            val target = file(context, channelId)
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(root.toString())
            if (!temp.renameTo(target)) {
                target.writeText(root.toString())
                temp.delete()
            }
        } catch (throwable: Throwable) {
        }
    }

    fun clear(context: Context, channelId: Long) {
        try {
            file(context, channelId).delete()
        } catch (throwable: Throwable) {
        }
    }

    private fun file(context: Context, channelId: Long): File {
        val directory = File(context.filesDir, "callstats")
        if (!directory.exists()) directory.mkdirs()
        return File(directory, "$channelId.json")
    }
}
