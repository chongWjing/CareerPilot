package com.careerpilot.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
                is MdBlock.Table -> Surface(
                    color = cp.cardSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val colCount = maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0)
                    val adaptive = colCount in 1..3
                    val scrollState = rememberScrollState()
                    val tableModifier = if (adaptive) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(scrollState)
                    }
                    fun colWeight(index: Int): Float = when {
                        colCount == 3 && index == 0 -> 0.78f
                        colCount == 3 -> 1.15f
                        else -> 1f
                    }
                    Column(modifier = tableModifier) {
                        Row(
                            modifier = (if (adaptive) Modifier.fillMaxWidth() else Modifier)
                                .background(cp.subtleSurface)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (i in 0 until colCount) {
                                Text(
                                    inlineMarkdown(block.headers.getOrElse(i) { "" }),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = if (adaptive) Modifier.weight(colWeight(i)) else Modifier.width(112.dp),
                                )
                            }
                        }
                        block.rows.forEach { row ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(cp.cardBorder),
                            )
                            Row(
                                modifier = (if (adaptive) Modifier.fillMaxWidth() else Modifier)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (i in 0 until colCount) {
                                    Text(
                                        inlineMarkdown(row.getOrElse(i) { "" }),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = if (adaptive) Modifier.weight(colWeight(i)) else Modifier.width(112.dp),
                                    )
                                }
                            }
                        }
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
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data class Paragraph(val text: String) : MdBlock
}

private fun isTableRow(line: String): Boolean = line.startsWith("|") && line.endsWith("|") && line.count { it == '|' } >= 2
private fun isTableSeparator(line: String): Boolean = isTableRow(line) && line.removePrefix("|").removeSuffix("|").split("|").all { it.trim().matches(Regex(":?-{2,}:?")) }
private fun splitTableCells(line: String): List<String> = line.removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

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

    var idx = 0
    while (idx < lines.size) {
        val raw = lines[idx]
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
            idx++
            continue
        }
        if (inCode) {
            codeBuf.append(raw).append('\n')
            idx++
            continue
        }
        if (trimmed.isEmpty()) {
            flushPara()
            idx++
            continue
        }
        if (isTableRow(trimmed) && idx + 1 < lines.size && isTableSeparator(lines[idx + 1].trim())) {
            flushPara()
            val headers = splitTableCells(trimmed)
            val rows = mutableListOf<List<String>>()
            idx += 2
            while (idx < lines.size && isTableRow(lines[idx].trim())) {
                rows += splitTableCells(lines[idx].trim())
                idx++
            }
            blocks += MdBlock.Table(headers, rows)
            continue
        }
        val headingMatch = Regex("^(#{1,3})\\s+(.+)$").find(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2])
            idx++
            continue
        }
        if (trimmed.startsWith("> ")) {
            flushPara()
            blocks += MdBlock.Quote(trimmed.removePrefix("> ").trim())
            idx++
            continue
        }
        val bulletMatch = Regex("^(?:[-*+]|\\d+\\.)\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks += MdBlock.ListItem(bulletMatch.groupValues[1])
            idx++
            continue
        }
        paraBuf += trimmed
        idx++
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
