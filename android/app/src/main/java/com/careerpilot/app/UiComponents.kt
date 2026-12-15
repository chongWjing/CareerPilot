package com.careerpilot.app

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Loaded<T>(val data: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

internal enum class BadgeTone { PRIMARY, SUCCESS, WARNING, ERROR, NEUTRAL }

@Composable
internal fun StatusBadge(
    text: String,
    tone: BadgeTone = BadgeTone.NEUTRAL,
    showDot: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors
    val (container, content, dotColor) = when (tone) {
        BadgeTone.PRIMARY -> Triple(scheme.primaryContainer, scheme.onPrimaryContainer, scheme.primary)
        BadgeTone.SUCCESS -> Triple(cp.successContainer, cp.onSuccessContainer, cp.success)
        BadgeTone.WARNING -> Triple(cp.warningContainer, cp.onWarningContainer, cp.warning)
        BadgeTone.ERROR -> Triple(scheme.errorContainer, scheme.onErrorContainer, scheme.error)
        BadgeTone.NEUTRAL -> Triple(cp.subtleSurface, scheme.onSurfaceVariant, scheme.onSurfaceVariant)
    }
    Surface(
        color = container,
        contentColor = content,
        shape = CircleShape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ProgressRing(
    progress: Float,
    centerLabel: String,
    modifier: Modifier = Modifier,
    subLabel: String? = null,
    size: Dp = 68.dp,
    strokeWidth: Dp = 6.dp,
    activeColor: Color = CpTheme.colors.heroAccent,
    trackColor: Color = Color.White.copy(alpha = 0.16f),
    centerTextColor: Color = CpTheme.colors.heroOnSurface,
    subTextColor: Color = CpTheme.colors.heroMuted,
) {
    val cp = CpTheme.colors
    val clamped = progress.coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "progressRing",
    )
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val strokePx = strokeWidth.toPx()
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            if (animatedProgress > 0f) {
                drawArc(
                    color = activeColor,
                    startAngle = -90f,
                    sweepAngle = 360f * animatedProgress,
                    useCenter = false,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = centerLabel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = centerTextColor,
            )
            if (!subLabel.isNullOrBlank()) {
                Text(
                    text = subLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = subTextColor,
                )
            }
        }
    }
}

@Composable
internal fun SegmentedPillTabs(
    titles: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cp = CpTheme.colors
    val dark = isSystemInDarkTheme()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = cp.subtleSurface,
        border = BorderStroke(1.dp, cp.cardBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            titles.forEachIndexed { idx, title ->
                val selected = idx == selectedIndex
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelect(idx) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                    border = if (selected) BorderStroke(1.dp, cp.cardBorder) else null,
                    shadowElevation = if (selected && !dark) 2.dp else 0.dp,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun ScreenHeader(
    title: String,
    subtitle: String? = null,
    @DrawableRes iconRes: Int? = null,
    onBack: (() -> Unit)? = null,
    backEnabled: Boolean = true,
) {
    val cp = CpTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onBack != null) {
            Surface(
                onClick = onBack,
                enabled = backEnabled,
                shape = RoundedCornerShape(12.dp),
                color = cp.cardSurface,
                border = BorderStroke(1.dp, cp.cardBorder),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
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
    val scheme = MaterialTheme.colorScheme
    SurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        containerColor = scheme.errorContainer,
        borderColor = scheme.error.copy(alpha = 0.25f),
        cornerRadius = 14.dp,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onErrorContainer,
            )
            if (onRetry != null || onDismiss != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    onRetry?.let {
                        TextButton(onClick = it) {
                            Text("重试", color = scheme.error, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    onDismiss?.let {
                        TextButton(onClick = it) {
                            Text("关闭", color = scheme.onErrorContainer)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TactileIconBadge(
    @DrawableRes drawableRes: Int,
    size: Dp = 50.dp,
    cornerRadius: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    val cp = CpTheme.colors
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier.size(size),
        shape = shape,
        color = cp.subtleSurface,
        border = BorderStroke(1.dp, cp.cardBorder),
        shadowElevation = 0.dp,
    ) {
        Image(
            painter = painterResource(drawableRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(shape),
        )
    }
}

@Composable
internal fun EmptyStateCard(
    title: String,
    description: String,
    actionLabel: String? = null,
    @DrawableRes illustrationRes: Int? = R.drawable.cp_empty_state,
    onAction: (() -> Unit)? = null,
) {
    val cp = CpTheme.colors
    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (illustrationRes != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cp.subtleSurface,
                    border = BorderStroke(1.dp, cp.cardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(136.dp),
                ) {
                    Image(
                        painter = painterResource(illustrationRes),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = CareerPilotIcons.Sparkles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(actionLabel)
                }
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
    val cp = CpTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        citations.forEach { citation ->
            val title = citation.heading.ifBlank { citation.title }.ifBlank { "查看来源" }
            Surface(
                onClick = { onSelect(citation) },
                shape = RoundedCornerShape(10.dp),
                color = cp.subtleSurface,
                border = BorderStroke(1.dp, cp.cardBorder),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = CircleShape,
                        modifier = Modifier.size(18.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = citation.citationIndex.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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

    val cp = CpTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = CareerPilotIcons.BookOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    citation.title.ifBlank { "来源原文定位" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
                            Text(
                                "章节：${detail.heading}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        val loc = buildString {
                            append(detail.sourcePath.ifBlank { "未知路径" })
                            if (detail.startLine > 0) append(" : 第 ${detail.startLine} 行")
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                loc,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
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
            TextButton(onClick = onDismiss) { Text("关闭", fontWeight = FontWeight.SemiBold) }
        },
    )
}

@Composable
internal fun MarkdownLiteText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val cp = CpTheme.colors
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
                    color = cp.subtleSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Text(
                            inlineMarkdown(block.text),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                is MdBlock.Code -> Surface(
                    color = cp.subtleSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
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

internal fun formatPercent(value: Double): String = "${(value * 100.0).roundToInt()}%"

internal fun formatShortTimestamp(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return ""
    val instant = runCatching { Instant.parse(trimmed) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(trimmed).toInstant() }.getOrNull()
        ?: return trimmed
    val formatter = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault())
    return formatter.format(instant)
}

internal fun formatSourceTypeLabel(sourceType: String): String = when (sourceType.lowercase()) {
    "diagnostic" -> "能力诊断"
    "quiz" -> "阶段测验"
    "practical_case" -> "岗位实战"
    else -> sourceType
}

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
