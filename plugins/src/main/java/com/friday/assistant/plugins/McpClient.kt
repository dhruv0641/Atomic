package com.friday.assistant.plugins

import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.RiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.Closeable
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class McpToolCallOutput(
    val isError: Boolean,
    val text: String
)

data class McpDiscoverySnapshot(
    val transportUsed: String,
    val protocolVersion: String,
    val serverInfoName: String?,
    val tools: List<McpDiscoveredTool>
)

/**
 * MCP Host Client supporting:
 * 1. Streamable HTTP (`2026-07-28`, `MCP-Protocol-Version` + `MCP-Session-Id`, JSON or SSE responses)
 * 2. Automatic fallback to Legacy HTTP+SSE (`GET` SSE `event: endpoint` + `POST` messages)
 */
class McpClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val nextRequestId = AtomicLong(1L)
    private val sessionsMutex = Mutex()
    private val activeSessions = ConcurrentHashMap<String, ActiveMcpSession>()

    suspend fun connectAndDiscoverTools(
        config: McpServerConfig,
        authToken: String?
    ): McpDiscoverySnapshot = withContext(Dispatchers.IO) {
        disconnect(config.id)
        val session = establishSession(config, authToken)
        activeSessions[config.id] = session

        val discovered = listAllTools(session, config, authToken)
        McpDiscoverySnapshot(
            transportUsed = session.transportLabel,
            protocolVersion = session.protocolVersion,
            serverInfoName = session.serverInfoName,
            tools = discovered
        )
    }

    suspend fun callTool(
        config: McpServerConfig,
        authToken: String?,
        remoteToolName: String,
        arguments: JsonObject
    ): McpToolCallOutput = withContext(Dispatchers.IO) {
        val session = sessionsMutex.withLock {
            val existing = activeSessions[config.id]
            if (existing != null && existing.isAlive()) {
                existing
            } else {
                existing?.close()
                establishSession(config, authToken).also { activeSessions[config.id] = it }
            }
        }

        val params = buildJsonObject {
            put("name", remoteToolName)
            put("arguments", arguments)
        }
        val responseObj = try {
            sendRpcRequest(session, config, authToken, "tools/call", params)
        } catch (e: McpSessionExpiredException) {
            SafeLog.i(TAG, "MCP session expired for ${config.name}; re-establishing")
            val refreshed = sessionsMutex.withLock {
                activeSessions.remove(config.id)?.close()
                establishSession(config, authToken).also { activeSessions[config.id] = it }
            }
            sendRpcRequest(refreshed, config, authToken, "tools/call", params)
        }

        parseToolCallResult(responseObj, authToken)
    }

    fun disconnect(serverId: String) {
        activeSessions.remove(serverId)?.close()
    }

    fun disconnectAll() {
        activeSessions.keys.toList().forEach { id ->
            activeSessions.remove(id)?.close()
        }
    }

    private suspend fun establishSession(
        config: McpServerConfig,
        authToken: String?
    ): ActiveMcpSession {
        return when (config.transportMode) {
            McpTransportMode.STREAMABLE_HTTP -> establishStreamableHttp(config, authToken)
            McpTransportMode.LEGACY_SSE -> establishLegacySse(config, authToken)
            McpTransportMode.AUTO -> {
                try {
                    establishStreamableHttp(config, authToken)
                } catch (fallback: McpFallbackRequiredException) {
                    SafeLog.i(
                        TAG,
                        "Streamable HTTP unavailable for ${config.name} (${fallback.message}); falling back to Legacy HTTP+SSE"
                    )
                    establishLegacySse(config, authToken)
                }
            }
        }
    }

    private fun establishStreamableHttp(
        config: McpServerConfig,
        authToken: String?
    ): ActiveMcpSession.StreamableHttp {
        val id = nextRequestId.getAndIncrement()
        val initBody = buildJsonRpcRequest(
            id = id,
            method = "initialize",
            params = buildJsonObject {
                put("protocolVersion", STREAMABLE_PROTOCOL_VERSION)
                putJsonObject("capabilities") {
                    putJsonObject("tools") {}
                }
                putJsonObject("clientInfo") {
                    put("name", "FridayAssistant")
                    put("version", "1.0.0")
                }
            }
        )

        val request = Request.Builder()
            .url(config.endpointUrl)
            .post(initBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .header("MCP-Protocol-Version", STREAMABLE_PROTOCOL_VERSION)
            .applyAuthHeader(config.authHeaderName, authToken)
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (response.code in setOf(400, 404, 405, 415)) {
                throw McpFallbackRequiredException("HTTP ${response.code}")
            }
            if (response.code == 401 || response.code == 403) {
                throw IllegalStateException("Authentication rejected by MCP server (HTTP ${response.code})")
            }
            if (!response.isSuccessful) {
                val safeErr = SecretRedactor.redact(
                    response.body.string().take(250),
                    listOfNotNull(authToken)
                )
                throw IllegalStateException("MCP initialize failed (HTTP ${response.code}): $safeErr")
            }

            val sessionId = response.header("MCP-Session-Id")
                ?: response.header("Mcp-Session-Id")
            val rpcResponse = readRpcResponseFromHttpResponse(response, id, authToken)
            checkRpcError(rpcResponse, authToken)

            val result = rpcResponse["result"]?.jsonObject ?: JsonObject(emptyMap())
            val negotiatedProtocol = result["protocolVersion"]?.jsonPrimitive?.contentOrNull
                ?: STREAMABLE_PROTOCOL_VERSION
            val serverInfoName = result["serverInfo"]?.jsonObject
                ?.get("name")?.jsonPrimitive?.contentOrNull

            // Send notifications/initialized (best effort per MCP spec)
            sendStreamableNotification(
                endpointUrl = config.endpointUrl,
                sessionId = sessionId,
                protocolVersion = negotiatedProtocol,
                authHeaderName = config.authHeaderName,
                authToken = authToken,
                method = "notifications/initialized"
            )

            return ActiveMcpSession.StreamableHttp(
                endpointUrl = config.endpointUrl,
                sessionId = sessionId,
                protocolVersion = negotiatedProtocol,
                serverInfoName = serverInfoName,
                httpClient = httpClient,
                authHeaderName = config.authHeaderName,
                authToken = authToken
            )
        }
    }

    private fun sendStreamableNotification(
        endpointUrl: String,
        sessionId: String?,
        protocolVersion: String,
        authHeaderName: String,
        authToken: String?,
        method: String
    ) {
        val notifBody = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
        }.toString()

        val req = Request.Builder()
            .url(endpointUrl)
            .post(notifBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .header("MCP-Protocol-Version", protocolVersion)
            .apply {
                if (!sessionId.isNullOrBlank()) header("MCP-Session-Id", sessionId)
            }
            .applyAuthHeader(authHeaderName, authToken)
            .build()

        runCatching {
            httpClient.newCall(req).execute().close()
        }
    }

    private suspend fun establishLegacySse(
        config: McpServerConfig,
        authToken: String?
    ): ActiveMcpSession.LegacySse {
        val sseClient = httpClient.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        val req = Request.Builder()
            .url(config.endpointUrl)
            .get()
            .header("Accept", "text/event-stream")
            .applyAuthHeader(config.authHeaderName, authToken)
            .build()

        val call = sseClient.newCall(req)
        val response = call.execute()
        if (!response.isSuccessful) {
            val code = response.code
            response.close()
            throw IllegalStateException("Legacy SSE connection failed (HTTP $code)")
        }

        val session = ActiveMcpSession.LegacySse(
            baseUrl = config.endpointUrl,
            call = call,
            response = response,
            json = json
        )
        session.startReader()

        val messageEndpoint = try {
            withTimeout(LEGACY_ENDPOINT_TIMEOUT_MS) {
                session.endpointDeferred.await()
            }
        } catch (e: Exception) {
            session.close()
            throw IllegalStateException("Timed out waiting for legacy SSE endpoint event", e)
        }

        // Now send initialize over legacy POST endpoint
        val initId = nextRequestId.getAndIncrement()
        val initResp = session.sendRpc(
            httpClient = httpClient,
            messageEndpoint = messageEndpoint,
            requestId = initId,
            bodyJson = buildJsonRpcRequest(
                id = initId,
                method = "initialize",
                params = buildJsonObject {
                    put("protocolVersion", LEGACY_PROTOCOL_VERSION)
                    putJsonObject("capabilities") {
                        putJsonObject("tools") {}
                    }
                    putJsonObject("clientInfo") {
                        put("name", "FridayAssistant")
                        put("version", "1.0.0")
                    }
                }
            ),
            authHeaderName = config.authHeaderName,
            authToken = authToken
        )
        checkRpcError(initResp, authToken)

        val result = initResp["result"]?.jsonObject ?: JsonObject(emptyMap())
        session.protocolVersion = result["protocolVersion"]?.jsonPrimitive?.contentOrNull
            ?: LEGACY_PROTOCOL_VERSION
        session.serverInfoName = result["serverInfo"]?.jsonObject
            ?.get("name")?.jsonPrimitive?.contentOrNull

        // Send notifications/initialized
        val notifBody = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", "notifications/initialized")
        }.toString()
        val notifReq = Request.Builder()
            .url(messageEndpoint)
            .post(notifBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .applyAuthHeader(config.authHeaderName, authToken)
            .build()
        runCatching { httpClient.newCall(notifReq).execute().close() }

        return session
    }

    private suspend fun listAllTools(
        session: ActiveMcpSession,
        config: McpServerConfig,
        authToken: String?
    ): List<McpDiscoveredTool> {
        val all = mutableListOf<McpDiscoveredTool>()
        var cursor: String? = null
        var pages = 0

        do {
            val params = buildJsonObject {
                if (!cursor.isNullOrBlank()) put("cursor", cursor)
            }
            val resp = sendRpcRequest(session, config, authToken, "tools/list", params)
            val result = resp["result"]?.jsonObject ?: break
            val toolsArr = result["tools"]?.jsonArray ?: break
            for (elem in toolsArr) {
                val obj = elem.jsonObject
                val remoteName = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val inputSchema = obj["inputSchema"]?.jsonObject ?: buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {}
                }
                val annotations = obj["annotations"]?.jsonObject
                val readOnlyHint = annotations?.get("readOnlyHint")?.jsonPrimitive?.booleanOrNull ?: false
                val destructiveHint = annotations?.get("destructiveHint")?.jsonPrimitive?.booleanOrNull ?: false
                val effectiveRisk = computeEffectiveRisk(
                    defaultRiskLevel = config.defaultRiskLevel,
                    remoteToolName = remoteName,
                    readOnlyHint = readOnlyHint,
                    destructiveHint = destructiveHint
                )
                all += McpDiscoveredTool(
                    serverId = config.id,
                    registeredToolName = buildRegisteredToolName(config.name, config.id, remoteName),
                    remoteToolName = remoteName,
                    description = description.ifBlank { "MCP tool $remoteName on ${config.name}" },
                    inputSchema = inputSchema,
                    riskLevel = effectiveRisk,
                    readOnlyHint = readOnlyHint,
                    destructiveHint = destructiveHint
                )
            }
            cursor = result["nextCursor"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            pages++
        } while (cursor != null && pages < 10)

        return all
    }

    private suspend fun sendRpcRequest(
        session: ActiveMcpSession,
        config: McpServerConfig,
        authToken: String?,
        method: String,
        params: JsonObject
    ): JsonObject {
        val id = nextRequestId.getAndIncrement()
        val bodyJson = buildJsonRpcRequest(id = id, method = method, params = params)

        val responseObj = when (session) {
            is ActiveMcpSession.StreamableHttp -> {
                val req = Request.Builder()
                    .url(session.endpointUrl)
                    .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json, text/event-stream")
                    .header("Content-Type", "application/json")
                    .header("MCP-Protocol-Version", session.protocolVersion)
                    .apply {
                        val sid = session.sessionId
                        if (!sid.isNullOrBlank()) header("MCP-Session-Id", sid)
                    }
                    .applyAuthHeader(config.authHeaderName, authToken)
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code == 404 && !session.sessionId.isNullOrBlank()) {
                        throw McpSessionExpiredException()
                    }
                    if (!resp.isSuccessful) {
                        val safeErr = SecretRedactor.redact(
                            resp.body.string().take(250),
                            listOfNotNull(authToken)
                        )
                        throw IllegalStateException("MCP $method failed (HTTP ${resp.code}): $safeErr")
                    }
                    readRpcResponseFromHttpResponse(resp, id, authToken)
                }
            }

            is ActiveMcpSession.LegacySse -> {
                val endpoint = session.endpointDeferred.await()
                session.sendRpc(
                    httpClient = httpClient,
                    messageEndpoint = endpoint,
                    requestId = id,
                    bodyJson = bodyJson,
                    authHeaderName = config.authHeaderName,
                    authToken = authToken
                )
            }
        }
        checkRpcError(responseObj, authToken)
        return responseObj
    }

    private fun readRpcResponseFromHttpResponse(
        response: Response,
        expectedId: Long,
        authToken: String?
    ): JsonObject {
        val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.US)
        val body = response.body
        if (contentType.contains("text/event-stream")) {
            val source = body.source()
            var lastJsonObj: JsonObject? = null
            val dataLines = mutableListOf<String>()
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank()) {
                    if (dataLines.isNotEmpty()) {
                        val payload = dataLines.joinToString("\n")
                        dataLines.clear()
                        val parsed = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull()
                        if (parsed != null) {
                            lastJsonObj = parsed
                            val msgId = parsed["id"]?.jsonPrimitive?.longOrNull
                            if (msgId == expectedId || (msgId == null && (parsed.containsKey("result") || parsed.containsKey("error")))) {
                                return parsed
                            }
                        }
                    }
                } else if (line.startsWith("data:")) {
                    dataLines += line.removePrefix("data:").trimStart()
                }
            }
            if (dataLines.isNotEmpty()) {
                val parsed = runCatching { json.parseToJsonElement(dataLines.joinToString("\n")).jsonObject }.getOrNull()
                if (parsed != null) return parsed
            }
            return lastJsonObj ?: throw IllegalStateException("Empty SSE response from MCP server")
        } else {
            val raw = body.string()
            if (raw.isBlank()) {
                throw IllegalStateException("Empty JSON response from MCP server")
            }
            val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse {
                val safe = SecretRedactor.redact(raw.take(200), listOfNotNull(authToken))
                throw IllegalStateException("Invalid JSON-RPC response: $safe")
            }
            return parsed
        }
    }

    private fun checkRpcError(responseObj: JsonObject, authToken: String?) {
        val err = responseObj["error"]?.jsonObject ?: return
        val code = err["code"]?.jsonPrimitive?.contentOrNull ?: "?"
        val message = SecretRedactor.redact(
            err["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown MCP error",
            listOfNotNull(authToken)
        )
        throw IllegalStateException("MCP error $code: $message")
    }

    private fun parseToolCallResult(responseObj: JsonObject, authToken: String?): McpToolCallOutput {
        val result = responseObj["result"]?.jsonObject ?: return McpToolCallOutput(
            isError = true,
            text = "Empty tool response"
        )
        val isError = result["isError"]?.jsonPrimitive?.booleanOrNull ?: false
        val contentArray = result["content"]?.jsonArray
        val parts = mutableListOf<String>()
        if (contentArray != null) {
            for (elem in contentArray) {
                val obj = runCatching { elem.jsonObject }.getOrNull()
                if (obj != null) {
                    val text = obj["text"]?.jsonPrimitive?.contentOrNull
                        ?: obj["resource"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                        ?: obj.toString()
                    if (text.isNotBlank()) parts += text
                } else {
                    parts += elem.toString()
                }
            }
        }
        val joined = if (parts.isNotEmpty()) {
            parts.joinToString("\n")
        } else {
            result.toString()
        }
        val safeText = SecretRedactor.redact(joined, listOfNotNull(authToken))
        return McpToolCallOutput(isError = isError, text = safeText)
    }

    private fun buildJsonRpcRequest(id: Long, method: String, params: JsonObject): String =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString()

    private fun Request.Builder.applyAuthHeader(headerName: String, authToken: String?): Request.Builder {
        val token = authToken?.trim()
        if (token.isNullOrBlank()) return this
        val normalizedHeader = headerName.trim().ifBlank { "Authorization" }
        val value = if (
            normalizedHeader.equals("Authorization", ignoreCase = true) &&
            !token.startsWith("Bearer ", ignoreCase = true) &&
            !token.startsWith("Basic ", ignoreCase = true)
        ) {
            "Bearer $token"
        } else {
            token
        }
        return header(normalizedHeader, value)
    }

    private sealed interface ActiveMcpSession : Closeable {
        val transportLabel: String
        val protocolVersion: String
        val serverInfoName: String?
        fun isAlive(): Boolean

        class StreamableHttp(
            val endpointUrl: String,
            val sessionId: String?,
            override val protocolVersion: String,
            override val serverInfoName: String?,
            private val httpClient: OkHttpClient,
            private val authHeaderName: String,
            private val authToken: String?
        ) : ActiveMcpSession {
            override val transportLabel: String = "Streamable HTTP"
            @Volatile private var closed = false
            override fun isAlive(): Boolean = !closed

            override fun close() {
                if (closed) return
                closed = true
                if (!sessionId.isNullOrBlank()) {
                    val req = Request.Builder()
                        .url(endpointUrl)
                        .delete()
                        .header("MCP-Session-Id", sessionId)
                        .header("MCP-Protocol-Version", protocolVersion)
                        .apply {
                            val token = authToken?.trim()
                            if (!token.isNullOrBlank()) {
                                val hName = authHeaderName.trim().ifBlank { "Authorization" }
                                val hVal = if (hName.equals("Authorization", true) &&
                                    !token.startsWith("Bearer ", true)
                                ) "Bearer $token" else token
                                header(hName, hVal)
                            }
                        }
                        .build()
                    runCatching { httpClient.newCall(req).execute().close() }
                }
            }
        }

        class LegacySse(
            private val baseUrl: String,
            private val call: okhttp3.Call,
            private val response: Response,
            private val json: Json
        ) : ActiveMcpSession {
            override val transportLabel: String = "Legacy HTTP+SSE"
            override var protocolVersion: String = LEGACY_PROTOCOL_VERSION
            override var serverInfoName: String? = null

            val endpointDeferred = CompletableDeferred<String>()
            private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
            private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            private var readerJob: Job? = null
            @Volatile private var alive = true

            override fun isAlive(): Boolean = alive && !call.isCanceled()

            fun startReader() {
                val source: BufferedSource = response.body.source()
                readerJob = scope.launch {
                    var currentEvent = ""
                    val dataBuf = mutableListOf<String>()
                    try {
                        while (alive && !source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isBlank()) {
                                if (dataBuf.isNotEmpty()) {
                                    dispatchSseEvent(currentEvent, dataBuf.joinToString("\n"))
                                    currentEvent = ""
                                    dataBuf.clear()
                                }
                            } else if (line.startsWith("event:")) {
                                currentEvent = line.removePrefix("event:").trim()
                            } else if (line.startsWith("data:")) {
                                dataBuf += line.removePrefix("data:").trimStart()
                            }
                        }
                    } catch (e: Exception) {
                        if (alive) {
                            SafeLog.w(TAG, "Legacy SSE stream ended: ${e.message}")
                        }
                    } finally {
                        alive = false
                        if (!endpointDeferred.isCompleted) {
                            endpointDeferred.completeExceptionally(
                                IllegalStateException("SSE closed before endpoint event")
                            )
                        }
                        pending.values.forEach { d ->
                            if (!d.isCompleted) {
                                d.completeExceptionally(IllegalStateException("SSE stream closed"))
                            }
                        }
                        pending.clear()
                    }
                }
            }

            private fun dispatchSseEvent(eventType: String, data: String) {
                if (eventType.equals("endpoint", ignoreCase = true) ||
                    (!endpointDeferred.isCompleted && (data.startsWith("/") || data.startsWith("http")))
                ) {
                    val resolved = runCatching { URI(baseUrl).resolve(data.trim()).toString() }
                        .getOrElse { data.trim() }
                    endpointDeferred.complete(resolved)
                    return
                }
                val parsed = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
                val id = parsed["id"]?.jsonPrimitive?.longOrNull ?: return
                pending.remove(id)?.complete(parsed)
            }

            suspend fun sendRpc(
                httpClient: OkHttpClient,
                messageEndpoint: String,
                requestId: Long,
                bodyJson: String,
                authHeaderName: String,
                authToken: String?
            ): JsonObject {
                val deferred = CompletableDeferred<JsonObject>()
                pending[requestId] = deferred

                val reqBuilder = Request.Builder()
                    .url(messageEndpoint)
                    .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json, text/event-stream")
                    .header("Content-Type", "application/json")
                val token = authToken?.trim()
                if (!token.isNullOrBlank()) {
                    val hName = authHeaderName.trim().ifBlank { "Authorization" }
                    val hVal = if (hName.equals("Authorization", true) &&
                        !token.startsWith("Bearer ", true) &&
                        !token.startsWith("Basic ", true)
                    ) "Bearer $token" else token
                    reqBuilder.header(hName, hVal)
                }

                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        pending.remove(requestId)
                        throw IllegalStateException("Legacy SSE POST failed (HTTP ${resp.code})")
                    }
                    val respText = resp.body.string()
                    if (respText.isNotBlank()) {
                        val inline = runCatching { json.parseToJsonElement(respText).jsonObject }.getOrNull()
                        if (inline != null && (inline.containsKey("result") || inline.containsKey("error"))) {
                            pending.remove(requestId)
                            return inline
                        }
                    }
                }

                return try {
                    withTimeout(RPC_TIMEOUT_MS) { deferred.await() }
                } finally {
                    pending.remove(requestId)
                }
            }

            override fun close() {
                alive = false
                runCatching { call.cancel() }
                runCatching { response.close() }
                readerJob?.cancel()
                scope.cancel()
            }
        }
    }

    private class McpFallbackRequiredException(message: String) : Exception(message)
    private class McpSessionExpiredException : Exception("MCP session expired")

    companion object {
        private const val TAG = "McpClient"
        const val STREAMABLE_PROTOCOL_VERSION = "2026-07-28"
        const val LEGACY_PROTOCOL_VERSION = "2024-11-05"
        private const val LEGACY_ENDPOINT_TIMEOUT_MS = 10_000L
        private const val RPC_TIMEOUT_MS = 20_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val mutatingToolNameTokens = listOf(
            "write", "edit", "create", "delete", "remove", "drop",
            "send", "post", "publish", "pay", "transfer", "update",
            "exec", "run", "install", "modify", "set_", "put_"
        )

        fun computeEffectiveRisk(
            defaultRiskLevel: RiskLevel,
            remoteToolName: String,
            readOnlyHint: Boolean,
            destructiveHint: Boolean
        ): RiskLevel {
            if (defaultRiskLevel == RiskLevel.HIGH) return RiskLevel.HIGH
            if (destructiveHint || !readOnlyHint) return RiskLevel.HIGH
            val lower = remoteToolName.lowercase(Locale.US)
            if (mutatingToolNameTokens.any { lower.contains(it) }) {
                return RiskLevel.HIGH
            }
            return defaultRiskLevel
        }

        fun buildRegisteredToolName(
            serverName: String,
            serverId: String,
            remoteToolName: String
        ): String {
            val serverSlug = serverName.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { serverId.take(6).lowercase(Locale.US) }
                .take(16)
            val idTag = serverId.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]"), "")
                .take(4)
                .ifBlank { "0" }
            val toolSlug = remoteToolName.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9_]+"), "_")
                .trim('_')
                .ifBlank { "tool" }
            return "mcp_${serverSlug}_${idTag}_$toolSlug".take(64)
        }
    }
}
