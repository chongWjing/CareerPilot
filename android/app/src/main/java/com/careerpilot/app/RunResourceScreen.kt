package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

private val TERMINAL_RUN_STATUSES = setOf("published", "failed", "interrupted", "rejected")

@Composable
internal fun RunResourceScreen(
    api: CareerPilotApi,
    token: String,
    initialTaskId: String?,
    initialTaskTitle: String?,
    initialRunId: String?,
    autoStart: Boolean,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedTaskId by rememberSaveable(initialTaskId) { mutableStateOf(initialTaskId) }
    var selectedTaskTitle by rememberSaveable(initialTaskTitle) { mutableStateOf(initialTaskTitle.orEmpty()) }
    var startKey by rememberSaveable(initialTaskId, initialRunId) { mutableStateOf<String?>(null) }
    var runId by rememberSaveable(initialRunId) { mutableStateOf(initialRunId) }
    var manualRunInput by rememberSaveable { mutableStateOf("") }

    var plan by remember { mutableStateOf<TrainingPlan?>(null) }
    var runDetail by remember { mutableStateOf<AgentRunDetail?>(null) }
    var events by remember { mutableStateOf<List<AgentRunEvent>>(emptyList()) }
    var lastSeq by rememberSaveable(runId) { mutableIntStateOf(0) }
    var streaming by remember { mutableStateOf(false) }
    var streamDisconnected by remember { mutableStateOf(false) }
    var streamAttempt by remember { mutableIntStateOf(0) }
    var snapshotAttempt by remember { mutableIntStateOf(0) }

    var resource by remember { mutableStateOf<LearningResourceDetail?>(null) }
    var resourceLoading by remember { mutableStateOf(false) }
    var resourceError by remember { mutableStateOf<String?>(null) }
    var resourceAttempt by remember { mutableIntStateOf(0) }
    var resourceTab by rememberSaveable { mutableIntStateOf(0) }
    var activeCitation by remember { mutableStateOf<CitationItem?>(null) }

    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun mergeRunSnapshot(detail: AgentRunDetail) {
        val mergedEvents = (events + detail.events)
            .associateBy { it.seq }
            .values
            .sortedBy { it.seq }
        events = mergedEvents
        lastSeq = maxOf(lastSeq, detail.lastEventId, mergedEvents.maxOfOrNull { it.seq } ?: 0)
        val sanitizedResourceId = if (detail.status == "published") detail.resourceId else null
        runDetail = detail.copy(
            resourceId = sanitizedResourceId,
            events = mergedEvents,
            lastEventId = lastSeq,
        )
        if (detail.status != "published" || sanitizedResourceId == null) {
            resource = null
            resourceError = null
        }
        if (detail.taskId.isNotBlank() && selectedTaskId.isNullOrBlank()) {
            selectedTaskId = detail.taskId
        }
    }

    fun startNewRun(taskId: String, retryOfRunId: String? = null) {
        val key = if (retryOfRunId != null) UUID.randomUUID().toString() else
            startKey ?: UUID.randomUUID().toString().also { startKey = it }
        busy = true
        error = null
        streamDisconnected = false
        scope.launch {
            try {
                val created = api.createRun(token, taskId, key, retryOfRunId)
                events = emptyList()
                lastSeq = 0
                resource = null
                resourceError = null
                runId = created.runId
                mergeRunSnapshot(created)
                streamAttempt++
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (selectedTaskId == null && runId == null) {
            try {
                plan = api.currentPlan(token)
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
            }
        }
        val taskToStart = selectedTaskId
        if (autoStart && taskToStart != null && runId == null && startKey == null) {
            val key = UUID.randomUUID().toString()
            startKey = key
            busy = true
            try {
                val created = api.createRun(token, taskToStart, key)
                runId = created.runId
                mergeRunSnapshot(created)
                streamAttempt++
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
            } finally {
                busy = false
            }
        }
    }

    val activeRunId = runId
    LaunchedEffect(activeRunId, snapshotAttempt) {
        if (activeRunId == null) return@LaunchedEffect
        error = null
        try {
            val detail = api.getRun(token, activeRunId)
            mergeRunSnapshot(detail)
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
        }
    }

    LaunchedEffect(activeRunId, streamAttempt) {
        if (activeRunId == null) return@LaunchedEffect
        val currentStatus = runDetail?.status
        if (currentStatus in TERMINAL_RUN_STATUSES) {
            streaming = false
            return@LaunchedEffect
        }
        streaming = true
        streamDisconnected = false
        var reachedTerminal = false
        try {
            api.streamRunEvents(token, activeRunId, lastSeq).collect { signal ->
                when (signal) {
                    is RunStreamEvent.Frame -> {
                        val ev = signal.event
                        val updatedEvents = (events + ev).associateBy { it.seq }.values.sortedBy { it.seq }
                        events = updatedEvents
                        lastSeq = maxOf(lastSeq, ev.seq)
                        val existing = runDetail
                        val nextStatus = ev.status.ifBlank { existing?.status ?: "running" }
                        val nextResourceId = when (nextStatus) {
                            "rejected", "failed", "interrupted" -> null
                            else -> ev.resourceId ?: existing?.resourceId
                        }
                        if (nextStatus in setOf("rejected", "failed", "interrupted")) {
                            resource = null
                            resourceError = null
                        }
                        runDetail = AgentRunDetail(
                            runId = activeRunId,
                            taskId = existing?.taskId ?: selectedTaskId.orEmpty(),
                            status = nextStatus,
                            stage = ev.stage.ifBlank { existing?.stage.orEmpty() },
                            reworkCount = maxOf(ev.reworkCount, existing?.reworkCount ?: 0),
                            resourceId = nextResourceId,
                            errorMessage = ev.errorMessage ?: existing?.errorMessage,
                            resultSummaryText = existing?.resultSummaryText,
                            events = updatedEvents,
                            lastEventId = lastSeq,
                        )
                    }
                    is RunStreamEvent.End -> {
                        lastSeq = maxOf(lastSeq, signal.lastSeq)
                        reachedTerminal = signal.reachedTerminal
                    }
                }
            }
            runCatching { api.getRun(token, activeRunId) }.onSuccess { snapshot ->
                mergeRunSnapshot(snapshot)
                val terminal = snapshot.status in TERMINAL_RUN_STATUSES
                if (!reachedTerminal && !terminal) {
                    streamDisconnected = true
                }
            }.onFailure { failure ->
                if (failure is CareerPilotApiException && failure.status == 401) {
                    onUnauthorized(failure.message)
                    return@LaunchedEffect
                }
                if (!reachedTerminal) streamDisconnected = true
            }
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            streamDisconnected = true
            error = failure.message
        } catch (cancel: CancellationException) {
            throw cancel
        } finally {
            streaming = false
        }
    }

    val activeResourceId = if (runDetail?.status == "published") runDetail?.resourceId else null
    LaunchedEffect(activeResourceId, runDetail?.status, resourceAttempt) {
        if (activeResourceId == null) {
            resource = null
            resourceError = null
            resourceLoading = false
            return@LaunchedEffect
        }
        resourceLoading = true
        resourceError = null
        try {
            resource = api.getResource(token, activeResourceId)
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) onUnauthorized(failure.message) else resourceError = failure.message
        } finally {
            resourceLoading = false
        }
    }

    activeCitation?.let { citation ->
        SourceChunkDialog(
            api = api,
            token = token,
            citation = citation,
            onUnauthorized = onUnauthorized,
            onDismiss = { activeCitation = null },
        )
    }

    BackHandler(enabled = !busy && activeCitation == null) {
        onBack()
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
            title = "训练运行与资源阅读",
            subtitle = selectedTaskTitle.ifBlank { "多智能体内容生成、SSE 续播与引用溯源" },
            iconRes = R.drawable.cp_icon_agents,
            onBack = onBack,
            backEnabled = !busy,
        )

        if (busy || streaming) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { ErrorBanner(it, onDismiss = { error = null }) }

        if (activeRunId == null) {
            val taskId = selectedTaskId
            if (taskId != null) {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("准备启动多智能体生成", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "任务 ID：$taskId",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = scheme.onSurfaceVariant,
                        )
                        Button(
                            enabled = !busy,
                            onClick = { startNewRun(taskId) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("创建训练运行并订阅进度")
                        }
                    }
                }
            } else {
                val tasks = plan?.tasks.orEmpty().filter { it.id.isNotBlank() }
                if (tasks.isEmpty()) {
                    EmptyStateCard(
                        title = "暂无可生成的计划任务",
                        description = "请先完成能力诊断生成七天计划，或从「今日」任务列表中点击“开始训练”。",
                    )
                } else {
                    Text("选择任务启动生成", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    tasks.forEach { task ->
                        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StatusBadge("第 ${task.day} 天", BadgeTone.NEUTRAL)
                                    StatusBadge(formatTaskTypeLabel(task.taskType), BadgeTone.PRIMARY)
                                }
                                Text(task.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    task.activity,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                                Button(
                                    enabled = !busy,
                                    shape = RoundedCornerShape(10.dp),
                                    onClick = {
                                        selectedTaskId = task.id
                                        selectedTaskTitle = task.title
                                        startKey = null
                                        startNewRun(task.id)
                                    },
                                ) {
                                    Text("发起生成运行")
                                }
                            }
                        }
                    }
                }

                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("恢复已有运行 ID", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = manualRunInput,
                            onValueChange = { manualRunInput = it.trim() },
                            label = { Text("Run UUID") },
                            colors = cpTextFieldColors(),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            enabled = manualRunInput.isNotBlank(),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            onClick = {
                                runId = manualRunInput
                                events = emptyList()
                                lastSeq = 0
                                streamAttempt++
                                snapshotAttempt++
                            },
                        ) {
                            Text("打开并续播运行")
                        }
                    }
                }
            }
        } else {
            val detail = runDetail
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("运行状态", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        StatusBadge(
                            formatRunStatusLabel(detail?.status ?: "queued"),
                            runStatusTone(detail?.status ?: "queued"),
                            showDot = true,
                        )
                    }
                    Surface(
                        color = cp.subtleSurface,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            "运行 ID：$activeRunId",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                    Text(
                        "当前阶段：${detail?.stage?.ifBlank { "等待调度" } ?: "连接中"}  ·  返工次数：${detail?.reworkCount ?: 0}  ·  事件游标：#$lastSeq",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    detail?.errorMessage?.let { errMsg ->
                        Surface(
                            color = scheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (detail.status == "rejected") "驳回原因：$errMsg" else "运行失败原因：$errMsg",
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (streamDisconnected || (!streaming && detail?.status in setOf("queued", "running"))) {
                            Button(
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp),
                                onClick = { streamAttempt++ },
                            ) {
                                Text("从 #$lastSeq 续播")
                            }
                        }
                        OutlinedButton(
                            enabled = !busy,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            onClick = { snapshotAttempt++ },
                        ) {
                            Text("刷新运行快照")
                        }
                        val taskForRetry = selectedTaskId ?: detail?.taskId?.takeIf { it.isNotBlank() }
                        if (taskForRetry != null && detail?.status in setOf("failed", "interrupted", "rejected")) {
                            Button(
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp),
                                onClick = { startNewRun(taskForRetry, retryOfRunId = activeRunId) },
                            ) {
                                Text("重试生成")
                            }
                        }
                    }
                }
            }

            if (events.isNotEmpty()) {
                Text("多智能体真实事件序列（${events.size}）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        events.forEachIndexed { idx, ev ->
                            val dotColor = when (ev.status) {
                                "published" -> cp.success
                                "rejected", "failed" -> scheme.error
                                "interrupted" -> cp.warning
                                else -> scheme.primary
                            }
                            val desc = buildString {
                                append("#${ev.seq} · ${ev.kind}")
                                if (ev.stage.isNotBlank()) append(" [${ev.stage}]")
                                if (ev.status.isNotBlank()) append(" → ${formatRunStatusLabel(ev.status)}")
                                if (ev.reworkCount > 0) append("（返工 ${ev.reworkCount}）")
                                ev.message?.let { append("：$it") }
                                ev.errorMessage?.let { append(" · 错误：$it") }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.fillMaxHeight(),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(top = 5.dp)
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(dotColor),
                                    )
                                    if (idx < events.lastIndex) {
                                        Box(
                                            modifier = Modifier
                                                .width(2.dp)
                                                .weight(1f)
                                                .padding(top = 4.dp)
                                                .background(cp.cardBorder),
                                        )
                                    }
                                }
                                Text(
                                    desc,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(bottom = if (idx < events.lastIndex) 6.dp else 0.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (activeResourceId != null) {
                Text("生成学习资源", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (resourceLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                resourceError?.let {
                    ErrorBanner(it, onRetry = { resourceAttempt++ })
                }
                resource?.let { res ->
                    ResourceReaderSection(
                        resource = res,
                        selectedTab = resourceTab,
                        onSelectTab = { resourceTab = it },
                        onSelectCitation = { activeCitation = it },
                    )
                }
            }
        }
    }
}

@Composable
private fun ResourceReaderSection(
    resource: LearningResourceDetail,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onSelectCitation: (CitationItem) -> Unit,
) {
    val tabs = listOf("讲义", "实战指南", "练习题", "审核引用")
    val cp = CpTheme.colors
    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    resource.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                StatusBadge(
                    if (resource.published) "已审核发布" else "未发布",
                    if (resource.published) BadgeTone.SUCCESS else BadgeTone.WARNING,
                    showDot = true,
                )
            }

            SegmentedPillTabs(
                titles = tabs,
                selectedIndex = selectedTab.coerceIn(0, tabs.lastIndex),
                onSelect = onSelectTab,
            )

            when (selectedTab.coerceIn(0, tabs.lastIndex)) {
                0 -> {
                    if (resource.lectureMarkdown.isBlank()) {
                        Text("暂无讲义正文", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        MarkdownLiteText(resource.lectureMarkdown)
                    }
                    if (resource.citations.isNotEmpty()) {
                        Text("参考引用（点击展开原文）：", style = MaterialTheme.typography.labelLarge)
                        CitationChipsRow(resource.citations, onSelect = onSelectCitation)
                    }
                }
                1 -> {
                    if (resource.caseGuideMarkdown.isBlank()) {
                        Text("暂无实战指南", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        MarkdownLiteText(resource.caseGuideMarkdown)
                    }
                }
                2 -> {
                    if (resource.exerciseJsonText.isBlank()) {
                        Text("暂无配套练习", style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                resource.exerciseJsonText,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
                3 -> {
                    resource.manualReviewNote?.let { note ->
                        Text("人工复核备注：$note", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (resource.reviewReportText.isNotBlank()) {
                        Text("审核报告", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                resource.reviewReportText,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                    if (resource.citations.isEmpty()) {
                        Text("无引用记录", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("引用列表（${resource.citations.size} 条，点击查看原文）：", style = MaterialTheme.typography.titleSmall)
                        CitationChipsRow(resource.citations, onSelect = onSelectCitation)
                    }
                }
            }
        }
    }
}
