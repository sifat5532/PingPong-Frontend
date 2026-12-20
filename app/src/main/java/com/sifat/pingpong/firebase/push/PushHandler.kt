package com.sifat.pingpong.firebase.push

import android.content.Context

/** One kind of FCM push. [type] is the value of the "type" key of the FCM data map. */
interface PushHandler {
    val type: String

    /** Runs off the main thread, with a time limit (see PingPongMessagingService). */
    suspend fun handle(context: Context, data: Map<String, String>): Boolean
}
