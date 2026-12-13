package com.careerpilot.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal data class TodayPlanOverview(
    val availableDays: List<Int>,
    val effectiveSelectedDay: Int,
    val nextPendingTask: TrainingTask?,
    val remainingMinutes: Int,
    val filteredTasks: List<TrainingTask>,
    val filteredPendingCount: Int,
    val filteredRemainingMinutes: Int,
)

internal fun summarizeTodayPlan(plan: TrainingPlan, selectedDay: Int): TodayPlanOverview {
    val availableDays = plan.tasks.map { it.day }.distinct().sorted()
    val effectiveSelectedDay =
        if (selectedDay == 0 || selectedDay in availableDays) selectedDay else 0
    val sortedPending = plan.tasks
        .filter { it.status == "pending" }
        .sortedBy { it.day }
    val nextPendingTask = sortedPending.firstOrNull()
    val remainingMinutes = sortedPending.sumOf { it.minutes.coerceAtLeast(0) }
    val filteredTasks = if (effectiveSelectedDay == 0) {
        plan.tasks
    } else {
        plan.tasks.filter { it.day == effectiveSelectedDay }
    }
    val filteredPending = filteredTasks.filter { it.status == "pending" }
    return TodayPlanOverview(
        availableDays = availableDays,
        effectiveSelectedDay = effectiveSelectedDay,
        nextPendingTask = nextPendingTask,
        remainingMinutes = remainingMinutes,
        filteredTasks = filteredTasks,
        filteredPendingCount = filteredPending.size,
        filteredRemainingMinutes = filteredPending.sumOf { it.minutes.coerceAtLeast(0) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodayScreen(
    api: CareerPilotApi,
    token: String,
    profile: LearningProfile,
    roleName: String,
    dataVersion: Int,
    selectedDay: Int,
    onSelectDay: (Int) -> Unit,
    onDataChanged: () -> Unit,
    onGoDiagnostic: () -> Unit,
    onStartTask: (TrainingTask) -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    var loadedRoleId by remember { mutableStateOf<String?>(null) }
    var planState by remember { mutableStateOf<LoadState<TrainingPlan?>>(LoadState.Loading) }
    var syncing by remember { mutableStateOf(false) }
    var busyTaskId by remember { mutableStateOf<String?>(null) }
    var actionError by remember(profile.roleId) { mutableStateOf<String?>(null) }
    var showReplanDialog by rememberSaveable { mutableStateOf(false) }
    var replanBusy by remember { mutableStateOf(false) }
    var replanError by remember { mutableStateOf<String?>(null) }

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
                if (failure.status == 401) {
                    onUnauthorized(failure.message)
                } else {
                    actionError = failure.message
                    if (failure.status == 409) reloadKey++
                }
            } finally {
                busyTaskId = null
            }
        }
    }

    LaunchedEffect(profile.roleId, dataVersion, reloadKey) {
        val hasVisiblePlanForRole = loadedRoleId == profile.roleId && planState is LoadState.Loaded
        if (hasVisiblePlanForRole) {
            syncing = true
        } else {
            planState = LoadState.Loading
        }
        try {
            val fetched = api.currentPlan(token)
            loadedRoleId = profile.roleId
            planState = LoadState.Loaded(fetched)
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            if (hasVisiblePlanForRole) {
                actionError = failure.message
            } else {
                planState = LoadState.Failed(failure.message)
            }
        } finally {
            syncing = false
        }
    }

    val loadedPlan = (planState as? LoadState.Loaded)?.data
    val planOverview = remember(loadedPlan, selectedDay) {
        loadedPlan?.let { summarizeTodayPlan(it, selectedDay) }
    }
    LaunchedEffect(planOverview?.effectiveSelectedDay) {
        val validDay = planOverview?.effectiveSelectedDay
        if (validDay != null && validDay != selectedDay) {
            onSelectDay(validDay)
        }
    }

    if (showReplanDialog) {
        val currentMinutes = loadedPlan?.dailyMinutes ?: profile.dailyMinutes
        ReplanDialog(
            initialMinutes = currentMinutes,
            busy = replanBusy,
            errorMessage = replanError,
            onClearError = { replanError = null },
            onDismiss = {
                if (!replanBusy) {
                    replanError = null
                    showReplanDialog = false
                }
            },
            onConfirm = { newMinutes, reason ->
                replanBusy = true
                replanError = null
                actionError = null
                scope.launch {
                    try {
                        val updated = api.recalculatePlan(token, newMinutes, reason)
                        loadedRoleId = profile.roleId
                        planState = LoadState.Loaded(updated)
                        showReplanDialog = false
                        onDataChanged()
                    } catch (failure: CareerPilotApiException) {
                        if (failure.status == 401) onUnauthorized(failure.message)
                        else replanError = failure.message
                    } finally {
                        replanBusy = false
                    }
                }
            },
        )
    }

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("今日训练", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    StatusBadge(roleName, BadgeTone.PRIMARY, showDot = true)
                }
                Text(
                    "目标：${profile.goal}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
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
                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("正在加载训练计划…", style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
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
                    val overview = planOverview ?: summarizeTodayPlan(plan, selectedDay)
                    val completedCount = plan.tasks.count { it.status == "completed" }
                    val totalCount = plan.tasks.size.coerceAtLeast(1)
                    val progress = completedCount.toFloat() / totalCount.toFloat()
                    val availableDays = overview.availableDays

                    item {
                        HeroBannerCard(modifier = Modifier.fillMaxWidth()) {
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            "七天计划 v${plan.version} · 每天 ${plan.dailyMinutes} 分钟",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = cp.heroOnSurface,
                                        )
                                        Text(
                                            "$completedCount / ${plan.tasks.size} 项已完成 · 待办预计 ${overview.remainingMinutes} 分钟",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cp.heroMuted,
                                        )
                                        if (syncing) {
                                            Text(
                                                "正在核对最新任务状态…",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cp.heroAccent,
                                            )
                                        }
                                        if (plan.replanReason.isNotBlank()) {
                                            Text(
                                                "重排依据：${plan.replanReason}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cp.heroMuted,
                                            )
                                        }
                                    }
                                    ProgressRing(
                                        progress = progress,
                                        centerLabel = "${(progress * 100f).roundToInt()}%",
                                        subLabel = "进度",
                                        size = 66.dp,
                                        activeColor = if (progress >= 0.99f) cp.success else cp.heroAccent,
                                    )
                                }

                                Surface(
                                    onClick = {
                                        replanError = null
                                        showReplanDialog = true
                                    },
                                    enabled = !replanBusy && busyTaskId == null,
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.White.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Icon(
                                            imageVector = CareerPilotIcons.Sliders,
                                            contentDescription = null,
                                            tint = cp.heroOnSurface,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            "调整每日时间并重排计划",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = cp.heroOnSurface,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val nextTask = overview.nextPendingTask
                    if (nextTask != null) {
                        item {
                            SurfaceCard(
                                modifier = Modifier.fillMaxWidth().animateContentSize(),
                                borderColor = scheme.primary.copy(alpha = 0.35f),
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
                                        Text(
                                            "下一项待办",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = scheme.primary,
                                        )
                                        StatusBadge("预计 ${nextTask.minutes} 分钟", BadgeTone.WARNING)
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        StatusBadge("第 ${nextTask.day} 天", BadgeTone.NEUTRAL)
                                        StatusBadge(formatTaskTypeLabel(nextTask.taskType), BadgeTone.PRIMARY)
                                        StatusBadge(nextTask.skillName, BadgeTone.NEUTRAL)
                                    }
                                    Text(
                                        nextTask.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            enabled = busyTaskId == null && nextTask.id.isNotBlank(),
                                            shape = RoundedCornerShape(10.dp),
                                            onClick = { onStartTask(nextTask) },
                                        ) {
                                            Text("立即开始", maxLines = 1)
                                        }
                                        if (nextTask.id.isNotBlank()) {
                                            OutlinedButton(
                                                enabled = busyTaskId == null,
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(1.dp, cp.cardBorder),
                                                onClick = { changeTaskStatus(nextTask.id, "completed") },
                                            ) {
                                                Text(
                                                    if (busyTaskId == nextTask.id) "更新中…" else "标记完成",
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        if (overview.effectiveSelectedDay != 0 &&
                                            overview.effectiveSelectedDay != nextTask.day
                                        ) {
                                            TextButton(
                                                onClick = { onSelectDay(nextTask.day) },
                                            ) {
                                                Text("定位第 ${nextTask.day} 天", maxLines = 1)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else if (plan.tasks.isNotEmpty()) {
                        item {
                            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "当前计划已全部处理",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            "可结合最新能力短板重排计划或复盘错题本。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                        )
                                    }
                                    StatusBadge("0 分钟待办", BadgeTone.SUCCESS)
                                }
                            }
                        }
                    }

                    if (availableDays.isNotEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        FilterChip(
                                            selected = overview.effectiveSelectedDay == 0,
                                            onClick = { onSelectDay(0) },
                                            shape = CircleShape,
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = scheme.primaryContainer,
                                                selectedLabelColor = scheme.onPrimaryContainer,
                                            ),
                                            label = { Text("全部 (${plan.tasks.size})") },
                                        )
                                    }
                                    items(availableDays) { day ->
                                        FilterChip(
                                            selected = overview.effectiveSelectedDay == day,
                                            onClick = { onSelectDay(day) },
                                            shape = CircleShape,
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = scheme.primaryContainer,
                                                selectedLabelColor = scheme.onPrimaryContainer,
                                            ),
                                            label = { Text("第 $day 天") },
                                        )
                                    }
                                }
                                Text(
                                    if (overview.effectiveSelectedDay == 0) {
                                        "全部共 ${overview.filteredTasks.size} 项 · ${overview.filteredPendingCount} 项待办（约 ${overview.filteredRemainingMinutes} 分钟）"
                                    } else {
                                        "第 ${overview.effectiveSelectedDay} 天共 ${overview.filteredTasks.size} 项 · ${overview.filteredPendingCount} 项待办（约 ${overview.filteredRemainingMinutes} 分钟）"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    val filteredTasks = overview.filteredTasks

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
                            val stripeColor = when (task.taskType) {
                                "practical_case" -> cp.aiAccent
                                "quiz" -> cp.success
                                else -> scheme.primary
                            }
                            SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                                Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                                    Box(
                                        modifier = Modifier
                                            .width(4.dp)
                                            .fillMaxHeight()
                                            .background(stripeColor),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            StatusBadge("第 ${task.day} 天", BadgeTone.NEUTRAL)
                                            StatusBadge(formatTaskTypeLabel(task.taskType), BadgeTone.PRIMARY)
                                            StatusBadge(formatDifficultyLabel(task.difficulty), BadgeTone.NEUTRAL)
                                            StatusBadge(
                                                formatTaskStatusLabel(task.status),
                                                taskStatusTone(task.status),
                                                showDot = true,
                                            )
                                        }
                                        Text(
                                            task.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Icon(
                                                imageVector = CareerPilotIcons.Clock,
                                                contentDescription = null,
                                                tint = scheme.onSurfaceVariant,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                "${task.skillName} · 预计 ${task.minutes} 分钟",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        if (task.activity.isNotBlank()) {
                                            Text(
                                                task.activity,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = scheme.onSurface,
                                            )
                                        }
                                        task.sourcePath?.let { path ->
                                            Surface(
                                                color = cp.subtleSurface,
                                                shape = RoundedCornerShape(8.dp),
                                            ) {
                                                Text(
                                                    "资料参考：$path",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                                    color = scheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Button(
                                                enabled = busyTaskId == null && task.id.isNotBlank(),
                                                shape = RoundedCornerShape(10.dp),
                                                onClick = { onStartTask(task) },
                                            ) {
                                                Text("开始训练", maxLines = 1)
                                            }
                                            if (task.id.isNotBlank()) {
                                                if (task.status == "pending") {
                                                    OutlinedButton(
                                                        enabled = busyTaskId == null,
                                                        shape = RoundedCornerShape(10.dp),
                                                        border = BorderStroke(1.dp, cp.cardBorder),
                                                        onClick = { changeTaskStatus(task.id, "completed") },
                                                    ) {
                                                        Text(
                                                            if (isUpdating) "更新中…" else "标记完成",
                                                            maxLines = 1,
                                                        )
                                                    }
                                                    TextButton(
                                                        enabled = busyTaskId == null,
                                                        onClick = { changeTaskStatus(task.id, "skipped") },
                                                    ) { Text("跳过", maxLines = 1) }
                                                } else {
                                                    OutlinedButton(
                                                        enabled = busyTaskId == null,
                                                        shape = RoundedCornerShape(10.dp),
                                                        border = BorderStroke(1.dp, cp.cardBorder),
                                                        onClick = { changeTaskStatus(task.id, "pending") },
                                                    ) {
                                                        Text(
                                                            if (isUpdating) "更新中…" else "恢复待办",
                                                            maxLines = 1,
                                                        )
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
}

@Composable
private fun ReplanDialog(
    initialMinutes: Int,
    busy: Boolean,
    errorMessage: String?,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (Int, String?) -> Unit,
) {
    var minutesInput by rememberSaveable { mutableStateOf(initialMinutes.toString()) }
    var reasonInput by rememberSaveable { mutableStateOf("") }
    val parsedMinutes = minutesInput.toIntOrNull()
    val valid = parsedMinutes != null && parsedMinutes in 5..480
    val fieldShape = RoundedCornerShape(12.dp)

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("调整每日时间并重排计划", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "系统会保留已完成与已跳过任务，按当前掌握度缺口与新时长重新编排未完成任务。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                errorMessage?.let { msg ->
                    ErrorBanner(msg, onDismiss = onClearError)
                }
                OutlinedTextField(
                    value = minutesInput,
                    onValueChange = {
                        onClearError()
                        minutesInput = it.filter { c -> c in '0'..'9' }.take(3)
                    },
                    label = { Text("每日学习分钟数（5–480）") },
                    singleLine = true,
                    enabled = !busy,
                    shape = fieldShape,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = reasonInput,
                    onValueChange = {
                        onClearError()
                        reasonInput = it.take(120)
                    },
                    label = { Text("调整原因（选填）") },
                    placeholder = { Text("例如：工作日时间压缩，优先补齐上线指标") },
                    maxLines = 3,
                    enabled = !busy,
                    shape = fieldShape,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && valid,
                shape = RoundedCornerShape(10.dp),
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
