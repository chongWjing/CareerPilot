package com.careerpilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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

    Text(action, style = MaterialTheme.typography.headlineLarge)
    OutlinedTextField(
        value = email,
        onValueChange = { email = it.take(254) },
        label = { Text("邮箱") },
        singleLine = true,
        enabled = !busy,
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
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
    )
    val emailValue = email.trim()
    val hasValidInput = android.util.Patterns.EMAIL_ADDRESS.matcher(emailValue).matches() && password.length >= 12
    Button(
        enabled = !busy && hasValidInput,
        onClick = { onSubmit(emailValue, password, registering) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(if (busy) "正在提交…" else action)
    }
    TextButton(
        enabled = !busy,
        onClick = {
            registering = !registering
            password = ""
            onModeChange()
        },
    ) { Text(if (registering) "已有账号？登录" else "创建账号") }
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

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("目标岗位", style = MaterialTheme.typography.titleMedium)
        if (roles.isEmpty()) Text("暂无可用岗位")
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
        Text("基础水平", style = MaterialTheme.typography.titleMedium)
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
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            maxLines = 5,
        )
        OutlinedTextField(
            value = minutes,
            onValueChange = { minutes = it.filter { c -> c in '0'..'9' }.take(3); onEdit() },
            label = { Text("每天可投入的分钟数") },
            supportingText = { Text("5–480 分钟") },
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
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            maxLines = 5,
        )
        val duration = minutes.toIntOrNull()
        val canSave = roles.any { it.id == roleId } && goal.isNotBlank() && duration != null && duration in 5..480
        Button(
            enabled = !busy && canSave,
            onClick = {
                if (canSave) {
                    onSave(LearningProfile(roleId, level, goal.trim(), duration, preferences.trim()))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "正在提交…" else submitLabel) }
    }
}

@Composable
private fun SelectOption(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick, enabled = enabled) { Text("已选：$label") }
    else OutlinedButton(onClick = onClick, enabled = enabled) { Text(label) }
}
