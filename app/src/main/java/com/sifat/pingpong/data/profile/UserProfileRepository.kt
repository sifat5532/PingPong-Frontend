package com.sifat.pingpong.data.profile

import com.sifat.pingpong.data.auth.ApiResponse
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

data class UserProfile(
    val userId: Int,
    val username: String,
    val name: String,
    val bio: String,
    val picture: String?,
)

sealed interface ProfileResult {
    data class Success(val profile: UserProfile) : ProfileResult
    data class Failure(val message: String) : ProfileResult
}

object UserProfileRepository {

    private val _me = MutableStateFlow<UserProfile?>(null)
    val me = _me.asStateFlow()

    suspend fun load(userId: Int): ProfileResult {
        val response = try {
            AuthRepository.callWithAuth { ProfileApi.getUser(userId, it.accessToken) }
        } catch (e: IOException) {
            return ProfileResult.Failure("Can't reach the server. Check your internet connection.")
        } ?: return ProfileResult.Failure("You are logged out. Please log in again.")

        val data = response.body?.optJSONObject("data")
        if (!response.isSuccess || data == null) {
            return ProfileResult.Failure(errorOf(response, "Couldn't load the profile."))
        }
        fun text(key: String) = if (data.isNull(key)) "" else data.optString(key)
        val profile = UserProfile(
            userId = data.optInt("id", userId),
            username = text("username"),
            name = text("name"),
            bio = text("bio"),
            picture = text("profile_pic_url").ifBlank { null },
        )
        if (profile.userId == AuthRepository.session.value?.userId) {
            _me.value = profile
            AuthRepository.updateNames(profile.name, profile.username)
        }
        return ProfileResult.Success(profile)
    }

    /** Sends only the changed fields (null = unchanged). Returns an error message, or null on success. */
    suspend fun save(name: String?, username: String?, bio: String?): String? {
        val body = JSONObject()
        name?.let { body.put("name", it) }
        username?.let { body.put("username", it) }
        bio?.let { body.put("bio", it) }

        val response = try {
            AuthRepository.callWithAuth { ProfileApi.updateProfile(body, it.accessToken) }
        } catch (e: IOException) {
            return "Can't reach the server. Check your internet connection."
        } ?: return "You are logged out. Please log in again."
        if (!response.isSuccess) return errorOf(response, "Couldn't save your profile.")

        val session = AuthRepository.session.value ?: return null
        AuthRepository.updateNames(name ?: session.name, username ?: session.username)
        _me.value = _me.value?.let {
            it.copy(name = name ?: it.name, username = username ?: it.username, bio = bio ?: it.bio)
        }
        return null
    }

    /** The other person in a direct chat, from the local database. */
    suspend fun peerOf(conversationId: Int): Int? = withContext(Dispatchers.IO) {
        synchronized(LocalDatabase) {
            LocalDatabase.database().rawQuery(
                "SELECT peer_user_id FROM conversations WHERE conversation_id = ?",
                arrayOf(conversationId.toString())
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null }
        }
    }

    private fun errorOf(response: ApiResponse, fallback: String): String {
        val error = response.body?.optJSONObject("error")
        val details = error?.optJSONObject("details")
        val field = details?.keys()?.asSequence()?.firstOrNull()
        return field?.let { details.optJSONArray(it)?.optString(0) }
            ?: error?.optString("message")?.takeIf { it.isNotBlank() }
            ?: fallback
    }
}
