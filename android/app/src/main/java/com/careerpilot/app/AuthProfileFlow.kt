package com.careerpilot.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SignInForm(
    busy: Boolean,
    recentAccounts: List<RecentAccountEntry> = emptyList(),
    onRemoveRecentAccount: (RecentAccountEntry) -> Unit = {},
    onModeChange: () -> Unit,
    onSubmit: (String, String, Boolean, String?) -> Unit,
) {
    var registering by rememberSaveable { mutableStateOf(false) }
    var displayName by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var pendingRemove by remember { mutableStateOf<RecentAccountEntry?>(null) }
    val action = if (registering) "注册" else "登录"
    val fieldShape = RoundedCornerShape(14.dp)
    val textColors = cpTextFieldColors()
    val cp = CpTheme.colors

    SegmentedPillTabs(
        titles = listOf("登录", "注册账号"),
        selectedIndex = if (registering) 1 else 0,
        onSelect = { idx ->
            val wantRegister = idx == 1
            if (wantRegister != registering && !busy) {
                registering = wantRegister
                password = ""
                onModeChange()
            }
        },
    )

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(action, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            if (registering) "创建学员账号并开启个性化训练" else "欢迎回来，继续你的每日岗位实战",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (!registering && recentAccounts.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "最近登录账号（点击填入邮箱）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                recentAccounts.forEach { entry ->
                    val selected = email.trim().equals(entry.email, ignoreCase = true)
                    Surface(
                        onClick = {
                            if (!busy) {
                                email = entry.email
                                password = ""
                                onModeChange()
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else cp.subtleSurface,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else cp.cardBorder,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Column {
                                Text(
                                    entry.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    maskEmailAddress(entry.email),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                enabled = !busy,
                                onClick = { pendingRemove = entry },
                            ) {
                                Text(
                                    "移除",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (registering) {
        OutlinedTextField(
            value = displayName,
            onValueChange = { displayName = it.take(40) },
            label = { Text("昵称（选填）") },
            placeholder = { Text("例如：航行员小陈") },
            singleLine = true,
            enabled = !busy,
            shape = fieldShape,
            colors = textColors,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    OutlinedTextField(
        value = email,
        onValueChange = { email = it.take(254) },
        label = { Text("邮箱") },
        placeholder = { Text("name@example.com") },
        singleLine = true,
        enabled = !busy,
        shape = fieldShape,
        colors = textColors,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
    )
    OutlinedTextField(
        value = password,
        onValueChange = { password = it.take(128) },
        label = { Text("密码") },
        supportingText = if (registering) { { Text("至少 12 个字符") } } else null,
        singleLine = true,
        enabled = !busy,
        shape = fieldShape,
        colors = textColors,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
    val emailValue = email.trim()
    val hasValidInput = android.util.Patterns.EMAIL_ADDRESS.matcher(emailValue).matches() && password.length >= 12
    PrimaryGradientButton(
        text = if (busy) "正在提交…" else action,
        enabled = !busy && hasValidInput,
        onClick = {
            onSubmit(
                emailValue,
                password,
                registering,
                displayName.trim().takeIf { registering && it.isNotEmpty() },
            )
        },
        minHeight = 50.dp,
        cornerRadius = 14.dp,
        modifier = Modifier.fillMaxWidth(),
    )

    pendingRemove?.let { target ->
        RemoveRecentAccountDialog(
            entry = target,
            onDismiss = { pendingRemove = null },
            onConfirmRemove = {
                pendingRemove = null
                onRemoveRecentAccount(target)
                if (email.trim().equals(target.email, ignoreCase = true)) {
                    email = ""
                    password = ""
                }
            },
        )
    }
}

internal data class ProfileDraft(
    val roleId: String,
    val level: String,
    val goal: String,
    val minutes: String,
    val preferences: String,
)

private val learningLevels = listOf("beginner" to "入门", "intermediate" to "进阶", "advanced" to "熟练")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileForm(
    roles: List<RoleSummary>,
    profile: LearningProfile?,
    busy: Boolean,
    submitLabel: String = "保存画像",
    draft: ProfileDraft? = null,
    onDraftChange: ((ProfileDraft) -> Unit)? = null,
    onDirtyChanged: (Boolean) -> Unit = {},
    onEdit: () -> Unit,
    onSave: (LearningProfile) -> Unit,
) {
    val defaultRole = roles.firstOrNull { it.id == PRIMARY_ROLE_ID } ?: roles.firstOrNull()
    val baseRoleId = profile?.roleId ?: defaultRole?.id.orEmpty()
    val baseLevel = profile?.level ?: "beginner"
    val baseGoal = profile?.goal.orEmpty()
    val baseMinutes = profile?.dailyMinutes?.toString() ?: "45"
    val basePreferences = profile?.preferences.orEmpty()

    var localRoleId by rememberSaveable(profile?.roleId) { mutableStateOf(baseRoleId) }
    var localLevel by rememberSaveable(profile?.level) { mutableStateOf(baseLevel) }
    var localGoal by rememberSaveable(profile?.goal) { mutableStateOf(baseGoal) }
    var localMinutes by rememberSaveable(profile?.dailyMinutes) { mutableStateOf(baseMinutes) }
    var localPreferences by rememberSaveable(profile?.preferences) { mutableStateOf(basePreferences) }

    val roleId = draft?.roleId ?: localRoleId
    val level = draft?.level ?: localLevel
    val goal = draft?.goal ?: localGoal
    val minutes = draft?.minutes ?: localMinutes
    val preferences = draft?.preferences ?: localPreferences

    fun updateDraft(
        nextRoleId: String = roleId,
        nextLevel: String = level,
        nextGoal: String = goal,
        nextMinutes: String = minutes,
        nextPreferences: String = preferences,
    ) {
        if (onDraftChange != null) {
            onDraftChange(ProfileDraft(nextRoleId, nextLevel, nextGoal, nextMinutes, nextPreferences))
        } else {
            localRoleId = nextRoleId
            localLevel = nextLevel
            localGoal = nextGoal
            localMinutes = nextMinutes
            localPreferences = nextPreferences
        }
        onEdit()
    }

    val isDirty = if (profile != null) {
        roleId != baseRoleId ||
            level != baseLevel ||
            goal != baseGoal ||
            minutes != baseMinutes ||
            preferences != basePreferences
    } else {
        goal.isNotBlank() ||
            preferences.isNotBlank() ||
            minutes != "45" ||
            level != "beginner" ||
            roleId != defaultRole?.id.orEmpty()
    }
    LaunchedEffect(isDirty) {
        onDirtyChanged(isDirty)
    }

    val fieldShape = RoundedCornerShape(14.dp)
    val textColors = cpTextFieldColors()

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("目标岗位", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (roles.isEmpty()) Text("暂无可用岗位", style = MaterialTheme.typography.bodySmall)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            roles.forEach { role ->
                VisualRoleOptionCard(
                    role = role,
                    selected = roleId == role.id,
                    enabled = !busy,
                    onClick = { updateDraft(nextRoleId = role.id) },
                )
            }
        }
        Text("基础水平", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            learningLevels.forEach { (value, label) ->
                SelectOption(label, level == value, !busy) {
                    updateDraft(nextLevel = value)
                }
            }
        }
        OutlinedTextField(
            value = goal,
            onValueChange = { updateDraft(nextGoal = it.take(500)) },
            label = { Text("学习目标") },
            placeholder = { Text("例如：2 周内掌握 AI 产品需求拆解与上线指标设计") },
            shape = fieldShape,
            colors = textColors,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            maxLines = 5,
        )
        OutlinedTextField(
            value = minutes,
            onValueChange = { updateDraft(nextMinutes = it.filter { c -> c in '0'..'9' }.take(3)) },
            label = { Text("每天可投入的分钟数") },
            supportingText = { Text("5–480 分钟") },
            shape = fieldShape,
            colors = textColors,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            value = preferences,
            onValueChange = { updateDraft(nextPreferences = it.take(500)) },
            label = { Text("学习偏好（选填）") },
            placeholder = { Text("例如：偏实战案例、多给反例") },
            shape = fieldShape,
            colors = textColors,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            maxLines = 5,
        )
        val duration = minutes.toIntOrNull()
        val canSave = roles.any { it.id == roleId } && goal.isNotBlank() && duration != null && duration in 5..480
        PrimaryGradientButton(
            text = if (busy) "正在提交…" else submitLabel,
            enabled = !busy && canSave,
            onClick = {
                if (canSave) {
                    onSave(LearningProfile(roleId, level, goal.trim(), duration, preferences.trim()))
                }
            },
            minHeight = 50.dp,
            cornerRadius = 14.dp,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun VisualRoleOptionCard(
    role: RoleSummary,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors
    val roleIcon = remember(role.id, role.name) {
        val lower = "${role.id.lowercase()} ${role.name.lowercase()}"
        when {
            "eval" in lower || "评测" in lower -> CareerPilotIcons.BarChart
            "app" in lower || "开发" in lower -> CareerPilotIcons.Sparkles
            else -> CareerPilotIcons.Compass
        }
    }
    val roleSubtitle = when {
        !role.isCustom -> "官方岗位"
        role.sourceType == "jd_import" -> "私有岗位 · JD 定制"
        else -> "私有岗位"
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        color = if (selected) cp.subtleSurface else scheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) scheme.onSurface else cp.cardBorder,
        ),
        shadowElevation = 0.dp,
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
                shape = RoundedCornerShape(11.dp),
                color = if (selected) scheme.onSurface else cp.subtleSurface,
                border = BorderStroke(1.dp, if (selected) scheme.onSurface else cp.cardBorder),
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = roleIcon,
                    contentDescription = null,
                    tint = if (selected) scheme.surface else scheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = role.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                Text(
                    text = roleSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = CareerPilotIcons.CheckCircle,
                    contentDescription = "已选",
                    tint = scheme.onSurface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectOption(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.primaryContainer.copy(alpha = 0.72f) else scheme.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) scheme.primary else cp.cardBorder,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = CareerPilotIcons.CheckCircle,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = if (selected) "已选：$label" else label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            )
        }
    }
}
