package com.careerpilot.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.NumberFormat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AccountScreen()
                }
            }
        }
    }
}

internal const val PRIMARY_ROLE_ID = "ai-product-manager"

private sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Loaded<T>(val data: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

@Composable
internal fun RoleCatalogScreen(api: CareerPilotApi, initialRoleId: String?, onBack: () -> Unit) {
    var roleRequest by remember { mutableIntStateOf(0) }
    var roles by remember { mutableStateOf<LoadState<List<RoleSummary>>>(LoadState.Loading) }
    var selectedId by rememberSaveable { mutableStateOf(initialRoleId) }

    if (api.isConfigured) {
        LaunchedEffect(roleRequest) {
            roles = load { api.roles() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text("返回学习画像") }
        Text("岗位能力", style = MaterialTheme.typography.headlineLarge)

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
            LoadState.Loading -> Loading("正在加载岗位…")
            is LoadState.Failed -> LoadError("岗位加载失败", result.message, refreshRoles)
            is LoadState.Loaded -> {
                val role = result.data.firstOrNull { it.id == selectedId }
                    ?: result.data.firstOrNull { it.id == PRIMARY_ROLE_ID }
                    ?: result.data.firstOrNull()
                if (role == null) {
                    Text("暂无可用岗位")
                    Button(onClick = refreshRoles) { Text("重新加载") }
                } else {
                    Text(role.name, style = MaterialTheme.typography.titleLarge)
                    result.data.filter { it.id != role.id }.forEach { other ->
                        TextButton(onClick = { selectedId = other.id }) { Text("查看${other.name}") }
                    }
                    RoleSkills(api, role.id)
                }
            }
        }

        ConnectionCheck(api)
    }
}

@Composable
private fun RoleSkills(api: CareerPilotApi, roleId: String) {
    var request by remember(roleId) { mutableIntStateOf(0) }
    var skills by remember(roleId) { mutableStateOf<LoadState<List<SkillSummary>>>(LoadState.Loading) }
    LaunchedEffect(roleId, request) {
        skills = load { api.skills(roleId) }
    }

    when (val result = skills) {
        LoadState.Loading -> Loading("正在加载能力项…")
        is LoadState.Failed -> LoadError("能力项加载失败", result.message) {
            skills = LoadState.Loading
            request++
        }
        is LoadState.Loaded -> {
            if (result.data.isEmpty()) {
                Text("该岗位暂无能力项")
            } else {
                val percentFormat = remember { NumberFormat.getPercentInstance() }
                result.data.forEach { skill ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(skill.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "掌握目标 ${percentFormat.format(skill.targetMastery)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Loading(message: String) {
    Text(message, style = MaterialTheme.typography.bodyLarge)
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}

@Composable
private fun LoadError(title: String, message: String, retry: () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(message, style = MaterialTheme.typography.bodyMedium)
    Button(onClick = retry) { Text("重试") }
}

@Composable
internal fun ConnectionCheck(api: CareerPilotApi) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    OutlinedButton(
        enabled = !checking,
        onClick = {
            checking = true
            status = null
            scope.launch {
                status = when (val result = load { api.isLive() }) {
                    is LoadState.Loaded -> if (result.data) "已连接服务" else "服务返回异常"
                    is LoadState.Failed -> result.message
                    LoadState.Loading -> null
                }
                checking = false
            }
        },
    ) {
        Text(if (checking) "正在检查服务…" else "检查服务连接")
    }
    status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

private suspend fun <T> load(block: suspend () -> T): LoadState<T> = try {
    LoadState.Loaded(block())
} catch (error: CareerPilotApiException) {
    LoadState.Failed(error.message)
}
