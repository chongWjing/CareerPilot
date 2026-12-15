package com.careerpilot.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal enum class RecommendedTaskScope {
    ALL_PLAN,
    SELECTED_DAY,
    FALLBACK_WEEK,
    NONE,
}

internal data class TodayPlanOverview(
    val availableDays: List<Int>,
    val effectiveSelectedDay: Int,
    val weekNextPendingTask: TrainingTask?,
    val selectedDayNextPendingTask: TrainingTask?,
    val nextPendingTask: TrainingTask?,
    val recommendedScope: RecommendedTaskScope,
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
    val weekNextPendingTask = sortedPending.firstOrNull()
    val selectedDayNextPendingTask = if (effectiveSelectedDay > 0) {
        sortedPending.firstOrNull { it.day == effectiveSelectedDay }
    } else {
        null
    }
    val (nextPendingTask, recommendedScope) = when {
        effectiveSelectedDay == 0 -> {
            weekNextPendingTask to if (weekNextPendingTask != null) {
                RecommendedTaskScope.ALL_PLAN
            } else {
                RecommendedTaskScope.NONE
            }
        }
        selectedDayNextPendingTask != null -> {
            selectedDayNextPendingTask to RecommendedTaskScope.SELECTED_DAY
        }
        weekNextPendingTask != null -> {
            weekNextPendingTask to RecommendedTaskScope.FALLBACK_WEEK
        }
        else -> {
            null to RecommendedTaskScope.NONE
        }
    }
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
        weekNextPendingTask = weekNextPendingTask,
        selectedDayNextPendingTask = selectedDayNextPendingTask,
        nextPendingTask = nextPendingTask,
        recommendedScope = recommendedScope,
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

    val scheme = MaterialTheme.colorScheme

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        BrandLogoMark(size = 30.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text("今日训练", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text(
                                roleName,
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (loadedPlan != null) {
                        TextButton(
                            enabled = !replanBusy && busyTaskId == null,
                            onClick = {
                                replanError = null
                                showReplanDialog = true
                            },
                        ) {
                            Icon(
                                imageVector = CareerPilotIcons.Sliders,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("调整计划", maxLines = 1)
                        }
                    }
                }
                if (profile.goal.isNotBlank()) {
                    Text(
                        "目标：${profile.goal}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
                    val availableDays = overview.availableDays
                    val featuredTaskId = overview.nextPendingTask?.id.orEmpty()

                    item {
                        TodayFocusTaskCard(
                            overview = overview,
                            busyTaskId = busyTaskId,
                            onStartTask = onStartTask,
                            onMarkCompleted = { taskId -> changeTaskStatus(taskId, "completed") },
                            onSelectDay = onSelectDay,
                            onOpenReplan = {
                                replanError = null
                                showReplanDialog = true
                            },
                        )
                    }

                    item {
                        TodayWeeklyProgressStrip(
                            plan = plan,
                            remainingMinutes = overview.remainingMinutes,
                            syncing = syncing,
                        )
                    }

                    if (availableDays.isNotEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        DayPillButton(
                                            label = "全部 (${plan.tasks.size})",
                                            selected = overview.effectiveSelectedDay == 0,
                                            onClick = { onSelectDay(0) },
                                        )
                                    }
                                    items(availableDays) { day ->
                                        DayPillButton(
                                            label = "第 $day 天",
                                            selected = overview.effectiveSelectedDay == day,
                                            onClick = { onSelectDay(day) },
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
                            TodayTaskRowCard(
                                task = task,
                                isFeatured = task.id.isNotBlank() && task.id == featuredTaskId,
                                busyTaskId = busyTaskId,
                                onStartTask = onStartTask,
                                onChangeStatus = ::changeTaskStatus,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodayFocusTaskCard(
    overview: TodayPlanOverview,
    busyTaskId: String?,
    onStartTask: (TrainingTask) -> Unit,
    onMarkCompleted: (String) -> Unit,
    onSelectDay: (Int) -> Unit,
    onOpenReplan: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors
    val nextTask = overview.nextPendingTask
    if (nextTask == null || overview.recommendedScope == RecommendedTaskScope.NONE) {
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        "当前计划已全部处理",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "可重新调整每日时间重排计划，或前往能力页复盘错题本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
                    onClick = onOpenReplan,
                ) {
                    Text("调整计划", maxLines = 1)
                }
            }
        }
        return
    }

    val scopeCaption = when (overview.recommendedScope) {
        RecommendedTaskScope.SELECTED_DAY -> "第 ${overview.effectiveSelectedDay} 天推荐任务"
        RecommendedTaskScope.FALLBACK_WEEK -> "第 ${overview.effectiveSelectedDay} 天任务已全部处理 · 继续本周待办（第 ${nextTask.day} 天）"
        RecommendedTaskScope.ALL_PLAN -> "下一项推荐任务 · 第 ${nextTask.day} 天"
        RecommendedTaskScope.NONE -> ""
    }

    SurfaceCard(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        borderColor = scheme.primary.copy(alpha = 0.32f),
        cornerRadius = 18.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = scopeCaption,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.primary,
            )
            Text(
                text = nextTask.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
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
                    text = "预计 ${nextTask.minutes} 分钟 · ${nextTask.skillName} · ${formatTaskTypeLabel(nextTask.taskType)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (nextTask.activity.isNotBlank()) {
                Text(
                    text = nextTask.activity,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrimaryGradientButton(
                    text = "开始训练",
                    enabled = busyTaskId == null && nextTask.id.isNotBlank(),
                    minHeight = 44.dp,
                    cornerRadius = 12.dp,
                    onClick = { onStartTask(nextTask) },
                )
                if (nextTask.id.isNotBlank()) {
                    TextButton(
                        enabled = busyTaskId == null,
                        onClick = { onMarkCompleted(nextTask.id) },
                    ) {
                        Text(
                            if (busyTaskId == nextTask.id) "更新中…" else "标记完成",
                            maxLines = 1,
                        )
                    }
                }
                if (overview.recommendedScope == RecommendedTaskScope.FALLBACK_WEEK) {
                    TextButton(
                        enabled = busyTaskId == null,
                        onClick = { onSelectDay(nextTask.day) },
                    ) {
                        Text("切到第 ${nextTask.day} 天", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TodayWeeklyProgressStrip(
    plan: TrainingPlan,
    remainingMinutes: Int,
    syncing: Boolean,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val completedCount = plan.tasks.count { it.status == "completed" }
    val totalCount = plan.tasks.size.coerceAtLeast(1)
    val progress = (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "七天计划 v${plan.version} · 已完成 $completedCount/${plan.tasks.size} · 待办约 $remainingMinutes 分钟",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${(progress * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (progress >= 0.99f) cp.success else scheme.primary,
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                color = if (progress >= 0.99f) cp.success else scheme.primary,
                trackColor = cp.subtleSurface,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
            )
            if (syncing || plan.replanReason.isNotBlank()) {
                val note = if (syncing) "正在核对最新任务状态…" else "重排依据：${plan.replanReason}"
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (syncing) scheme.primary else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodayTaskRowCard(
    task: TrainingTask,
    isFeatured: Boolean,
    busyTaskId: String?,
    onStartTask: (TrainingTask) -> Unit,
    onChangeStatus: (taskId: String, nextStatus: String) -> Unit,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val isUpdating = busyTaskId == task.id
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
                    text = "第 ${task.day} 天 · ${formatTaskTypeLabel(task.taskType)} · ${formatDifficultyLabel(task.difficulty)} · ${task.minutes} 分钟",
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StatusBadge(
                    formatTaskStatusLabel(task.status),
                    taskStatusTone(task.status),
                    showDot = true,
                )
            }
            Text(
                text = task.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "能力项：${task.skillName}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (task.activity.isNotBlank()) {
                Text(
                    text = task.activity,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                )
            }
            task.sourcePath?.let { path ->
                Text(
                    text = "资料参考：$path",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (task.id.isNotBlank()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (task.status == "pending") {
                        if (isFeatured) {
                            Text(
                                text = "已在上方推荐",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.primary,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        } else {
                            OutlinedButton(
                                enabled = busyTaskId == null,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, cp.cardBorder),
                                onClick = { onStartTask(task) },
                            ) {
                                Text("开始训练", maxLines = 1)
                            }
                        }
                        TextButton(
                            enabled = busyTaskId == null,
                            onClick = { onChangeStatus(task.id, "completed") },
                        ) {
                            Text(
                                if (isUpdating) "更新中…" else "标记完成",
                                maxLines = 1,
                            )
                        }
                        TextButton(
                            enabled = busyTaskId == null,
                            onClick = { onChangeStatus(task.id, "skipped") },
                        ) { Text("跳过", maxLines = 1) }
                    } else {
                        TextButton(
                            enabled = busyTaskId == null,
                            onClick = { onChangeStatus(task.id, "pending") },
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

@Composable
private fun DayPillButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors
    val dark = isSystemInDarkTheme()
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) scheme.primary else cp.cardSurface,
        border = BorderStroke(1.dp, if (selected) scheme.primary else cp.cardBorder),
        shadowElevation = if (selected && !dark) 2.dp else 0.dp,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else scheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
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
    val fieldShape = RoundedCornerShape(14.dp)
    val textColors = cpTextFieldColors()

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
                    colors = textColors,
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
                    colors = textColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            PrimaryGradientButton(
                text = if (busy) "正在重排…" else "确认重排",
                enabled = !busy && valid,
                minHeight = 40.dp,
                cornerRadius = 10.dp,
                onClick = { if (valid) onConfirm(parsedMinutes, reasonInput.trim().ifBlank { null }) },
            )
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}
