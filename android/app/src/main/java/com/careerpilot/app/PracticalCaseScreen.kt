package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

private const val CASE_HISTORY_PAGE_SIZE = 20

@Composable
internal fun PracticalCaseScreen(
    api: CareerPilotApi,
    token: String,
    roleId: String,
    initialSkillId: String?,
    initialTaskId: String?,
    initialQuestionId: String?,
    onBack: () -> Unit,
    onDataChanged: () -> Unit,
    onViewPlan: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    var cases by remember { mutableStateOf<List<PracticalCaseSummary>>(emptyList()) }
    var casesLoaded by remember { mutableStateOf(false) }
    var attemptId by rememberSaveable { mutableStateOf<String?>(null) }
    var startKey by rememberSaveable { mutableStateOf<String?>(null) }
    var submitKey by rememberSaveable { mutableStateOf<String?>(null) }
    var draftAnswer by rememberSaveable { mutableStateOf("") }
    var attempt by remember { mutableStateOf<TrainingAttempt?>(null) }

    var history by remember(roleId, token, attemptId) { mutableStateOf<List<CaseSubmissionSummary>?>(null) }
    var historyError by remember(roleId, token, attemptId) { mutableStateOf<String?>(null) }
    var historyOffset by remember(roleId, token, attemptId) { mutableIntStateOf(0) }
    var historyNextOffset by remember(roleId, token, attemptId) { mutableStateOf<Int?>(null) }
    var historyRevision by remember(roleId, token, attemptId) { mutableIntStateOf(0) }
    var historyLoading by remember(roleId, token, attemptId) { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun runRequest(block: suspend () -> Unit) {
        error = null
        try {
            block()
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
        } finally {
            busy = false
        }
    }

    fun openAttempt(next: TrainingAttempt) {
        attempt = next
        attemptId = next.id
        if (next.result != null) onDataChanged()
    }

    fun startCaseAttempt(skillId: String?, taskId: String?, questionId: String?) {
        val key = UUID.randomUUID().toString()
        startKey = key
        attemptId = null
        submitKey = null
        draftAnswer = ""
        attempt = null
        busy = true
        scope.launch {
            runRequest {
                openAttempt(
                    api.startAttempt(
                        token = token,
                        kind = "practical_case",
                        idempotencyKey = key,
                        skillId = skillId,
                        taskId = taskId,
                        questionId = questionId,
                    ),
                )
            }
        }
    }

    LaunchedEffect(roleId, reloadKey) {
        runRequest {
            cases = api.cases(token = token, roleId = roleId)
            casesLoaded = true
            val savedId = attemptId
            val pendingStart = startKey
            if (savedId != null) {
                try {
                    openAttempt(api.getAttempt(token, savedId))
                } catch (failure: CareerPilotApiException) {
                    if (failure.status != 404) throw failure
                    attemptId = null
                    startKey = null
                    submitKey = null
                }
            } else if (pendingStart != null) {
                openAttempt(
                    api.startAttempt(
                        token = token,
                        kind = "practical_case",
                        idempotencyKey = pendingStart,
                        skillId = initialSkillId,
                        taskId = initialTaskId,
                        questionId = initialQuestionId,
                    ),
                )
            } else if (initialTaskId != null || initialQuestionId != null) {
                val key = UUID.randomUUID().toString()
                startKey = key
                openAttempt(
                    api.startAttempt(
                        token = token,
                        kind = "practical_case",
                        idempotencyKey = key,
                        skillId = initialSkillId,
                        taskId = initialTaskId,
                        questionId = initialQuestionId,
                    ),
                )
            }
        }
    }

    LaunchedEffect(roleId, token, attemptId, historyOffset, historyRevision) {
        if (attemptId == null) {
            val offset = historyOffset
            historyLoading = true
            historyError = null
            try {
                val rows = api.caseSubmissions(token, offset, CASE_HISTORY_PAGE_SIZE + 1)
                val page = rows.take(CASE_HISTORY_PAGE_SIZE)
                history = if (offset == 0) page else (history.orEmpty() + page).distinctBy { it.id }
                val nextOffset = offset + page.size
                historyNextOffset = nextOffset.takeIf { rows.size > page.size && it <= 100_000 }
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message) else historyError = failure.message
            } finally {
                historyLoading = false
            }
        }
    }

    BackHandler(enabled = !busy) {
        if (attempt != null && initialTaskId == null) {
            attempt = null
            attemptId = null
            startKey = null
            submitKey = null
        } else {
            onBack()
        }
    }

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader(
            title = "岗位实战任务",
            subtitle = "阅读评分规范（Rubric），提交结构化实战方案并获取逐条反馈",
            iconRes = R.drawable.cp_icon_case,
            onBack = {
                if (attempt != null && initialTaskId == null) {
                    attempt = null
                    attemptId = null
                    startKey = null
                    submitKey = null
                } else {
                    onBack()
                }
            },
            backEnabled = !busy,
        )
        if (busy || (!casesLoaded && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let {
            ErrorBanner(
                message = it,
                onRetry = if (!casesLoaded) ({ reloadKey++ }) else null,
                onDismiss = { error = null },
            )
        }

        val currentAttempt = attempt
        val result = currentAttempt?.result
        when {
            !casesLoaded && currentAttempt == null -> Unit
            currentAttempt == null -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "我的实战记录",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    history?.takeIf { it.isNotEmpty() }?.let { list ->
                        StatusBadge("已显示 ${list.size} 条", BadgeTone.NEUTRAL)
                    }
                }
                if (historyError != null) {
                    ErrorBanner(message = historyError.orEmpty(), onRetry = { historyRevision++ })
                } else if (history == null) {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "正在读取作答记录…",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                } else if (history.orEmpty().isEmpty()) {
                    SurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = cp.subtleSurface,
                    ) {
                        Text(
                            "完成实战作答后，可在这里查看复核结果。",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
                history.orEmpty().forEach { item ->
                    val time = formatShortTimestamp(item.submittedAt)
                    val (statusLabel, statusTone) = when (item.gradingMode) {
                        "rule_pending_review" -> "待人工复核" to BadgeTone.WARNING
                        "llm", "llm_rubric", "llm_pending_review" -> "AI 初评 · 待人工复核" to BadgeTone.PRIMARY
                        "custom_llm" -> "私有岗位 · AI 自评" to BadgeTone.SUCCESS
                        "custom_rule" -> "私有岗位 · 规则自评" to BadgeTone.PRIMARY
                        "human_reviewed" -> "已完成人工复核" to BadgeTone.SUCCESS
                        else -> caseGradingLabel(item.gradingMode) to BadgeTone.NEUTRAL
                    }
                    val scoreRatio = if (item.score != null && item.maxScore != null && item.maxScore > 0.0) {
                        item.score / item.maxScore
                    } else {
                        null
                    }
                    val scoreTone = when {
                        scoreRatio == null -> BadgeTone.NEUTRAL
                        scoreRatio >= 0.7 -> BadgeTone.SUCCESS
                        else -> BadgeTone.PRIMARY
                    }
                    SurfaceCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = !busy) {
                                busy = true
                                scope.launch { runRequest { openAttempt(api.getAttempt(token, item.id)) } }
                            },
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        item.skillName.ifBlank { "岗位实战" },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (time.isNotBlank()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = CareerPilotIcons.Clock,
                                                contentDescription = null,
                                                tint = scheme.onSurfaceVariant,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                time,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                if (item.score != null && item.maxScore != null) {
                                    StatusBadge(
                                        "${formatScore(item.score)} / ${formatScore(item.maxScore)} 分",
                                        scoreTone,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StatusBadge(statusLabel, statusTone, showDot = true)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        "查看详情",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = scheme.primary,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Icon(
                                        imageVector = CareerPilotIcons.ChevronRight,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                historyNextOffset?.let { nextOffset ->
                    if (historyError == null) {
                        OutlinedButton(
                            onClick = { historyOffset = nextOffset },
                            enabled = !busy && !historyLoading && historyOffset != nextOffset,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (historyLoading) "正在加载…" else "加载更多记录")
                        }
                    }
                }
                Text("可选案例", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (cases.isEmpty()) {
                    EmptyStateCard(
                        title = "暂无已审核发布的岗位实战案例",
                        description = "管理员在工作台审核发布实战案例后，即可在此阅读评分规范并提交作答。",
                    )
                } else {
                    cases.forEach { item ->
                        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (item.skillName.isNotBlank()) StatusBadge(item.skillName, BadgeTone.PRIMARY)
                                    StatusBadge(formatDifficultyLabel(item.difficulty), BadgeTone.NEUTRAL)
                                }
                                Text(item.prompt, style = MaterialTheme.typography.bodyLarge)
                                if (item.rubric.isNotEmpty()) {
                                    val totalMax = item.rubric.sumOf { r -> r.maxScore }
                                    Surface(
                                        color = cp.subtleSurface,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            "评分维度（${item.rubric.size} 项 · 满分 $totalMax 分）：" +
                                                item.rubric.joinToString("、") { "${it.criterion}(${it.maxScore}分)" },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                            modifier = Modifier.padding(10.dp),
                                        )
                                    }
                                }
                                item.sourcePath?.let { path ->
                                    Text(
                                        "参考材料：$path",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                Button(
                                    enabled = !busy,
                                    shape = RoundedCornerShape(12.dp),
                                    onClick = {
                                        startCaseAttempt(
                                            skillId = item.skillId.ifBlank { null },
                                            taskId = initialTaskId,
                                            questionId = item.id,
                                        )
                                    },
                                ) {
                                    Text("查看评分规范并作答")
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val question = currentAttempt.questions.firstOrNull()
                if (question == null) {
                    EmptyStateCard(
                        title = "未加载到实战题目",
                        description = "请返回案例列表重试。",
                        actionLabel = "返回列表",
                        onAction = {
                            attempt = null
                            attemptId = null
                        },
                    )
                } else {
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (question.skillName.isNotBlank()) StatusBadge(question.skillName, BadgeTone.PRIMARY)
                                if (question.difficulty.isNotBlank()) {
                                    StatusBadge(formatDifficultyLabel(question.difficulty), BadgeTone.NEUTRAL)
                                }
                            }
                            Text("案例任务", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(question.prompt, style = MaterialTheme.typography.bodyLarge)
                            question.sourcePath?.let { path ->
                                Surface(
                                    color = cp.subtleSurface,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Text(
                                        "参考资料：$path",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = scheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    if (question.rubric.isNotEmpty()) {
                        Text("评分规范（Rubric）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        question.rubric.forEachIndexed { idx, criterion ->
                            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "${idx + 1}. ${criterion.criterion}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        StatusBadge("满分 ${criterion.maxScore} 分", BadgeTone.PRIMARY)
                                    }
                                    if (criterion.guidance.isNotBlank()) {
                                        Text(
                                            criterion.guidance,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (result == null) {
                        OutlinedTextField(
                            value = draftAnswer,
                            onValueChange = { if (submitKey == null) draftAnswer = it.take(6000) },
                            label = { Text("你的实战方案作答") },
                            placeholder = { Text("建议按评分规范逐条结构化作答…") },
                            supportingText = { Text("${draftAnswer.length} / 6000 字") },
                            minLines = 6,
                            maxLines = 14,
                            enabled = !busy && submitKey == null,
                            shape = RoundedCornerShape(14.dp),
                            colors = cpTextFieldColors(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        PrimaryGradientButton(
                            text = if (submitKey == null) "提交实战方案" else "重试提交",
                            enabled = !busy && draftAnswer.isNotBlank(),
                            minHeight = 50.dp,
                            cornerRadius = 14.dp,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val key = submitKey ?: UUID.randomUUID().toString().also { submitKey = it }
                                busy = true
                                scope.launch {
                                    runRequest {
                                        openAttempt(
                                            api.submitAttempt(
                                                token = token,
                                                attemptId = currentAttempt.id,
                                                idempotencyKey = key,
                                                answers = mapOf(question.id to draftAnswer.trim()),
                                            ),
                                        )
                                    }
                                }
                            },
                        )
                    } else {
                        PracticalCaseResultSection(result = result)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = onViewPlan,
                                enabled = result.plan != null,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, cp.cardBorder),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("查看更新后计划")
                            }
                            Button(
                                shape = RoundedCornerShape(12.dp),
                                onClick = {
                                    attempt = null
                                    attemptId = null
                                    startKey = null
                                    submitKey = null
                                    draftAnswer = ""
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("返回案例列表")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PracticalCaseResultSection(result: AttemptResult) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val total = result.totalScore ?: 0.0
    val max = result.maxScore ?: 20.0
    val ratio = if (max > 0.0) (total / max).toFloat() else 0f

    HeroBannerCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "实战评分结果",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = cp.heroOnSurface,
                    )
                    val mode = result.gradingMode
                    if (!mode.isNullOrBlank()) {
                        val badgeTone = when (mode) {
                            "human_reviewed", "custom_llm" -> BadgeTone.SUCCESS
                            "llm", "llm_rubric", "llm_pending_review", "custom_rule" -> BadgeTone.PRIMARY
                            "rule_pending_review" -> BadgeTone.WARNING
                            else -> BadgeTone.NEUTRAL
                        }
                        StatusBadge(
                            caseGradingLabel(mode),
                            badgeTone,
                            showDot = true,
                        )
                    }
                    if (result.totalScore != null && result.maxScore != null) {
                        Text(
                            "总分：${formatScore(result.totalScore)} / ${formatScore(result.maxScore)}",
                            style = MaterialTheme.typography.titleMedium,
                            color = cp.heroOnSurface,
                        )
                    }
                }
                if (result.totalScore != null && result.maxScore != null) {
                    ProgressRing(
                        progress = ratio,
                        centerLabel = formatScore(total),
                        subLabel = "/${formatScore(max)}",
                        size = 70.dp,
                        activeColor = if (ratio >= 0.7f) cp.success else cp.heroAccent,
                    )
                }
            }
        }
    }

    if (result.gradingMode in setOf("rule_pending_review", "llm", "llm_rubric", "llm_pending_review")) {
        SurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            containerColor = cp.warningContainer,
            borderColor = cp.warning.copy(alpha = 0.30f),
            cornerRadius = 14.dp,
        ) {
            Text(
                if (result.gradingMode == "rule_pending_review") {
                    "当前为规则初评，可返回实战记录查看人工复核结果。"
                } else {
                    "当前为 AI 初评，已同步至管理端复核队列供人工确认。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = cp.onWarningContainer,
                modifier = Modifier.padding(14.dp),
            )
        }
    }

    if (result.gradingMode in setOf("human_reviewed", "custom_llm", "custom_rule") && result.reviewNotice != null) {
        SurfaceCard(
            modifier = Modifier.fillMaxWidth().animateContentSize(),
            containerColor = cp.successContainer,
            borderColor = cp.success.copy(alpha = 0.30f),
            cornerRadius = 14.dp,
        ) {
            Text(
                result.reviewNotice,
                style = MaterialTheme.typography.bodyMedium,
                color = cp.onSuccessContainer,
                modifier = Modifier.padding(14.dp),
            )
        }
    }

    if (result.rubricBreakdown.isNotEmpty()) {
        Text("分项评分明细", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        result.rubricBreakdown.forEach { item ->
            val itemRatio = if (item.maxScore > 0.0) (item.score / item.maxScore).toFloat() else 0f
            val animatedItemRatio by animateFloatAsState(
                targetValue = itemRatio.coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
                label = "rubricBar",
            )
            SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            item.criterion,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        StatusBadge("${formatScore(item.score)} / ${formatScore(item.maxScore)}", BadgeTone.PRIMARY)
                    }
                    LinearProgressIndicator(
                        progress = { animatedItemRatio },
                        color = if (itemRatio >= 0.7f) cp.success else scheme.primary,
                        trackColor = cp.subtleSurface,
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                    )
                    if (item.comment.isNotBlank()) {
                        Text(
                            item.comment,
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (result.suggestions.isNotEmpty()) {
        Text("改进建议", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                result.suggestions.forEachIndexed { idx, suggestion ->
                    Text("${idx + 1}. $suggestion", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    result.plan?.let { PlanSummary(it) }
}

private fun caseGradingLabel(mode: String?): String = when (mode) {
    "rule_pending_review" -> "规则初评 · 待人工复核"
    "llm", "llm_rubric", "llm_pending_review" -> "AI 初评 · 待人工复核"
    "custom_llm" -> "私有岗位 · AI 自评"
    "custom_rule" -> "私有岗位 · 规则自评"
    "human_reviewed" -> "人工复核已完成"
    else -> "已提交"
}

private fun formatScore(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
