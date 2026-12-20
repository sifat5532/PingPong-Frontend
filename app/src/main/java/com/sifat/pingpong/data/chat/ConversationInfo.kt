package com.sifat.pingpong.data.chat

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** One member of a conversation (backend: `participants` over ws, `users` over HTTP). */
data class InfoUser(
    val userId: Int,
    val username: String,
    val name: String,
    val bio: String?,
    val profilePic: String?,
    val role: String,
    val joinedAt: Long?,
)

/** One active device of a member (backend: `participantDevices` over ws, `devices` over HTTP). */
data class InfoDevice(
    val deviceId: Int,
    val userId: Int,
    val deviceName: String?,
    val platform: String?,
    val publicKey: String,
)

/**
 * What 'convoparticipants:info' tells us about a new conversation.
 * [users] / [devices] are empty when only the conversation part is known (the FCM push).
 */
data class ConversationInfo(
    val conversationId: Int,
    val type: String,        // "direct" | "group"
    val creatorId: Int?,
    val name: String?,       // group only
    val users: List<InfoUser> = emptyList(),
    val devices: List<InfoDevice> = emptyList(),
)

/** Shared by the websocket path and the HTTP path (same user/device objects). */
internal object ConversationInfoParser {

    fun users(array: JSONArray): List<InfoUser> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        InfoUser(
            userId = o.getInt("user_id"),
            username = o.getString("username"),
            name = o.getString("name"),
            bio = o.stringOrNull("bio"),
            profilePic = o.stringOrNull("profile_pic_url"),
            role = o.optString("role", "member"),
            joinedAt = o.millisOrNull("joined_at"),
        )
    }

    fun devices(array: JSONArray): List<InfoDevice> = List(array.length()) { i ->
        val o = array.getJSONObject(i)
        InfoDevice(
            deviceId = o.getInt("device_id"),
            userId = o.getInt("user_id"),
            deviceName = o.stringOrNull("device_name"),
            platform = o.stringOrNull("platform"),
            publicKey = o.getString("public_key"),
        )
    }

    // JSON null must not become the text "null"
    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)

    private fun JSONObject.millisOrNull(key: String): Long? =
        if (isNull(key)) null else runCatching { Instant.parse(getString(key)).toEpochMilli() }.getOrNull()
}
