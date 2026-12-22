package com.careerpilot.app

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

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
            val detailObj = obj.optJSONObject("detail")
            code = obj.optString("code").takeIf { it.isNotBlank() }
                ?: detailObj?.optString("code")?.takeIf { it.isNotBlank() }
            messageId = obj.optString("message_id").takeIf { it.isNotBlank() }
                ?: detailObj?.optString("message_id")?.takeIf { it.isNotBlank() }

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
    val localized = serverMessage?.let { msg ->
        if (msg.contains("value is not a valid email address", ignoreCase = true)) {
            "请输入有效的邮箱地址（不能使用 .local 等保留域名）"
        } else {
            msg
        }
    }
    return ApiErrorPayload(
        message = localized ?: fallback,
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

internal fun decodeProfile(body: String): LearningProfile? {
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
            ?: payload.optNonBlankString("note")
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
    val status = root.optString("status", "queued")
    val explicitNullResource = root.has("resource_id") && root.isNull("resource_id")
    val resourceId = when {
        status in setOf("rejected", "failed", "interrupted") -> null
        explicitNullResource -> null
        else -> root.optNonBlankString("resource_id")
            ?: if (status == "published") {
                root.optJSONObject("result_summary")?.optNonBlankString("resource_id")
                    ?: events.lastOrNull { it.resourceId != null }?.resourceId
            } else {
                null
            }
    }
    val maxSeq = events.maxOfOrNull { it.seq } ?: root.optInt("last_event_id", 0)
    val summaryText = root.optJSONObject("result_summary")?.toString(2)
    return AgentRunDetail(
        runId = root.optNonBlankString("run_id") ?: root.optString("id", ""),
        taskId = root.optString("task_id", ""),
        status = status,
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
        analysisId = root.optNonBlankString("analysis_id"),
    )
}

internal fun decodeLearnerAccount(body: String): LearnerAccount {
    val root = JSONObject(body)
    val email = root.getString("email")
    val displayName = root.optString("display_name", "").trim()
        .ifBlank { email.substringBefore("@") }
    return LearnerAccount(
        id = root.getString("id"),
        email = email,
        displayName = displayName,
        accountRole = root.optString("account_role", "learner").ifBlank { "learner" },
    )
}

internal fun decodeChangePasswordResult(body: String): ChangePasswordResult {
    val root = JSONObject(body)
    val token = root.getString("access_token")
    if (token.isBlank()) throw JSONException("Missing rotated session token")
    return ChangePasswordResult(
        accessToken = token,
        expiresAt = root.optString("expires_at", ""),
        revokedSessions = root.optInt("revoked_sessions", 0),
    )
}

internal fun JSONObject.optNonBlankString(name: String): String? {
    if (!has(name) || isNull(name)) return null
    return optString(name).takeIf { it.isNotBlank() }
}

internal fun <T> JSONArray.objects(decode: (JSONObject) -> T): List<T> =
    List(length()) { decode(getJSONObject(it)) }

internal fun <T> JSONArray.objectsIndexed(decode: (Int, JSONObject) -> T): List<T> =
    List(length()) { decode(it, getJSONObject(it)) }

internal fun JSONArray.strings(): List<String> =
    List(length()) { optString(it, "") }.filter(String::isNotBlank)
