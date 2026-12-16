package com.careerpilot.app

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun McqAttemptSection(
    questions: List<AttemptQuestion>,
    answers: Map<String, String>,
    busy: Boolean,
    submitLocked: Boolean,
    submitLabel: String,
    onSelectAnswer: (questionId: String, optionId: String) -> Unit,
    onSubmit: () -> Unit,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    if (questions.isNotEmpty()) {
        val ratio = answers.size.toFloat() / questions.size.toFloat()
        val animatedRatio by animateFloatAsState(
            targetValue = ratio.coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
            label = "mcqProgress",
        )
        SurfaceCard(
            modifier = Modifier.fillMaxWidth().animateContentSize(),
            containerColor = cp.cardSurface,
            borderColor = scheme.primary.copy(alpha = 0.25f),
            cornerRadius = 16.dp,
        ) {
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
                        "作答进度",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                    )
                    StatusBadge("已完成 ${answers.size} / ${questions.size} 题", BadgeTone.PRIMARY, showDot = true)
                }
                LinearProgressIndicator(
                    progress = { animatedRatio },
                    trackColor = cp.subtleSurface,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(CircleShape),
                )
            }
        }
    }

    val dark = isSystemInDarkTheme()
    questions.forEachIndexed { index, question ->
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = scheme.primary,
                        contentColor = scheme.onPrimary,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            "第 ${index + 1} 题",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (question.skillName.isNotBlank()) StatusBadge(question.skillName, BadgeTone.PRIMARY)
                    if (question.difficulty.isNotBlank()) {
                        StatusBadge(formatDifficultyLabel(question.difficulty), BadgeTone.NEUTRAL)
                    }
                }
                Text(
                    question.prompt,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                question.options.forEachIndexed { optIdx, option ->
                    val selected = answers[question.id] == option.id
                    val enabled = !busy && !submitLocked
                    val optionCode = option.id.ifBlank { ('A' + optIdx).toString() }.uppercase()
                    Surface(
                        onClick = { onSelectAnswer(question.id, option.id) },
                        enabled = enabled,
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) scheme.primaryContainer.copy(alpha = 0.60f) else scheme.surface,
                        border = BorderStroke(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) scheme.primary else cp.cardBorder,
                        ),
                        shadowElevation = if (selected && !dark) 2.dp else 0.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (selected) scheme.primary else cp.subtleSurface,
                                contentColor = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        optionCode,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Text(
                                text = option.text,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                color = scheme.onSurface,
                                textAlign = TextAlign.Start,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) {
                                StatusBadge("已选", BadgeTone.PRIMARY)
                            }
                        }
                    }
                }
            }
        }
    }
    val canSubmit = questions.isNotEmpty() && questions.all { it.id in answers }
    PrimaryGradientButton(
        text = if (busy) "正在提交…" else submitLabel,
        enabled = !busy && canSubmit,
        onClick = onSubmit,
        minHeight = 50.dp,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun AttemptResultFeedbackSection(result: AttemptResult) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    if (result.total > 0 || result.skills.isNotEmpty()) {
        val ratio = if (result.total > 0) result.correct.toFloat() / result.total.toFloat() else 0f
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
                            "测评成绩概览",
                            style = MaterialTheme.typography.labelMedium,
                            color = cp.heroMuted,
                        )
                        if (result.total > 0) {
                            Text(
                                "答对 ${result.correct} / ${result.total} 题",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                color = cp.heroOnSurface,
                            )
                        }
                    }
                    if (result.total > 0) {
                        ProgressRing(
                            progress = ratio,
                            centerLabel = "${(ratio * 100f).roundToInt()}%",
                            subLabel = "正确率",
                            size = 68.dp,
                            activeColor = if (ratio >= 0.7f) cp.success else cp.heroAccent,
                        )
                    }
                }

                if (result.skills.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        result.skills.forEach { skill ->
                            val skillRatio = if (skill.total > 0) skill.correct.toFloat() / skill.total.toFloat() else 0f
                            val animatedSkillRatio by animateFloatAsState(
                                targetValue = skillRatio.coerceIn(0f, 1f),
                                animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
                                label = "attemptSkillBar",
                            )
                            val suffix = if (skill.score != null) " · ${formatPercent(skill.score)}" else ""
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        skill.skillName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cp.heroOnSurface,
                                    )
                                    Text(
                                        "${skill.correct} / ${skill.total}$suffix",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cp.heroMuted,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { animatedSkillRatio },
                                    color = if (skillRatio >= 0.7f) cp.success else cp.heroAccent,
                                    trackColor = Color.White.copy(alpha = 0.14f),
                                    strokeCap = StrokeCap.Round,
                                    gapSize = 0.dp,
                                    drawStopIndicator = {},
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (result.errorFocus.isNotEmpty()) {
        SurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            containerColor = cp.warningContainer,
            borderColor = cp.warning.copy(alpha = 0.30f),
            cornerRadius = 14.dp,
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "重点复习建议",
                    style = MaterialTheme.typography.labelLarge,
                    color = cp.onWarningContainer,
                )
                Text(
                    result.errorFocus.joinToString("、"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cp.onWarningContainer,
                )
            }
        }
    }

    if (result.feedback.isNotEmpty()) {
        Text("逐题解析", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        result.feedback.forEachIndexed { idx, fb ->
            val accentColor = if (fb.correct) cp.success else scheme.error
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .background(accentColor),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusBadge(
                                if (fb.correct) "第 ${idx + 1} 题 · 正确" else "第 ${idx + 1} 题 · 错题",
                                if (fb.correct) BadgeTone.SUCCESS else BadgeTone.ERROR,
                                showDot = true,
                            )
                            fb.errorTags.forEach { tag -> StatusBadge(tag, BadgeTone.WARNING) }
                        }
                        if (!fb.correct && fb.correctOptionId.isNotBlank()) {
                            Text(
                                "你的选择：${fb.selectedOptionId}  ·  参考答案：${fb.correctOptionId}",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.error,
                            )
                        }
                        if (fb.explanation.isNotBlank()) {
                            Text(
                                fb.explanation,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlanSummary(plan: TrainingPlan) {
    val cp = CpTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("七天训练计划（v${plan.version}）", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(
            "每天 ${plan.dailyMinutes} 分钟" + if (plan.replanReason.isNotBlank()) " · ${plan.replanReason}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        plan.tasks.forEach { task ->
            val accentColor = when (task.taskType) {
                "practical_case" -> cp.aiAccent
                "quiz" -> cp.success
                else -> MaterialTheme.colorScheme.primary
            }
            SurfaceCard(Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .background(accentColor),
                    )
                    Column(
                        Modifier
                            .weight(1f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusBadge(formatTaskTypeLabel(task.taskType), BadgeTone.PRIMARY)
                            StatusBadge(formatTaskStatusLabel(task.status), taskStatusTone(task.status), showDot = true)
                        }
                        Text(
                            "第 ${task.day} 天 · ${task.title} · ${task.minutes} 分钟",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            task.activity,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        task.sourcePath?.let { path ->
                            Text(
                                "学习资料：$path",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConnectionCheck(api: CareerPilotApi) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var ok by remember { mutableStateOf<Boolean?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedButton(
            enabled = !checking,
            shape = CircleShape,
            border = BorderStroke(1.dp, CpTheme.colors.cardBorder),
            onClick = {
                checking = true
                status = null
                ok = null
                scope.launch {
                    try {
                        val live = api.isLive()
                        ok = live
                        status = if (live) "已连接服务" else "服务返回异常"
                    } catch (error: CareerPilotApiException) {
                        ok = false
                        status = error.message
                    }
                    checking = false
                }
            },
        ) {
            Text(
                if (checking) "正在检查服务…" else "检查服务连接",
                style = MaterialTheme.typography.labelMedium,
            )
        }
        status?.let { msg ->
            StatusBadge(
                text = msg,
                tone = if (ok == true) BadgeTone.SUCCESS else BadgeTone.ERROR,
                showDot = true,
            )
        }
    }
}
