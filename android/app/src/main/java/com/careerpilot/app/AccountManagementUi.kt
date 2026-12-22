package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun AccountManagementCard(
    account: LearnerAccount,
    busy: Boolean,
    subtitle: String? = null,
    onEditNickname: () -> Unit,
    onChangePassword: () -> Unit,
    onSwitchAccount: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val initialChar = account.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "C"

    SurfaceCard(modifier = modifier.fillMaxWidth(), cornerRadius = 20.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = cp.primaryGradientStart,
                    contentColor = scheme.background,
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            initialChar,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        account.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        account.email,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                BrandLogoMark(size = 28.dp)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
                    onClick = onEditNickname,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("编辑昵称", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                OutlinedButton(
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
                    onClick = onChangePassword,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("修改密码", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                OutlinedButton(
                    enabled = !busy,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, cp.cardBorder),
                    onClick = onSwitchAccount,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("切换账号", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }

            OutlinedButton(
                enabled = !busy,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.30f)),
                onClick = onLogout,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp),
            ) {
                Icon(
                    imageVector = CareerPilotIcons.LogOut,
                    contentDescription = null,
                    tint = scheme.error,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("退出登录", color = scheme.error, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun NicknameEditDialog(
    api: AccountGateway,
    sessions: SessionPersistence,
    token: String,
    account: LearnerAccount,
    onDismiss: () -> Unit,
    onBusyChanged: (Boolean) -> Unit = {},
    onUpdated: (LearnerAccount, String) -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    var nicknameInput by rememberSaveable(account.id) { mutableStateOf(account.displayName) }
    var touched by rememberSaveable(account.id) { mutableStateOf(false) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val validation = validateNicknameInput(nicknameInput, account.displayName)
    val visibleError = serverError ?: if (touched) validation.error else null

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("编辑昵称", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "登录邮箱：${account.email}（只读）",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = nicknameInput,
                    onValueChange = {
                        nicknameInput = it.take(60)
                        touched = true
                        serverError = null
                    },
                    label = { Text("昵称（1–$MAX_DISPLAY_NAME_LENGTH 字）") },
                    supportingText = {
                        Text(
                            "${validation.trimmed.length} / $MAX_DISPLAY_NAME_LENGTH 字",
                            color = if (validation.trimmed.length > MAX_DISPLAY_NAME_LENGTH) {
                                scheme.error
                            } else {
                                scheme.onSurfaceVariant
                            },
                        )
                    },
                    singleLine = true,
                    enabled = !saving,
                    colors = cpTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                visibleError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && validation.canSubmit,
                shape = RoundedCornerShape(10.dp),
                onClick = {
                    touched = true
                    if (!validation.canSubmit) return@Button
                    saving = true
                    onBusyChanged(true)
                    serverError = null
                    scope.launch {
                        try {
                            when (
                                val outcome = executeNicknameUpdate(
                                    gateway = api,
                                    sessions = sessions,
                                    token = token,
                                    rawNickname = nicknameInput,
                                    currentDisplayName = account.displayName,
                                )
                            ) {
                                is NicknameUpdateOutcome.Updated -> {
                                    onUpdated(outcome.account, "昵称已更新为「${outcome.account.displayName}」。")
                                }
                                is NicknameUpdateOutcome.ReconciledAlreadyUpdated -> {
                                    onUpdated(outcome.account, "经核对，昵称已更新为「${outcome.account.displayName}」。")
                                }
                                is NicknameUpdateOutcome.ReconciledUnchanged -> {
                                    serverError = outcome.message
                                }
                                is NicknameUpdateOutcome.Unauthorized -> {
                                    onDismiss()
                                    onUnauthorized(outcome.message)
                                }
                                is NicknameUpdateOutcome.Failed -> {
                                    serverError = outcome.message
                                }
                            }
                        } finally {
                            saving = false
                            onBusyChanged(false)
                        }
                    }
                },
            ) {
                Text(if (saving) "保存中…" else "保存")
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
internal fun PasswordChangeDialog(
    api: AccountGateway,
    sessions: SessionPersistence,
    token: String,
    account: LearnerAccount,
    onDismiss: () -> Unit,
    onBusyChanged: (Boolean) -> Unit = {},
    onPasswordRotated: suspend (newToken: String, message: String) -> Unit,
    onPasswordRecoveryToLogin: suspend (message: String, cleanupFailed: Boolean) -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    fun clearFields() {
        currentPassword = ""
        newPassword = ""
        confirmPassword = ""
        passwordError = null
    }

    LaunchedEffect(account.id) {
        clearFields()
    }

    AlertDialog(
        onDismissRequest = {
            if (!submitting) {
                clearFields()
                onDismiss()
            }
        },
        title = { Text("修改密码", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "修改成功后，其他设备上的登录会话将立即失效并需重新登录，本机自动保持登录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = currentPassword,
                    onValueChange = {
                        currentPassword = it.take(160)
                        passwordError = null
                    },
                    label = { Text("当前密码") },
                    singleLine = true,
                    enabled = !submitting,
                    colors = cpTextFieldColors(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = newPassword,
                    onValueChange = {
                        newPassword = it.take(160)
                        passwordError = null
                    },
                    label = { Text("新密码（12–128 位）") },
                    singleLine = true,
                    enabled = !submitting,
                    colors = cpTextFieldColors(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it.take(160)
                        passwordError = null
                    },
                    label = { Text("确认新密码") },
                    singleLine = true,
                    enabled = !submitting,
                    colors = cpTextFieldColors(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                passwordError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                shape = RoundedCornerShape(10.dp),
                onClick = {
                    val validationError = validatePasswordChangeInput(
                        currentPassword = currentPassword,
                        newPassword = newPassword,
                        confirmPassword = confirmPassword,
                    )
                    if (validationError != null) {
                        passwordError = validationError
                        return@Button
                    }
                    val submittedCurrent = currentPassword
                    val submittedNew = newPassword
                    submitting = true
                    onBusyChanged(true)
                    passwordError = null
                    scope.launch {
                        try {
                            when (
                                val outcome = executePasswordChange(
                                    gateway = api,
                                    sessions = sessions,
                                    token = token,
                                    currentPassword = submittedCurrent,
                                    newPassword = submittedNew,
                                )
                            ) {
                                is PasswordChangeOutcome.Rotated -> {
                                    clearFields()
                                    onPasswordRotated(outcome.newToken, outcome.message)
                                }
                                is PasswordChangeOutcome.InvalidCurrentPassword -> {
                                    passwordError = outcome.message
                                }
                                is PasswordChangeOutcome.Unauthorized -> {
                                    clearFields()
                                    onDismiss()
                                    onUnauthorized(outcome.message)
                                }
                                is PasswordChangeOutcome.LocalSaveFailed -> {
                                    clearFields()
                                    onDismiss()
                                    onPasswordRecoveryToLogin(outcome.message, outcome.cleanupFailed)
                                }
                                is PasswordChangeOutcome.TimeoutUnknown -> {
                                    clearFields()
                                    onDismiss()
                                    onPasswordRecoveryToLogin(outcome.message, outcome.cleanupFailed)
                                }
                                is PasswordChangeOutcome.Failed -> {
                                    passwordError = outcome.message
                                }
                            }
                        } finally {
                            submitting = false
                            onBusyChanged(false)
                        }
                    }
                },
            ) {
                Text(if (submitting) "提交中…" else "确认修改")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !submitting,
                onClick = {
                    clearFields()
                    onDismiss()
                },
            ) {
                Text("取消")
            }
        },
    )
}

@Composable
internal fun LogoutConfirmDialog(
    account: LearnerAccount,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("退出当前账号？", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "当前登录：${account.displayName}（${account.email}）。\n\n" +
                    "退出后仅结束本机当前会话，下次进入需重新输入邮箱和密码登录。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                shape = RoundedCornerShape(10.dp),
                onClick = onConfirm,
            ) {
                Text(if (busy) "正在退出…" else "确认退出", color = scheme.onPrimary)
            }
        },
    )
}

@Composable
internal fun UnsavedProfileConfirmDialog(
    actionLabel: String,
    onContinueEditing: () -> Unit,
    onDiscardAndProceed: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onContinueEditing,
        title = { Text("存在未保存的编辑内容", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "你修改了学习画像但尚未保存。如果继续$actionLabel，未保存的输入将被放弃。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        dismissButton = {
            TextButton(onClick = onContinueEditing) { Text("继续编辑") }
        },
        confirmButton = {
            Button(
                shape = RoundedCornerShape(10.dp),
                onClick = onDiscardAndProceed,
            ) {
                Text("放弃修改并$actionLabel")
            }
        },
    )
}

@Composable
internal fun RemoveRecentAccountDialog(
    entry: RecentAccountEntry,
    onDismiss: () -> Unit,
    onConfirmRemove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从本机移除快捷记录？", fontWeight = FontWeight.Bold) },
        text = {
            Text(
                "将从本机最近账号列表中移除「${entry.displayName}」（${maskEmailAddress(entry.email)}）。\n\n" +
                    "此操作仅删除快捷入口，不会注销账号，也不会删除任何学习数据。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            TextButton(onClick = onConfirmRemove) {
                Text("从本机移除", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SwitchAccountScreen(
    api: AccountGateway,
    sessions: SessionPersistence,
    currentToken: String,
    currentAccount: LearnerAccount,
    recentAccounts: List<RecentAccountEntry>,
    onRemoveRecentAccount: (RecentAccountEntry) -> Unit,
    onSwitched: (newToken: String, newAccount: LearnerAccount) -> Unit,
    onHandoffLogoutPaused: (AccountSwitchOutcome.OldLogoutNetworkPaused) -> Unit,
    onCancel: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme

    var emailInput by rememberSaveable(currentAccount.id) { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var verifying by remember { mutableStateOf(false) }
    var attemptId by remember { mutableLongStateOf(0L) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var pendingRemove by remember { mutableStateOf<RecentAccountEntry?>(null) }

    fun cancelAndBack() {
        attemptId += 1L
        activeJob?.cancel()
        activeJob = null
        verifying = false
        passwordInput = ""
        onCancel()
    }

    BackHandler(enabled = true) { cancelAndBack() }

    val otherRecentAccounts = recentAccounts.filterNot {
        it.email.equals(currentAccount.email, ignoreCase = true)
    }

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
                title = "切换账号",
                subtitle = "先验证目标账号密码，成功后再结束当前会话",
                onBack = ::cancelAndBack,
                backEnabled = true,
            )

            SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "当前账号",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    Surface(
                        onClick = {
                            if (!verifying) {
                                errorMessage = null
                                infoMessage = "正在使用此账号"
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = cp.subtleSurface,
                        border = BorderStroke(1.dp, cp.cardBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    currentAccount.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    maskEmailAddress(currentAccount.email),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            StatusBadge("使用中", BadgeTone.PRIMARY, showDot = true)
                        }
                    }

                    if (otherRecentAccounts.isNotEmpty()) {
                        Text(
                            "本机最近账号",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            otherRecentAccounts.forEach { entry ->
                                val selected = emailInput.trim().equals(entry.email, ignoreCase = true)
                                Surface(
                                    onClick = {
                                        if (!verifying) {
                                            emailInput = entry.email
                                            passwordInput = ""
                                            errorMessage = null
                                            infoMessage = null
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (selected) {
                                        scheme.primaryContainer.copy(alpha = 0.55f)
                                    } else {
                                        scheme.surface
                                    },
                                    border = BorderStroke(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) scheme.primary else cp.cardBorder,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                entry.displayName,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                maskEmailAddress(entry.email),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = scheme.onSurfaceVariant,
                                            )
                                        }
                                        TextButton(
                                            enabled = !verifying,
                                            onClick = { pendingRemove = entry },
                                        ) {
                                            Text("移除", color = scheme.error, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "使用其他账号登录",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "验证失败或取消前，当前账号仍保持登录。如目标账号已存在，切换成功后将直接进入该账号空间。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = {
                            emailInput = it.take(254)
                            errorMessage = null
                            infoMessage = null
                        },
                        label = { Text("目标账号邮箱") },
                        placeholder = { Text("name@example.com") },
                        singleLine = true,
                        enabled = !verifying,
                        shape = RoundedCornerShape(14.dp),
                        colors = cpTextFieldColors(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = {
                            passwordInput = it.take(128)
                            errorMessage = null
                            infoMessage = null
                        },
                        label = { Text("目标账号密码") },
                        singleLine = true,
                        enabled = !verifying,
                        shape = RoundedCornerShape(14.dp),
                        colors = cpTextFieldColors(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    infoMessage?.let { msg ->
                        SurfaceCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = cp.subtleSurface,
                            borderColor = cp.cardBorder,
                            cornerRadius = 12.dp,
                        ) {
                            Text(
                                msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                    errorMessage?.let { ErrorBanner(it, onDismiss = { errorMessage = null }) }

                    val cleanEmail = emailInput.trim()
                    val validTarget = android.util.Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches() &&
                        passwordInput.length >= 12
                    PrimaryGradientButton(
                        text = if (verifying) "正在验证目标账号…" else "验证并切换",
                        enabled = !verifying && validTarget,
                        onClick = {
                            val myAttempt = attemptId + 1L
                            attemptId = myAttempt
                            errorMessage = null
                            infoMessage = null
                            verifying = true
                            val submittedEmail = cleanEmail
                            val submittedPassword = passwordInput
                            activeJob = scope.launch {
                                try {
                                    when (
                                        val outcome = executeAccountSwitch(
                                            gateway = api,
                                            sessions = sessions,
                                            currentToken = currentToken,
                                            currentAccount = currentAccount,
                                            targetEmail = submittedEmail,
                                            targetPassword = submittedPassword,
                                            isStillActive = { attemptId == myAttempt },
                                        )
                                    ) {
                                        is AccountSwitchOutcome.Switched -> {
                                            if (attemptId == myAttempt) {
                                                passwordInput = ""
                                                onSwitched(outcome.newToken, outcome.newAccount)
                                            }
                                        }
                                        is AccountSwitchOutcome.SameAccount -> {
                                            if (attemptId == myAttempt) {
                                                passwordInput = ""
                                                infoMessage = outcome.message
                                            }
                                        }
                                        is AccountSwitchOutcome.VerifyFailed -> {
                                            if (attemptId == myAttempt) {
                                                errorMessage = outcome.message
                                            }
                                        }
                                        is AccountSwitchOutcome.SaveTargetFailed -> {
                                            if (attemptId == myAttempt) {
                                                errorMessage = outcome.message
                                            }
                                        }
                                        is AccountSwitchOutcome.OldLogoutNetworkPaused -> {
                                            if (attemptId == myAttempt) {
                                                passwordInput = ""
                                                onHandoffLogoutPaused(outcome)
                                            }
                                        }
                                        AccountSwitchOutcome.Cancelled -> Unit
                                    }
                                } finally {
                                    if (attemptId == myAttempt) {
                                        verifying = false
                                        activeJob = null
                                    }
                                }
                            }
                        },
                        minHeight = 48.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (verifying) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    OutlinedButton(
                        onClick = ::cancelAndBack,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, cp.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp),
                    ) {
                        Text(if (verifying) "取消验证并返回原账号" else "返回原账号")
                    }
                }
            }
        }
    }

    pendingRemove?.let { target ->
        RemoveRecentAccountDialog(
            entry = target,
            onDismiss = { pendingRemove = null },
            onConfirmRemove = {
                pendingRemove = null
                onRemoveRecentAccount(target)
                if (emailInput.trim().equals(target.email, ignoreCase = true)) {
                    emailInput = ""
                    passwordInput = ""
                }
            },
        )
    }
}

@Composable
internal fun LogoutRecoveryScreen(
    title: String,
    description: String,
    errorMessage: String,
    warningText: String,
    retryButtonLabel: String,
    secondaryButtonLabel: String,
    busy: Boolean,
    onRetryLogout: () -> Unit,
    onSecondaryAction: () -> Unit,
    tertiaryButtonLabel: String? = null,
    onTertiaryAction: (() -> Unit)? = null,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    BackHandler(enabled = true) {}

    AppScreenBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(description, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    ErrorBanner(errorMessage)
                    Text(
                        warningText,
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.warning,
                    )
                    Button(
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        onClick = onRetryLogout,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(if (busy) "正在重试…" else retryButtonLabel)
                    }
                    OutlinedButton(
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, cp.cardBorder),
                        onClick = onSecondaryAction,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(secondaryButtonLabel)
                    }
                    if (!tertiaryButtonLabel.isNullOrBlank() && onTertiaryAction != null) {
                        TextButton(
                            enabled = !busy,
                            onClick = onTertiaryAction,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tertiaryButtonLabel, color = scheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RestartedRecoveryGateScreen(
    marker: PendingRecoveryMarker,
    busy: Boolean,
    onClearAndRelogin: () -> Unit,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    BackHandler(enabled = true) {}

    val (title, description, warning) = when (marker) {
        is PendingRecoveryMarker.ActiveLogout -> Triple(
            "上次退出尚未完成确认",
            "应用重启前，账号「${marker.accountName}」${marker.accountMaskedEmail.ifBlank { "" }.let { if (it.isNotEmpty()) "（$it）" else "" }}的服务端退出结果尚未确认。",
            "为避免误用旧会话，当前不会直接进入业务页面。请清理本机登录状态后重新登录；服务端旧会话可能仍保持有效。",
        )
        is PendingRecoveryMarker.SwitchHandoff -> Triple(
            "上次账号切换尚未完成确认",
            "应用重启前，从「${marker.oldAccountName}」${marker.oldAccountMaskedEmail.ifBlank { "" }.let { if (it.isNotEmpty()) "（$it）" else "" }}切换到「${marker.targetAccountName}」${marker.targetAccountMaskedEmail.ifBlank { "" }.let { if (it.isNotEmpty()) "（$it）" else "" }}时，原账号的服务端退出结果尚未确认。",
            "重启后无法自动重试退出原账号，也不能在未确认前直接进入任一账号。请清理本机登录状态后重新登录；原账号在服务端的会话可能仍有效。",
        )
        is PendingRecoveryMarker.Corrupted -> Triple(
            "无法确认上次账号操作结果",
            marker.errorMessage,
            "为避免误用旧会话或串号，当前不会直接进入业务页面。请清理本机登录状态后重新登录；原账号在服务端的会话可能仍有效。",
        )
    }

    AppScreenBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(description, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    if (marker is PendingRecoveryMarker.ActiveLogout && marker.errorMessage.isNotBlank()) {
                        ErrorBanner(marker.errorMessage)
                    } else if (marker is PendingRecoveryMarker.SwitchHandoff && marker.errorMessage.isNotBlank()) {
                        ErrorBanner(marker.errorMessage)
                    }
                    Text(
                        warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.warning,
                    )
                    Button(
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        onClick = onClearAndRelogin,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(if (busy) "正在清理…" else "清理本机状态并重新登录")
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalCleanupLockScreen(
    message: String,
    busy: Boolean,
    onRetryCleanup: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    BackHandler(enabled = true) {}

    AppScreenBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("需要完成本机清理", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.error,
                    )
                    Text(
                        "为避免误显示旧账号内容，当前已暂停进入业务页面，请重试清理本机登录状态。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Button(
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        onClick = onRetryCleanup,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(if (busy) "正在清理…" else "重试清理本机状态")
                    }
                }
            }
        }
    }
}
