package com.sifat.pingpong.firebase.push

import android.content.Context
import com.sifat.pingpong.data.chat.ConversationInfoRepository

object ConversationInfoPushHandler : PushHandler {
    override val type = ConversationInfoRepository.EVENT // "convoparticipants:info"

    override suspend fun handle(context: Context, data: Map<String, String>): Boolean =
        ConversationInfoRepository.handlePush(context, data)
}
