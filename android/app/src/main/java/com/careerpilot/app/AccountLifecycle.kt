package com.careerpilot.app

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

internal interface AccountGateway {
    suspend fun authenticate(
        email: String,
        password: String,
        register: Boolean,
        displayName: String? = null,
    ): String

    suspend fun account(token: String): LearnerAccount

    suspend fun updateDisplayName(token: String, displayName: String): LearnerAccount

    suspend fun changePassword(
        token: String,
        currentPassword: String,
        newPassword: String,
    ): ChangePasswordResult

    suspend fun logout(token: String)
}

internal sealed interface PendingRecoveryMarker {
    data class ActiveLogout(
        val accountName: String,
        val accountMaskedEmail: String,
        val errorMessage: String,
    ) : PendingRecoveryMarker

    data class SwitchHandoff(
        val oldAccountName: String,
        val oldAccountMaskedEmail: String,
        val targetAccountId: String,
        val targetAccountName: String,
        val targetAccountMaskedEmail: String,
        val errorMessage: String,
    ) : PendingRecoveryMarker

    data class Corrupted(
        val errorMessage: String = "本机恢复记录已损坏，无法确认上次退出或切换结果。",
    ) : PendingRecoveryMarker
}

internal class PendingRecoveryStore(
    private val storage: PendingKeyValueStore,
    private val server: String,
) {
    private val storageKey = "pending_recovery_${normalizeServerScope(server)}"

    fun read(): PendingRecoveryMarker? {
        return try {
            if (!storage.contains(storageKey)) return null
            val raw = storage.getString(storageKey)
            if (raw.isNullOrBlank()) return PendingRecoveryMarker.Corrupted()
            val obj = JSONObject(raw)
            when (obj.optString("kind")) {
                "active_logout" -> PendingRecoveryMarker.ActiveLogout(
                    accountName = obj.optString("account_name", "当前账号"),
                    accountMaskedEmail = obj.optString("account_masked_email", ""),
                    errorMessage = obj.optString("error_message", "网络异常，暂未确认退出"),
                )
                "switch_handoff" -> PendingRecoveryMarker.SwitchHandoff(
                    oldAccountName = obj.optString("old_account_name", "原账号"),
                    oldAccountMaskedEmail = obj.optString("old_account_masked_email", ""),
                    targetAccountId = obj.optString("target_account_id", ""),
                    targetAccountName = obj.optString("target_account_name", "目标账号"),
                    targetAccountMaskedEmail = obj.optString("target_account_masked_email", ""),
                    errorMessage = obj.optString("error_message", "网络异常，暂未确认原账号退出"),
                )
                else -> PendingRecoveryMarker.Corrupted()
            }
        } catch (_: Exception) {
            PendingRecoveryMarker.Corrupted()
        }
    }

    fun save(marker: PendingRecoveryMarker) {
        val obj = when (marker) {
            is PendingRecoveryMarker.ActiveLogout -> JSONObject()
                .put("kind", "active_logout")
                .put("account_name", marker.accountName)
                .put("account_masked_email", marker.accountMaskedEmail)
                .put("error_message", marker.errorMessage)
            is PendingRecoveryMarker.SwitchHandoff -> JSONObject()
                .put("kind", "switch_handoff")
                .put("old_account_name", marker.oldAccountName)
                .put("old_account_masked_email", marker.oldAccountMaskedEmail)
                .put("target_account_id", marker.targetAccountId)
                .put("target_account_name", marker.targetAccountName)
                .put("target_account_masked_email", marker.targetAccountMaskedEmail)
                .put("error_message", marker.errorMessage)
            is PendingRecoveryMarker.Corrupted ->
                throw IllegalArgumentException("Cannot persist Corrupted recovery marker")
        }
        storage.putString(storageKey, obj.toString())
    }

    fun clear() {
        if (storage.contains(storageKey)) {
            storage.remove(storageKey)
        }
    }
}

internal sealed interface LogoutRecoveryState {
    data class ActiveLogout(
        val token: String,
        val account: LearnerAccount?,
        val errorMessage: String,
    ) : LogoutRecoveryState

    data class HandoffOldLogout(
        val oldToken: String,
        val oldAccount: LearnerAccount,
        val targetToken: String,
        val targetAccount: LearnerAccount,
        val errorMessage: String,
    ) : LogoutRecoveryState
}

internal object AccountRecoveryMemoryCache {
    private val byServer = mutableMapOf<String, LogoutRecoveryState>()

    fun put(serverUrl: String, state: LogoutRecoveryState) {
        synchronized(byServer) {
            byServer[normalizeServerScope(serverUrl)] = state
        }
    }

    fun get(serverUrl: String): LogoutRecoveryState? = synchronized(byServer) {
        byServer[normalizeServerScope(serverUrl)]
    }

    fun clear(serverUrl: String) {
        synchronized(byServer) {
            byServer.remove(normalizeServerScope(serverUrl))
        }
    }
}

internal sealed interface StartupRecoveryDecision {
    data object Normal : StartupRecoveryDecision
    data object RestoreInMemoryRecovery : StartupRecoveryDecision
    data class RequireReloginAfterRestart(val marker: PendingRecoveryMarker) : StartupRecoveryDecision
}

internal fun resolveStartupRecovery(
    sessions: SessionPersistence,
    hasLiveRecoveryInMemory: Boolean,
): StartupRecoveryDecision {
    if (hasLiveRecoveryInMemory) {
        return StartupRecoveryDecision.RestoreInMemoryRecovery
    }
    val marker = try {
        sessions.readPendingRecovery()
    } catch (_: Exception) {
        PendingRecoveryMarker.Corrupted()
    }
    return if (marker != null) {
        StartupRecoveryDecision.RequireReloginAfterRestart(marker)
    } else {
        StartupRecoveryDecision.Normal
    }
}

internal interface SessionPersistence {
    suspend fun read(): String?
    suspend fun save(token: String)
    suspend fun clear()
    fun readRecentAccounts(): List<RecentAccountEntry>
    fun recordRecentAccount(email: String, displayName: String)
    fun removeRecentAccount(email: String)
    fun readPendingRecovery(): PendingRecoveryMarker? = null
    fun savePendingRecovery(marker: PendingRecoveryMarker) {}
    fun clearPendingRecovery() {}
}

internal fun normalizeServerScope(serverUrl: String): String =
    serverUrl.trim().trimEnd('/').lowercase(Locale.US)

internal class RecentAccountStore(
    private val storage: PendingKeyValueStore,
    private val server: String,
) {
    private val normalizedKey = "recent_${normalizeServerScope(server)}"
    private val legacyKey = "recent_$server"

    fun read(): List<RecentAccountEntry> {
        val raw = storage.getString(normalizedKey)
            ?: (if (legacyKey != normalizedKey) storage.getString(legacyKey) else null)
            ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val email = obj.optString("email").trim()
                if (email.isBlank()) return@mapNotNull null
                val name = obj.optString("display_name").trim().ifBlank { email.substringBefore("@") }
                RecentAccountEntry(email = email, displayName = name)
            }.take(MAX_RECENT_ACCOUNTS)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun record(email: String, displayName: String) {
        val normalizedEmail = email.trim().lowercase(Locale.US)
        if (normalizedEmail.isBlank()) return
        val normalizedName = displayName.trim().ifBlank { normalizedEmail.substringBefore("@") }
        val updated = buildList {
            add(RecentAccountEntry(email = normalizedEmail, displayName = normalizedName))
            read()
                .filterNot { it.email.equals(normalizedEmail, ignoreCase = true) }
                .forEach { add(it) }
        }.take(MAX_RECENT_ACCOUNTS)
        persist(updated)
    }

    fun remove(email: String) {
        val target = email.trim()
        if (target.isBlank()) return
        val remaining = read().filterNot { it.email.equals(target, ignoreCase = true) }
        try {
            if (remaining.isEmpty()) {
                if (storage.contains(normalizedKey)) storage.remove(normalizedKey)
            } else {
                persist(remaining)
            }
            if (legacyKey != normalizedKey && storage.contains(legacyKey)) {
                storage.remove(legacyKey)
            }
        } catch (_: IOException) {
        }
    }

    private fun persist(entries: List<RecentAccountEntry>) {
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(JSONObject().put("email", entry.email).put("display_name", entry.displayName))
        }
        try {
            storage.putString(normalizedKey, arr.toString())
            if (legacyKey != normalizedKey && storage.contains(legacyKey)) {
                storage.remove(legacyKey)
            }
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val MAX_RECENT_ACCOUNTS = 4
    }
}

internal fun maskEmailAddress(email: String): String {
    val clean = email.trim()
    val at = clean.indexOf('@')
    if (at <= 0 || at == clean.lastIndex) return clean
    val local = clean.substring(0, at)
    val domain = clean.substring(at + 1)
    val maskedLocal = when (local.length) {
        1 -> "*"
        2 -> "${local[0]}*"
        in 3..4 -> "${local.first()}**${local.last()}"
        else -> "${local.take(2)}***${local.takeLast(2)}"
    }
    return "$maskedLocal@$domain"
}

internal data class NicknameValidation(
    val trimmed: String,
    val error: String?,
    val canSubmit: Boolean,
)

internal fun validateNicknameInput(
    rawInput: String,
    currentDisplayName: String,
): NicknameValidation {
    val trimmed = rawInput.trim()
    return when {
        trimmed.isEmpty() -> NicknameValidation(
            trimmed = trimmed,
            error = "昵称不能为空",
            canSubmit = false,
        )
        trimmed.length > MAX_DISPLAY_NAME_LENGTH -> NicknameValidation(
            trimmed = trimmed,
            error = "昵称不能超过 $MAX_DISPLAY_NAME_LENGTH 个字符",
            canSubmit = false,
        )
        trimmed == currentDisplayName.trim() -> NicknameValidation(
            trimmed = trimmed,
            error = null,
            canSubmit = false,
        )
        else -> NicknameValidation(
            trimmed = trimmed,
            error = null,
            canSubmit = true,
        )
    }
}

internal const val MAX_DISPLAY_NAME_LENGTH = 40

internal fun validatePasswordChangeInput(
    currentPassword: String,
    newPassword: String,
    confirmPassword: String,
): String? = when {
    currentPassword.isEmpty() -> "请输入当前密码"
    newPassword.length < 12 -> "新密码长度至少为 12 个字符"
    newPassword.length > 128 -> "新密码长度不能超过 128 个字符"
    newPassword != confirmPassword -> "两次输入的新密码不一致"
    newPassword == currentPassword -> "新密码不能与当前密码相同"
    else -> null
}

internal sealed interface NicknameUpdateOutcome {
    data class Updated(val account: LearnerAccount) : NicknameUpdateOutcome
    data class ReconciledAlreadyUpdated(val account: LearnerAccount) : NicknameUpdateOutcome
    data class ReconciledUnchanged(val message: String) : NicknameUpdateOutcome
    data class Unauthorized(val message: String) : NicknameUpdateOutcome
    data class Failed(val message: String) : NicknameUpdateOutcome
}

internal suspend fun executeNicknameUpdate(
    gateway: AccountGateway,
    sessions: SessionPersistence,
    token: String,
    rawNickname: String,
    currentDisplayName: String,
): NicknameUpdateOutcome {
    val validation = validateNicknameInput(rawNickname, currentDisplayName)
    if (!validation.canSubmit) {
        return NicknameUpdateOutcome.Failed(validation.error ?: "昵称未发生变化")
    }
    val trimmed = validation.trimmed
    return try {
        val updated = gateway.updateDisplayName(token, trimmed)
        safeRecordRecentAccount(sessions, updated.email, updated.displayName)
        NicknameUpdateOutcome.Updated(updated)
    } catch (failure: CareerPilotApiException) {
        when {
            failure.status == 401 -> NicknameUpdateOutcome.Unauthorized(failure.message)
            failure.status == null && failure.errorCode == API_ERROR_NETWORK_TIMEOUT ->
                reconcileNicknameAfterTimeout(gateway, sessions, token, trimmed)
            else -> NicknameUpdateOutcome.Failed(failure.message)
        }
    }
}

private suspend fun reconcileNicknameAfterTimeout(
    gateway: AccountGateway,
    sessions: SessionPersistence,
    token: String,
    expectedDisplayName: String,
): NicknameUpdateOutcome = try {
    val refreshed = gateway.account(token)
    if (refreshed.displayName.trim() == expectedDisplayName) {
        safeRecordRecentAccount(sessions, refreshed.email, refreshed.displayName)
        NicknameUpdateOutcome.ReconciledAlreadyUpdated(refreshed)
    } else {
        NicknameUpdateOutcome.ReconciledUnchanged("请求超时，经核对昵称尚未修改，可重试保存。")
    }
} catch (failure: CareerPilotApiException) {
    if (failure.status == 401) {
        NicknameUpdateOutcome.Unauthorized(failure.message)
    } else {
        NicknameUpdateOutcome.Failed("提交超时，暂无法确认昵称是否保存成功，请稍后重试。")
    }
}

internal sealed interface PasswordChangeOutcome {
    data class Rotated(val newToken: String, val message: String) : PasswordChangeOutcome
    data class InvalidCurrentPassword(val message: String) : PasswordChangeOutcome
    data class Unauthorized(val message: String) : PasswordChangeOutcome
    data class LocalSaveFailed(val message: String, val cleanupFailed: Boolean) : PasswordChangeOutcome
    data class TimeoutUnknown(val message: String, val cleanupFailed: Boolean) : PasswordChangeOutcome
    data class Failed(val message: String) : PasswordChangeOutcome
}

internal suspend fun executePasswordChange(
    gateway: AccountGateway,
    sessions: SessionPersistence,
    token: String,
    currentPassword: String,
    newPassword: String,
): PasswordChangeOutcome {
    val result = try {
        gateway.changePassword(token, currentPassword, newPassword)
    } catch (failure: CareerPilotApiException) {
        return when {
            failure.status == 401 && failure.message.contains("当前密码") ->
                PasswordChangeOutcome.InvalidCurrentPassword(failure.message)
            failure.status == 401 ->
                PasswordChangeOutcome.Unauthorized("登录已过期，请重新登录")
            failure.status == null && failure.errorCode == API_ERROR_NETWORK_TIMEOUT -> {
                val cleared = clearLocalTokenSafely(sessions)
                PasswordChangeOutcome.TimeoutUnknown(
                    message = "未能确认密码是否修改，请重新登录核对",
                    cleanupFailed = !cleared,
                )
            }
            else -> PasswordChangeOutcome.Failed(failure.message)
        }
    }

    return try {
        sessions.save(result.accessToken)
        PasswordChangeOutcome.Rotated(
            newToken = result.accessToken,
            message = "密码已修改，其他设备需重新登录",
        )
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        val cleared = clearLocalTokenSafely(sessions)
        PasswordChangeOutcome.LocalSaveFailed(
            message = "密码已修改，请使用新密码重新登录",
            cleanupFailed = !cleared,
        )
    }
}

internal sealed interface AccountSwitchOutcome {
    data class Switched(val newToken: String, val newAccount: LearnerAccount) : AccountSwitchOutcome
    data class SameAccount(val message: String) : AccountSwitchOutcome
    data class VerifyFailed(val message: String) : AccountSwitchOutcome
    data class SaveTargetFailed(val message: String) : AccountSwitchOutcome
    data object Cancelled : AccountSwitchOutcome
    data class OldLogoutNetworkPaused(
        val oldToken: String,
        val oldAccount: LearnerAccount,
        val targetToken: String,
        val targetAccount: LearnerAccount,
        val message: String,
    ) : AccountSwitchOutcome
}

internal suspend fun executeAccountSwitch(
    gateway: AccountGateway,
    sessions: SessionPersistence,
    currentToken: String,
    currentAccount: LearnerAccount,
    targetEmail: String,
    targetPassword: String,
    isStillActive: () -> Boolean,
): AccountSwitchOutcome {
    val cleanEmail = targetEmail.trim()
    if (cleanEmail.equals(currentAccount.email, ignoreCase = true)) {
        return AccountSwitchOutcome.SameAccount("正在使用此账号")
    }

    val tokenB = try {
        gateway.authenticate(cleanEmail, targetPassword, register = false)
    } catch (failure: CareerPilotApiException) {
        return AccountSwitchOutcome.VerifyFailed(failure.message)
    }

    if (!isStillActive()) {
        bestEffortLogout(gateway, tokenB)
        return AccountSwitchOutcome.Cancelled
    }

    val accountB = try {
        gateway.account(tokenB)
    } catch (failure: CareerPilotApiException) {
        bestEffortLogout(gateway, tokenB)
        return AccountSwitchOutcome.VerifyFailed(failure.message)
    }

    if (!isStillActive()) {
        bestEffortLogout(gateway, tokenB)
        return AccountSwitchOutcome.Cancelled
    }

    if (accountB.id == currentAccount.id) {
        bestEffortLogout(gateway, tokenB)
        return AccountSwitchOutcome.SameAccount("正在使用此账号")
    }

    val handoffMarker = PendingRecoveryMarker.SwitchHandoff(
        oldAccountName = currentAccount.displayName,
        oldAccountMaskedEmail = maskEmailAddress(currentAccount.email),
        targetAccountId = accountB.id,
        targetAccountName = accountB.displayName,
        targetAccountMaskedEmail = maskEmailAddress(accountB.email),
        errorMessage = "",
    )
    try {
        sessions.savePendingRecovery(handoffMarker)
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        bestEffortLogout(gateway, tokenB)
        return AccountSwitchOutcome.SaveTargetFailed("无法在本机记录账号切换状态，已保留当前账号。")
    }

    try {
        sessions.save(tokenB)
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        safeClearPendingRecovery(sessions)
        bestEffortLogout(gateway, tokenB)
        return AccountSwitchOutcome.SaveTargetFailed("无法在本机保存目标账号登录状态，已保留当前账号。")
    }

    try {
        gateway.logout(currentToken)
    } catch (failure: CareerPilotApiException) {
        if (failure.status != 401) {
            safeSavePendingRecovery(sessions, handoffMarker.copy(errorMessage = failure.message))
            return AccountSwitchOutcome.OldLogoutNetworkPaused(
                oldToken = currentToken,
                oldAccount = currentAccount,
                targetToken = tokenB,
                targetAccount = accountB,
                message = failure.message,
            )
        }
    }

    try {
        sessions.clearPendingRecovery()
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        return AccountSwitchOutcome.OldLogoutNetworkPaused(
            oldToken = currentToken,
            oldAccount = currentAccount,
            targetToken = tokenB,
            targetAccount = accountB,
            message = "原账号已退出，但无法清理本机交接记录，请重试确认。",
        )
    }
    safeRecordRecentAccount(sessions, accountB.email, accountB.displayName)
    return AccountSwitchOutcome.Switched(tokenB, accountB)
}

internal sealed interface LogoutOutcome {
    data object LoggedOut : LogoutOutcome
    data class NetworkPaused(val message: String) : LogoutOutcome
    data class LocalCleanupFailed(val message: String) : LogoutOutcome
}

internal suspend fun executeLogout(
    gateway: AccountGateway,
    sessions: SessionPersistence,
    token: String,
    account: LearnerAccount? = null,
): LogoutOutcome {
    val accountName = account?.displayName ?: "当前账号"
    val maskedEmail = account?.email?.let(::maskEmailAddress).orEmpty()
    val preMarker = PendingRecoveryMarker.ActiveLogout(
        accountName = accountName,
        accountMaskedEmail = maskedEmail,
        errorMessage = "正在确认服务端退出…",
    )
    val preMarkerPersisted = try {
        sessions.savePendingRecovery(preMarker)
        true
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        false
    }
    val localClearedBeforeNetwork = if (!preMarkerPersisted) {
        try {
            sessions.clear()
            true
        } catch (clearFailure: Exception) {
            if (clearFailure is CancellationException) throw clearFailure
            false
        }
    } else {
        false
    }
    try {
        gateway.logout(token)
    } catch (failure: CareerPilotApiException) {
        if (failure.status != 401) {
            if (preMarkerPersisted) {
                val pausedMarker = PendingRecoveryMarker.ActiveLogout(
                    accountName = accountName,
                    accountMaskedEmail = maskedEmail,
                    errorMessage = failure.message,
                )
                try {
                    sessions.savePendingRecovery(pausedMarker)
                } catch (saveFailure: Exception) {
                    if (saveFailure is CancellationException) throw saveFailure
                }
                return LogoutOutcome.NetworkPaused(failure.message)
            }
            if (!localClearedBeforeNetwork) {
                return LogoutOutcome.LocalCleanupFailed(
                    "网络异常且无法保存退出恢复记录或清理本机登录状态，请重试清理。",
                )
            }
            return LogoutOutcome.NetworkPaused(
                "${failure.message}（本机无法写入退出恢复标记，已提前清除本机登录凭证；可立即重试服务端退出，重启后需重新登录。）",
            )
        }
    }
    return when (executeLocalOnlyLogout(sessions)) {
        LocalOnlyLogoutOutcome.Cleared -> LogoutOutcome.LoggedOut
        is LocalOnlyLogoutOutcome.LocalCleanupFailed ->
            LogoutOutcome.LocalCleanupFailed("服务端会话已结束，但无法清理本机登录状态，请重试清理。")
    }
}

internal sealed interface LocalOnlyLogoutOutcome {
    data object Cleared : LocalOnlyLogoutOutcome
    data class LocalCleanupFailed(val message: String) : LocalOnlyLogoutOutcome
}

internal suspend fun executeLocalOnlyLogout(
    sessions: SessionPersistence,
): LocalOnlyLogoutOutcome = try {
    sessions.clear()
    sessions.clearPendingRecovery()
    LocalOnlyLogoutOutcome.Cleared
} catch (failure: Exception) {
    if (failure is CancellationException) throw failure
    LocalOnlyLogoutOutcome.LocalCleanupFailed("无法清理本机登录状态，请重试清理。")
}

private suspend fun clearLocalTokenSafely(sessions: SessionPersistence): Boolean = try {
    sessions.clear()
    sessions.clearPendingRecovery()
    true
} catch (failure: Exception) {
    if (failure is CancellationException) throw failure
    false
}

private suspend fun bestEffortLogout(gateway: AccountGateway, token: String) {
    try {
        gateway.logout(token)
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
    }
}

private fun safeRecordRecentAccount(
    sessions: SessionPersistence,
    email: String,
    displayName: String,
) {
    try {
        sessions.recordRecentAccount(email, displayName)
    } catch (_: Exception) {
    }
}

private fun safeSavePendingRecovery(
    sessions: SessionPersistence,
    marker: PendingRecoveryMarker,
) {
    try {
        sessions.savePendingRecovery(marker)
    } catch (_: Exception) {
    }
}

private fun safeClearPendingRecovery(sessions: SessionPersistence) {
    try {
        sessions.clearPendingRecovery()
    } catch (_: Exception) {
    }
}

internal const val API_ERROR_NETWORK_TIMEOUT = "network_timeout"
internal const val API_ERROR_NETWORK = "network_error"
