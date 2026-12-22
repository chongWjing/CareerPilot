package com.careerpilot.app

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
    "rejected" -> "已驳回"
    "failed" -> "失败"
    "interrupted" -> "已中断"
    else -> status
}

internal fun runStatusTone(status: String): BadgeTone = when (status) {
    "published" -> BadgeTone.SUCCESS
    "rejected" -> BadgeTone.ERROR
    "failed" -> BadgeTone.ERROR
    "interrupted" -> BadgeTone.WARNING
    "running" -> BadgeTone.PRIMARY
    else -> BadgeTone.NEUTRAL
}
