package com.careerpilot.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun SignInForm(
    busy: Boolean,
    onModeChange: () -> Unit,
    onSubmit: (String, String, Boolean) -> Unit,
) {
    var registering by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val action = if (registering) "注册" else "登录"
    val fieldShape = RoundedCornerShape(12.dp)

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

    OutlinedTextField(
        value = email,
        onValueChange = { email = it.take(254) },
        label = { Text("邮箱") },
        placeholder = { Text("name@example.com") },
        singleLine = true,
        enabled = !busy,
        shape = fieldShape,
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
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
    val emailValue = email.trim()
    val hasValidInput = android.util.Patterns.EMAIL_ADDRESS.matcher(emailValue).matches() && password.length >= 12
    Button(
        enabled = !busy && hasValidInput,
        onClick = { onSubmit(emailValue, password, registering) },
        shape = fieldShape,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp),
    ) {
        Text(if (busy) "正在提交…" else action, style = MaterialTheme.typography.labelLarge)
    }
}

private val learningLevels = listOf("beginner" to "入门", "intermediate" to "进阶", "advanced" to "熟练")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileForm(
    roles: List<RoleSummary>,
    profile: LearningProfile?,
    busy: Boolean,
    submitLabel: String = "保存画像",
    onEdit: () -> Unit,
    onSave: (LearningProfile) -> Unit,
) {
    val defaultRole = roles.firstOrNull { it.id == PRIMARY_ROLE_ID } ?: roles.firstOrNull()
    var roleId by rememberSaveable(profile?.roleId) { mutableStateOf(profile?.roleId ?: defaultRole?.id.orEmpty()) }
    var level by rememberSaveable(profile?.level) { mutableStateOf(profile?.level ?: "beginner") }
    var goal by rememberSaveable(profile?.goal) { mutableStateOf(profile?.goal.orEmpty()) }
    var minutes by rememberSaveable(profile?.dailyMinutes) {
        mutableStateOf(profile?.dailyMinutes?.toString() ?: "45")
    }
    var preferences by rememberSaveable(profile?.preferences) { mutableStateOf(profile?.preferences.orEmpty()) }
    val fieldShape = RoundedCornerShape(12.dp)

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("目标岗位", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (roles.isEmpty()) Text("暂无可用岗位", style = MaterialTheme.typography.bodySmall)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            roles.forEach { role ->
                SelectOption(role.name, roleId == role.id, !busy) {
                    roleId = role.id
                    onEdit()
                }
            }
        }
        Text("基础水平", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            learningLevels.forEach { (value, label) ->
                SelectOption(label, level == value, !busy) {
                    level = value
                    onEdit()
                }
            }
        }
        OutlinedTextField(
            value = goal,
            onValueChange = { goal = it.take(500); onEdit() },
            label = { Text("学习目标") },
            placeholder = { Text("例如：2 周内掌握 AI 产品需求拆解与上线指标设计") },
            shape = fieldShape,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            maxLines = 5,
        )
        OutlinedTextField(
            value = minutes,
            onValueChange = { minutes = it.filter { c -> c in '0'..'9' }.take(3); onEdit() },
            label = { Text("每天可投入的分钟数") },
            supportingText = { Text("5–480 分钟") },
            shape = fieldShape,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        OutlinedTextField(
            value = preferences,
            onValueChange = { preferences = it.take(500); onEdit() },
            label = { Text("学习偏好（选填）") },
            placeholder = { Text("例如：偏实战案例、多给反例") },
            shape = fieldShape,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            maxLines = 5,
        )
        val duration = minutes.toIntOrNull()
        val canSave = roles.any { it.id == roleId } && goal.isNotBlank() && duration != null && duration in 5..480
        Button(
            enabled = !busy && canSave,
            shape = fieldShape,
            onClick = {
                if (canSave) {
                    onSave(LearningProfile(roleId, level, goal.trim(), duration, preferences.trim()))
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp),
        ) { Text(if (busy) "正在提交…" else submitLabel, style = MaterialTheme.typography.labelLarge) }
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
