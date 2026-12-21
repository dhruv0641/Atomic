package com.friday.assistant.providers

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PrivateModeInterceptorTest {
    @Test fun privateModeBlocksWebSocketHandshakeBeforeNetwork() {
        val server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder().addInterceptor(PrivateModeInterceptor { true }).build()
        val failed = java.util.concurrent.CountDownLatch(1)
        try {
            client.newWebSocket(Request.Builder().url(server.url("/")).build(), object : okhttp3.WebSocketListener() {
                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) {
                    failed.countDown()
                }
            })
            assertTrue(failed.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(0, server.requestCount)
        } finally {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            server.shutdown()
        }
    }

    @Test fun privateModeBlocksBeforeAnyHttpRequestAndRechecksEachCall() {
        val server = MockWebServer()
        server.start()
        var privateMode = true
        val client = OkHttpClient.Builder().addInterceptor(PrivateModeInterceptor { privateMode }).build()
        val request = Request.Builder().url(server.url("/")).build()
        try {
            assertTrue(runCatching { client.newCall(request).execute() }.exceptionOrNull() is IOException)
            assertEquals(0, server.requestCount)
            privateMode = false
            server.enqueue(MockResponse().setBody("ok"))
            client.newCall(request).execute().use { assertEquals(200, it.code) }
            assertEquals(1, server.requestCount)
            privateMode = true
            assertTrue(runCatching { client.newCall(request).execute() }.exceptionOrNull() is IOException)
            assertEquals(1, server.requestCount)
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            server.shutdown()
        }
    }
}
