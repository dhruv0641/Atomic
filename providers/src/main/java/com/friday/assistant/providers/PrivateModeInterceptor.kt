package com.friday.assistant.providers

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Last outbound HTTP/WebSocket-handshake boundary; evaluated for every request. */
class PrivateModeInterceptor(private val isPrivateMode: () -> Boolean) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (isPrivateMode()) throw IOException("Private Mode blocks network access")
        return chain.proceed(chain.request())
    }
}
