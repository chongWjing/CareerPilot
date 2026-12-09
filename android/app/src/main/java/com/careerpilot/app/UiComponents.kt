package com.careerpilot.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Loaded<T>(val data: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

internal enum class BadgeTone { PRIMARY, SUCCESS, WARNING, ERROR, NEUTRAL }

@Composable
internal fun StatusBadge(text: String, tone: BadgeTone = BadgeTone.NEUTRAL) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (tone) {
        BadgeTone.PRIMARY -> scheme.primaryContainer to scheme.onPrimaryContainer
        BadgeTone.SUCCESS -> scheme.secondaryContainer to scheme.onSecondaryContainer
        BadgeTone.WARNING -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        BadgeTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
        BadgeTone.NEUTRAL -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(
        color = container,
        contentColor = content,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, enabled = backEnabled) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun ErrorBanner(
    message: String,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            if (onRetry != null || onDismiss != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    onRetry?.let { TextButton(onClick = it) { Text("重试") } }
                    onDismiss?.let { TextButton(onClick = it) { Text("关闭") } }
                }
            }
        }
    }
}

@Composable
internal fun EmptyStateCard(
    title: String,
    description: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CitationChipsRow(
    citations: List<CitationItem>,
    onSelect: (CitationItem) -> Unit,
) {
    if (citations.isEmpty()) return
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        citations.forEach { citation ->
            val label = buildString {
                append("[${citation.citationIndex}] ")
                append(citation.heading.ifBlank { citation.title }.ifBlank { "查看来源" })
            }
            AssistChip(
                onClick = { onSelect(citation) },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
internal fun SourceChunkDialog(
    api: CareerPilotApi,
    token: String,
    citation: CitationItem,
    onUnauthorized: suspend (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var reloadCount by remember(citation.id, citation.chunkId) { mutableIntStateOf(0) }
    var state by remember(citation.id, citation.chunkId) {
        mutableStateOf<LoadState<SourceChunkDetail>>(LoadState.Loading)
    }

    LaunchedEffect(citation.chunkId, reloadCount) {
        val chunkId = citation.chunkId
        if (chunkId == null || chunkId <= 0) {
            state = LoadState.Loaded(
                SourceChunkDetail(
                    chunkId = 0,
                    documentId = null,
                    sourcePath = citation.sourcePath,
                    title = citation.title,
                    heading = citation.heading,
                    startLine = citation.startLine,
                    text = citation.snippet.ifBlank { "暂无可展开的原文片段" },
                    contentSha256 = null,
                ),
            )
            return@LaunchedEffect
        }
        state = LoadState.Loading
        try {
            state = LoadState.Loaded(api.getSourceChunk(token, chunkId))
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                onDismiss()
            } else {
                state = LoadState.Failed(failure.message)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                citation.title.ifBlank { "来源原文定位" },
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (val current = state) {
                    LoadState.Loading -> {
                        Text("正在加载原文片段…", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is LoadState.Failed -> {
                        ErrorBanner(current.message, onRetry = { reloadCount++ })
                        if (citation.snippet.isNotBlank()) {
                            Text("引用摘要：", style = MaterialTheme.typography.labelMedium)
                            SelectionContainer { Text(citation.snippet, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                    is LoadState.Loaded -> {
                        val detail = current.data
                        if (detail.heading.isNotBlank()) {
                            Text("章节：${detail.heading}", style = MaterialTheme.typography.labelLarge)
                        }
                        val loc = buildString {
                            append(detail.sourcePath.ifBlank { "未知路径" })
                            if (detail.startLine > 0) append(" : 第 ${detail.startLine} 行")
                        }
                        Text(
                            loc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    detail.text.ifBlank { citation.snippet.ifBlank { "无正文内容" } },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
internal fun MarkdownLiteText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(
                        inlineMarkdown(block.text),
                        style = style,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                is MdBlock.Quote -> Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        inlineMarkdown(block.text),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                is MdBlock.Code -> Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            block.code,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(10.dp),
                        )
                    }
                }
                is MdBlock.ListItem -> Text(
                    inlineMarkdown("• ${block.text}"),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 4.dp),
                )
                is MdBlock.Paragraph -> Text(
                    inlineMarkdown(block.text),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Code(val code: String) : MdBlock
    data class ListItem(val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
}

private fun parseMarkdownBlocks(markdown: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val lines = markdown.replace("\r\n", "\n").lines()
    var inCode = false
    val codeBuf = StringBuilder()
    val paraBuf = mutableListOf<String>()

    fun flushPara() {
        if (paraBuf.isNotEmpty()) {
            blocks += MdBlock.Paragraph(paraBuf.joinToString("\n"))
            paraBuf.clear()
        }
    }

    for (raw in lines) {
        val trimmed = raw.trim()
        if (trimmed.startsWith("```")) {
            flushPara()
            if (inCode) {
                blocks += MdBlock.Code(codeBuf.toString().trimEnd())
                codeBuf.clear()
                inCode = false
            } else {
                inCode = true
            }
            continue
        }
        if (inCode) {
            codeBuf.append(raw).append('\n')
            continue
        }
        if (trimmed.isEmpty()) {
            flushPara()
            continue
        }
        val headingMatch = Regex("^(#{1,3})\\s+(.+)$").find(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2])
            continue
        }
        if (trimmed.startsWith("> ")) {
            flushPara()
            blocks += MdBlock.Quote(trimmed.removePrefix("> ").trim())
            continue
        }
        val bulletMatch = Regex("^(?:[-*+]|\\d+\\.)\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks += MdBlock.ListItem(bulletMatch.groupValues[1])
            continue
        }
        paraBuf += trimmed
    }
    if (inCode && codeBuf.isNotEmpty()) {
        blocks += MdBlock.Code(codeBuf.toString().trimEnd())
    }
    flushPara()
    return blocks
}

private fun inlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var cursor = 0
    val pattern = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")
    for (match in pattern.findAll(text)) {
        if (match.range.first > cursor) {
            append(text.substring(cursor, match.range.first))
        }
        val bold = match.groupValues[1]
        val code = match.groupValues[2]
        if (bold.isNotEmpty()) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }
        } else {
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) append(text.substring(cursor))
}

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
    questions.forEachIndexed { index, question ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (question.skillName.isNotBlank() || question.difficulty.isNotBlank()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (question.skillName.isNotBlank()) StatusBadge(question.skillName, BadgeTone.PRIMARY)
                        if (question.difficulty.isNotBlank()) {
                            StatusBadge(formatDifficultyLabel(question.difficulty), BadgeTone.NEUTRAL)
                        }
                    }
                }
                Text("第 ${index + 1} 题 · ${question.prompt}", style = MaterialTheme.typography.titleMedium)
                question.options.forEach { option ->
                    val enabled = !busy && !submitLocked
                    if (answers[question.id] == option.id) {
                        Button(
                            onClick = { onSelectAnswer(question.id, option.id) },
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("已选 · ${option.text}")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { onSelectAnswer(question.id, option.id) },
                            enabled = enabled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(option.text)
                        }
                    }
                }
            }
        }
    }
    val canSubmit = questions.isNotEmpty() && questions.all { it.id in answers }
    Button(
        enabled = !busy && canSubmit,
        onClick = onSubmit,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(submitLabel)
    }
}

@Composable
internal fun AttemptResultFeedbackSection(result: AttemptResult) {
    if (result.total > 0) {
        Text("答对 ${result.correct} / ${result.total} 题", style = MaterialTheme.typography.titleLarge)
    }
    result.skills.forEach { skill ->
        val suffix = if (skill.score != null) "（${formatPercent(skill.score)}）" else ""
        Text("${skill.skillName}  ${skill.correct} / ${skill.total}$suffix")
    }
    if (result.errorFocus.isNotEmpty()) {
        Text("重点复习 · ${result.errorFocus.joinToString("、")}", style = MaterialTheme.typography.bodyMedium)
    }
    if (result.feedback.isNotEmpty()) {
        Text("逐题解析", style = MaterialTheme.typography.titleMedium)
        result.feedback.forEachIndexed { idx, fb ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusBadge(
                            if (fb.correct) "第 ${idx + 1} 题 · 正确" else "第 ${idx + 1} 题 · 错题",
                            if (fb.correct) BadgeTone.SUCCESS else BadgeTone.ERROR,
                        )
                        fb.errorTags.forEach { tag -> StatusBadge(tag, BadgeTone.WARNING) }
                    }
                    if (!fb.correct && fb.correctOptionId.isNotBlank()) {
                        Text(
                            "你的选择：${fb.selectedOptionId}  ·  参考答案：${fb.correctOptionId}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (fb.explanation.isNotBlank()) {
                        Text(fb.explanation, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlanSummary(plan: TrainingPlan) {
    Text("七天训练计划（v${plan.version}）", style = MaterialTheme.typography.titleLarge)
    Text("每天 ${plan.dailyMinutes} 分钟" + if (plan.replanReason.isNotBlank()) " · ${plan.replanReason}" else "")
    plan.tasks.forEach { task ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadge(formatTaskTypeLabel(task.taskType), BadgeTone.PRIMARY)
                    StatusBadge(formatTaskStatusLabel(task.status), taskStatusTone(task.status))
                }
                Text(
                    "第 ${task.day} 天 · ${task.title} · ${task.minutes} 分钟",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(task.activity, style = MaterialTheme.typography.bodyMedium)
                task.sourcePath?.let { Text("学习资料：$it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
internal fun ConnectionCheck(api: CareerPilotApi) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    OutlinedButton(
        enabled = !checking,
        onClick = {
            checking = true
            status = null
            scope.launch {
                status = try {
                    if (api.isLive()) "已连接服务" else "服务返回异常"
                } catch (error: CareerPilotApiException) {
                    error.message
                }
                checking = false
            }
        },
    ) {
        Text(if (checking) "正在检查服务…" else "检查服务连接")
    }
    status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

internal fun formatPercent(value: Double): String = "${(value * 100.0).roundToInt()}%"

internal fun formatConfidenceLabel(confidence: String): String = when (confidence.lowercase()) {
    "high" -> "高置信度"
    "medium" -> "中置信度"
    else -> "低置信度"
}

internal fun confidenceTone(confidence: String): BadgeTone = when (confidence.lowercase()) {
    "high" -> BadgeTone.SUCCESS
    "medium" -> BadgeTone.PRIMARY
    else -> BadgeTone.WARNING
}

internal fun formatTaskTypeLabel(type: String): String = when (type) {
    "practical_case" -> "岗位实战"
    "quiz" -> "阶段测验"
    else -> "讲义学习"
}

internal fun formatDifficultyLabel(difficulty: String): String = when (difficulty.lowercase()) {
    "basic" -> "基础"
    "challenge" -> "挑战"
    else -> "进阶"
}

internal fun formatTaskStatusLabel(status: String): String = when (status) {
    "completed" -> "已完成"
    "skipped" -> "已跳过"
    else -> "待完成"
}

internal fun taskStatusTone(status: String): BadgeTone = when (status) {
    "completed" -> BadgeTone.SUCCESS
    "skipped" -> BadgeTone.NEUTRAL
    else -> BadgeTone.WARNING
}

internal fun formatRunStatusLabel(status: String): String = when (status) {
    "queued" -> "排队中"
    "running" -> "运行中"
    "published" -> "已发布"
    "failed" -> "失败"
    "interrupted" -> "已中断"
    else -> status
}

internal fun runStatusTone(status: String): BadgeTone = when (status) {
    "published" -> BadgeTone.SUCCESS
    "failed" -> BadgeTone.ERROR
    "interrupted" -> BadgeTone.WARNING
    "running" -> BadgeTone.PRIMARY
    else -> BadgeTone.NEUTRAL
}
