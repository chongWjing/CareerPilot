package com.careerpilot.app

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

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
    onAskTutor: (String) -> Unit = {},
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
    var filterResolved by rememberSaveable { mutableStateOf("unresolved") }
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
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TactileIconBadge(
                        drawableRes = R.drawable.cp_icon_diagnostic,
                        size = 36.dp,
                        cornerRadius = 10.dp,
                    )
                    Text("能力画像", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                }
                StatusBadge(roleName, BadgeTone.PRIMARY, showDot = true)
            }
            SegmentedPillTabs(
                titles = sectionTitles,
                selectedIndex = selectedSection,
                onSelect = { selectedSection = it },
            )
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
                                val totalWeight = itemsList.sumOf { it.weight.coerceAtLeast(0.01) }
                                val weightedAvg = if (totalWeight > 0.0) {
                                    itemsList.sumOf { it.score * it.weight.coerceAtLeast(0.01) } / totalWeight
                                } else {
                                    0.0
                                }
                                val weightedTarget = if (totalWeight > 0.0) {
                                    itemsList.sumOf { it.targetMastery * it.weight.coerceAtLeast(0.01) } / totalWeight
                                } else {
                                    0.8
                                }
                                val reachedCount = itemsList.count { it.score >= it.targetMastery }

                                item {
                                    HeroBannerCard(modifier = Modifier.fillMaxWidth()) {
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
                                                    "岗位综合胜任度",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = cp.heroOnSurface,
                                                )
                                                Text(
                                                    "$reachedCount / ${itemsList.size} 项达标 · 目标 ${formatPercent(weightedTarget)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cp.heroMuted,
                                                )
                                                Text(
                                                    "综合诊断、阶段测验与岗位实战实时加权更新",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cp.heroMuted,
                                                )
                                            }
                                            ProgressRing(
                                                progress = weightedAvg.toFloat(),
                                                centerLabel = formatPercent(weightedAvg),
                                                subLabel = "当前",
                                                size = 72.dp,
                                                activeColor = if (weightedAvg >= weightedTarget) cp.success else cp.heroAccent,
                                            )
                                        }
                                    }
                                }

                                if (itemsList.size >= 3) {
                                    item {
                                        SkillRadarChart(
                                            items = itemsList,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }

                                items(itemsList, key = { it.skillId }) { item ->
                                    val barColor = when {
                                        item.score >= item.targetMastery -> cp.success
                                        item.score >= 0.5 -> scheme.primary
                                        else -> cp.warning
                                    }
                                    SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                                        Column(
                                            modifier = Modifier.padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        item.skillName,
                                                        style = MaterialTheme.typography.titleMedium,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                    Spacer(Modifier.height(4.dp))
                                                    StatusBadge(
                                                        formatConfidenceLabel(item.confidence),
                                                        confidenceTone(item.confidence),
                                                        showDot = true,
                                                    )
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = barColor.copy(alpha = 0.12f),
                                                    border = BorderStroke(1.dp, barColor.copy(alpha = 0.25f)),
                                                ) {
                                                    Text(
                                                        text = formatPercent(item.score),
                                                        style = MaterialTheme.typography.titleMedium,
                                                        color = barColor,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                    )
                                                }
                                            }

                                            MasteryBarWithTarget(
                                                score = item.score.toFloat(),
                                                target = item.targetMastery.toFloat(),
                                                fillColor = barColor,
                                                trackColor = cp.subtleSurface,
                                                tickColor = scheme.onSurface.copy(alpha = 0.55f),
                                            )

                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    "目标线 ${formatPercent(item.targetMastery)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                                Text(
                                                    "样本 ${item.sampleCount} · 权重 ${item.weight}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = scheme.onSurfaceVariant,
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
                                    CapabilityFilterPill(
                                        label = "未解决",
                                        selected = filterResolved == "unresolved",
                                        onClick = { filterResolved = "unresolved" },
                                    )
                                }
                                item {
                                    CapabilityFilterPill(
                                        label = "全部",
                                        selected = filterResolved == "all",
                                        onClick = { filterResolved = "all" },
                                    )
                                }
                                item {
                                    CapabilityFilterPill(
                                        label = "已解决",
                                        selected = filterResolved == "resolved",
                                        onClick = { filterResolved = "resolved" },
                                    )
                                }
                            }
                            if (skills.any { it.id.isNotBlank() }) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        CapabilityFilterPill(
                                            label = "全部能力",
                                            selected = filterSkillId == null,
                                            onClick = { filterSkillId = null },
                                        )
                                    }
                                    items(skills.filter { it.id.isNotBlank() }, key = { it.id }) { skill ->
                                        CapabilityFilterPill(
                                            label = skill.name,
                                            selected = filterSkillId == skill.id,
                                            onClick = { filterSkillId = skill.id },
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
                                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (item.skillName.isNotBlank()) StatusBadge(item.skillName, BadgeTone.PRIMARY)
                                                StatusBadge(
                                                    if (item.dueForReview && item.resolved) "到期复训" else if (item.resolved) "已解决" else "待复习",
                                                    if (item.dueForReview) BadgeTone.WARNING else if (item.resolved) BadgeTone.SUCCESS else BadgeTone.WARNING,
                                                    showDot = true,
                                                )
                                                val retentionPct = (item.retrievability * 100.0).roundToInt().coerceIn(0, 100)
                                                StatusBadge("记忆保持 $retentionPct%", BadgeTone.NEUTRAL)
                                                if (item.stabilityDays >= 1.0) {
                                                    StatusBadge(
                                                        "稳定 ${String.format(Locale.US, "%.1f", item.stabilityDays)}天",
                                                        BadgeTone.NEUTRAL,
                                                    )
                                                }
                                                if (item.lapses > 1) {
                                                    StatusBadge("复错 ${item.lapses}次", BadgeTone.ERROR)
                                                }
                                                item.errorTags.forEach { tag -> StatusBadge(tag, BadgeTone.NEUTRAL) }
                                            }
                                            val retentionRatio = item.retrievability.toFloat().coerceIn(0f, 1f)
                                            val retentionColor = when {
                                                retentionRatio >= 0.8f -> cp.success
                                                retentionRatio >= 0.5f -> scheme.primary
                                                else -> cp.warning
                                            }
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Text(
                                                        "FSRS 记忆强度",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = scheme.onSurfaceVariant,
                                                    )
                                                    Text(
                                                        "${(retentionRatio * 100f).roundToInt()}%",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = retentionColor,
                                                    )
                                                }
                                                LinearProgressIndicator(
                                                    progress = { retentionRatio },
                                                    color = retentionColor,
                                                    trackColor = cp.subtleSurface,
                                                    strokeCap = StrokeCap.Round,
                                                    gapSize = 0.dp,
                                                    drawStopIndicator = {},
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(6.dp)
                                                        .clip(CircleShape),
                                                )
                                            }
                                            Text(
                                                item.prompt,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Surface(
                                                color = scheme.errorContainer,
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .width(3.dp)
                                                            .fillMaxHeight()
                                                            .background(scheme.error),
                                                    )
                                                    Text(
                                                        "你的答案：${item.selectedAnswer}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = scheme.onErrorContainer,
                                                        modifier = Modifier.padding(10.dp),
                                                    )
                                                }
                                            }
                                            Surface(
                                                color = cp.successContainer,
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .width(3.dp)
                                                            .fillMaxHeight()
                                                            .background(cp.success),
                                                    )
                                                    Text(
                                                        "正确答案：${item.correctAnswer}",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = cp.onSuccessContainer,
                                                        modifier = Modifier.padding(10.dp),
                                                    )
                                                }
                                            }
                                            if (item.explanation.isNotBlank()) {
                                                Text(
                                                    item.explanation,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                            }
                                            val updating = busyMistakeId == item.id
                                            val tagsPart = if (item.errorTags.isNotEmpty()) {
                                                "（错因标签：${item.errorTags.joinToString("、")}）"
                                            } else {
                                                ""
                                            }
                                            val tutorPrompt = buildString {
                                                append("我在")
                                                if (item.skillName.isNotBlank()) append("「${item.skillName}」")
                                                append("做错了这道题")
                                                append(tagsPart)
                                                append("：「${item.prompt.take(90)}」。我误选了「${item.selectedAnswer}」，")
                                                append("请结合岗位资料对比「${item.correctAnswer}」讲解易混点和判断步骤。")
                                            }
                                            FlowRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                if (item.resolved) {
                                                    OutlinedButton(
                                                        enabled = busyMistakeId == null,
                                                        shape = RoundedCornerShape(10.dp),
                                                        border = BorderStroke(1.dp, cp.cardBorder),
                                                        onClick = { toggleMistakeResolved(item) },
                                                    ) {
                                                        Text(if (updating) "更新中…" else "恢复待复习", maxLines = 1)
                                                    }
                                                } else {
                                                    Button(
                                                        enabled = busyMistakeId == null,
                                                        shape = RoundedCornerShape(10.dp),
                                                        onClick = { toggleMistakeResolved(item) },
                                                    ) {
                                                        Text(if (updating) "更新中…" else "标记已解决", maxLines = 1)
                                                    }
                                                }
                                                Surface(
                                                    onClick = { if (busyMistakeId == null) onAskTutor(tutorPrompt) },
                                                    enabled = busyMistakeId == null,
                                                    shape = CircleShape,
                                                    color = cp.aiAccentContainer,
                                                    border = BorderStroke(1.dp, cp.aiAccent.copy(alpha = 0.32f)),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Icon(
                                                            imageVector = CareerPilotIcons.Sparkles,
                                                            contentDescription = null,
                                                            tint = cp.aiAccent,
                                                            modifier = Modifier.size(16.dp),
                                                        )
                                                        Text(
                                                            "问助教补救",
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = cp.onAiAccentContainer,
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

                2 -> {
                    when (val state = reportState) {
                        LoadState.Loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        is LoadState.Failed -> item { ErrorBanner(state.message, onRetry = { reloadKey++ }) }
                        is LoadState.Loaded -> {
                            val report = state.data
                            val ratio = if (report.totalTasks > 0) {
                                report.completedTasks.toFloat() / report.totalTasks.toFloat()
                            } else {
                                0f
                            }
                            item {
                                HeroBannerCard(modifier = Modifier.fillMaxWidth()) {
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
                                                "阶段成长报告",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = cp.heroOnSurface,
                                            )
                                            Text(
                                                "已完成 ${report.completedTasks} / ${report.totalTasks} 项任务",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cp.heroMuted,
                                            )
                                            Text(
                                                "累计 ${report.changes.size} 次能力更新 · 计划版本 ${report.planHistory.size} 轮",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cp.heroMuted,
                                            )
                                        }
                                        ProgressRing(
                                            progress = ratio.coerceIn(0f, 1f),
                                            centerLabel = formatPercent(ratio.toDouble()),
                                            subLabel = "任务完成",
                                            size = 72.dp,
                                            activeColor = if (ratio >= 0.8f) cp.success else cp.heroAccent,
                                        )
                                    }
                                }
                            }

                            item {
                                Text("掌握度变化轨迹", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                                    val deltaPct = ((change.afterScore - change.beforeScore) * 100.0).roundToInt()
                                    val deltaLabel = when {
                                        deltaPct > 0 -> "+$deltaPct%"
                                        deltaPct < 0 -> "$deltaPct%"
                                        else -> "0%"
                                    }
                                    val deltaTone = when {
                                        deltaPct > 0 -> BadgeTone.SUCCESS
                                        deltaPct < 0 -> BadgeTone.ERROR
                                        else -> BadgeTone.NEUTRAL
                                    }
                                    val stripeColor = when {
                                        deltaPct > 0 -> cp.success
                                        deltaPct < 0 -> scheme.error
                                        else -> cp.cardBorder
                                    }
                                    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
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
                                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        change.skillName,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        StatusBadge(deltaLabel, deltaTone)
                                                        StatusBadge(formatSourceTypeLabel(change.sourceType), BadgeTone.PRIMARY)
                                                    }
                                                }
                                                Text(
                                                    "${formatPercent(change.beforeScore)} → ${formatPercent(change.afterScore)}",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                if (change.reason.isNotBlank()) {
                                                    Text(
                                                        change.reason,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = scheme.onSurfaceVariant,
                                                    )
                                                }
                                                val formattedTime = formatShortTimestamp(change.createdAt)
                                                if (formattedTime.isNotBlank()) {
                                                    Text(
                                                        formattedTime,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = scheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            item {
                                Text("计划调整历史", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                                                    "版本 v${hist.version} · 每天 ${hist.dailyMinutes} 分钟",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                StatusBadge(
                                                    if (hist.active) "当前生效" else "历史版本",
                                                    if (hist.active) BadgeTone.SUCCESS else BadgeTone.NEUTRAL,
                                                    showDot = true,
                                                )
                                            }
                                            if (hist.replanReason.isNotBlank()) {
                                                Text(
                                                    hist.replanReason,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                            }
                                            val formattedTime = formatShortTimestamp(hist.createdAt)
                                            if (formattedTime.isNotBlank()) {
                                                Text(
                                                    formattedTime,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = scheme.onSurfaceVariant,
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

@Composable
private fun CapabilityFilterPill(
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
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
internal fun SkillRadarChart(
    items: List<SkillMasteryItem>,
    modifier: Modifier = Modifier,
) {
    val radarItems = items.take(4)
    if (radarItems.size < 3) return

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()
    val labelBaseStyle = MaterialTheme.typography.labelSmall.copy(
        color = scheme.onSurface,
        fontWeight = FontWeight.SemiBold,
    )
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { revealed = true }
    val revealFraction by animateFloatAsState(
        targetValue = if (revealed) 1f else 0.05f,
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
        label = "radarReveal",
    )
    val animatedScores = radarItems.map { item ->
        val scoreAnim by animateFloatAsState(
            targetValue = item.score.toFloat().coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
            label = "radarScore_${item.skillId}",
        )
        scoreAnim * revealFraction
    }

    SurfaceCard(modifier = modifier.animateContentSize()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "能力掌握雷达",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "对比 80% 岗位目标基线",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                StatusBadge("${radarItems.size} 维评估", BadgeTone.PRIMARY)
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(272.dp),
            ) {
                val count = radarItems.size
                val cx = size.width / 2f
                val cy = size.height / 2f
                val maxRadius = minOf(size.width * 0.24f, size.height * 0.30f)
                val angles = List(count) { idx -> -PI / 2.0 + (2.0 * PI * idx / count) }

                fun vertexAt(angle: Double, fraction: Float): Offset = Offset(
                    x = cx + (maxRadius * fraction * cos(angle)).toFloat(),
                    y = cy + (maxRadius * fraction * sin(angle)).toFloat(),
                )

                fun buildPolygonPath(fractions: List<Float>): Path = Path().apply {
                    fractions.forEachIndexed { idx, fraction ->
                        val point = vertexAt(angles[idx], fraction)
                        if (idx == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                    }
                    close()
                }

                // Concentric grid polygons (25%, 50%, 75%, 100%)
                val levels = listOf(0.25f, 0.50f, 0.75f, 1.0f)
                levels.reversed().forEach { level ->
                    val gridPath = buildPolygonPath(List(count) { level })
                    if (level == 1.0f) {
                        drawPath(path = gridPath, color = cp.subtleSurface.copy(alpha = 0.55f))
                    }
                    drawPath(
                        path = gridPath,
                        color = cp.cardBorder,
                        style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Round),
                    )
                }

                // Axis spokes from center
                angles.forEach { angle ->
                    drawLine(
                        color = cp.cardBorder,
                        start = Offset(cx, cy),
                        end = vertexAt(angle, 1.0f),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                // 80% target reference polygon
                val targetPath = buildPolygonPath(List(count) { 0.80f })
                drawPath(
                    path = targetPath,
                    color = cp.success.copy(alpha = 0.06f),
                )
                drawPath(
                    path = targetPath,
                    color = cp.success.copy(alpha = 0.80f),
                    style = Stroke(
                        width = 1.6.dp.toPx(),
                        join = StrokeJoin.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f), 0f),
                    ),
                )

                // Current mastery filled polygon + stroke + vertex dots
                val masteryPoints = animatedScores.mapIndexed { idx, value ->
                    vertexAt(angles[idx], value.coerceIn(0.03f, 1f))
                }
                val masteryPath = Path().apply {
                    masteryPoints.forEachIndexed { idx, pt ->
                        if (idx == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                    }
                    close()
                }
                drawPath(
                    path = masteryPath,
                    brush = Brush.radialGradient(
                        colors = listOf(
                            scheme.primary.copy(alpha = 0.34f),
                            cp.aiAccent.copy(alpha = 0.14f),
                        ),
                        center = Offset(cx, cy),
                        radius = maxRadius,
                    ),
                )
                drawPath(
                    path = masteryPath,
                    color = scheme.primary,
                    style = Stroke(width = 2.2.dp.toPx(), join = StrokeJoin.Round),
                )
                masteryPoints.forEach { pt ->
                    drawCircle(
                        color = scheme.primary.copy(alpha = 0.22f),
                        radius = 8.dp.toPx(),
                        center = pt,
                    )
                    drawCircle(
                        color = cp.cardSurface,
                        radius = 5.5.dp.toPx(),
                        center = pt,
                    )
                    drawCircle(
                        color = scheme.primary,
                        radius = 3.8.dp.toPx(),
                        center = pt,
                    )
                }

                // Labeled skill axes positioned outside outer polygon without clipping
                val labelGap = 10.dp.toPx()
                val sideMaxWidth = ((size.width / 2f) - maxRadius - labelGap - 4.dp.toPx())
                    .toInt()
                    .coerceAtLeast(64.dp.roundToPx())
                val topBottomMaxWidth = (size.width * 0.56f).toInt().coerceAtLeast(120.dp.roundToPx())

                radarItems.forEachIndexed { idx, item ->
                    val angle = angles[idx]
                    val cosA = cos(angle)
                    val sinA = sin(angle)
                    val isHorizontalLeft = cosA < -0.35
                    val isHorizontalRight = cosA > 0.35
                    val textAlign = when {
                        isHorizontalLeft -> TextAlign.End
                        isHorizontalRight -> TextAlign.Start
                        else -> TextAlign.Center
                    }
                    val maxWidthPx = if (isHorizontalLeft || isHorizontalRight) sideMaxWidth else topBottomMaxWidth
                    val labelText = buildAnnotatedString {
                        append(item.skillName)
                        append("\n")
                        withStyle(SpanStyle(color = scheme.primary, fontWeight = FontWeight.Bold)) {
                            append(formatPercent(item.score))
                        }
                    }
                    val measured = textMeasurer.measure(
                        text = labelText,
                        style = labelBaseStyle.copy(textAlign = textAlign),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 3,
                        constraints = Constraints(maxWidth = maxWidthPx),
                    )
                    val tip = vertexAt(angle, 1.0f)
                    val rawX = when {
                        isHorizontalLeft -> tip.x - labelGap - measured.size.width
                        isHorizontalRight -> tip.x + labelGap
                        else -> tip.x - measured.size.width / 2f
                    }
                    val rawY = when {
                        sinA < -0.5 -> tip.y - labelGap - measured.size.height
                        sinA > 0.5 -> tip.y + labelGap
                        else -> tip.y - measured.size.height / 2f
                    }
                    val clampedX = rawX.coerceIn(0f, (size.width - measured.size.width).coerceAtLeast(0f))
                    val clampedY = rawY.coerceIn(0f, (size.height - measured.size.height).coerceAtLeast(0f))
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(clampedX, clampedY),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(scheme.primary),
                    )
                    Text(
                        "当前掌握度",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(14.dp)
                            .height(2.dp)
                            .background(cp.success),
                    )
                    Text(
                        "80% 目标参考线",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MasteryBarWithTarget(
    score: Float,
    target: Float,
    fillColor: Color,
    trackColor: Color,
    tickColor: Color,
) {
    val animatedScore by animateFloatAsState(
        targetValue = score.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "masteryBar",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val barHeight = 8.dp.toPx()
            val topY = (size.height - barHeight) / 2f
            val radius = CornerRadius(barHeight / 2f, barHeight / 2f)
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(0f, topY),
                size = Size(size.width, barHeight),
                cornerRadius = radius,
            )
            val fillWidth = (size.width * animatedScore).coerceAtLeast(if (animatedScore > 0f) barHeight else 0f)
            if (fillWidth > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(fillColor, fillColor.copy(alpha = 0.80f)),
                        startX = 0f,
                        endX = fillWidth,
                    ),
                    topLeft = Offset(0f, topY),
                    size = Size(fillWidth, barHeight),
                    cornerRadius = radius,
                )
            }
            val targetX = size.width * target.coerceIn(0.05f, 0.98f)
            drawLine(
                color = tickColor,
                start = Offset(targetX, 0f),
                end = Offset(targetX, size.height),
                strokeWidth = 2.dp.toPx(),
            )
            drawCircle(
                color = tickColor,
                radius = 3.dp.toPx(),
                center = Offset(targetX, size.height / 2f),
            )
        }
    }
}
