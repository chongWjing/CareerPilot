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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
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

internal class SseLineParser(initialLastEventId: String? = null) {
    private var currentId: String? = null
    private var currentEvent: String? = null
    private val dataLines = mutableListOf<String>()
    var lastEventId: String? = initialLastEventId
        private set

    fun onLine(rawLine: String): SseFrame? {
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) {
            return flush()
        }
        if (line.startsWith(':')) {
            return null
        }
        val colonIndex = line.indexOf(':')
        val field: String
        val value: String
        if (colonIndex == -1) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colonIndex)
            val afterColon = line.substring(colonIndex + 1)
            value = if (afterColon.startsWith(" ")) afterColon.substring(1) else afterColon
        }
        when (field) {
            "id" -> if ('\u0000' !in value) {
                currentId = value
                lastEventId = value
            }
            "event" -> currentEvent = value
            "data" -> dataLines += value
        }
        return null
    }

    fun finish(): SseFrame? = flush()

    private fun flush(): SseFrame? {
        val hadData = dataLines.isNotEmpty()
        val frame = if (hadData) {
            SseFrame(
                id = currentId,
                event = currentEvent?.takeIf { it.isNotBlank() } ?: "message",
                data = dataLines.joinToString("\n"),
            )
        } else {
            null
        }
        currentId = null
        currentEvent = null
        dataLines.clear()
        return frame
    }
}

internal fun parseApiError(
    status: Int,
    body: String,
    path: String,
    hasToken: Boolean,
): ApiErrorPayload {
    var code: String? = null
    var messageId: String? = null
    var serverMessage: String? = null

    if (body.isNotBlank()) {
        try {
            val obj = JSONObject(body)
            code = obj.optString("code").takeIf { it.isNotBlank() }
            messageId = obj.optString("message_id").takeIf { it.isNotBlank() }
                ?: obj.optJSONObject("detail")?.optString("message_id")?.takeIf { it.isNotBlank() }

            serverMessage = obj.optString("message").takeIf { it.isNotBlank() }
                ?: extractDetailMessage(obj.opt("detail"))
        } catch (_: JSONException) {
            // Fall back to default status message
        }
    }

    val fallback = when (status) {
        401 -> if (!hasToken) "邮箱或密码不正确" else "登录已失效，请重新登录"
        404 -> "没有找到所请求的数据"
        409 -> if (path == "/auth/register") "该邮箱已注册，可直接登录" else "操作发生冲突，请稍后重试"
        422 -> "请检查填写的内容"
        429 -> "操作过于频繁，请稍后重试"
        else -> "服务暂不可用（HTTP $status）"
    }
    return ApiErrorPayload(
        message = serverMessage ?: fallback,
        code = code,
        messageId = messageId,
    )
}

private fun extractDetailMessage(detail: Any?): String? = when (detail) {
    is String -> detail.takeIf { it.isNotBlank() }
    is JSONObject -> detail.optString("message").takeIf { it.isNotBlank() }
        ?: detail.optString("detail").takeIf { it.isNotBlank() }
    is JSONArray -> {
        val parts = (0 until detail.length()).mapNotNull { index ->
            val item = detail.opt(index)
            when (item) {
                is JSONObject -> item.optString("msg").takeIf { it.isNotBlank() }
                is String -> item.takeIf { it.isNotBlank() }
                else -> null
            }
        }
        parts.joinToString("；").takeIf { it.isNotBlank() }
    }
    else -> null
}

internal fun decodeTrainingTask(task: JSONObject): TrainingTask {
    val skillName = task.optString("skill_name", "")
    val title = task.optString("title", "").ifBlank { skillName }
    return TrainingTask(
        id = task.optString("id", ""),
        day = task.optInt("day", 1),
        skillId = task.optString("skill_id", ""),
        skillName = skillName,
        taskType = task.optString("task_type", "study").ifBlank { "study" },
        title = title,
        activity = task.optString("activity", ""),
        minutes = task.optInt("minutes", 0),
        difficulty = task.optString("difficulty", "medium").ifBlank { "medium" },
        sourcePath = task.optNonBlankString("source_path"),
        status = task.optString("status", "pending").ifBlank { "pending" },
    )
}

internal fun decodeTrainingPlan(plan: JSONObject): TrainingPlan = TrainingPlan(
    id = plan.optString("id", ""),
    roleId = plan.optString("role_id", ""),
    version = plan.optInt("version", 1),
    dailyMinutes = plan.getInt("daily_minutes"),
    replanReason = plan.optString("replan_reason", ""),
    tasks = plan.optJSONArray("tasks")?.objects(::decodeTrainingTask).orEmpty(),
)

internal fun decodeRubricList(array: JSONArray?): List<RubricItem> = array?.objects { item ->
    RubricItem(
        criterion = item.optString("criterion", ""),
        maxScore = item.optInt("max_score", 0),
        guidance = item.optString("guidance", ""),
    )
}.orEmpty()

internal fun decodePracticalCases(body: String): List<PracticalCaseSummary> {
    val root = JSONObject(body)
    return root.optJSONArray("items")?.objects { item ->
        PracticalCaseSummary(
            id = item.getString("id"),
            roleId = item.optString("role_id", ""),
            skillId = item.optString("skill_id", ""),
            skillName = item.optString("skill_name", ""),
            difficulty = item.optString("difficulty", "medium"),
            prompt = item.getString("prompt"),
            rubric = decodeRubricList(item.optJSONArray("rubric")),
            sourcePath = item.optNonBlankString("source_path"),
        )
    }.orEmpty()
}

internal fun decodeTrainingAttempt(body: String): TrainingAttempt {
    val response = JSONObject(body)
    return TrainingAttempt(
        id = response.getString("id"),
        roleId = response.optString("role_id", ""),
        kind = response.optString("kind", "diagnostic").ifBlank { "diagnostic" },
        taskId = response.optNonBlankString("task_id"),
        status = response.optString("status", "in_progress"),
        questions = response.optJSONArray("questions")?.objects { question ->
            AttemptQuestion(
                id = question.getString("id"),
                prompt = question.getString("prompt"),
                skillId = question.optString("skill_id", ""),
                skillName = question.optString("skill_name", ""),
                difficulty = question.optString("difficulty", ""),
                sourcePath = question.optNonBlankString("source_path"),
                options = question.optJSONArray("options")?.objects { option ->
                    AttemptOption(option.getString("id"), option.getString("text"))
                }.orEmpty(),
                rubric = decodeRubricList(question.optJSONArray("rubric")),
            )
        }.orEmpty(),
        result = response.optJSONObject("result")?.let(::decodeAttemptResult),
    )
}

internal fun decodeAttemptResult(result: JSONObject): AttemptResult {
    val suggestionsList = mutableListOf<String>()
    val suggestionsJson = result.opt("suggestions") ?: result.opt("improvement_suggestions")
    when (suggestionsJson) {
        is JSONArray -> {
            for (i in 0 until suggestionsJson.length()) {
                val value = suggestionsJson.optString(i).trim()
                if (value.isNotEmpty()) suggestionsList += value
            }
        }
        is String -> if (suggestionsJson.isNotBlank()) suggestionsList += suggestionsJson.trim()
    }

    val breakdown = result.optJSONArray("rubric_breakdown")?.objects { item ->
        RubricBreakdownItem(
            criterion = item.optString("criterion", ""),
            score = item.optDouble("score", 0.0),
            maxScore = item.optDouble("max_score", 0.0),
            comment = item.optString("comment").ifBlank {
                item.optString("feedback").ifBlank { item.optString("reason", "") }
            },
        )
    }.orEmpty()

    return AttemptResult(
        correct = result.optInt("correct", 0),
        total = result.optInt("total", 0),
        score = if (result.has("score") && !result.isNull("score")) result.optDouble("score") else null,
        skills = result.optJSONArray("skills")?.objects { skill ->
            AttemptSkillResult(
                skillId = skill.optString("skill_id", ""),
                skillName = skill.optString("skill_name", ""),
                correct = skill.optInt("correct", 0),
                total = skill.optInt("total", 0),
                score = if (skill.has("score") && !skill.isNull("score")) skill.optDouble("score") else null,
            )
        }.orEmpty(),
        plan = result.optJSONObject("plan")?.let(::decodeTrainingPlan),
        errorFocus = result.optJSONArray("error_focus")?.objects { focus ->
            val tag = focus.optString("tag", "")
            val count = focus.optInt("count", 0)
            if (count > 0) "$tag（$count 次）" else tag
        }?.filter(String::isNotBlank).orEmpty(),
        feedback = result.optJSONArray("feedback")?.objects { fb ->
            val tags = fb.optJSONArray("error_tags")?.strings().orEmpty()
            AttemptFeedback(
                questionId = fb.optString("question_id", ""),
                selectedOptionId = fb.optString("selected_option_id", ""),
                correctOptionId = fb.optString("correct_option_id", ""),
                correct = fb.optBoolean("correct", false),
                explanation = fb.optString("explanation", ""),
                errorTags = tags,
            )
        }.orEmpty(),
        rubricBreakdown = breakdown,
        totalScore = if (result.has("total_score") && !result.isNull("total_score")) {
            result.optDouble("total_score")
        } else null,
        maxScore = if (result.has("max_score") && !result.isNull("max_score")) {
            result.optDouble("max_score")
        } else null,
        suggestions = suggestionsList,
        gradingMode = result.optNonBlankString("grading_mode"),
        reviewNotice = result.optNonBlankString("review_notice"),
    )
}

internal fun decodeMasteryItem(item: JSONObject): SkillMasteryItem = SkillMasteryItem(
    skillId = item.getString("skill_id"),
    skillName = item.optString("skill_name", item.getString("skill_id")),
    score = item.getDouble("score"),
    targetMastery = item.optDouble("target_mastery", 0.8),
    weight = item.optDouble("weight", 1.0),
    sampleCount = item.optInt("sample_count", 0),
    confidence = item.optString("confidence", "low"),
    updatedAt = item.optString("updated_at", ""),
)

internal fun decodeMasteryResponse(body: String): MasteryResponse {
    val root = JSONObject(body)
    return MasteryResponse(
        roleId = root.optString("role_id", ""),
        items = root.optJSONArray("items")?.objects(::decodeMasteryItem).orEmpty(),
    )
}

internal fun decodeLearningReport(body: String): LearningReport {
    val root = JSONObject(body)
    return LearningReport(
        roleId = root.optString("role_id", ""),
        mastery = root.optJSONArray("mastery")?.objects(::decodeMasteryItem).orEmpty(),
        changes = root.optJSONArray("changes")?.objects { item ->
            MasteryChangeItem(
                id = item.optString("id", ""),
                skillId = item.optString("skill_id", ""),
                skillName = item.optString("skill_name", ""),
                sourceType = item.optString("source_type", ""),
                beforeScore = item.optDouble("before_score", 0.0),
                afterScore = item.optDouble("after_score", 0.0),
                reason = item.optString("reason", ""),
                createdAt = item.optString("created_at", ""),
            )
        }.orEmpty(),
        planHistory = root.optJSONArray("plan_history")?.objects { item ->
            PlanHistoryItem(
                id = item.optString("id", ""),
                version = item.optInt("version", 1),
                dailyMinutes = item.optInt("daily_minutes", 0),
                active = item.optBoolean("active", false),
                replanReason = item.optString("replan_reason", ""),
                createdAt = item.optString("created_at", ""),
            )
        }.orEmpty(),
        completedTasks = root.optInt("completed_tasks", 0),
        totalTasks = root.optInt("total_tasks", 0),
    )
}

internal fun decodeMistakeItems(body: String): List<MistakeItem> {
    val root = JSONObject(body)
    return root.optJSONArray("items")?.objects { item ->
        val resolved = item.optBoolean("resolved", false)
        MistakeItem(
            id = item.getString("id"),
            skillId = item.optString("skill_id", ""),
            skillName = item.optString("skill_name", ""),
            questionId = item.optString("question_id", ""),
            prompt = item.optString("prompt", ""),
            selectedAnswer = item.optString("selected_answer", ""),
            correctAnswer = item.optString("correct_answer", ""),
            explanation = item.optString("explanation", ""),
            errorTags = item.optJSONArray("error_tags")?.strings().orEmpty(),
            resolved = resolved,
            createdAt = item.optString("created_at", ""),
            stabilityDays = item.optDouble("stability_days", 0.4),
            difficulty = item.optDouble("difficulty", 5.5),
            retrievability = item.optDouble("retrievability", 1.0),
            reps = item.optInt("reps", 0),
            lapses = item.optInt("lapses", 1),
            nextReviewAt = item.optNonBlankString("next_review_at"),
            dueForReview = item.optBoolean("due_for_review", !resolved),
        )
    }.orEmpty()
}

internal fun decodeTutorContext(body: String): TutorContextSummary {
    val root = JSONObject(body)
    val weakSkills = root.optJSONArray("weak_skills")?.objects { item ->
        TutorContextWeakSkill(
            skillId = item.optString("skill_id", ""),
            skillName = item.optString("skill_name", ""),
            score = item.optDouble("score", 0.0),
            targetMastery = item.optDouble("target_mastery", 0.8),
        )
    }.orEmpty()
    return TutorContextSummary(
        roleId = root.optString("role_id", ""),
        weakSkills = weakSkills,
        errorFocus = root.optJSONArray("error_focus")?.strings().orEmpty(),
        dueMistakeCount = root.optInt("due_mistake_count", 0),
        nextTaskTitle = root.optJSONObject("next_task")?.optNonBlankString("title"),
        suggestedPrompts = root.optJSONArray("suggested_prompts")?.strings().orEmpty(),
    )
}

internal fun decodeAgentRunEvent(
    eventKind: String,
    frameId: String?,
    dataObj: JSONObject,
    createdAt: String? = null,
): AgentRunEvent {
    val payload = dataObj.optJSONObject("data") ?: dataObj
    val seq = dataObj.optInt("seq", frameId?.toIntOrNull() ?: 0)
    return AgentRunEvent(
        seq = seq,
        kind = eventKind.ifBlank { dataObj.optString("kind", "progress") },
        stage = payload.optString("stage", dataObj.optString("stage", "")),
        status = payload.optString("status", dataObj.optString("status", "")),
        reworkCount = payload.optInt("rework_count", dataObj.optInt("rework_count", 0)),
        message = payload.optNonBlankString("message")
            ?: payload.optNonBlankString("reason")
            ?: payload.optNonBlankString("detail"),
        resourceId = payload.optNonBlankString("resource_id") ?: dataObj.optNonBlankString("resource_id"),
        errorMessage = payload.optNonBlankString("error_message") ?: dataObj.optNonBlankString("error_message"),
        createdAt = createdAt ?: dataObj.optNonBlankString("created_at"),
    )
}

internal fun decodeAgentRunDetail(body: String): AgentRunDetail {
    val root = JSONObject(body)
    val events = root.optJSONArray("events")?.objects { item ->
        decodeAgentRunEvent(
            eventKind = item.optString("kind", "progress"),
            frameId = null,
            dataObj = item,
            createdAt = item.optNonBlankString("created_at"),
        )
    }.orEmpty()
    val resourceId = root.optNonBlankString("resource_id")
        ?: root.optJSONObject("result_summary")?.optNonBlankString("resource_id")
        ?: events.lastOrNull { it.resourceId != null }?.resourceId
    val maxSeq = events.maxOfOrNull { it.seq } ?: root.optInt("last_event_id", 0)
    val summaryText = root.optJSONObject("result_summary")?.toString(2)
    return AgentRunDetail(
        runId = root.optNonBlankString("run_id") ?: root.optString("id", ""),
        taskId = root.optString("task_id", ""),
        status = root.optString("status", "queued"),
        stage = root.optString("stage", ""),
        reworkCount = root.optInt("rework_count", 0),
        resourceId = resourceId,
        errorMessage = root.optNonBlankString("error_message"),
        resultSummaryText = summaryText,
        events = events,
        lastEventId = maxSeq,
    )
}

internal fun decodeCitations(array: JSONArray?): List<CitationItem> = array?.objectsIndexed { index, item ->
    CitationItem(
        id = item.optString("id", "${index + 1}"),
        citationIndex = item.optInt("citation_index", index + 1),
        chunkId = if (item.has("chunk_id") && !item.isNull("chunk_id")) item.optInt("chunk_id") else null,
        sourcePath = item.optString("source_path", ""),
        title = item.optString("title", ""),
        heading = item.optString("heading", ""),
        startLine = item.optInt("start_line", 0),
        snippet = item.optString("snippet", item.optString("text", "")),
    )
}.orEmpty()

internal fun decodeLearningResourceDetail(body: String): LearningResourceDetail {
    val root = JSONObject(body)
    val exerciseRaw = root.opt("exercise_json")
    val exerciseText = when (exerciseRaw) {
        is JSONObject -> exerciseRaw.toString(2)
        is JSONArray -> exerciseRaw.toString(2)
        is String -> exerciseRaw
        else -> ""
    }
    val reviewRaw = root.opt("review_report")
    val reviewText = when (reviewRaw) {
        is JSONObject -> reviewRaw.toString(2)
        is JSONArray -> reviewRaw.toString(2)
        is String -> reviewRaw
        else -> ""
    }
    return LearningResourceDetail(
        id = root.getString("id"),
        runId = root.optString("run_id", ""),
        title = root.optString("title", "学习资源"),
        lectureMarkdown = root.optString("lecture_markdown", ""),
        caseGuideMarkdown = root.optString("case_guide_markdown", ""),
        exerciseJsonText = exerciseText,
        reviewReportText = reviewText,
        published = root.optBoolean("published", false),
        manualReviewNote = root.optNonBlankString("manual_review_note"),
        citations = decodeCitations(root.optJSONArray("citations")),
    )
}

internal fun decodeSourceChunkDetail(body: String): SourceChunkDetail {
    val root = JSONObject(body)
    return SourceChunkDetail(
        chunkId = root.optInt("chunk_id", root.optInt("id", 0)),
        documentId = if (root.has("document_id") && !root.isNull("document_id")) root.optInt("document_id") else null,
        sourcePath = root.optString("source_path", ""),
        title = root.optString("title", ""),
        heading = root.optString("heading", ""),
        startLine = root.optInt("start_line", 0),
        text = root.optString("text").ifBlank { root.optString("snippet", "") },
        contentSha256 = root.optNonBlankString("content_sha256"),
    )
}

internal fun decodeTutorConversation(obj: JSONObject): TutorConversation = TutorConversation(
    id = obj.getString("id"),
    roleId = obj.optString("role_id", ""),
    title = obj.optString("title", "新对话").ifBlank { "新对话" },
    createdAt = obj.optString("created_at", ""),
    updatedAt = obj.optString("updated_at", ""),
)

internal fun decodeTutorConversations(body: String): List<TutorConversation> {
    val trimmed = body.trim()
    val array = if (trimmed.startsWith("[")) {
        JSONArray(trimmed)
    } else {
        JSONObject(trimmed).optJSONArray("items") ?: JSONArray()
    }
    return array.objects(::decodeTutorConversation)
}

internal fun decodeTutorMessages(body: String): List<TutorMessage> {
    val trimmed = body.trim()
    val array = if (trimmed.startsWith("[")) {
        JSONArray(trimmed)
    } else {
        JSONObject(trimmed).optJSONArray("items") ?: JSONArray()
    }
    return array.objects { item ->
        TutorMessage(
            id = item.optString("id", ""),
            conversationId = item.optString("conversation_id", ""),
            clientMessageId = item.optString("client_message_id", ""),
            role = item.optString("role", "assistant"),
            content = item.optString("content", ""),
            citations = decodeCitations(item.optJSONArray("citations")),
            retrievalMode = item.optNonBlankString("retrieval_mode"),
            status = item.optString("status", "completed"),
            errorDetail = item.optNonBlankString("error_detail"),
            createdAt = item.optString("created_at", ""),
        )
    }
}

internal fun decodeTutorMetaEvent(data: String): TutorStreamEvent.Meta {
    val obj = JSONObject(data)
    return TutorStreamEvent.Meta(
        conversationId = obj.optString("conversation_id", ""),
        messageId = obj.optString("message_id", ""),
        clientMessageId = obj.optString("client_message_id", ""),
        retrievalMode = obj.optNonBlankString("retrieval_mode"),
        citations = decodeCitations(obj.optJSONArray("citations")),
    )
}

internal fun decodeTutorDoneEvent(data: String): TutorStreamEvent.Done {
    val obj = JSONObject(data)
    return TutorStreamEvent.Done(
        messageId = obj.optString("message_id", ""),
        status = obj.optString("status", "completed"),
        citations = decodeCitations(obj.optJSONArray("citations")),
    )
}

internal fun decodeTutorErrorEvent(data: String): TutorStreamEvent.Error {
    val obj = JSONObject(data)
    return TutorStreamEvent.Error(
        code = obj.optNonBlankString("code"),
        message = obj.optString("message", "助教生成失败"),
    )
}

internal fun decodeRoleList(body: String): List<RoleSummary> {
    val array = JSONArray(body)
    return List(array.length()) { index ->
        val role = array.getJSONObject(index)
        RoleSummary(
            id = role.getString("id"),
            name = role.getString("name"),
            isCustom = role.optBoolean("is_custom", false),
            sourceType = role.optString("source_type", "official").ifBlank { "official" },
        )
    }
}

internal fun decodeCustomRolePreview(body: String): CustomRolePreviewResult {
    val root = JSONObject(body)
    val skills = root.optJSONArray("skills")?.objects { item ->
        CustomSkillDraft(
            name = item.getString("name"),
            weight = item.optDouble("weight", 1.0),
            targetMastery = item.optDouble("target_mastery", 0.8),
            rationale = item.optString("rationale", ""),
        )
    }.orEmpty()
    return CustomRolePreviewResult(
        roleName = root.optString("role_name", ""),
        summary = root.optString("summary", ""),
        jdHighlights = root.optJSONArray("jd_highlights")?.strings().orEmpty(),
        skills = skills,
    )
}

internal fun decodeCustomRoleCreate(body: String): CustomRoleCreateResult {
    val root = JSONObject(body)
    val roleObj = root.getJSONObject("role")
    val role = RoleSummary(
        id = roleObj.getString("id"),
        name = roleObj.getString("name"),
        isCustom = roleObj.optBoolean("is_custom", true),
        sourceType = roleObj.optString("source_type", "custom").ifBlank { "custom" },
    )
    val skills = root.optJSONArray("skills")?.objects { skill ->
        SkillSummary(
            id = skill.optString("id", ""),
            name = skill.getString("name"),
            weight = skill.optDouble("weight", 1.0),
            targetMastery = skill.optDouble("target_mastery", 0.8),
        )
    }.orEmpty()
    return CustomRoleCreateResult(
        role = role,
        skills = skills,
        questionCount = root.optInt("question_count", 0),
        documentCount = root.optInt("document_count", 0),
        switchedProfile = root.optBoolean("switched_profile", false),
    )
}

internal fun decodeJdMatchResult(body: String): JdMatchResult {
    val root = JSONObject(body)
    val gaps = root.optJSONArray("skill_gaps")?.objects { item ->
        JdSkillGapItem(
            skillId = item.optString("skill_id", ""),
            skillName = item.optString("skill_name", ""),
            currentScore = item.optDouble("current_score", 0.0),
            targetMastery = item.optDouble("target_mastery", 0.8),
            jdPriority = item.optString("jd_priority", "medium").ifBlank { "medium" },
            matchedPoints = item.optJSONArray("matched_points")?.strings().orEmpty(),
            gapPoints = item.optJSONArray("gap_points")?.strings().orEmpty(),
        )
    }.orEmpty()
    return JdMatchResult(
        roleId = root.optString("role_id", ""),
        roleName = root.optString("role_name", ""),
        overallMatchScore = root.optInt("overall_match_score", 0),
        summary = root.optString("summary", ""),
        recommendedFocus = root.optString("recommended_focus", ""),
        skillGaps = gaps,
        plan = root.optJSONObject("plan")?.let(::decodeTrainingPlan),
    )
}

internal class CareerPilotApi(private val baseUrl: String) {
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
    ): JdMatchResult {
        val payload = JSONObject()
            .put("jd_text", jdText)
            .put("apply_replan", applyReplan)
        if (!roleId.isNullOrBlank()) payload.put("role_id", roleId)
        if (dailyMinutes != null) payload.put("daily_minutes", dailyMinutes)
        return request(
            "/me/jd-match",
            method = "POST",
            token = token,
            payload = payload,
            readTimeoutMs = 45_000,
            decode = ::decodeJdMatchResult,
        )
    }

    suspend fun isLive(): Boolean = request("/health/live") { body ->
        JSONObject(body).getString("status") == "ok"
    }

    suspend fun authenticate(email: String, password: String, register: Boolean): String {
        val path = if (register) "/auth/register" else "/auth/login"
        val payload = JSONObject().put("email", email).put("password", password)
        return request(path, method = "POST", payload = payload) { body ->
            JSONObject(body).getString("access_token").also { token ->
                if (token.isBlank()) throw JSONException("Missing session token")
            }
        }
    }

    suspend fun logout(token: String) = request("/auth/logout", method = "POST", token = token) { Unit }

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
    ): TrainingPlan? {
        val payload = JSONObject()
        if (dailyMinutes != null) payload.put("daily_minutes", dailyMinutes)
        if (!reason.isNullOrBlank()) payload.put("reason", reason.trim())
        return request("/plans/recalculate", method = "POST", token = token, payload = payload) { body ->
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
                break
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

    private fun decodeProfile(body: String): LearningProfile? {
        val response = JSONObject(body)
        if (response.has("profile") && response.isNull("profile")) return null
        val profile = response.getJSONObject("profile")
        return LearningProfile(
            roleId = profile.getString("role_id"),
            level = profile.getString("level"),
            goal = profile.getString("goal"),
            dailyMinutes = profile.getInt("daily_minutes"),
            preferences = profile.optString("preferences"),
        )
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
        } catch (_: IOException) {
            throw CareerPilotApiException("无法连接服务，请检查网络和 API 地址")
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
        val TERMINAL_RUN_STATUSES = setOf("published", "failed", "interrupted")
    }
}

private fun encodeSegment(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

private fun JSONObject.optNonBlankString(name: String): String? {
    if (!has(name) || isNull(name)) return null
    return optString(name).takeIf { it.isNotBlank() }
}

private fun <T> JSONArray.objects(decode: (JSONObject) -> T): List<T> =
    List(length()) { decode(getJSONObject(it)) }

private fun <T> JSONArray.objectsIndexed(decode: (Int, JSONObject) -> T): List<T> =
    List(length()) { decode(it, getJSONObject(it)) }

private fun JSONArray.strings(): List<String> =
    List(length()) { optString(it, "") }.filter(String::isNotBlank)

private fun readHttpLine(input: InputStream): String? {
    val buffer = ByteArrayOutputStream()
    while (true) {
        val next = input.read()
        if (next == -1) {
            return if (buffer.size() == 0) null else buffer.toByteArray().toString(Charsets.US_ASCII)
        }
        if (next == '\n'.code) break
        if (next != '\r'.code) buffer.write(next)
    }
    return buffer.toByteArray().toString(Charsets.US_ASCII)
}

private fun readExactBytes(input: InputStream, length: Int): ByteArray {
    if (length <= 0) return ByteArray(0)
    val result = ByteArray(length)
    var offset = 0
    while (offset < length) {
        val read = input.read(result, offset, length - offset)
        if (read == -1) break
        offset += read
    }
    return if (offset == length) result else result.copyOf(offset)
}

private fun readChunkedBody(input: InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    while (true) {
        val sizeLine = readHttpLine(input) ?: break
        val sizeHex = sizeLine.substringBefore(';').trim()
        val chunkSize = sizeHex.toIntOrNull(16) ?: break
        if (chunkSize == 0) {
            while (true) {
                val trailer = readHttpLine(input)
                if (trailer.isNullOrEmpty()) break
            }
            break
        }
        val chunk = readExactBytes(input, chunkSize)
        out.write(chunk)
        readHttpLine(input)
    }
    return out.toByteArray()
}
