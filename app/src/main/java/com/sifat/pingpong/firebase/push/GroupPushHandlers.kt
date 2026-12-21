package com.sifat.pingpong.firebase.push

import android.content.Context
import com.sifat.pingpong.data.chat.GroupEventData
import com.sifat.pingpong.data.chat.GroupEvents

/**
 * FCM version of the group events (backend group.service.js notifyUsers falls back to FCM when the
 * device has no websocket or did not ack). Same data keys as the websocket trigger, as strings:
 * conversation_id, user_id, reason, new_admin_id.
 */
abstract class GroupPushHandler(final override val type: String) : PushHandler {
    override suspend fun handle(context: Context, data: Map<String, String>): Boolean {
        val event = GroupEventData.fromPush(data) ?: return false
        return GroupEvents.apply(type, event)
    }
}

object GroupAdminChangedPushHandler : GroupPushHandler(GroupEvents.ADMIN_CHANGED)
object GroupMemberRemovedPushHandler : GroupPushHandler(GroupEvents.MEMBER_REMOVED)
object GroupRemovedPushHandler : GroupPushHandler(GroupEvents.REMOVED)
object GroupDeletedPushHandler : GroupPushHandler(GroupEvents.DELETED)
