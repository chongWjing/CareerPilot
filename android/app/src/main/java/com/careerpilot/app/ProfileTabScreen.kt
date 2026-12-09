package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun ProfileTabScreen(
    api: CareerPilotApi,
    token: String,
    roles: List<RoleSummary>,
    profile: LearningProfile,
    onProfileUpdated: (LearningProfile) -> Unit,
    onOpenCatalog: () -> Unit,
    onLogout: suspend () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val roleName = roles.firstOrNull { it.id == profile.roleId }?.name ?: profile.roleId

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
            Text("个人中心", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            StatusBadge(roleName, BadgeTone.PRIMARY)
        }

        error?.let { ErrorBanner(it, onDismiss = { error = null }) }
        if (saved) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "学习画像已保存。如切换了目标岗位，建议前往「训练 → 能力诊断」重新生成计划。",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("编辑学习画像与切换岗位", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                ProfileForm(
                    roles = roles,
                    profile = profile,
                    busy = busy,
                    submitLabel = "保存画像设置",
                    onEdit = {
                        saved = false
                        error = null
                    },
                    onSave = { updated ->
                        busy = true
                        saved = false
                        error = null
                        scope.launch {
                            try {
                                val nextProfile = api.saveProfile(token, updated)
                                onProfileUpdated(nextProfile)
                                saved = true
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

        OutlinedButton(
            enabled = !busy,
            onClick = onOpenCatalog,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("浏览岗位与能力目录")
        }

        ConnectionCheck(api)

        TextButton(
            enabled = !busy,
            onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        api.logout(token)
                        onLogout()
                    } catch (failure: CareerPilotApiException) {
                        if (failure.status == 401) onLogout() else error = failure.message
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("退出登录", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun RoleCatalogScreen(
    api: CareerPilotApi,
    initialRoleId: String?,
    onBack: () -> Unit,
) {
    var roleRequest by remember { mutableIntStateOf(0) }
    var roles by remember { mutableStateOf<LoadState<List<RoleSummary>>>(LoadState.Loading) }
    var selectedId by rememberSaveable(initialRoleId) { mutableStateOf(initialRoleId) }

    if (api.isConfigured) {
        LaunchedEffect(roleRequest) {
            roles = loadSafely { api.roles() }
        }
    }

    BackHandler(onBack = onBack)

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
            onBack = onBack,
        )

        if (!api.isConfigured) {
            Text("尚未配置服务地址")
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(role.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        StatusBadge(role.id, BadgeTone.PRIMARY)
                    }
                    result.data.filter { it.id != role.id }.forEach { other ->
                        OutlinedButton(onClick = { selectedId = other.id }) {
                            Text("切换到 ${other.name}")
                        }
                    }
                    RoleSkillsSection(api, role.id)
                }
            }
        }

        ConnectionCheck(api)
    }
}

@Composable
private fun RoleSkillsSection(api: CareerPilotApi, roleId: String) {
    var request by remember(roleId) { mutableIntStateOf(0) }
    var skills by remember(roleId) { mutableStateOf<LoadState<List<SkillSummary>>>(LoadState.Loading) }
    LaunchedEffect(roleId, request) {
        skills = loadSafely { api.skills(roleId) }
    }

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
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(skill.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "目标掌握度 ${formatPercent(skill.targetMastery)} · 权重 ${skill.weight}",
                                style = MaterialTheme.typography.bodyMedium,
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
