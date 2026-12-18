package com.aliuwucord.callstats

import com.aliucord.Http
import com.aliucord.utils.IOUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class NotDmException : Exception("Not a DM")

object CallStatsApi {
    data class ChannelInfo(val name: String, val isGroup: Boolean)

    private data class ApiResponse(
        val status: Int,
        val body: String,
        val remaining: Int?,
        val resetAfter: Double?,
    ) {
        val ok: Boolean get() = status in 200..299
    }

    fun fetchChannel(channelId: Long): ChannelInfo {
        val response = requestWithRetry("/channels/$channelId", 4)
        if (!response.ok) throw IOException("Discord returned ${response.status}")

        val root = JSONObject(response.body)
        val type = root.optInt("type", -1)
        if (type != 1 && type != 3) throw NotDmException()

        val recipients = root.optJSONArray("recipients") ?: JSONArray()
        val name = if (type == 3) {
            val title = root.optString("name")
            val fallback = (0 until recipients.length())
                .mapNotNull { index -> recipients.optJSONObject(index)?.let(::displayName) }
                .joinToString(", ")
            val base = if (title.isNotBlank()) title else fallback
            "$base · ${recipients.length() + 1} members"
        } else {
            val recipient = recipients.optJSONObject(0)
            if (recipient != null) "with ${displayName(recipient)}" else ""
        }

        return ChannelInfo(name, type == 3)
    }

    fun fetchMessages(channelId: Long, after: String): JSONArray {
        val response = requestWithRetry("/channels/$channelId/messages?limit=100&after=$after", 6)
        if (!response.ok) throw IOException("Discord returned ${response.status}")
        return JSONArray(response.body)
    }

    fun fetchMessage(channelId: Long, messageId: String): JSONObject? {
        val response = requestWithRetry("/channels/$channelId/messages/$messageId", 4)
        if (response.status == 404) return null
        if (!response.ok) throw IOException("Discord returned ${response.status}")
        return JSONObject(response.body)
    }

    fun countNew(channelId: Long, after: String): Long? {
        return try {
            val response = requestWithRetry(
                "/channels/$channelId/messages/search?min_id=$after&sort_by=timestamp&sort_order=desc&offset=0",
                3,
            )
            if (!response.ok) {
                null
            } else {
                JSONObject(response.body).optLong("total_results", -1L).takeIf { it >= 0L }
            }
        } catch (throwable: Throwable) {
            null
        }
    }

    private fun displayName(user: JSONObject): String {
        val friendNickname = user.optString("friend_nickname")
        if (friendNickname.isNotBlank() && friendNickname != "null") return friendNickname
        val globalName = user.optString("global_name")
        if (globalName.isNotBlank() && globalName != "null") return globalName
        return user.optString("username")
    }

    private fun requestWithRetry(route: String, attempts: Int): ApiResponse {
        var last = ApiResponse(0, "", null, null)
        repeat(attempts) {
            val response = request(route)
            last = response
            if (response.status == 429 || response.status == 202) {
                sleep(retryDelay(response))
                return@repeat
            }
            if (response.ok && response.remaining == 0) {
                sleep(((response.resetAfter ?: 1.0) * 1000.0).toLong() + 50L)
            }
            return response
        }
        return last
    }

    private fun request(route: String): ApiResponse {
        val request = Http.Request.newDiscordRequest(route)
        request.setRequestTimeout(30_000)
        try {
            val response = request.execute()
            val body = if (response.ok()) {
                response.text()
            } else {
                val stream = request.conn.errorStream
                if (stream != null) IOUtils.readAsText(stream) else ""
            }
            return ApiResponse(
                status = response.statusCode,
                body = body,
                remaining = request.conn.getHeaderField("X-RateLimit-Remaining")?.toIntOrNull(),
                resetAfter = request.conn.getHeaderField("X-RateLimit-Reset-After")?.toDoubleOrNull(),
            )
        } finally {
            request.close()
        }
    }

    private fun retryDelay(response: ApiResponse): Long {
        val fromBody = try {
            val root = JSONObject(response.body)
            if (root.has("retry_after")) root.optDouble("retry_after", 0.0) else 0.0
        } catch (throwable: Throwable) {
            0.0
        }
        val seconds = if (fromBody > 0.0) fromBody else (response.resetAfter ?: 2.0)
        return (seconds * 1000.0).toLong() + 250L
    }

    private fun sleep(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
