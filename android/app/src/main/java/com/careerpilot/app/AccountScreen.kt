package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AccountScreen() {
    val context = LocalContext.current.applicationContext
    val api = remember { CareerPilotApi(BuildConfig.API_BASE_URL) }
    val sessions = remember(context) { SessionStore(context, BuildConfig.API_BASE_URL) }
    val scope = rememberCoroutineScope()
    var sessionLoaded by remember { mutableStateOf(false) }
    var storageAttempt by remember { mutableIntStateOf(0) }
    var token by remember { mutableStateOf<String?>(null) }
    var roles by remember { mutableStateOf<List<RoleSummary>?>(null) }
    var profile by remember { mutableStateOf<LearningProfile?>(null) }
    var requestAttempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    var catalog by rememberSaveable { mutableStateOf(false) }
    var showDiagnosis by rememberSaveable { mutableStateOf(false) }
    val diagnosisState = key(token) { rememberSaveableStateHolder() }

    suspend fun discardSession(message: String?) {
        profile?.roleId?.let(diagnosisState::removeState)
        try {
            sessions.clear()
            error = message
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "会话已结束，但无法清理本机登录记录"
        }
        token = null
        roles = null
        profile = null
        saved = false
        catalog = false
        showDiagnosis = false
    }

    LaunchedEffect(storageAttempt) {
        try {
            token = sessions.read()
            sessionLoaded = true
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "无法读取本机登录记录"
        }
    }

    val activeToken = token
    LaunchedEffect(activeToken, requestAttempt) {
        if (activeToken == null) return@LaunchedEffect
        try {
            profile = api.profile(activeToken)
            roles = api.roles()
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) discardSession(failure.message) else error = failure.message
        }
    }

    if (activeToken != null && catalog && roles != null) {
        BackHandler { catalog = false }
        RoleCatalogScreen(api, profile?.roleId) { catalog = false }
        return
    }

    val diagnosisRole = profile?.roleId
    if (activeToken != null && showDiagnosis && diagnosisRole != null && roles != null) {
        diagnosisState.SaveableStateProvider(diagnosisRole) {
            DiagnosticScreen(api, activeToken, onBack = { showDiagnosis = false }, onUnauthorized = ::discardSession)
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("CareerPilot", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        if (!api.isConfigured) {
            Text("尚未配置服务地址")
            return@Column
        }

        when {
            !sessionLoaded -> {
                if (error == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Button(onClick = { error = null; storageAttempt++ }) { Text("重试") }
                }
            }
            activeToken == null -> {
                SignInForm(busy = busy, onModeChange = { error = null }) { email, password, register ->
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val newToken = api.authenticate(email, password, register)
                            sessions.save(newToken)
                            token = newToken
                        } catch (failure: CareerPilotApiException) {
                            error = failure.message
                        } catch (failure: Exception) {
                            if (failure is CancellationException) throw failure
                            error = "无法在本机保存登录记录"
                        } finally {
                            busy = false
                        }
                    }
                }
                ConnectionCheck(api)
            }
            else -> {
                Text("学习画像", style = MaterialTheme.typography.headlineLarge)
                val availableRoles = roles
                if (availableRoles == null) {
                    if (error == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        Button(enabled = !busy, onClick = { error = null; requestAttempt++ }) { Text("重新加载") }
                    }
                } else {
                    ProfileForm(
                        roles = availableRoles,
                        profile = profile,
                        busy = busy,
                        onEdit = { saved = false; error = null },
                    ) { updated ->
                        busy = true
                        saved = false
                        error = null
                        scope.launch {
                            try {
                                profile = api.saveProfile(activeToken, updated)
                                saved = true
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) discardSession(failure.message) else error = failure.message
                            } finally {
                                busy = false
                            }
                        }
                    }
                    if (saved) Text("画像已保存")
                    if (diagnosisRole != null) {
                        Button(enabled = !busy, onClick = { showDiagnosis = true }) { Text("能力诊断与训练计划") }
                    }
                    OutlinedButton(enabled = !busy, onClick = { catalog = true }) { Text("查看岗位能力") }
                }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            api.logout(activeToken)
                            discardSession(null)
                        } catch (failure: CareerPilotApiException) {
                            if (failure.status == 401) discardSession(null) else error = failure.message
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("退出登录") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun SignInForm(busy: Boolean, onModeChange: () -> Unit, onSubmit: (String, String, Boolean) -> Unit) {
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
    Button(enabled = !busy && hasValidInput, onClick = { onSubmit(emailValue, password, registering) }) {
        Text(if (busy) "正在提交…" else action)
    }
    TextButton(enabled = !busy, onClick = {
        registering = !registering
        password = ""
        onModeChange()
    }) { Text(if (registering) "已有账号？登录" else "创建账号") }
}

private val levels = listOf("beginner" to "入门", "intermediate" to "进阶", "advanced" to "熟练")

@Composable
private fun ProfileForm(
    roles: List<RoleSummary>,
    profile: LearningProfile?,
    busy: Boolean,
    onEdit: () -> Unit,
    onSave: (LearningProfile) -> Unit,
) {
    val defaultRole = roles.firstOrNull { it.id == PRIMARY_ROLE_ID } ?: roles.firstOrNull()
    var roleId by rememberSaveable(profile?.roleId) { mutableStateOf(profile?.roleId ?: defaultRole?.id.orEmpty()) }
    var level by rememberSaveable(profile?.level) { mutableStateOf(profile?.level ?: "beginner") }
    var goal by rememberSaveable(profile?.goal) { mutableStateOf(profile?.goal.orEmpty()) }
    var minutes by rememberSaveable(profile?.dailyMinutes) { mutableStateOf(profile?.dailyMinutes?.toString().orEmpty()) }
    var preferences by rememberSaveable(profile?.preferences) { mutableStateOf(profile?.preferences.orEmpty()) }

    Text("目标岗位", style = MaterialTheme.typography.titleMedium)
    if (roles.isEmpty()) Text("暂无可用岗位")
    roles.forEach { role ->
        SelectOption(role.name, roleId == role.id, !busy) { roleId = role.id; onEdit() }
    }
    Text("基础水平", style = MaterialTheme.typography.titleMedium)
    levels.forEach { (value, label) ->
        SelectOption(label, level == value, !busy) { level = value; onEdit() }
    }
    OutlinedTextField(
        value = goal,
        onValueChange = { goal = it.take(500); onEdit() },
        label = { Text("学习目标") },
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
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        maxLines = 5,
    )
    val duration = minutes.toIntOrNull()
    val canSave = roles.any { it.id == roleId } && goal.isNotBlank() && duration != null && duration in 5..480
    Button(enabled = !busy && canSave, onClick = {
        if (canSave) {
            onSave(LearningProfile(roleId, level, goal.trim(), duration, preferences.trim()))
        }
    }) { Text(if (busy) "正在提交…" else "保存画像") }
}

@Composable
private fun SelectOption(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick, enabled = enabled) { Text("已选：$label") }
    else OutlinedButton(onClick = onClick, enabled = enabled) { Text(label) }
}
