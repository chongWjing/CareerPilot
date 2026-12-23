package com.careerpilot.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext

internal class CareerPilotApiException(
    override val message: String,
    val status: Int? = null,
    val errorCode: String? = null,
    val existingMessageId: String? = null,
) : Exception(message)

internal data class ApiErrorPayload(
    val message: String,
    val code: String? = null,
    val messageId: String? = null,
)

internal class CareerPilotApi(private val baseUrl: String) : AccountGateway {
    internal val serverUrl: String get() = baseUrl
    val isConfigured: Boolean get() = baseUrl.isNotBlank()

    suspend fun roles(token: String? = null): List<RoleSummary> =
        request("/roles", token = token, decode = ::decodeRoleList)

    suspend fun skills(roleId: String, token: String? = null): List<SkillSummary> =
        request("/roles/${encodeSegment(roleId)}/skills", token = token) { body ->
            val array = JSONArray(body)
            List(array.length()) { index ->
                val skill = array.getJSONObject(index)
                SkillSummary(
                    id = skill.optString("id", ""),
                    name = skill.getString("name"),
                    weight = skill.optDouble("weight", 1.0),
                    targetMastery = skill.getDouble("target_mastery"),
                )
            }
        }

    suspend fun previewCustomRole(
        token: String,
        roleName: String,
        jdText: String,
    ): CustomRolePreviewResult = request(
        "/me/custom-roles/preview",
        method = "POST",
        token = token,
        payload = JSONObject()
            .put("role_name", roleName)
            .put("jd_text", jdText),
        readTimeoutMs = 45_000,
        decode = ::decodeCustomRolePreview,
    )

    suspend fun createCustomRole(
        token: String,
        roleName: String,
        jdText: String,
        skills: List<CustomSkillDraft>,
        switchProfile: Boolean = true,
        idempotencyKey: String? = null,
    ): CustomRoleCreateResult {
        val skillsJson = JSONArray()
        skills.forEach { item ->
            skillsJson.put(
                JSONObject()
                    .put("name", item.name)
                    .put("weight", item.weight)
                    .put("target_mastery", item.targetMastery)
                    .put("rationale", item.rationale),
            )
        }
        val payload = JSONObject()
            .put("role_name", roleName)
            .put("jd_text", jdText)
            .put("skills", skillsJson)
            .put("switch_profile", switchProfile)
        return request(
            "/me/custom-roles",
            method = "POST",
            token = token,
            payload = payload,
            idempotencyKey = idempotencyKey,
            readTimeoutMs = 60_000,
            decode = ::decodeCustomRoleCreate,
        )
    }

    suspend fun deleteCustomRole(token: String, roleId: String) {
        request("/me/custom-roles/${encodeSegment(roleId)}", method = "DELETE", token = token) { Unit }
    }

    suspend fun matchJobDescription(
        token: String,
        roleId: String?,
        jdText: String,
        applyReplan: Boolean,
        dailyMinutes: Int? = null,
        analysisId: String? = null,
        idempotencyKey: String? = null,
    ): JdMatchResult {
        val payload = JSONObject()
            .put("jd_text", jdText)
            .put("apply_replan", applyReplan)
        if (!roleId.isNullOrBlank()) payload.put("role_id", roleId)
        if (dailyMinutes != null) payload.put("daily_minutes", dailyMinutes)
        if (!analysisId.isNullOrBlank()) payload.put("analysis_id", analysisId)
        return request(
            "/me/jd-match",
            method = "POST",
            token = token,
            payload = payload,
            idempotencyKey = idempotencyKey,
            readTimeoutMs = 45_000,
            decode = ::decodeJdMatchResult,
        )
    }

    suspend fun isLive(): Boolean = request("/health/live") { body ->
        JSONObject(body).getString("status") == "ok"
    }

    override suspend fun authenticate(
        email: String,
        password: String,
        register: Boolean,
        displayName: String?,
    ): String {
        val path = if (register) "/auth/register" else "/auth/login"
        val payload = JSONObject().put("email", email).put("password", password)
        if (register && !displayName.isNullOrBlank()) {
            payload.put("display_name", displayName.trim())
        }
        return request(path, method = "POST", payload = payload) { body ->
            JSONObject(body).getString("access_token").also { token ->
                if (token.isBlank()) throw JSONException("Missing session token")
            }
        }
    }

    override suspend fun account(token: String): LearnerAccount =
        request("/me/account", token = token, decode = ::decodeLearnerAccount)

    override suspend fun updateDisplayName(token: String, displayName: String): LearnerAccount = request(
        "/me/account",
        method = "PATCH",
        token = token,
        payload = JSONObject().put("display_name", displayName.trim()),
        decode = ::decodeLearnerAccount,
    )

    override suspend fun changePassword(
        token: String,
        currentPassword: String,
        newPassword: String,
    ): ChangePasswordResult = request(
        "/me/password",
        method = "POST",
        token = token,
        payload = JSONObject()
            .put("current_password", currentPassword)
            .put("new_password", newPassword),
        decode = ::decodeChangePasswordResult,
    )

    override suspend fun logout(token: String) = request("/auth/logout", method = "POST", token = token) { Unit }

    suspend fun profile(token: String): LearningProfile? =
        request("/me/profile", token = token, decode = ::decodeProfile)

    suspend fun saveProfile(token: String, profile: LearningProfile): LearningProfile {
        val payload = JSONObject()
            .put("role_id", profile.roleId)
            .put("level", profile.level)
            .put("goal", profile.goal)
            .put("daily_minutes", profile.dailyMinutes)
            .put("preferences", profile.preferences)
        return request("/me/profile", method = "PUT", token = token, payload = payload) { body ->
            decodeProfile(body) ?: throw JSONException("Missing saved profile")
        }
    }

    suspend fun mastery(token: String): MasteryResponse =
        request("/me/mastery", token = token, decode = ::decodeMasteryResponse)

    suspend fun report(token: String): LearningReport =
        request("/me/report", token = token, decode = ::decodeLearningReport)

    suspend fun mistakes(
        token: String,
        skillId: String? = null,
        resolved: Boolean? = null,
    ): List<MistakeItem> {
        val params = buildList {
            if (!skillId.isNullOrBlank()) add("skill_id=${encodeSegment(skillId)}")
            if (resolved != null) add("resolved=$resolved")
        }
        val query = if (params.isEmpty()) "" else "?${params.joinToString("&")}"
        return request("/me/mistakes$query", token = token, decode = ::decodeMistakeItems)
    }

    suspend fun resolveMistake(token: String, mistakeId: String, resolved: Boolean): Boolean {
        val payload = JSONObject().put("resolved", resolved)
        return request(
            "/me/mistakes/${encodeSegment(mistakeId)}",
            method = "PATCH",
            token = token,
            payload = payload,
        ) { body ->
            JSONObject(body).optBoolean("resolved", resolved)
        }
    }

    suspend fun currentPlan(token: String): TrainingPlan? = request("/plans/current", token = token) { body ->
        JSONObject(body).optJSONObject("plan")?.let(::decodeTrainingPlan)
    }

    suspend fun recalculatePlan(
        token: String,
        dailyMinutes: Int? = null,
        reason: String? = null,
        roleId: String? = null,
        sourcePlanId: String? = null,
    ): TrainingPlan? {
        val payload = JSONObject()
        if (!roleId.isNullOrBlank()) payload.put("role_id", roleId.trim())
        if (!sourcePlanId.isNullOrBlank()) payload.put("source_plan_id", sourcePlanId.trim())
        if (dailyMinutes != null) payload.put("daily_minutes", dailyMinutes)
        if (!reason.isNullOrBlank()) payload.put("reason", reason.trim())
        return request("/plans/recalculate", method = "POST", token = token, payload = payload) { body ->
            JSONObject(body).optJSONObject("plan")?.let(::decodeTrainingPlan)
        }
    }

    suspend fun startNextRoundPlan(
        token: String,
        idempotencyKey: String,
        dailyMinutes: Int? = null,
        reason: String? = null,
        roleId: String? = null,
        sourcePlanId: String? = null,
    ): TrainingPlan? {
        val payload = JSONObject()
        if (!roleId.isNullOrBlank()) payload.put("role_id", roleId.trim())
        if (!sourcePlanId.isNullOrBlank()) payload.put("source_plan_id", sourcePlanId.trim())
        if (dailyMinutes != null) payload.put("daily_minutes", dailyMinutes)
        if (!reason.isNullOrBlank()) payload.put("reason", reason.trim())
        return request(
            "/plans/next-round",
            method = "POST",
            token = token,
            payload = payload,
            idempotencyKey = idempotencyKey,
        ) { body ->
            JSONObject(body).optJSONObject("plan")?.let(::decodeTrainingPlan)
        }
    }

    suspend fun updateTaskStatus(token: String, taskId: String, status: String): TrainingTask {
        val payload = JSONObject().put("status", status)
        return request("/tasks/${encodeSegment(taskId)}", method = "PATCH", token = token, payload = payload) { body ->
            val root = JSONObject(body)
            decodeTrainingTask(root.optJSONObject("task") ?: root)
        }
    }

    suspend fun cases(token: String? = null, roleId: String? = null): List<PracticalCaseSummary> {
        val query = if (roleId.isNullOrBlank()) "" else "?role_id=${encodeSegment(roleId)}"
        return request("/cases$query", token = token, decode = ::decodePracticalCases)
    }

    suspend fun startAttempt(
        token: String,
        kind: String,
        idempotencyKey: String,
        skillId: String? = null,
        taskId: String? = null,
        questionId: String? = null,
    ): TrainingAttempt {
        val payload = JSONObject().put("kind", kind)
        if (!skillId.isNullOrBlank()) payload.put("skill_id", skillId)
        if (!taskId.isNullOrBlank()) payload.put("task_id", taskId)
        if (!questionId.isNullOrBlank()) payload.put("question_id", questionId)
        return request(
            "/attempts",
            method = "POST",
            token = token,
            idempotencyKey = idempotencyKey,
            payload = payload,
            decode = ::decodeTrainingAttempt,
        )
    }

    suspend fun getAttempt(token: String, attemptId: String): TrainingAttempt =
        request("/attempts/${encodeSegment(attemptId)}", token = token, decode = ::decodeTrainingAttempt)

    suspend fun caseSubmissions(token: String, offset: Int, limit: Int): List<CaseSubmissionSummary> =
        request("/me/case-submissions?offset=$offset&limit=$limit", token = token) { body ->
            val items = JSONObject(body).getJSONArray("items")
            List(items.length()) { index ->
                val item = items.getJSONObject(index)
                CaseSubmissionSummary(
                    id = item.getString("id"),
                    submittedAt = item.getString("submitted_at"),
                    skillName = item.optNonBlankString("skill_name") ?: "实战案例",
                    gradingMode = item.optNonBlankString("grading_mode"),
                    score = item.optDouble("total_score").takeIf { it.isFinite() },
                    maxScore = item.optDouble("max_score").takeIf { it.isFinite() },
                )
            }
        }

    suspend fun submitAttempt(
        token: String,
        attemptId: String,
        idempotencyKey: String,
        answers: Map<String, String>,
    ): TrainingAttempt = request(
        "/attempts/${encodeSegment(attemptId)}/submit",
        method = "POST",
        token = token,
        idempotencyKey = idempotencyKey,
        payload = JSONObject().put("answers", JSONObject(answers)),
        readTimeoutMs = 45_000,
        decode = ::decodeTrainingAttempt,
    )

    suspend fun createRun(
        token: String,
        taskId: String,
        idempotencyKey: String,
        retryOfRunId: String? = null,
    ): AgentRunDetail {
        val payload = JSONObject()
        if (!retryOfRunId.isNullOrBlank()) payload.put("retry_of_run_id", retryOfRunId)
        return request(
            "/tasks/${encodeSegment(taskId)}/runs",
            method = "POST",
            token = token,
            idempotencyKey = idempotencyKey,
            payload = payload,
            decode = ::decodeAgentRunDetail,
        )
    }

    suspend fun getRun(token: String, runId: String): AgentRunDetail =
        request("/runs/${encodeSegment(runId)}", token = token, decode = ::decodeAgentRunDetail)

    fun streamRunEvents(
        token: String,
        runId: String,
        lastEventId: Int = 0,
    ): Flow<RunStreamEvent> = streamSse(
        path = "/runs/${encodeSegment(runId)}/events",
        method = "GET",
        token = token,
        lastEventId = lastEventId.takeIf { it > 0 },
    ) { parser, input ->
        var highestSeq = lastEventId
        var reachedTerminal = false
        val reader = input.bufferedReader(Charsets.UTF_8)
        while (true) {
            coroutineContext.ensureActive()
            val line = reader.readLine() ?: break
            val frame = parser.onLine(line) ?: continue
            if (frame.data.isBlank()) continue
            val dataObj = JSONObject(frame.data)
            val event = decodeAgentRunEvent(frame.event, frame.id, dataObj)
            if (event.seq > 0 && event.seq <= highestSeq) continue
            highestSeq = maxOf(highestSeq, event.seq)
            trySend(RunStreamEvent.Frame(event))
            if (frame.event in TERMINAL_RUN_EVENTS || event.status in TERMINAL_RUN_STATUSES) {
                reachedTerminal = true
            }
        }
        if (!reachedTerminal) {
            val tail = parser.finish()
            if (tail != null && tail.data.isNotBlank()) {
                val dataObj = JSONObject(tail.data)
                val event = decodeAgentRunEvent(tail.event, tail.id, dataObj)
                if (event.seq == 0 || event.seq > highestSeq) {
                    highestSeq = maxOf(highestSeq, event.seq)
                    trySend(RunStreamEvent.Frame(event))
                    if (tail.event in TERMINAL_RUN_EVENTS || event.status in TERMINAL_RUN_STATUSES) {
                        reachedTerminal = true
                    }
                }
            }
        }
        trySend(RunStreamEvent.End(highestSeq, reachedTerminal))
    }

    suspend fun getResource(token: String, resourceId: String): LearningResourceDetail =
        request("/resources/${encodeSegment(resourceId)}", token = token, decode = ::decodeLearningResourceDetail)

    suspend fun getSourceChunk(token: String, chunkId: Int): SourceChunkDetail =
        request("/sources/$chunkId", token = token, decode = ::decodeSourceChunkDetail)

    suspend fun createConversation(
        token: String,
        roleId: String? = null,
        title: String? = null,
    ): TutorConversation {
        val payload = JSONObject()
        if (!roleId.isNullOrBlank()) payload.put("role_id", roleId)
        if (!title.isNullOrBlank()) payload.put("title", title)
        return request("/conversations", method = "POST", token = token, payload = payload) { body ->
            decodeTutorConversation(JSONObject(body))
        }
    }

    suspend fun listConversations(token: String): List<TutorConversation> =
        request("/conversations", token = token, decode = ::decodeTutorConversations)

    suspend fun tutorContext(token: String, roleId: String? = null): TutorContextSummary {
        val cleanRole = roleId?.trim().orEmpty()
        val query = if (cleanRole.isNotEmpty()) "?role_id=${encodeSegment(cleanRole)}" else ""
        return request("/me/tutor-context$query", token = token, decode = ::decodeTutorContext)
    }

    suspend fun getMessages(token: String, conversationId: String): List<TutorMessage> =
        request("/conversations/${encodeSegment(conversationId)}/messages", token = token, decode = ::decodeTutorMessages)

    fun streamTutorMessage(
        token: String,
        conversationId: String,
        clientMessageId: String,
        content: String,
    ): Flow<TutorStreamEvent> = streamSse(
        path = "/conversations/${encodeSegment(conversationId)}/messages",
        method = "POST",
        token = token,
        payload = JSONObject()
            .put("client_message_id", clientMessageId)
            .put("content", content),
    ) { parser, input ->
        val reader = input.bufferedReader(Charsets.UTF_8)
        while (true) {
            coroutineContext.ensureActive()
            val line = reader.readLine() ?: break
            val frame = parser.onLine(line) ?: continue
            if (dispatchTutorFrame(frame) { ev -> if (trySend(ev).isFailure) Unit }) {
                return@streamSse
            }
        }
        parser.finish()?.let { dispatchTutorFrame(it) { ev -> if (trySend(ev).isFailure) Unit } }
    }

    private fun dispatchTutorFrame(
        frame: SseFrame,
        emit: (TutorStreamEvent) -> Unit,
    ): Boolean {
        if (frame.data.isBlank()) return false
        return when (frame.event) {
            "meta" -> {
                emit(decodeTutorMetaEvent(frame.data))
                false
            }
            "delta" -> {
                val text = JSONObject(frame.data).optString("text", "")
                if (text.isNotEmpty()) emit(TutorStreamEvent.Delta(text))
                false
            }
            "done" -> {
                emit(decodeTutorDoneEvent(frame.data))
                true
            }
            "error" -> {
                emit(decodeTutorErrorEvent(frame.data))
                true
            }
            else -> false
        }
    }

    private fun <T> streamSse(
        path: String,
        method: String,
        token: String,
        lastEventId: Int? = null,
        payload: JSONObject? = null,
        consume: suspend kotlinx.coroutines.channels.ProducerScope<T>.(SseLineParser, InputStream) -> Unit,
    ): Flow<T> = callbackFlow {
        val connectionRef = AtomicReference<HttpURLConnection?>(null)
        val job = launch(Dispatchers.IO) {
            try {
                val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    instanceFollowRedirects = false
                    connectTimeout = 6_000
                    readTimeout = 45_000
                    setRequestProperty("Accept", "text/event-stream")
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("Authorization", "Bearer $token")
                    if (lastEventId != null && lastEventId > 0) {
                        setRequestProperty("Last-Event-ID", lastEventId.toString())
                    }
                    if (payload != null) {
                        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setFixedLengthStreamingMode(bytes.size)
                        outputStream.use { it.write(bytes) }
                    }
                }
                connectionRef.set(connection)
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_NO_CONTENT) {
                    close()
                    return@launch
                }
                if (code !in 200..299) {
                    val errorBody = runCatching {
                        connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    }.getOrDefault("")
                    val parsed = parseApiError(code, errorBody, path, hasToken = true)
                    close(CareerPilotApiException(parsed.message, code, parsed.code, parsed.messageId))
                    return@launch
                }
                val parser = SseLineParser(lastEventId?.toString())
                connection.inputStream.use { input ->
                    consume(parser, input)
                }
                close()
            } catch (_: IOException) {
                close(CareerPilotApiException("流式连接中断，请检查网络后重试"))
            } catch (_: JSONException) {
                close(CareerPilotApiException("服务端流式数据格式异常"))
            } catch (throwable: Throwable) {
                close(throwable)
            } finally {
                try {
                    connectionRef.getAndSet(null)?.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        awaitClose {
            job.cancel()
            try {
                connectionRef.getAndSet(null)?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun <T> request(
        path: String,
        method: String = "GET",
        token: String? = null,
        payload: JSONObject? = null,
        idempotencyKey: String? = null,
        readTimeoutMs: Int = 15_000,
        decode: (String) -> T,
    ): T = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(baseUrl + path)
            val request = url.openConnection() as HttpURLConnection
            connection = request
            val useSocketPatch = try {
                request.requestMethod = method
                false
            } catch (error: ProtocolException) {
                if (method == "PATCH") true else throw error
            }

            val (code, body) = if (useSocketPatch) {
                request.disconnect()
                connection = null
                sendPatchViaSocket(url, token, payload, idempotencyKey)
            } else {
                request.instanceFollowRedirects = false
                request.connectTimeout = 5_000
                request.readTimeout = readTimeoutMs
                request.setRequestProperty("Accept", "application/json")
                if (token != null) request.setRequestProperty("Authorization", "Bearer $token")
                if (idempotencyKey != null) request.setRequestProperty("Idempotency-Key", idempotencyKey)
                if (payload != null) {
                    val bytes = payload.toString().toByteArray(Charsets.UTF_8)
                    request.doOutput = true
                    request.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    request.setFixedLengthStreamingMode(bytes.size)
                    request.outputStream.use { it.write(bytes) }
                }
                val responseCode = request.responseCode
                val responseBody = when {
                    responseCode == HttpURLConnection.HTTP_NO_CONTENT -> ""
                    responseCode in 200..299 ->
                        request.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    else -> runCatching {
                        request.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    }.getOrDefault("")
                }
                responseCode to responseBody
            }

            if (code !in 200..299) {
                val parsed = parseApiError(code, body, path, hasToken = token != null)
                throw CareerPilotApiException(parsed.message, code, parsed.code, parsed.messageId)
            }
            decode(body)
        } catch (apiError: CareerPilotApiException) {
            throw apiError
        } catch (_: SocketTimeoutException) {
            throw CareerPilotApiException(
                message = "请求超时，暂未收到服务端响应",
                status = null,
                errorCode = API_ERROR_NETWORK_TIMEOUT,
            )
        } catch (_: EOFException) {
            throw CareerPilotApiException(
                message = "请求超时，暂未收到服务端响应",
                status = null,
                errorCode = API_ERROR_NETWORK_TIMEOUT,
            )
        } catch (ioError: IOException) {
            val isTimeoutLike = ioError.message?.let { msg ->
                msg.contains("unexpected end of file", ignoreCase = true) ||
                    msg.contains("connection reset", ignoreCase = true)
            } == true
            throw CareerPilotApiException(
                message = if (isTimeoutLike) {
                    "请求超时，暂未收到服务端响应"
                } else {
                    "无法连接服务，请检查网络和 API 地址"
                },
                status = null,
                errorCode = if (isTimeoutLike) API_ERROR_NETWORK_TIMEOUT else API_ERROR_NETWORK,
            )
        } catch (_: JSONException) {
            throw CareerPilotApiException("服务返回了无法读取的数据")
        } finally {
            connection?.disconnect()
        }
    }

    /** Fallback HTTP/1.1 PATCH over Socket/SSLSocket for runtimes whose HttpURLConnection rejects PATCH. */
    private fun sendPatchViaSocket(
        url: URL,
        token: String?,
        payload: JSONObject?,
        idempotencyKey: String?,
    ): Pair<Int, String> {
        val host = url.host
        val port = if (url.port != -1) url.port else url.defaultPort
        val target = url.file.ifEmpty { "/" }
        val hostHeader = if (url.port != -1) "$host:$port" else host
        val bodyBytes = payload?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)

        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(host, port), 5_000)
        rawSocket.soTimeout = 15_000
        val socket: Socket = if (url.protocol.equals("https", ignoreCase = true)) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(rawSocket, host, port, true) as SSLSocket
            val params = ssl.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = params
            ssl.startHandshake()
            ssl
        } else {
            rawSocket
        }

        return socket.use { sock ->
            val headerBuilder = StringBuilder()
                .append("PATCH ").append(target).append(" HTTP/1.1\r\n")
                .append("Host: ").append(hostHeader).append("\r\n")
                .append("Accept: application/json\r\n")
                .append("Accept-Encoding: identity\r\n")
                .append("Connection: close\r\n")
            if (token != null) headerBuilder.append("Authorization: Bearer ").append(token).append("\r\n")
            if (idempotencyKey != null) headerBuilder.append("Idempotency-Key: ").append(idempotencyKey).append("\r\n")
            if (payload != null) {
                headerBuilder
                    .append("Content-Type: application/json; charset=utf-8\r\n")
                    .append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            }
            headerBuilder.append("\r\n")

            val out = sock.getOutputStream()
            out.write(headerBuilder.toString().toByteArray(Charsets.US_ASCII))
            if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
            out.flush()

            val input = BufferedInputStream(sock.getInputStream())
            val statusLine = readHttpLine(input) ?: throw IOException("Empty HTTP response")
            val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Invalid HTTP status line")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readHttpLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            if (statusCode == HttpURLConnection.HTTP_NO_CONTENT) {
                return@use statusCode to ""
            }
            val rawBody = when {
                headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
                    readChunkedBody(input)
                headers["content-length"] != null -> {
                    val length = headers["content-length"]!!.toIntOrNull() ?: 0
                    readExactBytes(input, length)
                }
                else -> input.readBytes()
            }
            statusCode to rawBody.toString(Charsets.UTF_8)
        }
    }

    private companion object {
        val TERMINAL_RUN_EVENTS = setOf("done", "error")
        val TERMINAL_RUN_STATUSES = setOf("published", "failed", "interrupted", "rejected")
    }
}
