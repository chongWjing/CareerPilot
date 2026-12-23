package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private data class PendingProfileReplan(
    val roleId: String,
    val sourcePlanId: String,
    val targetMinutes: Int,
)

@Composable
internal fun ProfileTabScreen(
    api: CareerPilotApi,
    sessions: SessionPersistence,
    token: String,
    account: LearnerAccount,
    roles: List<RoleSummary>,
    profile: LearningProfile,
    onAccountUpdated: (LearnerAccount) -> Unit,
    onTokenRotated: suspend (String) -> Unit,
    onPasswordRecoveryToLogin: suspend (String, Boolean) -> Unit,
    onProfileUpdated: (LearningProfile) -> Unit,
    onOpenCatalog: () -> Unit,
    onOpenCustomRole: () -> Unit,
    onOpenJdMatch: () -> Unit,
    onOpenSwitchAccount: () -> Unit,
    onRequestLogout: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var savedBanner by remember { mutableStateOf<String?>(null) }
    var pendingReplan by remember { mutableStateOf<PendingProfileReplan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var profileDirty by remember { mutableStateOf(false) }

    LaunchedEffect(profile.roleId) {
        if (pendingReplan?.roleId != profile.roleId) {
            pendingReplan = null
        }
    }

    var showNicknameDialog by rememberSaveable { mutableStateOf(false) }
    var showPasswordDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var pendingUnsavedAction by remember { mutableStateOf<String?>(null) } // "switch" or "logout"

    val roleName = roles.firstOrNull { it.id == profile.roleId }?.name ?: profile.roleId
    val levelLabel = when (profile.level.lowercase()) {
        "intermediate" -> "进阶"
        "advanced" -> "熟练"
        else -> "入门"
    }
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("个人中心", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            StatusBadge(roleName, BadgeTone.PRIMARY, showDot = true)
        }

        // Section 1: Learner Account Card (independent from learning settings)
        AccountManagementCard(
            account = account,
            busy = busy,
            onEditNickname = {
                savedBanner = null
                error = null
                showNicknameDialog = true
            },
            onChangePassword = {
                savedBanner = null
                error = null
                showPasswordDialog = true
            },
            onSwitchAccount = {
                if (profileDirty) {
                    pendingUnsavedAction = "switch"
                } else {
                    onOpenSwitchAccount()
                }
            },
            onLogout = {
                if (profileDirty) {
                    pendingUnsavedAction = "logout"
                } else {
                    showLogoutDialog = true
                }
            },
        )

        error?.let { ErrorBanner(it, onDismiss = { error = null }) }
        savedBanner?.let { msg ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.successContainer,
                borderColor = cp.success.copy(alpha = 0.30f),
                cornerRadius = 14.dp,
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.onSuccessContainer,
                    )
                    pendingReplan?.let { target ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    busy = true
                                    error = null
                                    scope.launch {
                                        try {
                                            val updated = api.recalculatePlan(
                                                token = token,
                                                dailyMinutes = target.targetMinutes,
                                                reason = "按学习设置的新时长重排当前计划",
                                                roleId = target.roleId,
                                                sourcePlanId = target.sourcePlanId,
                                            )
                                            pendingReplan = null
                                            val appliedMinutes = updated?.dailyMinutes ?: target.targetMinutes
                                            onProfileUpdated(profile.copy(dailyMinutes = appliedMinutes))
                                            savedBanner = "已按每天 $appliedMinutes 分钟重排当前计划。"
                                        } catch (failure: CareerPilotApiException) {
                                            if (failure.errorCode in setOf("role_changed", "plan_version_changed")) {
                                                pendingReplan = null
                                                savedBanner = null
                                                error = failure.message
                                                try {
                                                    api.profile(token)?.let { latest ->
                                                        onProfileUpdated(latest)
                                                    }
                                                } catch (_: CareerPilotApiException) {
                                                }
                                            } else if (failure.status == 401) {
                                                onUnauthorized(failure.message)
                                            } else {
                                                error = failure.message
                                            }
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                            ) {
                                Text("按新时长重排", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, cp.cardBorder),
                                onClick = { pendingReplan = null },
                            ) {
                                Text("稍后", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }

        // Section 2: Learning Settings Card (independent from account identity)
        SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp),
                ) {
                    Image(
                        painter = painterResource(roleCoverDrawableRes(profile.roleId)),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            color = cp.cardSurface.copy(alpha = 0.88f),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, cp.cardBorder),
                        ) {
                            Text(
                                text = levelLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        Surface(
                            color = cp.cardSurface.copy(alpha = 0.88f),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, cp.cardBorder),
                        ) {
                            Text(
                                text = "每天 ${profile.dailyMinutes} 分钟",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "学习设置与目标岗位",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "$roleName · ${profile.goal}",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ProfileForm(
                        roles = roles,
                        profile = profile,
                        busy = busy,
                        submitLabel = "保存学习设置",
                        onDirtyChanged = { profileDirty = it },
                        onEdit = {
                            savedBanner = null
                            error = null
                        },
                        onSave = { updated ->
                            busy = true
                            savedBanner = null
                            pendingReplan = null
                            error = null
                            scope.launch {
                                try {
                                    val nextProfile = api.saveProfile(token, updated)
                                    onProfileUpdated(nextProfile)
                                    profileDirty = false
                                    val currentPlan = try {
                                        api.currentPlan(token)
                                    } catch (_: CareerPilotApiException) {
                                        null
                                    }
                                    if (
                                        currentPlan != null &&
                                        currentPlan.roleId == nextProfile.roleId &&
                                        currentPlan.dailyMinutes != nextProfile.dailyMinutes
                                    ) {
                                        pendingReplan = PendingProfileReplan(
                                            roleId = currentPlan.roleId,
                                            sourcePlanId = currentPlan.id,
                                            targetMinutes = nextProfile.dailyMinutes,
                                        )
                                        savedBanner = "学习设置已保存，当前计划仍为每天 ${currentPlan.dailyMinutes} 分钟。"
                                    } else {
                                        savedBanner = "学习设置已保存。如切换了目标岗位，建议前往「训练 → 能力诊断」重新生成计划。"
                                    }
                                } catch (failure: CareerPilotApiException) {
                                    if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    )
                }
            }
        }

        PrimaryGradientButton(
            text = "新建自定义岗位（支持贴 JD）",
            enabled = !busy,
            onClick = onOpenCustomRole,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedButton(
            enabled = !busy,
            onClick = onOpenJdMatch,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, cp.cardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Icon(
                imageVector = CareerPilotIcons.Target,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("导入 JD 匹配当前岗位并重排", style = MaterialTheme.typography.labelLarge)
        }

        OutlinedButton(
            enabled = !busy,
            onClick = onOpenCatalog,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, cp.cardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Icon(
                imageVector = CareerPilotIcons.BookOpen,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text("浏览岗位与能力目录", style = MaterialTheme.typography.labelLarge)
        }

        ConnectionCheck(api)
    }

    if (showNicknameDialog) {
        NicknameEditDialog(
            api = api,
            sessions = sessions,
            token = token,
            account = account,
            onDismiss = { showNicknameDialog = false },
            onBusyChanged = { busy = it },
            onUpdated = { updated, message ->
                onAccountUpdated(updated)
                showNicknameDialog = false
                savedBanner = message
            },
            onUnauthorized = onUnauthorized,
        )
    }

    if (showPasswordDialog) {
        PasswordChangeDialog(
            api = api,
            sessions = sessions,
            token = token,
            account = account,
            onDismiss = { showPasswordDialog = false },
            onBusyChanged = { busy = it },
            onPasswordRotated = { newToken, message ->
                onTokenRotated(newToken)
                showPasswordDialog = false
                savedBanner = message
            },
            onPasswordRecoveryToLogin = { message, cleanupFailed ->
                showPasswordDialog = false
                onPasswordRecoveryToLogin(message, cleanupFailed)
            },
            onUnauthorized = onUnauthorized,
        )
    }

    if (showLogoutDialog) {
        LogoutConfirmDialog(
            account = account,
            busy = busy,
            onDismiss = { showLogoutDialog = false },
            onConfirm = {
                showLogoutDialog = false
                onRequestLogout()
            },
        )
    }

    pendingUnsavedAction?.let { action ->
        val label = if (action == "switch") "切换账号" else "退出登录"
        UnsavedProfileConfirmDialog(
            actionLabel = label,
            onContinueEditing = { pendingUnsavedAction = null },
            onDiscardAndProceed = {
                pendingUnsavedAction = null
                if (action == "switch") {
                    onOpenSwitchAccount()
                } else {
                    showLogoutDialog = true
                }
            },
        )
    }
}

@Composable
internal fun RoleCatalogScreen(
    api: CareerPilotApi,
    token: String? = null,
    initialRoleId: String?,
    onBack: () -> Unit,
) {
    var roleRequest by remember { mutableIntStateOf(0) }
    var roles by remember { mutableStateOf<LoadState<List<RoleSummary>>>(LoadState.Loading) }
    var selectedId by rememberSaveable(initialRoleId) { mutableStateOf(initialRoleId) }

    if (api.isConfigured) {
        LaunchedEffect(roleRequest, token) {
            roles = loadSafely { api.roles(token) }
        }
    }

    BackHandler(onBack = onBack)

    val cp = CpTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader(
            title = "岗位与能力目录",
            subtitle = "查看平台开放岗位的能力项、权重与目标掌握度",
            iconRes = R.drawable.cp_icon_knowledge,
            onBack = onBack,
        )

        if (!api.isConfigured) {
            ErrorBanner("尚未配置服务地址")
            return@Column
        }

        val refreshRoles = {
            roles = LoadState.Loading
            roleRequest++
            Unit
        }

        when (val result = roles) {
            LoadState.Loading -> {
                Text("正在加载岗位…")
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            is LoadState.Failed -> ErrorBanner(result.message, onRetry = refreshRoles)
            is LoadState.Loaded -> {
                val role = result.data.firstOrNull { it.id == selectedId }
                    ?: result.data.firstOrNull { it.id == PRIMARY_ROLE_ID }
                    ?: result.data.firstOrNull()
                if (role == null) {
                    EmptyStateCard(
                        title = "暂无可用岗位",
                        description = "请稍后重试刷新岗位目录。",
                        actionLabel = "重新加载",
                        onAction = refreshRoles,
                    )
                } else {
                    SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                        Column {
                            Image(
                                painter = painterResource(roleCoverDrawableRes(role.id)),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(136.dp),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    role.name,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                StatusBadge(
                                    text = if (role.isCustom) "私有岗位" else "官方岗位",
                                    tone = BadgeTone.PRIMARY,
                                )
                            }
                        }
                    }
                    result.data.filter { it.id != role.id }.forEach { other ->
                        OutlinedButton(
                            onClick = { selectedId = other.id },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                        ) {
                            Text("切换到 ${other.name}")
                        }
                    }
                    RoleSkillsSection(api, token, role.id)
                }
            }
        }

        ConnectionCheck(api)
    }
}

@Composable
private fun RoleSkillsSection(api: CareerPilotApi, token: String?, roleId: String) {
    var request by remember(roleId) { mutableIntStateOf(0) }
    var skills by remember(roleId) { mutableStateOf<LoadState<List<SkillSummary>>>(LoadState.Loading) }
    LaunchedEffect(roleId, token, request) {
        skills = loadSafely { api.skills(roleId, token) }
    }

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme

    when (val result = skills) {
        LoadState.Loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        is LoadState.Failed -> ErrorBanner(result.message) {
            skills = LoadState.Loading
            request++
        }
        is LoadState.Loaded -> {
            if (result.data.isEmpty()) {
                EmptyStateCard("该岗位暂无能力项", "等待管理员配置能力树。")
            } else {
                result.data.forEach { skill ->
                    val animatedTarget by animateFloatAsState(
                        targetValue = skill.targetMastery.toFloat().coerceIn(0f, 1f),
                        animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
                        label = "roleSkillTarget",
                    )
                    SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    skill.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                StatusBadge("目标 ${formatPercent(skill.targetMastery)}", BadgeTone.PRIMARY)
                            }
                            LinearProgressIndicator(
                                progress = { animatedTarget },
                                trackColor = cp.subtleSurface,
                                strokeCap = StrokeCap.Round,
                                gapSize = 0.dp,
                                drawStopIndicator = {},
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape),
                            )
                            Text(
                                "权重 ${skill.weight}",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun <T> loadSafely(block: suspend () -> T): LoadState<T> = try {
    LoadState.Loaded(block())
} catch (error: CareerPilotApiException) {
    LoadState.Failed(error.message)
}
