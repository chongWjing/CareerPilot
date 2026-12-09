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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CapabilityScreen(
    api: CareerPilotApi,
    token: String,
    profile: LearningProfile,
    roleName: String,
    dataVersion: Int,
    requestedSection: Int?,
    onSectionConsumed: () -> Unit,
    onGoDiagnostic: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedSection by rememberSaveable { mutableIntStateOf(0) }
    var reloadKey by remember { mutableIntStateOf(0) }

    var masteryState by remember { mutableStateOf<LoadState<MasteryResponse>>(LoadState.Loading) }
    var reportState by remember { mutableStateOf<LoadState<LearningReport>>(LoadState.Loading) }
    var mistakesState by remember { mutableStateOf<LoadState<List<MistakeItem>>>(LoadState.Loading) }
    var skills by remember { mutableStateOf<List<SkillSummary>>(emptyList()) }

    var filterSkillId by rememberSaveable { mutableStateOf<String?>(null) }
    var filterResolved by rememberSaveable { mutableStateOf("unresolved") } // "unresolved" | "all" | "resolved"
    var busyMistakeId by remember { mutableStateOf<String?>(null) }
    var mistakeActionError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(requestedSection) {
        if (requestedSection != null) {
            selectedSection = requestedSection.coerceIn(0, 2)
            onSectionConsumed()
        }
    }

    LaunchedEffect(profile.roleId, dataVersion, reloadKey) {
        skills = runCatching { api.skills(profile.roleId) }.getOrDefault(emptyList())
        masteryState = LoadState.Loading
        reportState = LoadState.Loading
        try {
            masteryState = LoadState.Loaded(api.mastery(token))
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            masteryState = LoadState.Failed(failure.message)
        }
        try {
            reportState = LoadState.Loaded(api.report(token))
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            reportState = LoadState.Failed(failure.message)
        }
    }

    LaunchedEffect(profile.roleId, dataVersion, reloadKey, filterSkillId, filterResolved) {
        mistakesState = LoadState.Loading
        mistakeActionError = null
        val resolvedParam = when (filterResolved) {
            "unresolved" -> false
            "resolved" -> true
            else -> null
        }
        try {
            mistakesState = LoadState.Loaded(api.mistakes(token, filterSkillId, resolvedParam))
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            mistakesState = LoadState.Failed(failure.message)
        }
    }

    fun toggleMistakeResolved(item: MistakeItem) {
        val nextResolved = !item.resolved
        busyMistakeId = item.id
        mistakeActionError = null
        scope.launch {
            try {
                val updated = api.resolveMistake(token, item.id, nextResolved)
                val current = (mistakesState as? LoadState.Loaded)?.data.orEmpty()
                val nextList = current.mapNotNull { entry ->
                    if (entry.id != item.id) {
                        entry
                    } else {
                        val updatedEntry = entry.copy(resolved = updated)
                        when {
                            filterResolved == "unresolved" && updatedEntry.resolved -> null
                            filterResolved == "resolved" && !updatedEntry.resolved -> null
                            else -> updatedEntry
                        }
                    }
                }
                mistakesState = LoadState.Loaded(nextList)
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message)
                else mistakeActionError = failure.message
            } finally {
                busyMistakeId = null
            }
        }
    }

    val sectionTitles = listOf("能力掌握度", "错题本", "成长报告")

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("能力画像", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                StatusBadge(roleName, BadgeTone.PRIMARY)
            }
            TabRow(selectedTabIndex = selectedSection) {
                sectionTitles.forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedSection == idx,
                        onClick = { selectedSection = idx },
                        text = { Text(title, maxLines = 1) },
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (selectedSection) {
                0 -> {
                    when (val state = masteryState) {
                        LoadState.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        is LoadState.Failed -> item { ErrorBanner(state.message, onRetry = { reloadKey++ }) }
                        is LoadState.Loaded -> {
                            val itemsList = state.data.items
                            if (itemsList.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "暂无掌握度评估记录",
                                        description = "完成一次能力诊断、阶段测验或实战任务后，将生成各能力项的动态掌握度。",
                                        actionLabel = "前往能力诊断",
                                        onAction = onGoDiagnostic,
                                    )
                                }
                            } else {
                                items(itemsList, key = { it.skillId }) { item ->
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
                                                    item.skillName,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                StatusBadge(
                                                    formatConfidenceLabel(item.confidence),
                                                    confidenceTone(item.confidence),
                                                )
                                            }
                                            LinearProgressIndicator(
                                                progress = { item.score.toFloat().coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    "当前掌握：${formatPercent(item.score)} / 目标 ${formatPercent(item.targetMastery)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                                Text(
                                                    "样本 ${item.sampleCount} · 权重 ${item.weight}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    FilterChip(
                                        selected = filterResolved == "unresolved",
                                        onClick = { filterResolved = "unresolved" },
                                        label = { Text("未解决") },
                                    )
                                }
                                item {
                                    FilterChip(
                                        selected = filterResolved == "all",
                                        onClick = { filterResolved = "all" },
                                        label = { Text("全部") },
                                    )
                                }
                                item {
                                    FilterChip(
                                        selected = filterResolved == "resolved",
                                        onClick = { filterResolved = "resolved" },
                                        label = { Text("已解决") },
                                    )
                                }
                            }
                            if (skills.any { it.id.isNotBlank() }) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        FilterChip(
                                            selected = filterSkillId == null,
                                            onClick = { filterSkillId = null },
                                            label = { Text("全部能力") },
                                        )
                                    }
                                    items(skills.filter { it.id.isNotBlank() }, key = { it.id }) { skill ->
                                        FilterChip(
                                            selected = filterSkillId == skill.id,
                                            onClick = { filterSkillId = skill.id },
                                            label = { Text(skill.name) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    mistakeActionError?.let { msg ->
                        item { ErrorBanner(msg, onDismiss = { mistakeActionError = null }) }
                    }

                    when (val state = mistakesState) {
                        LoadState.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        is LoadState.Failed -> item { ErrorBanner(state.message, onRetry = { reloadKey++ }) }
                        is LoadState.Loaded -> {
                            val list = state.data
                            if (list.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "当前筛选下没有错题记录",
                                        description = "答题产生的错题会自动沉淀到这里，供阶段强化测验复训。",
                                    )
                                }
                            } else {
                                items(list, key = { it.id }) { item ->
                                    Card(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (item.skillName.isNotBlank()) StatusBadge(item.skillName, BadgeTone.PRIMARY)
                                                StatusBadge(
                                                    if (item.resolved) "已解决" else "待复习",
                                                    if (item.resolved) BadgeTone.SUCCESS else BadgeTone.WARNING,
                                                )
                                                item.errorTags.forEach { tag -> StatusBadge(tag, BadgeTone.NEUTRAL) }
                                            }
                                            Text(item.prompt, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "你的答案：${item.selectedAnswer}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                            Text(
                                                "正确答案：${item.correctAnswer}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            if (item.explanation.isNotBlank()) {
                                                Text(item.explanation, style = MaterialTheme.typography.bodyMedium)
                                            }
                                            val updating = busyMistakeId == item.id
                                            if (item.resolved) {
                                                OutlinedButton(
                                                    enabled = busyMistakeId == null,
                                                    onClick = { toggleMistakeResolved(item) },
                                                ) {
                                                    Text(if (updating) "更新中…" else "恢复待复习")
                                                }
                                            } else {
                                                Button(
                                                    enabled = busyMistakeId == null,
                                                    onClick = { toggleMistakeResolved(item) },
                                                ) {
                                                    Text(if (updating) "更新中…" else "标记已解决")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                2 -> {
                    when (val state = reportState) {
                        LoadState.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        is LoadState.Failed -> item { ErrorBanner(state.message, onRetry = { reloadKey++ }) }
                        is LoadState.Loaded -> {
                            val report = state.data
                            item {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text("任务完成概览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                        val ratio = if (report.totalTasks > 0) {
                                            report.completedTasks.toFloat() / report.totalTasks.toFloat()
                                        } else 0f
                                        LinearProgressIndicator(
                                            progress = { ratio.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Text(
                                            "已完成 ${report.completedTasks} / ${report.totalTasks} 项任务（${formatPercent(ratio.toDouble())}）",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }

                            item {
                                Text("掌握度变化轨迹", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            }
                            if (report.changes.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "暂无掌握度变化记录",
                                        description = "完成诊断、阶段测验或岗位实战后，每次能力波动都会记录原因与前后分值。",
                                    )
                                }
                            } else {
                                items(report.changes, key = { it.id }) { change ->
                                    Card(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    change.skillName,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                StatusBadge(change.sourceType, BadgeTone.PRIMARY)
                                            }
                                            Text(
                                                "${formatPercent(change.beforeScore)} → ${formatPercent(change.afterScore)}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            if (change.reason.isNotBlank()) {
                                                Text(change.reason, style = MaterialTheme.typography.bodySmall)
                                            }
                                            if (change.createdAt.isNotBlank()) {
                                                Text(
                                                    change.createdAt,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                Text("计划调整历史", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            }
                            if (report.planHistory.isEmpty()) {
                                item {
                                    EmptyStateCard(
                                        title = "暂无计划调整历史",
                                        description = "生成计划或调整每日投入时间重排后将在此保留历史版本。",
                                    )
                                }
                            } else {
                                items(report.planHistory, key = { it.id }) { hist ->
                                    Card(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    "版本 v${hist.version} · 每天 ${hist.dailyMinutes} 分钟",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Medium,
                                                )
                                                StatusBadge(
                                                    if (hist.active) "当前生效" else "历史版本",
                                                    if (hist.active) BadgeTone.SUCCESS else BadgeTone.NEUTRAL,
                                                )
                                            }
                                            if (hist.replanReason.isNotBlank()) {
                                                Text(hist.replanReason, style = MaterialTheme.typography.bodySmall)
                                            }
                                            if (hist.createdAt.isNotBlank()) {
                                                Text(
                                                    hist.createdAt,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
