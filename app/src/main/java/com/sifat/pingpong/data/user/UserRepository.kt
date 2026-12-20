package com.sifat.pingpong.data.user

import com.sifat.pingpong.data.ws.WebSocketManager
import org.json.JSONException
import org.json.JSONObject

data class UserSummary(
    val userId: Int,
    val username: String,
    val name: String,
    val bio: String?,
    val profilePicUrl: String?,
)

sealed interface SearchResult {
    data class Success(val users: List<UserSummary>) : SearchResult
    data class Failure(val message: String) : SearchResult
}

/** Talks to the backend's src/user (websocket event 'user:search'). */
object UserRepository {

    /** The backend requires 2..50 characters. */
    suspend fun searchUsers(query: String): SearchResult {
        val response = WebSocketManager.request("user:search", JSONObject().put("query", query))
        if (!response.success) {
            return SearchResult.Failure(response.error ?: "Search failed. Please try again.")
        }
        val array = response.data?.optJSONArray("users")
            ?: return SearchResult.Failure("The server sent an unexpected response.")

        return try {
            val users = buildList {
                for (i in 0 until array.length()) {
                    val u = array.optJSONObject(i) ?: continue
                    add(
                        UserSummary(
                            userId = u.getInt("user_id"),
                            username = u.getString("username"),
                            name = u.getString("name"),
                            bio = u.stringOrNull("bio"),
                            profilePicUrl = u.stringOrNull("profile_pic_url"),
                        )
                    )
                }
            }
            SearchResult.Success(users)
        } catch (e: JSONException) {
            SearchResult.Failure("The server sent an unexpected response.")
        }
    }

    // JSON null must not become the text "null"
    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)
}
