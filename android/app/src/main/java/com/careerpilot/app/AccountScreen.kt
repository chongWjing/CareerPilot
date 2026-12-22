package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface LearningDataState {
    data object Loading : LearningDataState
    data class Failed(val message: String) : LearningDataState
    data class OnboardingRequired(val roles: List<RoleSummary>) : LearningDataState
    data class Ready(val profile: LearningProfile, val roles: List<RoleSummary>) : LearningDataState
}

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
    var sessionEpoch by remember { mutableLongStateOf(0L) }
    var account by remember { mutableStateOf<LearnerAccount?>(null) }
    var recentAccounts by remember { mutableStateOf(sessions.readRecentAccounts()) }
    var learningDataState by remember { mutableStateOf<LearningDataState>(LearningDataState.Loading) }
    var learningLoadAttempt by remember { mutableIntStateOf(0) }
    var loadedLearningAttempt by remember { mutableIntStateOf(-1) }
    var loadedLearningAccountId by remember { mutableStateOf<String?>(null) }
    var accountLoadAttempt by remember { mutableIntStateOf(0) }

    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var authNotice by remember { mutableStateOf<String?>(null) }
    var overlayBanner by remember { mutableStateOf<String?>(null) }

    var onboardingCatalog by rememberSaveable { mutableStateOf(false) }
    var showOnboardingAccountManager by rememberSaveable { mutableStateOf(false) }
    var onboardingDraft by remember { mutableStateOf<ProfileDraft?>(null) }
    var onboardingDirty by remember { mutableStateOf(false) }

    var showSwitchAccount by remember { mutableStateOf(false) }
    var showOverlayNicknameDialog by remember { mutableStateOf(false) }
    var showOverlayPasswordDialog by remember { mutableStateOf(false) }
    var showOverlayLogoutDialog by remember { mutableStateOf(false) }
    var pendingUnsavedAction by remember { mutableStateOf<String?>(null) } // "switch" or "logout"

    var logoutRecovery by remember { mutableStateOf<LogoutRecoveryState?>(null) }
    var restartedRecoveryMarker by remember { mutableStateOf<PendingRecoveryMarker?>(null) }
    var localCleanupLockMessage by remember { mutableStateOf<String?>(null) }

    fun setLogoutRecoveryState(next: LogoutRecoveryState?) {
        logoutRecovery = next
        if (next != null) {
            AccountRecoveryMemoryCache.put(api.serverUrl, next)
        } else {
            AccountRecoveryMemoryCache.clear(api.serverUrl)
        }
    }

    fun resetAccountUiMemory() {
        loadedForToken = null
        account = null
        learningDataState = LearningDataState.Loading
        loadedLearningAttempt = -1
        loadedLearningAccountId = null
        onboardingCatalog = false
        showOnboardingAccountManager = false
        onboardingDraft = null
        onboardingDirty = false
        showSwitchAccount = false
        showOverlayNicknameDialog = false
        showOverlayPasswordDialog = false
        showOverlayLogoutDialog = false
        pendingUnsavedAction = null
        overlayBanner = null
        restartedRecoveryMarker = null
        setLogoutRecoveryState(null)
    }

    suspend fun discardSession(
        message: String?,
        isNotice: Boolean = false,
        knownCleanupFailed: Boolean = false,
    ) {
        sessionEpoch += 1L
        val cleanupFailed = if (knownCleanupFailed) {
            true
        } else {
            try {
                sessions.clear()
                sessions.clearPendingRecovery()
                false
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                true
            }
        }
        resetAccountUiMemory()
        token = null
        recentAccounts = sessions.readRecentAccounts()
        if (cleanupFailed) {
            authNotice = null
            error = null
            localCleanupLockMessage = if (!message.isNullOrBlank()) {
                "$message（同时无法清理本机登录状态，请重试清理）"
            } else {
                "会话已结束，但无法清理本机登录状态，请重试清理。"
            }
            return
        }
        localCleanupLockMessage = null
        if (isNotice) {
            error = null
            authNotice = message
        } else {
            authNotice = null
            error = message
        }
    }

    fun applyAccountSwitchSuccess(newToken: String, newAccount: LearnerAccount) {
        sessionEpoch += 1L
        try {
            sessions.clearPendingRecovery()
        } catch (_: Exception) {
        }
        resetAccountUiMemory()
        error = null
        authNotice = null
        recentAccounts = sessions.readRecentAccounts()
        account = newAccount
        loadedForToken = newToken
        token = newToken
        learningDataState = LearningDataState.Loading
        learningLoadAttempt += 1
    }

    fun triggerSafeLogout(activeTok: String, activeAcc: LearnerAccount? = account) {
        busy = true
        error = null
        scope.launch {
            try {
                when (val outcome = executeLogout(api, sessions, activeTok, activeAcc)) {
                    LogoutOutcome.LoggedOut -> {
                        showOverlayLogoutDialog = false
                        discardSession(null)
                    }
                    is LogoutOutcome.NetworkPaused -> {
                        showOverlayLogoutDialog = false
                        setLogoutRecoveryState(
                            LogoutRecoveryState.ActiveLogout(activeTok, activeAcc, outcome.message),
                        )
                    }
                    is LogoutOutcome.LocalCleanupFailed -> {
                        showOverlayLogoutDialog = false
                        discardSession(outcome.message, knownCleanupFailed = true)
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(storageAttempt) {
        try {
            val cachedRecovery = AccountRecoveryMemoryCache.get(api.serverUrl)
            when (val decision = resolveStartupRecovery(sessions, cachedRecovery != null)) {
                StartupRecoveryDecision.RestoreInMemoryRecovery -> {
                    logoutRecovery = cachedRecovery
                    restartedRecoveryMarker = null
                    sessionLoaded = true
                }
                is StartupRecoveryDecision.RequireReloginAfterRestart -> {
                    restartedRecoveryMarker = decision.marker
                    logoutRecovery = null
                    sessionLoaded = true
                }
                StartupRecoveryDecision.Normal -> {
                    restartedRecoveryMarker = null
                    token = sessions.read()
                    sessionLoaded = true
                }
            }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            error = "无法读取本机登录记录"
        }
    }

    val activeToken = token
    LaunchedEffect(activeToken, accountLoadAttempt, learningLoadAttempt, sessionEpoch) {
        if (activeToken == null) return@LaunchedEffect
        val launchedEpoch = sessionEpoch
        val currentAcc = if (activeToken == loadedForToken && account != null) {
            account!!
        } else {
            learningDataState = LearningDataState.Loading
            error = null
            try {
                val loadedAccount = api.account(activeToken)
                if (sessionEpoch != launchedEpoch) return@LaunchedEffect
                account = loadedAccount
                loadedForToken = activeToken
                sessions.recordRecentAccount(loadedAccount.email, loadedAccount.displayName)
                recentAccounts = sessions.readRecentAccounts()
                loadedAccount
            } catch (failure: CareerPilotApiException) {
                if (sessionEpoch != launchedEpoch) return@LaunchedEffect
                if (failure.status == 401) {
                    discardSession("登录已过期，请重新登录")
                } else {
                    error = failure.message
                }
                return@LaunchedEffect
            }
        }

        val alreadyLoadedForAccount = loadedLearningAccountId == currentAcc.id &&
            loadedLearningAttempt == learningLoadAttempt &&
            (learningDataState is LearningDataState.Ready || learningDataState is LearningDataState.OnboardingRequired)
        if (alreadyLoadedForAccount) {
            return@LaunchedEffect
        }

        learningDataState = LearningDataState.Loading
        try {
            val loadedProfile = api.profile(activeToken)
            val loadedRoles = api.roles(activeToken)
            if (sessionEpoch != launchedEpoch) return@LaunchedEffect
            loadedLearningAccountId = currentAcc.id
            loadedLearningAttempt = learningLoadAttempt
            learningDataState = if (loadedProfile == null) {
                LearningDataState.OnboardingRequired(loadedRoles)
            } else {
                LearningDataState.Ready(loadedProfile, loadedRoles)
            }
        } catch (failure: CareerPilotApiException) {
            if (sessionEpoch != launchedEpoch) return@LaunchedEffect
            if (failure.status == 401) {
                discardSession("登录已过期，请重新登录")
            } else {
                learningDataState = LearningDataState.Failed(failure.message)
            }
        }
    }

    // Priority 1: Local cleanup lock screen (EX-03)
    val cleanupLock = localCleanupLockMessage
    if (cleanupLock != null) {
        LocalCleanupLockScreen(
            message = cleanupLock,
            busy = busy,
            onRetryCleanup = {
                busy = true
                scope.launch {
                    try {
                        when (val outcome = executeLocalOnlyLogout(sessions)) {
                            LocalOnlyLogoutOutcome.Cleared -> {
                                localCleanupLockMessage = null
                                error = null
                                authNotice = "已清理本机登录状态，请重新登录。"
                            }
                            is LocalOnlyLogoutOutcome.LocalCleanupFailed -> {
                                localCleanupLockMessage = outcome.message
                            }
                        }
                    } finally {
                        busy = false
                    }
                }
            },
        )
        return
    }

    // Priority 1.5: Cold-restart recovery gate (CP-67 / AC-11)
    val restartMarker = restartedRecoveryMarker
    if (restartMarker != null) {
        RestartedRecoveryGateScreen(
            marker = restartMarker,
            busy = busy,
            onClearAndRelogin = {
                busy = true
                scope.launch {
                    try {
                        when (val cleared = executeLocalOnlyLogout(sessions)) {
                            LocalOnlyLogoutOutcome.Cleared -> {
                                discardSession(
                                    message = when (restartMarker) {
                                        is PendingRecoveryMarker.ActiveLogout ->
                                            "已清理本机登录状态，请重新登录。原账号在服务端的退出结果未知。"
                                        is PendingRecoveryMarker.SwitchHandoff ->
                                            "已清理本机登录状态，请重新登录。原账号「${restartMarker.oldAccountName}」在服务端的退出结果未知。"
                                        is PendingRecoveryMarker.Corrupted ->
                                            "已清理本机登录状态，请重新登录。原账号在服务端的退出结果未知。"
                                    },
                                    isNotice = true,
                                )
                            }
                            is LocalOnlyLogoutOutcome.LocalCleanupFailed -> {
                                discardSession(cleared.message, knownCleanupFailed = true)
                            }
                        }
                    } finally {
                        busy = false
                    }
                }
            },
        )
        return
    }

    // Priority 2: Logout recovery screen (EX-03 / CP-67)
    val recovery = logoutRecovery
    if (recovery != null) {
        when (recovery) {
            is LogoutRecoveryState.ActiveLogout -> {
                LogoutRecoveryScreen(
                    title = "暂未能确认服务端退出",
                    description = "网络异常导致无法确认当前会话是否已在服务端退出。你可以重试退出，或仅退出本机后返回登录页。",
                    errorMessage = recovery.errorMessage,
                    warningText = "提示：选择「仅退出本机」后将清理本机登录状态并返回登录页；网络恢复前，服务端旧会话可能仍保持有效。",
                    retryButtonLabel = "重试退出",
                    secondaryButtonLabel = "仅退出本机",
                    busy = busy,
                    onRetryLogout = { triggerSafeLogout(recovery.token, recovery.account) },
                    onSecondaryAction = {
                        busy = true
                        scope.launch {
                            try {
                                when (val cleared = executeLocalOnlyLogout(sessions)) {
                                    LocalOnlyLogoutOutcome.Cleared -> {
                                        discardSession(
                                            message = "已仅退出本机。网络恢复前，原设备会话在服务端可能仍保持有效。",
                                            isNotice = true,
                                        )
                                    }
                                    is LocalOnlyLogoutOutcome.LocalCleanupFailed -> {
                                        discardSession(cleared.message, knownCleanupFailed = true)
                                    }
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            }
            is LogoutRecoveryState.HandoffOldLogout -> {
                LogoutRecoveryScreen(
                    title = "账号切换待完成",
                    description = "目标账号「${recovery.targetAccount.displayName}」已在本机验证并保存，但网络异常导致暂未能退出原账号「${recovery.oldAccount.displayName}」的服务端会话。",
                    errorMessage = recovery.errorMessage,
                    warningText = "提示：选择「仅退出原账号并进入「${recovery.targetAccount.displayName}」」后将进入目标账号，但原账号的服务端会话可能仍保持有效。",
                    retryButtonLabel = "重试退出原账号",
                    secondaryButtonLabel = "仅退出原账号并进入「${recovery.targetAccount.displayName}」",
                    tertiaryButtonLabel = "清理本机并重新登录",
                    busy = busy,
                    onRetryLogout = {
                        busy = true
                        scope.launch {
                            try {
                                try {
                                    api.logout(recovery.oldToken)
                                    val cleared = try {
                                        sessions.clearPendingRecovery()
                                        true
                                    } catch (_: Exception) {
                                        false
                                    }
                                    if (!cleared) {
                                        setLogoutRecoveryState(
                                            recovery.copy(
                                                errorMessage = "已处理原账号，但无法清理本机交接记录，请重试或选择「清理本机并重新登录」。",
                                            ),
                                        )
                                    } else {
                                        try {
                                            sessions.recordRecentAccount(
                                                recovery.targetAccount.email,
                                                recovery.targetAccount.displayName,
                                            )
                                        } catch (_: Exception) {
                                        }
                                        applyAccountSwitchSuccess(recovery.targetToken, recovery.targetAccount)
                                    }
                                } catch (failure: CareerPilotApiException) {
                                    if (failure.status == 401) {
                                        val cleared = try {
                                            sessions.clearPendingRecovery()
                                            true
                                        } catch (_: Exception) {
                                            false
                                        }
                                        if (!cleared) {
                                            setLogoutRecoveryState(
                                                recovery.copy(
                                                    errorMessage = "已处理原账号，但无法清理本机交接记录，请重试或选择「清理本机并重新登录」。",
                                                ),
                                            )
                                        } else {
                                            try {
                                                sessions.recordRecentAccount(
                                                    recovery.targetAccount.email,
                                                    recovery.targetAccount.displayName,
                                                )
                                            } catch (_: Exception) {
                                            }
                                            applyAccountSwitchSuccess(recovery.targetToken, recovery.targetAccount)
                                        }
                                    } else {
                                        val updated = recovery.copy(errorMessage = failure.message)
                                        try {
                                            sessions.savePendingRecovery(
                                                PendingRecoveryMarker.SwitchHandoff(
                                                    oldAccountName = recovery.oldAccount.displayName,
                                                    oldAccountMaskedEmail = maskEmailAddress(recovery.oldAccount.email),
                                                    targetAccountId = recovery.targetAccount.id,
                                                    targetAccountName = recovery.targetAccount.displayName,
                                                    targetAccountMaskedEmail = maskEmailAddress(recovery.targetAccount.email),
                                                    errorMessage = failure.message,
                                                ),
                                            )
                                        } catch (_: Exception) {
                                        }
                                        setLogoutRecoveryState(updated)
                                    }
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                    onSecondaryAction = {
                        val cleared = try {
                            sessions.clearPendingRecovery()
                            true
                        } catch (_: Exception) {
                            false
                        }
                        if (!cleared) {
                            setLogoutRecoveryState(
                                recovery.copy(
                                    errorMessage = "已处理原账号，但无法清理本机交接记录，请重试或选择「清理本机并重新登录」。",
                                ),
                            )
                        } else {
                            try {
                                sessions.recordRecentAccount(
                                    recovery.targetAccount.email,
                                    recovery.targetAccount.displayName,
                                )
                            } catch (_: Exception) {
                            }
                            applyAccountSwitchSuccess(recovery.targetToken, recovery.targetAccount)
                            overlayBanner = "已进入「${recovery.targetAccount.displayName}」（原账号服务端会话可能仍有效）。"
                        }
                    },
                    onTertiaryAction = {
                        busy = true
                        scope.launch {
                            try {
                                when (val cleared = executeLocalOnlyLogout(sessions)) {
                                    LocalOnlyLogoutOutcome.Cleared -> {
                                        discardSession(
                                            message = "已清理本机登录状态，请重新登录。原账号「${recovery.oldAccount.displayName}」在服务端的退出结果未知。",
                                            isNotice = true,
                                        )
                                    }
                                    is LocalOnlyLogoutOutcome.LocalCleanupFailed -> {
                                        discardSession(cleared.message, knownCleanupFailed = true)
                                    }
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            }
        }
        return
    }

    val activeAccount = account

    // Priority 3: Safe Switch Account screen (hides Account A business content per BR-02)
    if (activeToken != null && activeAccount != null && showSwitchAccount) {
        SwitchAccountScreen(
            api = api,
            sessions = sessions,
            currentToken = activeToken,
            currentAccount = activeAccount,
            recentAccounts = recentAccounts,
            onRemoveRecentAccount = { entry ->
                sessions.removeRecentAccount(entry.email)
                recentAccounts = sessions.readRecentAccounts()
            },
            onSwitched = { newToken, newAccount ->
                applyAccountSwitchSuccess(newToken, newAccount)
            },
            onHandoffLogoutPaused = { paused ->
                showSwitchAccount = false
                setLogoutRecoveryState(
                    LogoutRecoveryState.HandoffOldLogout(
                        oldToken = paused.oldToken,
                        oldAccount = paused.oldAccount,
                        targetToken = paused.targetToken,
                        targetAccount = paused.targetAccount,
                        errorMessage = paused.message,
                    ),
                )
            },
            onCancel = { showSwitchAccount = false },
        )
        return
    }

    // Priority 4: Main App (Ready)
    val currentLearning = learningDataState
    if (activeToken != null && activeAccount != null && currentLearning is LearningDataState.Ready) {
        key(activeAccount.id, sessionEpoch) {
            AppScaffold(
                api = api,
                sessions = sessions,
                token = activeToken,
                account = activeAccount,
                roles = currentLearning.roles,
                profile = currentLearning.profile,
                onAccountUpdated = { updated ->
                    account = updated
                    sessions.recordRecentAccount(updated.email, updated.displayName)
                    recentAccounts = sessions.readRecentAccounts()
                },
                onTokenRotated = { newToken ->
                    loadedForToken = newToken
                    token = newToken
                },
                onPasswordRecoveryToLogin = { message, cleanupFailed ->
                    discardSession(message, isNotice = !cleanupFailed, knownCleanupFailed = cleanupFailed)
                },
                onProfileUpdated = { updatedProfile ->
                    val latestRoles = (learningDataState as? LearningDataState.Ready)?.roles ?: currentLearning.roles
                    learningDataState = LearningDataState.Ready(updatedProfile, latestRoles)
                },
                onRolesUpdated = { updatedRoles ->
                    val latestProfile = (learningDataState as? LearningDataState.Ready)?.profile ?: currentLearning.profile
                    learningDataState = LearningDataState.Ready(latestProfile, updatedRoles)
                },
                onOpenSwitchAccount = { showSwitchAccount = true },
                onRequestLogout = { triggerSafeLogout(activeToken) },
                onUnauthorized = { msg -> discardSession(msg) },
            )
        }
        return
    }

    // Priority 5: Onboarding / Failed-state Account Management overlay (preserves onboardingDraft!)
    if (activeToken != null && activeAccount != null && showOnboardingAccountManager) {
        BackHandler(enabled = !busy) { showOnboardingAccountManager = false }
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ScreenHeader(
                    title = "管理账号",
                    subtitle = "可随时编辑昵称、修改密码、切换账号或退出登录",
                    onBack = { showOnboardingAccountManager = false },
                    backEnabled = !busy,
                )
                overlayBanner?.let { msg ->
                    SurfaceCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = CpTheme.colors.successContainer,
                        borderColor = CpTheme.colors.success.copy(alpha = 0.30f),
                        cornerRadius = 14.dp,
                    ) {
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = CpTheme.colors.onSuccessContainer,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
                AccountManagementCard(
                    account = activeAccount,
                    busy = busy,
                    subtitle = "尚未完成学习建档",
                    onEditNickname = {
                        overlayBanner = null
                        showOverlayNicknameDialog = true
                    },
                    onChangePassword = {
                        overlayBanner = null
                        showOverlayPasswordDialog = true
                    },
                    onSwitchAccount = {
                        if (onboardingDirty) {
                            pendingUnsavedAction = "switch"
                        } else {
                            showOnboardingAccountManager = false
                            showSwitchAccount = true
                        }
                    },
                    onLogout = {
                        if (onboardingDirty) {
                            pendingUnsavedAction = "logout"
                        } else {
                            showOverlayLogoutDialog = true
                        }
                    },
                )
                OutlinedButton(
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    onClick = { showOnboardingAccountManager = false },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("返回继续建档")
                }
            }
        }
    } else if (activeToken != null && onboardingCatalog && currentLearning is LearningDataState.OnboardingRequired) {
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                RoleCatalogScreen(
                    api = api,
                    token = activeToken,
                    initialRoleId = currentLearning.roles.firstOrNull { it.id == PRIMARY_ROLE_ID }?.id,
                    onBack = { onboardingCatalog = false },
                )
            }
        }
        return
    } else {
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
                                    onRemoveRecentAccount = { entry ->
                                        sessions.removeRecentAccount(entry.email)
                                        recentAccounts = sessions.readRecentAccounts()
                                    },
                                    onModeChange = {
                                        error = null
                                        authNotice = null
                                    },
                                ) { email, password, register, displayName ->
                                    busy = true
                                    error = null
                                    authNotice = null
                                    val attemptEpoch = sessionEpoch
                                    scope.launch {
                                        try {
                                            val newToken = api.authenticate(email, password, register, displayName)
                                            sessions.save(newToken)
                                            if (sessionEpoch == attemptEpoch) {
                                                token = newToken
                                                accountLoadAttempt += 1
                                            }
                                        } catch (failure: CareerPilotApiException) {
                                            if (sessionEpoch == attemptEpoch) error = failure.message
                                        } catch (failure: Exception) {
                                            if (failure is CancellationException) throw failure
                                            if (sessionEpoch == attemptEpoch) error = "无法在本机保存登录记录"
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }
                            }
                        }
                        ConnectionCheck(api)
                    }

                    activeAccount == null -> {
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
                                        onClick = { error = null; accountLoadAttempt++ },
                                        shape = RoundedCornerShape(12.dp),
                                    ) { Text("重新加载") }
                                }
                                TextButton(
                                    enabled = !busy,
                                    onClick = { triggerSafeLogout(activeToken) },
                                ) { Text("退出登录") }
                            }
                        }
                    }

                    currentLearning is LearningDataState.Loading -> {
                        CompactAccountStrip(
                            account = activeAccount,
                            onManageAccount = {
                                overlayBanner = null
                                showOnboardingAccountManager = true
                            },
                        )
                        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("正在加载学习资料…", style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }

                    currentLearning is LearningDataState.Failed -> {
                        overlayBanner?.let { msg ->
                            SurfaceCard(
                                modifier = Modifier.fillMaxWidth(),
                                containerColor = CpTheme.colors.successContainer,
                                borderColor = CpTheme.colors.success.copy(alpha = 0.30f),
                                cornerRadius = 14.dp,
                            ) {
                                Text(
                                    msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CpTheme.colors.onSuccessContainer,
                                    modifier = Modifier.padding(14.dp),
                                )
                            }
                        }
                        AccountManagementCard(
                            account = activeAccount,
                            busy = busy,
                            subtitle = "学习数据加载异常",
                            onEditNickname = {
                                overlayBanner = null
                                showOverlayNicknameDialog = true
                            },
                            onChangePassword = {
                                overlayBanner = null
                                showOverlayPasswordDialog = true
                            },
                            onSwitchAccount = { showSwitchAccount = true },
                            onLogout = { showOverlayLogoutDialog = true },
                        )
                        SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    "学习数据加载失败",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    currentLearning.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Button(
                                    enabled = !busy,
                                    shape = RoundedCornerShape(12.dp),
                                    onClick = { learningLoadAttempt++ },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("重试加载学习数据")
                                }
                            }
                        }
                    }

                    currentLearning is LearningDataState.OnboardingRequired -> {
                        CompactAccountStrip(
                            account = activeAccount,
                            onManageAccount = {
                                overlayBanner = null
                                showOnboardingAccountManager = true
                            },
                        )
                        overlayBanner?.let { msg ->
                            SurfaceCard(
                                modifier = Modifier.fillMaxWidth(),
                                containerColor = CpTheme.colors.successContainer,
                                borderColor = CpTheme.colors.success.copy(alpha = 0.30f),
                                cornerRadius = 14.dp,
                            ) {
                                Text(
                                    msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CpTheme.colors.onSuccessContainer,
                                    modifier = Modifier.padding(14.dp),
                                )
                            }
                        }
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
                                    roles = currentLearning.roles,
                                    profile = null,
                                    busy = busy,
                                    submitLabel = "保存画像并开始训练",
                                    draft = onboardingDraft,
                                    onDraftChange = { onboardingDraft = it },
                                    onDirtyChanged = { onboardingDirty = it },
                                    onEdit = { error = null },
                                ) { updated ->
                                    busy = true
                                    error = null
                                    val saveEpoch = sessionEpoch
                                    scope.launch {
                                        try {
                                            val savedProfile = api.saveProfile(activeToken, updated)
                                            if (sessionEpoch != saveEpoch) return@launch
                                            onboardingDraft = null
                                            onboardingDirty = false
                                            learningDataState = LearningDataState.Ready(
                                                savedProfile,
                                                currentLearning.roles,
                                            )
                                        } catch (failure: CareerPilotApiException) {
                                            if (sessionEpoch != saveEpoch) return@launch
                                            if (failure.status == 401) {
                                                discardSession("登录已过期，请重新登录")
                                            } else {
                                                error = failure.message
                                            }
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
                    }
                }
                error?.let { ErrorBanner(it, onDismiss = { error = null }) }
            }
        }
    }

    // Shared dialogs for onboarding / failed-state account management
    if (activeToken != null && activeAccount != null) {
        if (showOverlayNicknameDialog) {
            NicknameEditDialog(
                api = api,
                sessions = sessions,
                token = activeToken,
                account = activeAccount,
                onDismiss = { showOverlayNicknameDialog = false },
                onBusyChanged = { busy = it },
                onUpdated = { updated, message ->
                    account = updated
                    recentAccounts = sessions.readRecentAccounts()
                    showOverlayNicknameDialog = false
                    overlayBanner = message
                },
                onUnauthorized = { msg -> discardSession(msg) },
            )
        }
        if (showOverlayPasswordDialog) {
            PasswordChangeDialog(
                api = api,
                sessions = sessions,
                token = activeToken,
                account = activeAccount,
                onDismiss = { showOverlayPasswordDialog = false },
                onBusyChanged = { busy = it },
                onPasswordRotated = { newToken, message ->
                    showOverlayPasswordDialog = false
                    loadedForToken = newToken
                    token = newToken
                    overlayBanner = message
                },
                onPasswordRecoveryToLogin = { message, cleanupFailed ->
                    showOverlayPasswordDialog = false
                    discardSession(message, isNotice = !cleanupFailed, knownCleanupFailed = cleanupFailed)
                },
                onUnauthorized = { msg ->
                    showOverlayPasswordDialog = false
                    discardSession(msg)
                },
            )
        }
        if (showOverlayLogoutDialog) {
            LogoutConfirmDialog(
                account = activeAccount,
                busy = busy,
                onDismiss = { showOverlayLogoutDialog = false },
                onConfirm = { triggerSafeLogout(activeToken) },
            )
        }
        pendingUnsavedAction?.let { action ->
            val label = if (action == "switch") "切换账号" else "退出登录"
            UnsavedProfileConfirmDialog(
                actionLabel = label,
                onContinueEditing = { pendingUnsavedAction = null },
                onDiscardAndProceed = {
                    pendingUnsavedAction = null
                    onboardingDraft = null
                    onboardingDirty = false
                    if (action == "switch") {
                        showOnboardingAccountManager = false
                        showSwitchAccount = true
                    } else {
                        showOverlayLogoutDialog = true
                    }
                },
            )
        }
    }
}

@Composable
private fun CompactAccountStrip(
    account: LearnerAccount,
    onManageAccount: () -> Unit,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val initialChar = account.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "C"
    SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 14.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = cp.primaryGradientStart,
                contentColor = scheme.background,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        initialChar,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    account.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    account.email,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onManageAccount) {
                Text("管理账号", style = MaterialTheme.typography.labelMedium)
            }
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
