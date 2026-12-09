package com.myclivebot

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class LiveHistoryRecord(
    val startedAt: Long,
    val endedAt: Long,
    val username: String,
    val commentsReceived: Long,
    val newFollowers: Long,
    val shares: Long,
    val totalLikes: Long,
    val totalDiamonds: Long,
    val recentFollowers: List<String>,
    val topDonors: List<HistoryRankEntry>,
    val topLikes: List<HistoryRankEntry>
)

data class HistoryRankEntry(
    val displayName: String,
    val total: Long
)

/** Small, bounded local archive of completed LIVE sessions. */
class LiveHistoryStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("live_session_history", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): List<LiveHistoryRecord> {
        val raw = preferences.getString(KEY_RECORDS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                fun ranks(key: String): List<HistoryRankEntry> {
                    val values = item.optJSONArray(key) ?: return emptyList()
                    return (0 until values.length()).mapNotNull { rankIndex ->
                        val rank = values.optJSONObject(rankIndex) ?: return@mapNotNull null
                        HistoryRankEntry(rank.optString("name", "Usuario"), rank.optLong("total").coerceAtLeast(0L))
                    }
                }
                val followers = item.optJSONArray("recentFollowers") ?: JSONArray()
                LiveHistoryRecord(
                    startedAt = item.optLong("startedAt"),
                    endedAt = item.optLong("endedAt"),
                    username = item.optString("username"),
                    commentsReceived = item.optLong("commentsReceived").coerceAtLeast(0L),
                    newFollowers = item.optLong("newFollowers").coerceAtLeast(0L),
                    shares = item.optLong("shares").coerceAtLeast(0L),
                    totalLikes = item.optLong("totalLikes").coerceAtLeast(0L),
                    totalDiamonds = item.optLong("totalDiamonds").coerceAtLeast(0L),
                    recentFollowers = (0 until followers.length()).map { followers.optString(it) }.filter { it.isNotBlank() },
                    topDonors = ranks("topDonors"),
                    topLikes = ranks("topLikes")
                )
            }.sortedByDescending { it.startedAt }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun save(record: LiveHistoryRecord) {
        val existing = load().filterNot { it.startedAt == record.startedAt && it.username.equals(record.username, true) }
        val records = (listOf(record) + existing).take(MAX_RECORDS)
        val array = JSONArray()
        records.forEach { session ->
            fun encode(entries: List<HistoryRankEntry>): JSONArray = JSONArray().also { values ->
                entries.forEach { entry -> values.put(JSONObject().put("name", entry.displayName).put("total", entry.total)) }
            }
            val followers = JSONArray().also { values -> session.recentFollowers.forEach { values.put(it) } }
            array.put(
                JSONObject()
                    .put("startedAt", session.startedAt)
                    .put("endedAt", session.endedAt)
                    .put("username", session.username)
                    .put("commentsReceived", session.commentsReceived)
                    .put("newFollowers", session.newFollowers)
                    .put("shares", session.shares)
                    .put("totalLikes", session.totalLikes)
                    .put("totalDiamonds", session.totalDiamonds)
                    .put("recentFollowers", followers)
                    .put("topDonors", encode(session.topDonors))
                    .put("topLikes", encode(session.topLikes))
            )
        }
        preferences.edit().putString(KEY_RECORDS, array.toString()).apply()
    }

    companion object {
        private const val KEY_RECORDS = "records_json"
        private const val MAX_RECORDS = 50
    }
}
