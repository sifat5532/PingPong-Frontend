package com.sifat.pingpong.firebase.push

import android.content.Context
import com.sifat.pingpong.data.device.DeviceRepository

object DeviceNewPushHandler : PushHandler {
    override val type = DeviceRepository.EVENT_NEW
    override suspend fun handle(context: Context, data: Map<String, String>): Boolean =
        DeviceRepository.handlePush(type, data)
}

object DeviceLoggedOutPushHandler : PushHandler {
    override val type = DeviceRepository.EVENT_LOGGED_OUT
    override suspend fun handle(context: Context, data: Map<String, String>): Boolean =
        DeviceRepository.handlePush(type, data)
}
