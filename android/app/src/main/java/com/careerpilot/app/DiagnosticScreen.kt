package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class DiagnosticOption(val id: String, val text: String)
internal data class DiagnosticQuestion(val id: String, val prompt: String, val options: List<DiagnosticOption>)
internal data class DiagnosticAttempt(
    val id: String,
    val questions: List<DiagnosticQuestion>,
    val result: DiagnosticResult?,
)
internal data class DiagnosticResult(
    val correct: Int,
    val total: Int,
    val skills: List<DiagnosticSkill>,
    val plan: TrainingPlan?,
    val errorFocus: List<String>,
    val corrections: List<String>,
)
internal data class DiagnosticSkill(val name: String, val correct: Int, val total: Int)
internal data class TrainingPlan(val dailyMinutes: Int, val tasks: List<TrainingTask>)
internal data class TrainingTask(
    val day: Int, val skillName: String, val minutes: Int, val activity: String, val sourcePath: String?,
)

internal fun decodeTrainingPlan(plan: JSONObject): TrainingPlan = TrainingPlan(
    dailyMinutes = plan.getInt("daily_minutes"),
    tasks = plan.getJSONArray("tasks").objects { task ->
        TrainingTask(
            day = task.getInt("day"),
            skillName = task.getString("skill_name"),
            minutes = task.getInt("minutes"),
            activity = task.getString("activity"),
            sourcePath = task.optString("source_path").takeUnless { it.isBlank() || task.isNull("source_path") },
        )
    },
)

internal fun decodeDiagnosticAttempt(body: String): DiagnosticAttempt {
    val response = JSONObject(body)
    return DiagnosticAttempt(
        id = response.getString("id"),
        questions = response.optJSONArray("questions")?.objects { question ->
            DiagnosticQuestion(
                id = question.getString("id"),
                prompt = question.getString("prompt"),
                options = question.getJSONArray("options").objects { option ->
                    DiagnosticOption(option.getString("id"), option.getString("text"))
                },
            )
        }.orEmpty(),
        result = response.optJSONObject("result")?.let { result ->
            DiagnosticResult(
                correct = result.getInt("correct"),
                total = result.getInt("total"),
                skills = result.getJSONArray("skills").objects { skill ->
                    DiagnosticSkill(skill.getString("skill_name"), skill.getInt("correct"), skill.getInt("total"))
                },
                plan = result.optJSONObject("plan")?.let(::decodeTrainingPlan),
                errorFocus = result.optJSONArray("error_focus")?.objects { focus ->
                    "${focus.getString("tag")}（${focus.getInt("count")} 次）"
                }.orEmpty(),
                corrections = result.optJSONArray("feedback")?.objects { feedback ->
                    if (feedback.getBoolean("correct")) "" else feedback.getString("explanation")
                }.orEmpty().filter(String::isNotBlank),
            )
        },
    )
}

private fun <T> JSONArray.objects(decode: (JSONObject) -> T): List<T> =
    List(length()) { decode(getJSONObject(it)) }

@Composable
internal fun DiagnosticScreen(
    api: CareerPilotApi,
    token: String,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var attemptId by rememberSaveable { mutableStateOf<String?>(null) }
    var startKey by rememberSaveable { mutableStateOf<String?>(null) }
    var submitKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val answers = selection.chunked(2).associate { (question, answer) -> question to answer }

    var attempt by remember { mutableStateOf<DiagnosticAttempt?>(null) }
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

    fun openAttempt(next: DiagnosticAttempt) {
        attempt = next
        attemptId = next.id
        next.result?.plan?.let { plan = it }
    }

    LaunchedEffect(loadCount) {
        runRequest {
            plan = api.currentPlan(token)
            val savedId = attemptId
            val pendingStart = startKey
            if (savedId != null) {
                try {
                    openAttempt(api.diagnosis(token, savedId))
                } catch (failure: CareerPilotApiException) {
                    if (failure.status != 404) throw failure
                    attemptId = null
                    startKey = null
                    submitKey = null
                    selection = arrayListOf()
                }
            } else if (pendingStart != null) {
                openAttempt(api.startDiagnosis(token, pendingStart))
            }
            loaded = true
        }
    }

    BackHandler { if (!busy) onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(enabled = !busy, onClick = onBack) { Text("返回学习画像") }
        Text("能力诊断", style = MaterialTheme.typography.headlineLarge)
        if (busy || (!loaded && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        val current = attempt
        val result = current?.result
        when {
            !loaded -> if (!busy && error != null) {
                Button(onClick = { loadCount++ }) { Text("重试") }
            }
            current == null || result != null -> {
                if (result != null) {
                    Text("答对 ${result.correct} / ${result.total} 题", style = MaterialTheme.typography.titleLarge)
                    result.skills.forEach { skill -> Text("${skill.name}  ${skill.correct} / ${skill.total}") }
                    if (result.errorFocus.isNotEmpty()) Text("重点复习 · ${result.errorFocus.joinToString("、")}")
                    if (result.corrections.isNotEmpty()) {
                        Text("错题解析", style = MaterialTheme.typography.titleMedium)
                        result.corrections.forEach { explanation -> Text(explanation) }
                    }
                }
                plan?.let { PlanSummary(it) }
                Button(enabled = !busy, onClick = {
                    val key = if (result != null) UUID.randomUUID().toString() else
                        startKey ?: UUID.randomUUID().toString()
                    startKey = key
                    attemptId = null
                    submitKey = null
                    selection = arrayListOf()
                    attempt = null
                    busy = true
                    scope.launch { runRequest { openAttempt(api.startDiagnosis(token, key)) } }
                }) { Text(if (result != null || plan != null) "重新诊断" else "开始诊断") }
            }
            else -> {
                current.questions.forEachIndexed { index, question ->
                    Text("第 ${index + 1} 题 · ${question.prompt}", style = MaterialTheme.typography.titleMedium)
                    question.options.forEach { option ->
                        val select = {
                            val nextAnswers = answers + (question.id to option.id)
                            selection = ArrayList(nextAnswers.entries.flatMap { listOf(it.key, it.value) })
                        }
                        val enabled = !busy && submitKey == null
                        if (answers[question.id] == option.id) {
                            Button(onClick = select, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                                Text("已选 · ${option.text}")
                            }
                        } else {
                            OutlinedButton(onClick = select, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                                Text(option.text)
                            }
                        }
                    }
                }
                val canSubmit = current.questions.isNotEmpty() && current.questions.all { it.id in answers }
                Button(enabled = !busy && canSubmit, onClick = {
                    val key = submitKey ?: UUID.randomUUID().toString().also { submitKey = it }
                    busy = true
                    scope.launch { runRequest { openAttempt(api.submitDiagnosis(token, current.id, key, answers)) } }
                }) { Text(if (submitKey == null) "提交诊断" else "重试提交") }
            }
        }
    }
}

@Composable
private fun PlanSummary(plan: TrainingPlan) {
    Text("七天训练计划", style = MaterialTheme.typography.titleLarge)
    Text("每天 ${plan.dailyMinutes} 分钟")
    plan.tasks.forEach { task ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("第 ${task.day} 天 · ${task.skillName} · ${task.minutes} 分钟", style = MaterialTheme.typography.titleMedium)
                Text(task.activity)
                task.sourcePath?.let { Text("学习资料：$it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
