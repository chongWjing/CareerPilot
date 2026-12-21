package com.careerpilot.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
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
    var loadedForToken by remember { mutableStateOf<String?>(null) }
    var account by remember { mutableStateOf<LearnerAccount?>(null) }
    var recentAccounts by remember { mutableStateOf(sessions.readRecentAccounts()) }
    var roles by remember { mutableStateOf<List<RoleSummary>?>(null) }
    var profile by remember { mutableStateOf<LearningProfile?>(null) }
    var profileLoaded by remember { mutableStateOf(false) }
    var requestAttempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var authNotice by remember { mutableStateOf<String?>(null) }
    var onboardingCatalog by rememberSaveable { mutableStateOf(false) }

    suspend fun discardSession(message: String?, isNotice: Boolean = false) {
        try {
            sessions.clear()
            if (isNotice) {
                error = null
                authNotice = message
            } else {
                authNotice = null
                error = message
            }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            authNotice = null
            error = "会话已结束，但无法清理本机登录记录"
        }
        recentAccounts = sessions.readRecentAccounts()
        token = null
        loadedForToken = null
        account = null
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
        if (activeToken == loadedForToken && profileLoaded && account != null && roles != null) {
            return@LaunchedEffect
        }
        profileLoaded = false
        error = null
        try {
            val loadedAccount = api.account(activeToken)
            val loadedProfile = api.profile(activeToken)
            val loadedRoles = api.roles(activeToken)
            account = loadedAccount
            sessions.recordRecentAccount(loadedAccount.email, loadedAccount.displayName)
            recentAccounts = sessions.readRecentAccounts()
            profile = loadedProfile
            roles = loadedRoles
            loadedForToken = activeToken
            profileLoaded = true
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) discardSession(failure.message) else error = failure.message
        }
    }

    val availableRoles = roles
    val activeProfile = profile
    val activeAccount = account
    if (activeToken != null && profileLoaded && activeAccount != null && availableRoles != null && activeProfile != null) {
        key(activeAccount.id) {
            AppScaffold(
                api = api,
                token = activeToken,
                account = activeAccount,
                roles = availableRoles,
                profile = activeProfile,
                onAccountUpdated = { updated ->
                    account = updated
                    sessions.recordRecentAccount(updated.email, updated.displayName)
                    recentAccounts = sessions.readRecentAccounts()
                },
                onTokenRotated = { newToken ->
                    sessions.save(newToken)
                    loadedForToken = newToken
                    token = newToken
                },
                onProfileUpdated = { profile = it },
                onRolesUpdated = { roles = it },
                onLogout = { discardSession(null) },
                onSwitchAccount = {
                    discardSession("已退出当前账号，请选择或输入其他账号登录。", isNotice = true)
                },
                onUnauthorized = ::discardSession,
            )
        }
        return
    }

    if (activeToken != null && onboardingCatalog && availableRoles != null) {
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                RoleCatalogScreen(
                    api = api,
                    token = activeToken,
                    initialRoleId = availableRoles.firstOrNull { it.id == PRIMARY_ROLE_ID }?.id,
                    onBack = { onboardingCatalog = false },
                )
            }
        }
        return
    }

    AppScreenBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BrandLogoMark(size = 40.dp)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "CareerPilot",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "AI 岗位实战训练平台",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

        if (!api.isConfigured) {
            ErrorBanner("尚未配置服务地址，请检查构建配置")
            return@Column
        }

        when {
            !sessionLoaded -> {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (error == null) {
                            Text("正在恢复本地登录状态…", style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            Button(
                                onClick = { error = null; storageAttempt++ },
                                shape = RoundedCornerShape(12.dp),
                            ) { Text("重试") }
                        }
                    }
                }
            }

            activeToken == null -> {
                val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                if (!imeVisible) {
                    AccountEditorialHero(
                        badgeText = "AI 岗位能力驾驶舱",
                        headline = "精准诊断短板，实战进阶更快",
                    )
                }
                authNotice?.let { noticeText ->
                    SurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = CpTheme.colors.subtleSurface,
                        borderColor = CpTheme.colors.cardBorder,
                        cornerRadius = 14.dp,
                    ) {
                        Text(
                            noticeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
                SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SignInForm(
                            busy = busy,
                            recentAccounts = recentAccounts,
                            onModeChange = {
                                error = null
                                authNotice = null
                            },
                        ) { email, password, register, displayName ->
                            busy = true
                            error = null
                            authNotice = null
                            scope.launch {
                                try {
                                    val newToken = api.authenticate(email, password, register, displayName)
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
                    }
                }
                ConnectionCheck(api)
            }

            !profileLoaded || availableRoles == null -> {
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("正在同步账号信息…", style = MaterialTheme.typography.titleMedium)
                        if (error == null) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            Button(
                                enabled = !busy,
                                onClick = { error = null; requestAttempt++ },
                                shape = RoundedCornerShape(12.dp),
                            ) { Text("重新加载") }
                        }
                        TextButton(
                            enabled = !busy,
                            onClick = { scope.launch { discardSession(null) } },
                        ) { Text("切换账号") }
                    }
                }
            }

            else -> {
                AccountEditorialHero(
                    badgeText = "个性化训练配置",
                    headline = "定制七天岗位实战路径",
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "建立学习画像",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "选择目标岗位与每日投入时间后，即可开启诊断、实战训练与 AI 助教。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                    Column(modifier = Modifier.padding(18.dp)) {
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
                    }
                }

                OutlinedButton(
                    enabled = !busy,
                    onClick = { onboardingCatalog = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("查看岗位与能力目录")
                }

                TextButton(
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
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
                ) {
                    Text("退出登录", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        error?.let { ErrorBanner(it, onDismiss = { error = null }) }
        }
    }
}

@Composable
internal fun AccountEditorialHero(
    badgeText: String,
    headline: String,
) {
    val cp = CpTheme.colors
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(cp.heroStart, cp.heroEnd),
                    start = Offset.Zero,
                    end = Offset(900f, 420f),
                ),
            ),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            cp.heroAccent.copy(alpha = 0.22f),
                            Color.Transparent,
                        ),
                        center = Offset(780f, 20f),
                        radius = 480f,
                    ),
                ),
        )
        Surface(
            color = Color.Transparent,
            shape = shape,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.09f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = cp.heroAccent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = headline,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = cp.heroOnSurface,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("能力诊断", "实战评分", "动态规划").forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                        ) {
                            Text(
                                text = tag,
                                style = MaterialTheme.typography.labelSmall,
                                color = cp.heroMuted,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
