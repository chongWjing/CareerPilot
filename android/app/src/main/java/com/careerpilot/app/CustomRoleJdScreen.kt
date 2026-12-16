package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
internal fun CustomRoleCreatorScreen(
    api: CareerPilotApi,
    token: String,
    roles: List<RoleSummary>,
    currentRoleId: String,
    onRolesUpdated: (List<RoleSummary>) -> Unit,
    onSwitchedRole: (String) -> Unit,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var roleNameInput by rememberSaveable { mutableStateOf("") }
    var jdInput by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<CustomRolePreviewResult?>(null) }
    var editableRoleName by remember { mutableStateOf("") }
    var editableSkills by remember { mutableStateOf<List<CustomSkillDraft>>(emptyList()) }
    var pendingDeleteRole by remember { mutableStateOf<RoleSummary?>(null) }

    BackHandler(enabled = !busy, onBack = onBack)

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val fieldShape = RoundedCornerShape(14.dp)
    val textColors = cpTextFieldColors()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader(
            title = "新建自定义岗位",
            subtitle = "填岗位名称与可选招聘 JD，AI 一次建模并生成题库与大纲",
            onBack = onBack,
            backEnabled = !busy,
        )

        error?.let { ErrorBanner(it, onDismiss = { error = null }) }
        statusNotice?.let { msg ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.successContainer,
                borderColor = cp.success.copy(alpha = 0.30f),
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = cp.onSuccessContainer,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = roleNameInput,
                    onValueChange = { roleNameInput = it.take(80) },
                    label = { Text("目标岗位名称（若仅贴 JD 可留空）") },
                    placeholder = { Text("例如：Java 后端开发工程师") },
                    singleLine = true,
                    enabled = !busy,
                    shape = fieldShape,
                    colors = textColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = jdInput,
                    onValueChange = { jdInput = it.take(8000) },
                    label = { Text("招聘 JD 文本（选填，贴入后更贴合真实考点）") },
                    placeholder = { Text("粘贴岗位职责、任职要求、必备技术栈…") },
                    minLines = 4,
                    maxLines = 8,
                    enabled = !busy,
                    shape = fieldShape,
                    colors = textColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                PrimaryGradientButton(
                    text = if (busy && preview == null) "正在调用 DeepSeek 解析…" else "AI 解析能力模型",
                    enabled = !busy && (roleNameInput.isNotBlank() || jdInput.isNotBlank()),
                    onClick = {
                        busy = true
                        error = null
                        statusNotice = null
                        scope.launch {
                            try {
                                val parsed = api.previewCustomRole(
                                    token = token,
                                    roleName = roleNameInput.trim(),
                                    jdText = jdInput.trim(),
                                )
                                preview = parsed
                                editableRoleName = parsed.roleName
                                editableSkills = parsed.skills
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        preview?.let { parsed ->
            SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("确认岗位与 4 项核心能力", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (parsed.summary.isNotBlank()) {
                        Text(
                            parsed.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    if (parsed.jdHighlights.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            parsed.jdHighlights.forEach { tag ->
                                StatusBadge(tag, BadgeTone.PRIMARY)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = editableRoleName,
                        onValueChange = { editableRoleName = it.take(80) },
                        label = { Text("最终岗位名称") },
                        singleLine = true,
                        enabled = !busy,
                        shape = fieldShape,
                        colors = textColors,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    editableSkills.forEachIndexed { idx, skill ->
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = skill.name,
                                    onValueChange = { nextName ->
                                        editableSkills = editableSkills.mapIndexed { i, item ->
                                            if (i == idx) item.copy(name = nextName.take(60)) else item
                                        }
                                    },
                                    label = { Text("能力项 ${idx + 1}") },
                                    singleLine = true,
                                    enabled = !busy,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = textColors,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (skill.rationale.isNotBlank()) {
                                    Text(
                                        skill.rationale,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("目标：", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                    listOf(0.7, 0.8, 0.9).forEach { target ->
                                        val selected = kotlin.math.abs(skill.targetMastery - target) < 0.03
                                        Surface(
                                            onClick = {
                                                if (!busy) {
                                                    editableSkills = editableSkills.mapIndexed { i, item ->
                                                        if (i == idx) item.copy(targetMastery = target) else item
                                                    }
                                                }
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (selected) scheme.primary else cp.cardSurface,
                                            border = BorderStroke(1.dp, if (selected) scheme.primary else cp.cardBorder),
                                        ) {
                                            Text(
                                                text = formatPercent(target),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (selected) scheme.onPrimary else scheme.onSurface,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val validSkills = editableSkills.all { it.name.isNotBlank() } && editableSkills.size in 3..6
                    PrimaryGradientButton(
                        text = if (busy) "正在创建题库与大纲…" else "确认创建并切换",
                        enabled = !busy && editableRoleName.isNotBlank() && validSkills,
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    val created = api.createCustomRole(
                                        token = token,
                                        roleName = editableRoleName.trim(),
                                        jdText = jdInput.trim(),
                                        skills = editableSkills.map { it.copy(name = it.name.trim()) },
                                        switchProfile = true,
                                    )
                                    val updatedRoles = api.roles(token)
                                    onRolesUpdated(updatedRoles)
                                    if (created.switchedProfile) {
                                        onSwitchedRole(created.role.id)
                                    } else {
                                        statusNotice = "已创建「${created.role.name}」，生成 ${created.questionCount} 道初始题与学习大纲。"
                                        preview = null
                                    }
                                } catch (failure: CareerPilotApiException) {
                                    if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        val customRoles = roles.filter { it.isCustom }
        if (customRoles.isNotEmpty()) {
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("已创建的私有岗位（${customRoles.size}/5）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    customRoles.forEach { role ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(role.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (role.sourceType == "jd_import") "来源于招聘 JD" else "自定义建模",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            if (role.id == currentRoleId) {
                                StatusBadge("当前使用", BadgeTone.PRIMARY)
                            } else {
                                TextButton(
                                    enabled = !busy,
                                    onClick = { pendingDeleteRole = role },
                                ) {
                                    Text("删除", color = scheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDeleteRole?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!busy) pendingDeleteRole = null },
            title = { Text("确认删除私有岗位？") },
            text = {
                Text(
                    "确定要删除「${target.name}」吗？\n\n" +
                        "删除后将永久清除该岗位下的训练计划、诊断与实战作答、错题本、能力画像变化及助教对话记录，且不可恢复。",
                )
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { pendingDeleteRole = null },
                ) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        pendingDeleteRole = null
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                api.deleteCustomRole(token, target.id)
                                val updated = api.roles(token)
                                onRolesUpdated(updated)
                                statusNotice = "已删除私有岗位「${target.name}」。"
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text("确认删除", color = scheme.error, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JdMatchScreen(
    api: CareerPilotApi,
    token: String,
    profile: LearningProfile,
    roleName: String,
    onPlanReplanned: () -> Unit,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var jdInput by rememberSaveable { mutableStateOf("") }
    var analyzedJdText by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<JdMatchResult?>(null) }

    BackHandler(enabled = !busy, onBack = onBack)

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
            title = "导入 JD 匹配当前岗位",
            subtitle = "目标岗位：$roleName · 对比能力差距并按优先项重排计划",
            onBack = onBack,
            backEnabled = !busy,
        )

        error?.let { ErrorBanner(it, onDismiss = { error = null }) }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = jdInput,
                    onValueChange = { raw ->
                        val next = raw.take(8000)
                        jdInput = next
                        if (result != null && next.trim() != analyzedJdText) {
                            result = null
                        }
                    },
                    label = { Text("粘贴招聘 JD（至少 20 字）") },
                    placeholder = { Text("将心仪公司岗位的岗位职责与任职要求粘贴到这里…") },
                    minLines = 5,
                    maxLines = 10,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = cpTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )

                PrimaryGradientButton(
                    text = if (busy && result == null) "正在调用 DeepSeek 分析差距…" else "AI 分析能力差距",
                    enabled = !busy && jdInput.trim().length >= 20,
                    onClick = {
                        val trimmedJd = jdInput.trim()
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                val parsed = api.matchJobDescription(
                                    token = token,
                                    roleId = profile.roleId,
                                    jdText = trimmedJd,
                                    applyReplan = false,
                                )
                                analyzedJdText = trimmedJd
                                result = parsed
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        result?.let { match ->
            SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("岗位匹配评估", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (match.recommendedFocus.isNotBlank()) {
                                Text(
                                    "优先方向：${match.recommendedFocus}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.primary,
                                )
                            }
                        }
                        StatusBadge("${match.overallMatchScore}%", BadgeTone.PRIMARY, showDot = true)
                    }

                    if (match.summary.isNotBlank()) {
                        Text(match.summary, style = MaterialTheme.typography.bodyMedium)
                    }

                    match.skillGaps.forEach { gap ->
                        val (priorityLabel, tone) = when (gap.jdPriority) {
                            "high" -> "高优先" to BadgeTone.WARNING
                            "medium" -> "中优先" to BadgeTone.PRIMARY
                            else -> "常规" to BadgeTone.NEUTRAL
                        }
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        gap.skillName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StatusBadge(priorityLabel, tone)
                                }
                                Text(
                                    "当前掌握度 ${formatPercent(gap.currentScore)} / 目标 ${formatPercent(gap.targetMastery)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                                if (gap.matchedPoints.isNotEmpty()) {
                                    Text(
                                        "已匹配：${gap.matchedPoints.joinToString("；")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cp.success,
                                    )
                                }
                                if (gap.gapPoints.isNotEmpty()) {
                                    Text(
                                        "需补齐：${gap.gapPoints.joinToString("；")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    PrimaryGradientButton(
                        text = if (busy) "正在重排 7 天计划…" else "按 JD 差距重排 7 天计划",
                        enabled = !busy && jdInput.trim().length >= 20 && jdInput.trim() == analyzedJdText,
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    api.matchJobDescription(
                                        token = token,
                                        roleId = profile.roleId,
                                        jdText = analyzedJdText ?: jdInput.trim(),
                                        applyReplan = true,
                                        dailyMinutes = profile.dailyMinutes,
                                        analysisId = match.analysisId,
                                    )
                                    onPlanReplanned()
                                } catch (failure: CareerPilotApiException) {
                                    if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
