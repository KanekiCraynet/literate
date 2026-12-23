package com.literate.novel.data

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Saved user reviews and novel comments persistence.
 * Extracted from GuestStorage (1,566 LOC god object); owns no
 * state of its own and reads the SharedPreferences GuestStorage
 * initialized, through the provider so init order stays exactly
 * as before. Prefs keys and JSON shapes are unchanged.
 */
class GuestSocialStore(
    private val prefsProvider: () -> SharedPreferences?
) {
    private val prefs: SharedPreferences?
        get() = prefsProvider()

    fun saveUserReviews(list: List<SavedUserReview>) {
        val p = prefs ?: return
        val arr = JSONArray()
        for (entry in list) {
            arr.put(
                JSONObject().apply {
                    put("novelId", entry.novelId)
                    put("novelTitle", entry.novelTitle)
                    put("id", entry.review.id)
                    put("userName", entry.review.userName)
                    put("avatarColor", entry.review.avatarColor)
                    put("stars", entry.review.stars.toDouble())
                    put("content", entry.review.content)
                    put("isSpoiler", entry.review.isSpoiler)
                    put("progressTag", entry.review.progressTag ?: "")
                    put("helpfulCount", entry.review.helpfulCount)
                }
            )
        }
        p.edit().putString("user_reviews_json", arr.toString()).apply()
    }

    fun loadUserReviews(): List<SavedUserReview> {
        val raw = prefs?.getString("user_reviews_json", null) ?: return emptyList()
        val result = mutableListOf<SavedUserReview>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val novelId = obj.optString("novelId", "")
                val novelTitle = obj.optString("novelTitle", "")
                if (novelId.isBlank()) continue
                val tag = obj.optString("progressTag", "").ifBlank { null }
                result.add(
                    SavedUserReview(
                        novelId = novelId,
                        novelTitle = novelTitle,
                        review = ReviewItem(
                            id = obj.optString("id", "rev_$i"),
                            userName = obj.optString("userName", "Tamu (Guest)"),
                            avatarColor = obj.optLong("avatarColor", 0xFF6366F1),
                            stars = obj.optDouble("stars", 5.0).toFloat(),
                            content = obj.optString("content", ""),
                            isSpoiler = obj.optBoolean("isSpoiler", false),
                            progressTag = tag,
                            helpfulCount = obj.optInt("helpfulCount", 0)
                        )
                    )
                )
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return result
    }

    fun saveComments(map: Map<String, List<CommentItem>>) {
        val p = prefs ?: return
        val root = JSONObject()
        for ((novelId, list) in map) {
            val arr = JSONArray()
            for (c in list) {
                arr.put(
                    JSONObject().apply {
                        put("id", c.id)
                        put("userName", c.userName)
                        put("avatarColor", c.avatarColor)
                        put("content", c.content)
                        put("timestampText", c.timestampText)
                    }
                )
            }
            root.put(novelId, arr)
        }
        p.edit().putString("novel_comments_json", root.toString()).apply()
    }

    fun loadComments(): Map<String, MutableList<CommentItem>> {
        val raw = prefs?.getString("novel_comments_json", null) ?: return emptyMap()
        val result = mutableMapOf<String, MutableList<CommentItem>>()
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val novelId = keys.next()
                val arr = root.optJSONArray(novelId) ?: continue
                val list = mutableListOf<CommentItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    list.add(
                        CommentItem(
                            id = obj.optString("id", "c_$i"),
                            userName = obj.optString("userName", "Tamu (Guest)"),
                            avatarColor = obj.optLong("avatarColor", 0xFF1F1E2E),
                            content = obj.optString("content", ""),
                            timestampText = obj.optString("timestampText", "Baru saja")
                        )
                    )
                }
                if (list.isNotEmpty()) result[novelId] = list
            }
        } catch (e: Exception) {
            AppLog.swallowed("GuestStorage", e)
        }
        return result
    }
}
