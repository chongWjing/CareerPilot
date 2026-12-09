package com.careerpilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodayScreen(
    api: CareerPilotApi,
    token: String,
    profile: LearningProfile,
    roleName: String,
    dataVersion: Int,
    onDataChanged: () -> Unit,
    onGoDiagnostic: () -> Unit,
    onStartTask: (TrainingTask) -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    var planState by remember { mutableStateOf<LoadState<TrainingPlan?>>(LoadState.Loading) }
    var selectedDay by rememberSaveable { mutableIntStateOf(0) }
    var busyTaskId by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var showReplanDialog by rememberSaveable { mutableStateOf(false) }
    var replanBusy by remember { mutableStateOf(false) }

    fun changeTaskStatus(taskId: String, nextStatus: String) {
        busyTaskId = taskId
        actionError = null
        scope.launch {
            try {
                val updatedTask = api.updateTaskStatus(token, taskId, nextStatus)
                val currentPlan = (planState as? LoadState.Loaded)?.data
                if (currentPlan != null) {
                    planState = LoadState.Loaded(
                        currentPlan.copy(
                            tasks = currentPlan.tasks.map {
                                if (it.id == updatedTask.id) updatedTask else it
                            },
                        ),
                    )
                }
                onDataChanged()
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message)
                else actionError = failure.message
            } finally {
                busyTaskId = null
            }
        }
    }

    LaunchedEffect(profile.roleId, dataVersion, reloadKey) {
        planState = LoadState.Loading
        actionError = null
        planState = try {
            LoadState.Loaded(api.currentPlan(token))
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            LoadState.Failed(failure.message)
        }
    }

    if (showReplanDialog) {
        val currentMinutes = (planState as? LoadState.Loaded)?.data?.dailyMinutes ?: profile.dailyMinutes
        ReplanDialog(
            initialMinutes = currentMinutes,
            busy = replanBusy,
            onDismiss = { if (!replanBusy) showReplanDialog = false },
            onConfirm = { newMinutes, reason ->
                replanBusy = true
                actionError = null
                scope.launch {
                    try {
                        val updated = api.recalculatePlan(token, newMinutes, reason)
                        planState = LoadState.Loaded(updated)
                        showReplanDialog = false
                        onDataChanged()
                    } catch (failure: CareerPilotApiException) {
                        if (failure.status == 401) onUnauthorized(failure.message)
                        else actionError = failure.message
                    } finally {
                        replanBusy = false
                    }
                }
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("今日训练", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    StatusBadge(roleName, BadgeTone.PRIMARY)
                }
                Text(
                    "目标：${profile.goal}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        actionError?.let { msg ->
            item {
                ErrorBanner(msg, onDismiss = { actionError = null })
            }
        }

        when (val current = planState) {
            LoadState.Loading -> {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("正在加载训练计划…", style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            is LoadState.Failed -> {
                item {
                    ErrorBanner(current.message, onRetry = { reloadKey++ })
                }
            }
            is LoadState.Loaded -> {
                val plan = current.data
                if (plan == null) {
                    item {
                        EmptyStateCard(
                            title = "尚未生成七天训练计划",
                            description = "先完成一次岗位能力诊断，系统将根据你的掌握度短板与每日可用时间生成个性化任务。",
                            actionLabel = "开始能力诊断",
                            onAction = onGoDiagnostic,
                        )
                    }
                } else {
                    val completedCount = plan.tasks.count { it.status == "completed" }
                    val totalCount = plan.tasks.size.coerceAtLeast(1)
                    val progress = completedCount.toFloat() / totalCount.toFloat()
                    val availableDays = plan.tasks.map { it.day }.distinct().sorted()
                    if (selectedDay != 0 && selectedDay !in availableDays) {
                        selectedDay = 0
                    }

                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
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
                                        "七天计划 v${plan.version} · 每天 ${plan.dailyMinutes} 分钟",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text("$completedCount / ${plan.tasks.size}", style = MaterialTheme.typography.labelLarge)
                                }
                                LinearProgressIndicator(
                                    progress = { progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (plan.replanReason.isNotBlank()) {
                                    Text(
                                        "重排依据：${plan.replanReason}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(
                                    enabled = !replanBusy && busyTaskId == null,
                                    onClick = { showReplanDialog = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("调整每日时间并重排计划")
                                }
                            }
                        }
                    }

                    if (availableDays.isNotEmpty()) {
                        item {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    FilterChip(
                                        selected = selectedDay == 0,
                                        onClick = { selectedDay = 0 },
                                        label = { Text("全部 (${plan.tasks.size})") },
                                    )
                                }
                                items(availableDays) { day ->
                                    FilterChip(
                                        selected = selectedDay == day,
                                        onClick = { selectedDay = day },
                                        label = { Text("第 $day 天") },
                                    )
                                }
                            }
                        }
                    }

                    val filteredTasks = if (selectedDay == 0) {
                        plan.tasks
                    } else {
                        plan.tasks.filter { it.day == selectedDay }
                    }

                    if (filteredTasks.isEmpty()) {
                        item {
                            EmptyStateCard(
                                title = "当天暂无任务",
                                description = "可切换查看全部天数，或重新调整每日投入时间重排计划。",
                            )
                        }
                    } else {
                        items(filteredTasks, key = { "${it.id}_${it.day}_${it.title}" }) { task ->
                            val isUpdating = busyTaskId == task.id
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        StatusBadge("第 ${task.day} 天", BadgeTone.NEUTRAL)
                                        StatusBadge(formatTaskTypeLabel(task.taskType), BadgeTone.PRIMARY)
                                        StatusBadge(formatDifficultyLabel(task.difficulty), BadgeTone.NEUTRAL)
                                        StatusBadge(formatTaskStatusLabel(task.status), taskStatusTone(task.status))
                                    }
                                    Text(
                                        task.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        "${task.skillName} · ${task.minutes} 分钟",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (task.activity.isNotBlank()) {
                                        Text(task.activity, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    task.sourcePath?.let { path ->
                                        Text(
                                            "资料参考：$path",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            enabled = busyTaskId == null && task.id.isNotBlank(),
                                            onClick = { onStartTask(task) },
                                        ) {
                                            Text("开始训练")
                                        }
                                        if (task.id.isNotBlank()) {
                                            if (task.status == "pending") {
                                                OutlinedButton(
                                                    enabled = busyTaskId == null,
                                                    onClick = { changeTaskStatus(task.id, "completed") },
                                                ) {
                                                    Text(if (isUpdating) "更新中…" else "标记完成")
                                                }
                                                TextButton(
                                                    enabled = busyTaskId == null,
                                                    onClick = { changeTaskStatus(task.id, "skipped") },
                                                ) { Text("跳过") }
                                            } else {
                                                OutlinedButton(
                                                    enabled = busyTaskId == null,
                                                    onClick = { changeTaskStatus(task.id, "pending") },
                                                ) {
                                                    Text(if (isUpdating) "更新中…" else "恢复待办")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplanDialog(
    initialMinutes: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Int, String?) -> Unit,
) {
    var minutesInput by rememberSaveable { mutableStateOf(initialMinutes.toString()) }
    var reasonInput by rememberSaveable { mutableStateOf("") }
    val parsedMinutes = minutesInput.toIntOrNull()
    val valid = parsedMinutes != null && parsedMinutes in 5..480

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("调整每日时间并重排计划") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "系统会保留已完成任务，按当前掌握度缺口与新时长重新编排未完成任务。",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = minutesInput,
                    onValueChange = { minutesInput = it.filter { c -> c in '0'..'9' }.take(3) },
                    label = { Text("每日学习分钟数（5–480）") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = reasonInput,
                    onValueChange = { reasonInput = it.take(120) },
                    label = { Text("调整原因（选填）") },
                    placeholder = { Text("例如：工作日时间压缩，优先补齐上线指标") },
                    maxLines = 3,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && valid,
                onClick = { if (valid) onConfirm(parsedMinutes, reasonInput.trim().ifBlank { null }) },
            ) {
                Text(if (busy) "正在重排…" else "确认重排")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}
