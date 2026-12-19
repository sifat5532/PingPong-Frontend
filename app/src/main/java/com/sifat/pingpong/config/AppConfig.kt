package com.sifat.pingpong.config

import com.sifat.pingpong.BuildConfig

/** Backend addresses, read from env.properties at build time. */
object AppConfig {
    /** HTTP base URL, e.g. http://10.0.2.2:3000 (no trailing slash). */
    val BASE_URL: String = BuildConfig.API_BASE_URL.trimEnd('/')

    /** WebSocket URL, e.g. ws://10.0.2.2:3000/ws (the backend only accepts paths starting with /ws). */
    val WS_URL: String = BuildConfig.WS_URL.trimEnd('/')
}