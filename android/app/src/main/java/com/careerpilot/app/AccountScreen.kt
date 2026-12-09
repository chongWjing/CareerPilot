package com.careerpilot.app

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    var profileLoaded by remember { mutableStateOf(false) }
    var requestAttempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var onboardingCatalog by rememberSaveable { mutableStateOf(false) }

    suspend fun discardSession(message: String?) {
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
        profileLoaded = false
        onboardingCatalog = false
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
        profileLoaded = false
        error = null
        try {
            val loadedProfile = api.profile(activeToken)
            val loadedRoles = api.roles()
            profile = loadedProfile
            roles = loadedRoles
            profileLoaded = true
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) discardSession(failure.message) else error = failure.message
        }
    }

    val availableRoles = roles
    val activeProfile = profile
    if (activeToken != null && profileLoaded && availableRoles != null && activeProfile != null) {
        key(activeToken) {
            AppScaffold(
                api = api,
                token = activeToken,
                roles = availableRoles,
                profile = activeProfile,
                onProfileUpdated = { profile = it },
                onLogout = { discardSession(null) },
                onUnauthorized = ::discardSession,
            )
        }
        return
    }

    if (activeToken != null && onboardingCatalog && availableRoles != null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            RoleCatalogScreen(
                api = api,
                initialRoleId = availableRoles.firstOrNull { it.id == PRIMARY_ROLE_ID }?.id,
                onBack = { onboardingCatalog = false },
            )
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
            !profileLoaded || availableRoles == null -> {
                Text("正在同步账号信息…", style = MaterialTheme.typography.titleMedium)
                if (error == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    Button(enabled = !busy, onClick = { error = null; requestAttempt++ }) { Text("重新加载") }
                }
                TextButton(enabled = !busy, onClick = {
                    scope.launch { discardSession(null) }
                }) { Text("切换账号") }
            }
            else -> {
                Text("建立学习画像", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "选择目标岗位与每日投入时间后，即可开启诊断、实战训练与 AI 助教。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ProfileForm(
                    roles = availableRoles,
                    profile = null,
                    busy = busy,
                    submitLabel = "保存画像并开始训练",
                    onEdit = { error = null },
                ) { updated ->
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            profile = api.saveProfile(activeToken, updated)
                        } catch (failure: CareerPilotApiException) {
                            if (failure.status == 401) discardSession(failure.message) else error = failure.message
                        } finally {
                            busy = false
                        }
                    }
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { onboardingCatalog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("查看岗位与能力目录")
                }
                TextButton(
                    enabled = !busy,
                    onClick = {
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
                    },
                ) { Text("退出登录") }
            }
        }
        error?.let { ErrorBanner(it, onDismiss = { error = null }) }
    }
}
