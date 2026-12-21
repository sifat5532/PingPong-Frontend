package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.data.ws.WebSocketManager
import org.json.JSONArray
import org.json.JSONObject

sealed interface AddMembersResult {
    data class Success(val addedCount: Int) : AddMembersResult
    data class Failure(val message: String) : AddMembersResult
}

sealed interface GroupActionResult {
    data object Success : GroupActionResult
    data class Failure(val message: String) : GroupActionResult
}

/** One member of a group (backend 'group:members'). [role] is "admin" or "member". */
data class GroupMember(
    val userId: Int,
    val username: String,
    val name: String,
    val profilePic: String?,
    val role: String,
) {
    val isAdmin: Boolean get() = role == "admin"
}

/** Talks to the backend's src/chat ('conversation:create', type group) and src/group ('group:*'). */
object GroupRepository {

    private const val TAG = "PingPongGroup"

    const val MAX_NAME = 100           // conversations.name is VARCHAR(100)
    const val MAX_MEMBERS_PER_ADD = 50 // group.schema.js: user_ids max 50

    // ---------------------------------------------------------------------------------------
    // Create / add
    // ---------------------------------------------------------------------------------------

    /**
     * 1) conversation:create (group, name, participants = the picked users; the server adds me as admin)
     * 2) saves the group locally so it shows in the chat list
     * 3) opens it (conversation:openOrExit "open")
     */
    suspend fun createGroup(name: String, members: List<UserSummary>): StartConversationResult {
        val created = WebSocketManager.request(
            "conversation:create",
            JSONObject()
                .put("type", "group")
                .put("name", name.trim())
                .put("participants", JSONArray(members.map { it.userId }))
        )
        if (!created.success) {
            return StartConversationResult.Failure(created.error ?: "Couldn't create the group.")
        }
        val data = created.data
            ?: return StartConversationResult.Failure("The server sent an unexpected response.")
        if (!data.optBoolean("created", false)) {
            return StartConversationResult.Failure(
                data.optString("message").takeIf { it.isNotBlank() } ?: "Couldn't create the group."
            )
        }
        val conversationId = data.optInt("conversation_id", -1)
        if (conversationId <= 0) {
            return StartConversationResult.Failure("The server sent an unexpected response.")
        }

        val myUserId = AuthRepository.session.value?.userId
        if (myUserId != null) {
            try {
                LocalChatStore.saveGroupConversation(conversationId, myUserId, name.trim(), members)
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't save the group locally", e) // not fatal
            }
        }
        return ConversationSession.enter(conversationId)
    }

    /** group:addMembers. Only the users the server really added (not already members) are saved locally. */
    suspend fun addMembers(conversationId: Int, users: List<UserSummary>): AddMembersResult {
        if (users.isEmpty()) return AddMembersResult.Failure("Pick at least one person.")
        val response = WebSocketManager.request(
            "group:addMembers",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("user_ids", JSONArray(users.map { it.userId }))
        )
        if (!response.success) {
            return AddMembersResult.Failure(response.error ?: "Couldn't add the members.")
        }
        val data = response.data
            ?: return AddMembersResult.Failure("The server sent an unexpected response.")

        val array = data.optJSONArray("user_ids")
        val addedIds = buildSet {
            if (array != null) for (i in 0 until array.length()) add(array.optInt(i, -1))
        }
        val added = users.filter { it.userId in addedIds }
        try {
            LocalChatStore.addGroupMembers(conversationId, added)
            ConversationInfoRepository.refreshParticipants(conversationId)   // <-- ADD
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't save the new members locally", e) // not fatal
        }
        return AddMembersResult.Success(added.size)
    }

    // ---------------------------------------------------------------------------------------
    // Members list (group:members) -> saved into the local database
    // ---------------------------------------------------------------------------------------

    /** Asks the server for the group (name, members, roles) and stores it locally. */
    suspend fun refreshGroup(conversationId: Int): GroupActionResult {
        val response = WebSocketManager.request(
            "group:members",
            JSONObject().put("conversation_id", conversationId)
        )
        if (!response.success) {
            return GroupActionResult.Failure(response.error ?: "Couldn't load the group.")
        }
        val data = response.data
        val group = data?.optJSONObject("group")
        val array = data?.optJSONArray("members")
        if (group == null || array == null) {
            return GroupActionResult.Failure("The server sent an unexpected response.")
        }
        return try {
            val members = buildList {
                for (i in 0 until array.length()) {
                    val u = array.optJSONObject(i) ?: continue
                    add(
                        GroupMember(
                            userId = u.getInt("user_id"),
                            username = u.getString("username"),
                            name = u.getString("name"),
                            profilePic = u.stringOrNull("profile_pic_url"),
                            role = u.getString("role"),
                        )
                    )
                }
            }
            val createdBy = if (group.isNull("created_by")) null else group.getInt("created_by")
            val pictureUrl = if (group.isNull("picture_url")) null else group.getString("picture_url")
            LocalChatStore.saveGroupSnapshot(
                conversationId = conversationId,
                name = group.getString("name"),
                createdBy = createdBy,
                members = members,
                pictureUrl = pictureUrl,
            )
            GroupActionResult.Success
        } catch (e: Exception) {
            Log.e(TAG, "Bad group:members response", e)
            GroupActionResult.Failure("The server sent an unexpected response.")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Admin / member actions
    // ---------------------------------------------------------------------------------------

    /** group:makeAdmin (admin only). */
    suspend fun makeAdmin(conversationId: Int, userId: Int): GroupActionResult =
        act(
            event = "group:makeAdmin",
            payload = JSONObject().put("conversation_id", conversationId).put("user_id", userId),
            okKey = "updated",
            fallback = "Couldn't make this person an admin.",
        ) { LocalChatStore.setMemberRole(conversationId, userId, "admin") }

    /** group:kick (admin only). */
    suspend fun kickMember(conversationId: Int, userId: Int): GroupActionResult =
        act(
            event = "group:kick",
            payload = JSONObject().put("conversation_id", conversationId).put("user_id", userId),
            okKey = "kicked",
            fallback = "Couldn't remove this person.",
        ) { LocalChatStore.markMemberLeft(conversationId, userId) }

    /** group:leave (any member). If I was the only admin the server promotes the oldest member. */
    suspend fun leaveGroup(conversationId: Int): GroupActionResult =
        act(
            event = "group:leave",
            payload = JSONObject().put("conversation_id", conversationId),
            okKey = "left",
            fallback = "Couldn't leave the group.",
        ) {
            ConversationSession.leave(conversationId)
            LocalChatStore.markConversationLeft(conversationId)
        }

    /** group:delete (admin only). Deletes the group for everybody. */
    suspend fun deleteGroup(conversationId: Int): GroupActionResult =
        act(
            event = "group:delete",
            payload = JSONObject().put("conversation_id", conversationId),
            okKey = "deleted",
            fallback = "Couldn't delete the group.",
        ) {
            ConversationSession.leave(conversationId)
            LocalChatStore.deleteConversation(conversationId)
        }

    /**
     * Sends [event]; the backend answers success = false with an error text (not admin, not a member...)
     * or success = true with a flag ([okKey]) that is false when nothing happened.
     * [onSuccess] updates the local database.
     */
    private suspend fun act(
        event: String,
        payload: JSONObject,
        okKey: String,
        fallback: String,
        onSuccess: suspend () -> Unit,
    ): GroupActionResult {
        val response = WebSocketManager.request(event, payload)
        if (!response.success) return GroupActionResult.Failure(response.error ?: fallback)
        val data = response.data
            ?: return GroupActionResult.Failure("The server sent an unexpected response.")
        if (!data.optBoolean(okKey, false)) {
            return GroupActionResult.Failure(
                data.optString("message").takeIf { it.isNotBlank() } ?: fallback
            )
        }
        try {
            onSuccess()
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't update the local database after $event", e) // not fatal
        }
        return GroupActionResult.Success
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)
}
