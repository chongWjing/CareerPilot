package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun DiagnosticScreen(
    api: CareerPilotApi,
    token: String,
    onBack: () -> Unit,
    onPlanUpdated: () -> Unit,
    onViewPlan: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var attemptId by rememberSaveable { mutableStateOf<String?>(null) }
    var startKey by rememberSaveable { mutableStateOf<String?>(null) }
    var submitKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val answers = selection.chunked(2).associate { (question, answer) -> question to answer }

    var attempt by remember { mutableStateOf<TrainingAttempt?>(null) }
    var plan by remember { mutableStateOf<TrainingPlan?>(null) }
    var loadCount by remember { mutableIntStateOf(0) }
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
        next.result?.plan?.let {
            plan = it
            onPlanUpdated()
        }
    }

    LaunchedEffect(loadCount) {
        runRequest {
            plan = api.currentPlan(token)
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
                openAttempt(api.startAttempt(token, kind = "diagnostic", idempotencyKey = pendingStart))
            }
            loaded = true
        }
    }

    BackHandler(enabled = !busy) { onBack() }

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
            title = "能力诊断",
            subtitle = "完成 8 道岗位摸底题，生成或更新七天训练计划",
            iconRes = R.drawable.cp_icon_diagnostic,
            onBack = onBack,
            backEnabled = !busy,
        )
        if (busy || (!loaded && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { ErrorBanner(it, onDismiss = { error = null }) }

        val current = attempt
        val result = current?.result
        when {
            !loaded -> if (!busy && error != null) {
                Button(onClick = { loadCount++ }, shape = RoundedCornerShape(12.dp)) { Text("重试") }
            }
            current == null || result != null -> {
                if (result != null) {
                    AttemptResultFeedbackSection(result)
                }
                plan?.let {
                    OutlinedButton(
                        onClick = onViewPlan,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, cp.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp),
                    ) {
                        Text("前往「今日」查看并执行计划")
                    }
                    PlanSummary(it)
                }
                PrimaryGradientButton(
                    text = if (result != null || plan != null) "重新诊断" else "开始诊断",
                    enabled = !busy,
                    minHeight = 50.dp,
                    cornerRadius = 14.dp,
                    modifier = Modifier.fillMaxWidth(),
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
                                openAttempt(api.startAttempt(token, kind = "diagnostic", idempotencyKey = key))
                            }
                        }
                    },
                )
            }
            else -> {
                McqAttemptSection(
                    questions = current.questions,
                    answers = answers,
                    busy = busy,
                    submitLocked = submitKey != null,
                    submitLabel = if (submitKey == null) "提交诊断" else "重试提交",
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
