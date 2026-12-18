package com.aliuwucord.callstats

import android.content.Context
import com.aliucord.Utils
import com.aliucord.annotations.AliucordPlugin
import com.aliucord.api.CommandsAPI
import com.aliucord.entities.Plugin
import com.discord.api.commands.ApplicationCommandType
import java.util.Collections

@AliucordPlugin(requiresRestart = false)
@Suppress("unused")
class CallStats : Plugin() {
    private val activeScans = Collections.synchronizedSet(mutableSetOf<Long>())

    override fun start(context: Context) {
        commands.registerCommand(
            "callstats",
            "show call statistics for this DM/GROUP",
            listOf(
                Utils.createCommandOption(
                    ApplicationCommandType.BOOLEAN,
                    "rescan",
                    "ignore the cache",
                ),
            ),
        ) { ctx ->
            val channelId = ctx.channelId
            val rescan = ctx.getBoolOrDefault("rescan", false)

            if (activeScans.contains(channelId)) {
                return@registerCommand CommandsAPI.CommandResult(
                    "a scan is already running, please wait",
                    null,
                    false,
                )
            }

            try {
                val info = CallStatsApi.fetchChannel(channelId)
                Utils.mainThread.post {
                    val sheet = CallStatsSheet(Utils.appActivity, info.name)
                    sheet.onRescan = { startScan(channelId, info, true, sheet) }
                    try {
                        sheet.show(Utils.appActivity.supportFragmentManager, "CallStatsSheet")
                    } catch (throwable: Throwable) {
                        logger.error(throwable)
                        Utils.showToast("could not open call stats: ${throwable.message}")
                        return@post
                    }
                    startScan(channelId, info, rescan, sheet)
                }
                CommandsAPI.CommandResult()
            } catch (exception: NotDmException) {
                CommandsAPI.CommandResult(
                    "only works in DMs and group DMs",
                    null,
                    false,
                )
            } catch (throwable: Throwable) {
                logger.error(throwable)
                CommandsAPI.CommandResult(
                    "failed: ${throwable.message ?: throwable}",
                    null,
                    false,
                )
            }
        }
    }

    override fun stop(context: Context) {
        commands.unregisterAll()
    }

    private fun startScan(
        channelId: Long,
        info: CallStatsApi.ChannelInfo,
        force: Boolean,
        sheet: CallStatsSheet,
    ) {
        if (!activeScans.add(channelId)) {
            Utils.showToast(
                "a scan is already running, please wait",
            )
            return
        }

        val controller = ScanController()
        sheet.attach(controller)
        val appContext = Utils.appContext

        Utils.threadPool.execute {
            try {
                if (force) CallStatsCache.clear(appContext, channelId)
                val cache = if (force) null else CallStatsCache.load(appContext, channelId)
                val calls = LinkedHashMap<String, CallRecord>()
                var cursor = "0"
                var fromCache = 0

                if (cache != null) {
                    for (call in cache.calls) calls[call.id] = call
                    fromCache = calls.size
                    cursor = cache.cursor

                    val cutoff = System.currentTimeMillis() - 7L * DAY
                    val open = cache.calls.filter { it.end == null && it.start > cutoff }
                    if (open.isNotEmpty()) {
                        sheet.showProgress("looking at open calls…", null)
                        for (item in open) {
                            if (controller.cancelled) return@execute
                            try {
                                val message = CallStatsApi.fetchMessage(channelId, item.id) ?: continue
                                if (message.optInt("type", 0) == 3 && message.has("call") && !message.isNull("call")) {
                                    val call = message.getJSONObject("call")
                                    val start =
                                        CallStatsFormat.parseTimestamp(message.optString("timestamp")) ?: item.start
                                    val ended =
                                        if (call.isNull("ended_timestamp")) null else call.optString("ended_timestamp")
                                    val end = CallStatsFormat.parseTimestamp(ended)
                                    val people = call.optJSONArray("participants")?.length() ?: item.people
                                    calls[item.id] = CallRecord(item.id, start, end, people)
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }

                sheet.showProgress(
                    if (fromCache > 0) {
                        "Loaded $fromCache calls from cache, checking for new messages…"
                    } else {
                        "Scanning…"
                    },
                    0,
                )

                val total = CallStatsApi.countNew(channelId, cursor)

                var fetched = 0L
                var pages = 0
                val shouldScan = total == null || total > 0L

                if (shouldScan) {
                    if (total != null && total > 0L) {
                        sheet.showProgress("Scanning...", 0)
                    }
                    while (!controller.cancelled) {
                        val batch = CallStatsApi.fetchMessages(channelId, cursor)
                        if (batch.length() == 0) break

                        var newest = cursor.toLongOrNull() ?: 0L
                        for (index in 0 until batch.length()) {
                            val message = batch.getJSONObject(index)
                            val id = message.optString("id")
                            id.toLongOrNull()?.let { if (it > newest) newest = it }

                            if (message.optInt("type", 0) == 3 && message.has("call") && !message.isNull("call")) {
                                val call = message.getJSONObject("call")
                                val start = CallStatsFormat.parseTimestamp(message.optString("timestamp")) ?: continue
                                val ended =
                                    if (call.isNull("ended_timestamp")) null else call.optString("ended_timestamp")
                                val end = CallStatsFormat.parseTimestamp(ended)
                                val people = call.optJSONArray("participants")?.length() ?: 0
                                calls[id] = CallRecord(id, start, end, people)
                            }
                        }

                        fetched += batch.length().toLong()
                        pages++
                        cursor = newest.toString()

                        if (pages % 20 == 0) {
                            CallStatsCache.save(appContext, channelId, cursor, calls.values)
                        }

                        val percent = if (total != null && total > 0L) {
                            ((fetched * 100L) / total).toInt().coerceIn(0, 100)
                        } else {
                            ((fetched * 100L) / (fetched + 150L)).toInt().coerceIn(1, 95)
                        }
                        sheet.showProgress(
                            "Scanning… ${CallStatsFormat.date(CallStatsFormat.snowflakeToMs(newest.toString()))} · ${calls.size} calls found",
                            percent,
                        )

                        if (batch.length() < 100) break
                    }
                }

                CallStatsCache.save(appContext, channelId, cursor, calls.values)
                if (controller.cancelled) return@execute

                val data = CallStatsCalculator.compute(
                    info.name,
                    info.isGroup,
                    calls.values.toList(),
                )
                sheet.showResult(data, fetched.toInt(), fromCache)
            } catch (throwable: Throwable) {
                logger.error(throwable)
                if (!controller.cancelled) sheet.showError(throwable.message ?: throwable.toString())
            } finally {
                activeScans.remove(channelId)
            }
        }
    }

    companion object {
        private const val DAY = 86_400_000L
    }
}

class ScanController {
    @Volatile
    var cancelled = false
}
