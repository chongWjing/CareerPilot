package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuizScreen(
    api: CareerPilotApi,
    token: String,
    roleId: String,
    initialSkillId: String?,
    initialTaskId: String?,
    onBack: () -> Unit,
    onDataChanged: () -> Unit,
    onViewPlan: () -> Unit,
    onViewMistakes: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedSkillId by rememberSaveable(initialSkillId) { mutableStateOf(initialSkillId) }
    var attemptId by rememberSaveable { mutableStateOf<String?>(null) }
    var startKey by rememberSaveable { mutableStateOf<String?>(null) }
    var submitKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val answers = selection.chunked(2).associate { (question, answer) -> question to answer }

    var skills by remember(roleId) { mutableStateOf<List<SkillSummary>>(emptyList()) }
    var attempt by remember { mutableStateOf<TrainingAttempt?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun runRequest(request: suspend () -> Unit) {
        error = null
        try {
            request()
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

    LaunchedEffect(roleId) {
        runRequest {
            skills = runCatching { api.skills(roleId) }.getOrDefault(emptyList())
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
                    selection = arrayListOf()
                }
            } else if (pendingStart != null) {
                openAttempt(
                    api.startAttempt(
                        token = token,
                        kind = "quiz",
                        idempotencyKey = pendingStart,
                        skillId = selectedSkillId,
                        taskId = initialTaskId,
                    ),
                )
            } else if (initialTaskId != null) {
                val key = UUID.randomUUID().toString()
                startKey = key
                openAttempt(
                    api.startAttempt(
                        token = token,
                        kind = "quiz",
                        idempotencyKey = key,
                        skillId = selectedSkillId,
                        taskId = initialTaskId,
                    ),
                )
            }
            loaded = true
        }
    }

    BackHandler(enabled = !busy) { onBack() }

    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader(
            title = "阶段强化测验",
            subtitle = "按技能或薄弱项组卷（最多 5 题，含错题复训加权）",
            onBack = onBack,
            backEnabled = !busy,
        )
        if (busy || (!loaded && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { ErrorBanner(it, onDismiss = { error = null }) }

        val current = attempt
        val result = current?.result
        when {
            !loaded -> Unit
            current == null || result != null -> {
                if (result != null) {
                    AttemptResultFeedbackSection(result)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onViewMistakes,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("查看错题本")
                        }
                        OutlinedButton(
                            onClick = onViewPlan,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("查看今日计划")
                        }
                    }
                    result.plan?.let { PlanSummary(it) }
                }

                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("选择测验范围", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            FilterChip(
                                selected = selectedSkillId == null,
                                onClick = { if (!busy) selectedSkillId = null },
                                shape = CircleShape,
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = scheme.primaryContainer,
                                    selectedLabelColor = scheme.onPrimaryContainer,
                                ),
                                label = { Text("综合薄弱项") },
                            )
                            skills.filter { it.id.isNotBlank() }.forEach { skill ->
                                FilterChip(
                                    selected = selectedSkillId == skill.id,
                                    onClick = { if (!busy) selectedSkillId = skill.id },
                                    shape = CircleShape,
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = scheme.primaryContainer,
                                        selectedLabelColor = scheme.onPrimaryContainer,
                                    ),
                                    label = { Text(skill.name) },
                                )
                            }
                        }

                        Button(
                            enabled = !busy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                            onClick = {
                                val key = if (result != null) UUID.randomUUID().toString() else
                                    startKey ?: UUID.randomUUID().toString()
                                startKey = key
                                attemptId = null
                                submitKey = null
                                selection = arrayListOf()
                                attempt = null
                                busy = true
                                scope.launch {
                                    runRequest {
                                        openAttempt(
                                            api.startAttempt(
                                                token = token,
                                                kind = "quiz",
                                                idempotencyKey = key,
                                                skillId = selectedSkillId,
                                                taskId = initialTaskId,
                                            ),
                                        )
                                    }
                                }
                            },
                        ) {
                            Text(if (result != null) "再测一组" else "开始阶段测验", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            current.questions.isEmpty() -> {
                EmptyStateCard(
                    title = "当前范围暂无可用测验题",
                    description = "请切换其他能力项或先联系管理员在工作台审核发布客观题。",
                    actionLabel = "返回",
                    onAction = onBack,
                )
            }
            else -> {
                McqAttemptSection(
                    questions = current.questions,
                    answers = answers,
                    busy = busy,
                    submitLocked = submitKey != null,
                    submitLabel = if (submitKey == null) "提交测验" else "重试提交",
                    onSelectAnswer = { questionId, optionId ->
                        val nextAnswers = answers + (questionId to optionId)
                        selection = ArrayList(nextAnswers.entries.flatMap { listOf(it.key, it.value) })
                    },
                    onSubmit = {
                        val key = submitKey ?: UUID.randomUUID().toString().also { submitKey = it }
                        busy = true
                        scope.launch {
                            runRequest {
                                openAttempt(api.submitAttempt(token, current.id, key, answers))
                            }
                        }
                    },
                )
            }
        }
    }
}
