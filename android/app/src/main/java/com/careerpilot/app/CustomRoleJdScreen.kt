package com.careerpilot.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal fun customRoleAccountScope(serverUrl: String, accountId: String): String =
    sha256Hex("custom_role|${normalizeServerScope(serverUrl)}|${accountId.trim()}")

internal fun legacyCustomRoleTokenScope(token: String): String =
    sha256Hex(token.trim())

internal fun customRoleCreatePayloadSignature(
    userScope: String,
    roleName: String,
    jdText: String,
    skills: List<CustomSkillDraft>,
    switchProfile: Boolean,
): String {
    val skillsArray = JSONArray()
    skills.forEach { s ->
        skillsArray.put(
            JSONObject()
                .put("name", s.name.trim())
                .put("weight", String.format(Locale.US, "%.2f", s.weight))
                .put("target_mastery", String.format(Locale.US, "%.2f", s.targetMastery))
                .put("rationale", s.rationale.trim()),
        )
    }
    val canonical = JSONObject()
        .put("user_scope", userScope)
        .put("role_name", roleName.trim())
        .put("jd_text", jdText.trim())
        .put("switch_profile", switchProfile)
        .put("skills", skillsArray)
        .toString()
    return sha256Hex(canonical)
}

private fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        digest.forEach { b -> append(String.format(Locale.US, "%02x", b)) }
    }
}

internal const val MAX_CUSTOM_ROLES = 5
internal const val MAX_JD_LENGTH = 8000

internal fun removeDeletedRole(existing: List<RoleSummary>, deletedRoleId: String): List<RoleSummary> =
    existing.filterNot { it.id == deletedRoleId }

internal data class DeleteSyncState(
    val deletedRoleId: String,
    val deletedRoleName: String,
    val confirmedDeleted: Boolean,
    val message: String,
)

internal fun resolveDeleteTimeoutCheck(
    roles: List<RoleSummary>,
    targetId: String,
    targetName: String,
): Pair<Boolean, String> {
    val stillExists = roles.any { it.id == targetId }
    return if (!stillExists) {
        true to "经核对，私有岗位「$targetName」已删除。"
    } else {
        false to "删除请求超时，岗位「$targetName」仍在列表中，请重新操作删除。"
    }
}

internal data class CustomRolePendingSnapshot(
    val roleNameInput: String,
    val jdInput: String,
    val preview: CustomRolePreviewResult,
    val previewedRoleNameInput: String,
    val previewedJdInput: String,
    val editableRoleName: String,
    val editableSkills: List<CustomSkillDraft>,
)

internal sealed interface PendingPersistResult {
    data object Saved : PendingPersistResult
    data class Failed(val message: String) : PendingPersistResult
}

internal fun persistCustomRoleBeforeCreate(
    store: CustomRolePendingStore,
    userScope: String,
    nextState: CustomRoleCreatorState,
): PendingPersistResult = try {
    store.write(userScope, nextState)
    PendingPersistResult.Saved
} catch (_: IOException) {
    PendingPersistResult.Failed("无法在本机保存创建操作标识，暂未发起请求，请检查存储空间后重试。")
}

internal fun persistJdReplanBeforeSubmit(
    store: JdMatchPendingStore,
    scopeKey: String,
    nextState: JdMatchUiState,
): PendingPersistResult = try {
    store.write(scopeKey, nextState)
    PendingPersistResult.Saved
} catch (_: IOException) {
    PendingPersistResult.Failed("无法在本机保存重排操作标识，暂未发起请求，请检查存储空间后重试。")
}

internal fun clearPendingAfterSuccess(clearAction: () -> Unit): PendingPersistResult = try {
    clearAction()
    PendingPersistResult.Saved
} catch (_: IOException) {
    PendingPersistResult.Failed("本机临时记录清理失败，请点击重试清理（请勿重复提交）。")
}

internal data class JdMatchUiState(
    val jdInput: String = "",
    val analyzedJdText: String? = null,
    val result: JdMatchResult? = null,
    val jdTruncatedWarning: Boolean = false,
    val expiredNotice: String? = null,
    val error: String? = null,
    val pendingReplanIdempotencyKey: String? = null,
    val pendingReplanPayloadSignature: String? = null,
    val pendingReplanDailyMinutes: Int? = null,
    val pendingCleanupAfterSuccess: Boolean = false,
) {
    fun canAnalyze(): Boolean = !pendingCleanupAfterSuccess && jdInput.trim().length >= 20

    fun canReplan(): Boolean =
        !pendingCleanupAfterSuccess &&
            result != null &&
            jdInput.trim().length >= 20 &&
            jdInput.trim() == analyzedJdText

    fun onJdChanged(raw: String): JdMatchUiState {
        if (pendingCleanupAfterSuccess) return this
        val truncated = raw.length > MAX_JD_LENGTH
        val next = raw.take(MAX_JD_LENGTH)
        val changed = result != null && next.trim() != analyzedJdText
        return copy(
            jdInput = next,
            jdTruncatedWarning = truncated,
            result = if (changed) null else result,
            analyzedJdText = if (changed) null else analyzedJdText,
            expiredNotice = if (changed) null else expiredNotice,
            pendingReplanIdempotencyKey = if (changed) null else pendingReplanIdempotencyKey,
            pendingReplanPayloadSignature = if (changed) null else pendingReplanPayloadSignature,
            pendingReplanDailyMinutes = if (changed) null else pendingReplanDailyMinutes,
        )
    }

    fun onAnalyzeSucceeded(parsed: JdMatchResult, submittedJd: String): JdMatchUiState = copy(
        result = parsed,
        analyzedJdText = submittedJd.trim(),
        expiredNotice = null,
        error = null,
        pendingReplanIdempotencyKey = null,
        pendingReplanPayloadSignature = null,
        pendingReplanDailyMinutes = null,
    )

    fun ensureReplanIdempotencyKey(
        payloadSignature: String,
        dailyMinutes: Int? = null,
        generator: () -> String = { UUID.randomUUID().toString() },
    ): Pair<JdMatchUiState, String> {
        val existing = pendingReplanIdempotencyKey
        if (!existing.isNullOrBlank() && pendingReplanPayloadSignature == payloadSignature) {
            return copy(pendingReplanDailyMinutes = pendingReplanDailyMinutes ?: dailyMinutes) to existing
        }
        val created = generator()
        return copy(
            pendingReplanIdempotencyKey = created,
            pendingReplanPayloadSignature = payloadSignature,
            pendingReplanDailyMinutes = dailyMinutes,
        ) to created
    }

    fun onReplanSucceeded(cleanupFailed: Boolean = false): JdMatchUiState = copy(
        error = null,
        expiredNotice = if (cleanupFailed) {
            "计划已按 JD 重排成功，但本机暂存记录清理失败。请先核对新版计划，切勿重复提交重排。"
        } else {
            null
        },
        pendingReplanIdempotencyKey = null,
        pendingReplanPayloadSignature = null,
        pendingReplanDailyMinutes = null,
        pendingCleanupAfterSuccess = cleanupFailed,
    )

    fun onReplanFailed(status: Int?, errorCode: String?, message: String): JdMatchUiState {
        val isAnalysisExpired = status == 409 && (
            errorCode == "jd_analysis_expired" ||
                (errorCode != "role_skills_missing" && message.contains("失效"))
            )
        val keepKey = !isAnalysisExpired && (status == null || status >= 500)
        return if (isAnalysisExpired) {
            copy(
                result = null,
                analyzedJdText = null,
                expiredNotice = "本次 JD 分析结果已过期或与当前岗位不匹配，已为你保留原文。请重新点击「AI 分析能力差距」后再重排计划。",
                error = null,
                pendingReplanIdempotencyKey = null,
                pendingReplanPayloadSignature = null,
                pendingReplanDailyMinutes = null,
            )
        } else {
            copy(
                error = message,
                pendingReplanIdempotencyKey = if (keepKey) pendingReplanIdempotencyKey else null,
                pendingReplanPayloadSignature = if (keepKey) pendingReplanPayloadSignature else null,
                pendingReplanDailyMinutes = if (keepKey) pendingReplanDailyMinutes else null,
            )
        }
    }
}

internal fun jdMatchScopeKey(serverUrl: String, accountId: String, roleId: String): String =
    sha256Hex("jd_match|${normalizeServerScope(serverUrl)}|${accountId.trim()}|${roleId.trim()}")

internal fun legacyJdMatchTokenScopeKey(token: String, roleId: String): String =
    sha256Hex("${token.trim()}|${roleId.trim()}")

internal fun encodeJdMatchUiState(
    state: JdMatchUiState,
    scopeKey: String,
): String {
    val root = JSONObject()
        .put("scope_key", scopeKey)
        .put("jd_input", state.jdInput)
        .put("analyzed_jd_text", state.analyzedJdText ?: JSONObject.NULL)
        .put("expired_notice", state.expiredNotice ?: JSONObject.NULL)
        .put("pending_replan_idempotency_key", state.pendingReplanIdempotencyKey ?: JSONObject.NULL)
        .put("pending_replan_payload_signature", state.pendingReplanPayloadSignature ?: JSONObject.NULL)
        .put("pending_replan_daily_minutes", state.pendingReplanDailyMinutes ?: JSONObject.NULL)
        .put("pending_cleanup_after_success", state.pendingCleanupAfterSuccess)

    state.result?.let { r ->
        val gapsJson = JSONArray()
        r.skillGaps.forEach { g ->
            gapsJson.put(
                JSONObject()
                    .put("skill_id", g.skillId)
                    .put("skill_name", g.skillName)
                    .put("current_score", g.currentScore)
                    .put("target_mastery", g.targetMastery)
                    .put("jd_priority", g.jdPriority)
                    .put("matched_points", JSONArray(g.matchedPoints))
                    .put("gap_points", JSONArray(g.gapPoints)),
            )
        }
        root.put(
            "result",
            JSONObject()
                .put("role_id", r.roleId)
                .put("role_name", r.roleName)
                .put("overall_match_score", r.overallMatchScore)
                .put("summary", r.summary)
                .put("recommended_focus", r.recommendedFocus)
                .put("analysis_id", r.analysisId ?: JSONObject.NULL)
                .put("skill_gaps", gapsJson),
        )
    }
    return root.toString()
}

internal fun decodeJdMatchUiState(
    rawJson: String?,
    expectedScopeKey: String,
): JdMatchUiState {
    if (rawJson.isNullOrBlank()) return JdMatchUiState()
    return try {
        val root = JSONObject(rawJson)
        if (root.optString("scope_key", "") != expectedScopeKey) {
            return JdMatchUiState()
        }
        val result = root.optJSONObject("result")?.let { r ->
            val gapsArr = r.optJSONArray("skill_gaps") ?: JSONArray()
            val gaps = List(gapsArr.length()) { idx ->
                val g = gapsArr.getJSONObject(idx)
                JdSkillGapItem(
                    skillId = g.optString("skill_id", ""),
                    skillName = g.optString("skill_name", ""),
                    currentScore = g.optDouble("current_score", 0.0),
                    targetMastery = g.optDouble("target_mastery", 0.8),
                    jdPriority = g.optString("jd_priority", "medium").ifBlank { "medium" },
                    matchedPoints = g.optJSONArray("matched_points")?.strings().orEmpty(),
                    gapPoints = g.optJSONArray("gap_points")?.strings().orEmpty(),
                )
            }
            JdMatchResult(
                roleId = r.optString("role_id", ""),
                roleName = r.optString("role_name", ""),
                overallMatchScore = r.optInt("overall_match_score", 0),
                summary = r.optString("summary", ""),
                recommendedFocus = r.optString("recommended_focus", ""),
                skillGaps = gaps,
                plan = null,
                analysisId = r.optNonBlankString("analysis_id"),
            )
        }
        val pendingMinutes = if (root.has("pending_replan_daily_minutes") && !root.isNull("pending_replan_daily_minutes")) {
            root.optInt("pending_replan_daily_minutes")
        } else {
            null
        }
        JdMatchUiState(
            jdInput = root.optString("jd_input", ""),
            analyzedJdText = root.optNonBlankString("analyzed_jd_text"),
            result = result,
            expiredNotice = root.optNonBlankString("expired_notice"),
            pendingReplanIdempotencyKey = root.optNonBlankString("pending_replan_idempotency_key"),
            pendingReplanPayloadSignature = root.optNonBlankString("pending_replan_payload_signature"),
            pendingReplanDailyMinutes = pendingMinutes,
            pendingCleanupAfterSuccess = root.optBoolean("pending_cleanup_after_success", false),
        )
    } catch (_: JSONException) {
        JdMatchUiState()
    }
}

internal interface PendingKeyValueStore {
    fun contains(key: String): Boolean
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal class JdMatchPendingStore(private val storage: PendingKeyValueStore) {
    constructor(context: Context) : this(
        SharedPreferencesPendingStore(context, "careerpilot_jd_match_pending"),
    )

    private fun keyFor(scopeKey: String): String = "$KEY_PREFIX$scopeKey"

    fun read(expectedScopeKey: String, legacyScopeKey: String? = null): JdMatchUiState {
        val rawPrimary = try {
            storage.getString(keyFor(expectedScopeKey))
        } catch (_: Exception) {
            null
        }
        val primary = decodeJdMatchUiState(rawPrimary, expectedScopeKey)
        if (!primary.pendingReplanIdempotencyKey.isNullOrBlank()) {
            return primary
        }
        if (!legacyScopeKey.isNullOrBlank() && legacyScopeKey != expectedScopeKey) {
            val legacyKey = keyFor(legacyScopeKey)
            val legacyRaw = try {
                storage.getString(legacyKey)
            } catch (_: Exception) {
                null
            }
            if (!legacyRaw.isNullOrBlank()) {
                val migrated = decodeJdMatchUiState(legacyRaw, legacyScopeKey)
                if (!migrated.pendingReplanIdempotencyKey.isNullOrBlank()) {
                    val savedNew = try {
                        storage.putString(keyFor(expectedScopeKey), encodeJdMatchUiState(migrated, expectedScopeKey))
                        true
                    } catch (_: IOException) {
                        false
                    }
                    if (savedNew) {
                        try {
                            if (storage.contains(legacyKey)) {
                                storage.remove(legacyKey)
                            }
                        } catch (_: IOException) {
                        }
                    }
                    return migrated
                }
            }
        }
        return primary
    }

    fun write(scopeKey: String, state: JdMatchUiState) {
        if (state.pendingReplanIdempotencyKey.isNullOrBlank()) {
            clear(scopeKey)
            return
        }
        storage.putString(keyFor(scopeKey), encodeJdMatchUiState(state, scopeKey))
    }

    fun clear(scopeKey: String) {
        val key = keyFor(scopeKey)
        if (storage.contains(key)) {
            storage.remove(key)
        }
    }

    private companion object {
        const val KEY_PREFIX = "snapshot_"
    }
}

private fun jdMatchUiStateSaver(scopeKey: String): Saver<JdMatchUiState, String> =
    Saver(
        save = { state -> encodeJdMatchUiState(state, scopeKey) },
        restore = { raw -> decodeJdMatchUiState(raw, scopeKey) },
    )

internal fun jdReplanPayloadSignature(
    roleId: String,
    analysisId: String?,
    dailyMinutes: Int,
    jdText: String,
): String {
    val canonical = JSONObject()
        .put("role_id", roleId.trim())
        .put("analysis_id", analysisId?.trim().orEmpty())
        .put("daily_minutes", dailyMinutes)
        .put("jd_text", jdText.trim())
        .toString()
    return sha256Hex(canonical)
}

internal data class CustomRoleCreatorState(
    val roleNameInput: String = "",
    val jdInput: String = "",
    val jdTruncatedWarning: Boolean = false,
    val preview: CustomRolePreviewResult? = null,
    val previewedRoleNameInput: String? = null,
    val previewedJdInput: String? = null,
    val editableRoleName: String = "",
    val editableSkills: List<CustomSkillDraft> = emptyList(),
    val invalidationNotice: String? = null,
    val pendingCreateIdempotencyKey: String? = null,
    val pendingCreatePayloadSignature: String? = null,
    val pendingCreateSnapshot: CustomRolePendingSnapshot? = null,
    val pendingSyncResult: CustomRoleCreateResult? = null,
    val syncError: String? = null,
) {
    fun canStartNewParse(customRoleCount: Int): Boolean {
        val hasInput = roleNameInput.isNotBlank() || jdInput.isNotBlank()
        return customRoleCount < MAX_CUSTOM_ROLES && hasInput
    }

    fun hasPendingCreateRetry(): Boolean =
        !pendingCreateIdempotencyKey.isNullOrBlank() && !pendingCreatePayloadSignature.isNullOrBlank()

    fun currentSubmitPayloadSignature(
        userScope: String,
        switchProfile: Boolean = true,
    ): String? {
        if (!canSubmitCreateBase()) return null
        return customRoleCreatePayloadSignature(
            userScope = userScope,
            roleName = editableRoleName.trim(),
            jdText = previewedJdInput.orEmpty(),
            skills = editableSkills.map { it.copy(name = it.name.trim()) },
            switchProfile = switchProfile,
        )
    }

    fun matchesPendingCreatePayload(
        userScope: String,
        switchProfile: Boolean = true,
    ): Boolean {
        if (!hasPendingCreateRetry()) return false
        return currentSubmitPayloadSignature(userScope, switchProfile) == pendingCreatePayloadSignature
    }

    private fun canSubmitCreateBase(): Boolean {
        return preview != null &&
            roleNameInput.trim() == previewedRoleNameInput &&
            jdInput.trim() == previewedJdInput &&
            editableRoleName.isNotBlank() &&
            editableSkills.size in 3..6 &&
            editableSkills.all { it.name.isNotBlank() }
    }

    fun canSubmitCreate(
        customRoleCount: Int = 0,
        userScope: String? = null,
        switchProfile: Boolean = true,
    ): Boolean {
        if (!canSubmitCreateBase()) return false
        if (customRoleCount < MAX_CUSTOM_ROLES) return true
        return userScope != null && matchesPendingCreatePayload(userScope, switchProfile)
    }

    fun restorePendingCreateSnapshot(): CustomRoleCreatorState {
        val snap = pendingCreateSnapshot ?: return this
        return copy(
            roleNameInput = snap.roleNameInput,
            jdInput = snap.jdInput,
            jdTruncatedWarning = false,
            preview = snap.preview,
            previewedRoleNameInput = snap.previewedRoleNameInput,
            previewedJdInput = snap.previewedJdInput,
            editableRoleName = snap.editableRoleName,
            editableSkills = snap.editableSkills,
            invalidationNotice = null,
        )
    }

    fun onOriginalRoleNameChanged(raw: String): CustomRoleCreatorState {
        val next = raw.take(80)
        val trimmed = next.trim()
        val invalidated = preview != null && trimmed != previewedRoleNameInput
        return if (invalidated) {
            copy(
                roleNameInput = next,
                preview = null,
                previewedRoleNameInput = null,
                previewedJdInput = null,
                editableRoleName = "",
                editableSkills = emptyList(),
                invalidationNotice = "原始岗位名称已变更，旧能力预览已失效，请重新 AI 解析后再创建。",
            )
        } else {
            copy(roleNameInput = next)
        }
    }

    fun onOriginalJdChanged(raw: String): CustomRoleCreatorState {
        val truncated = raw.length > MAX_JD_LENGTH
        val next = raw.take(MAX_JD_LENGTH)
        val trimmed = next.trim()
        val invalidated = preview != null && trimmed != previewedJdInput
        return if (invalidated) {
            copy(
                jdInput = next,
                jdTruncatedWarning = truncated,
                preview = null,
                previewedRoleNameInput = null,
                previewedJdInput = null,
                editableRoleName = "",
                editableSkills = emptyList(),
                invalidationNotice = "招聘 JD 已变更，旧能力预览已失效，请重新 AI 解析后再创建。",
            )
        } else {
            copy(jdInput = next, jdTruncatedWarning = truncated)
        }
    }

    fun onPreviewStarted(): CustomRoleCreatorState = copy(
        preview = null,
        previewedRoleNameInput = null,
        previewedJdInput = null,
        editableRoleName = "",
        editableSkills = emptyList(),
        invalidationNotice = null,
    )

    fun onPreviewSucceeded(
        parsed: CustomRolePreviewResult,
        submittedRoleName: String,
        submittedJd: String,
    ): CustomRoleCreatorState = copy(
        preview = parsed,
        previewedRoleNameInput = submittedRoleName.trim(),
        previewedJdInput = submittedJd.trim(),
        editableRoleName = parsed.roleName,
        editableSkills = parsed.skills,
        invalidationNotice = null,
        pendingSyncResult = null,
        syncError = null,
    )

    fun onPreviewFailed(): CustomRoleCreatorState = copy(
        preview = null,
        previewedRoleNameInput = null,
        previewedJdInput = null,
        editableRoleName = "",
        editableSkills = emptyList(),
    )

    fun onEditableRoleNameChanged(raw: String): CustomRoleCreatorState =
        copy(editableRoleName = raw.take(80))

    fun onEditableSkillsChanged(nextSkills: List<CustomSkillDraft>): CustomRoleCreatorState =
        copy(editableSkills = nextSkills)

    fun ensureCreateIdempotencyKey(
        payloadSignature: String,
        generator: () -> String = { UUID.randomUUID().toString() },
    ): Pair<CustomRoleCreatorState, String> {
        val snapshot = preview?.let { currentPreview ->
            CustomRolePendingSnapshot(
                roleNameInput = roleNameInput,
                jdInput = jdInput,
                preview = currentPreview,
                previewedRoleNameInput = previewedRoleNameInput.orEmpty(),
                previewedJdInput = previewedJdInput.orEmpty(),
                editableRoleName = editableRoleName,
                editableSkills = editableSkills,
            )
        }
        val existing = pendingCreateIdempotencyKey
        if (!existing.isNullOrBlank() && pendingCreatePayloadSignature == payloadSignature) {
            return copy(pendingCreateSnapshot = pendingCreateSnapshot ?: snapshot) to existing
        }
        val created = generator()
        return copy(
            pendingCreateIdempotencyKey = created,
            pendingCreatePayloadSignature = payloadSignature,
            pendingCreateSnapshot = snapshot,
        ) to created
    }

    fun prepareCreateSubmit(
        customRoleCount: Int,
        userScope: String,
        switchProfile: Boolean = true,
        generator: () -> String = { UUID.randomUUID().toString() },
    ): Pair<CustomRoleCreatorState, String>? {
        if (!canSubmitCreate(customRoleCount, userScope, switchProfile)) return null
        val payloadSignature = currentSubmitPayloadSignature(userScope, switchProfile) ?: return null
        if (customRoleCount >= MAX_CUSTOM_ROLES) {
            val existing = pendingCreateIdempotencyKey
            if (existing.isNullOrBlank() || pendingCreatePayloadSignature != payloadSignature) {
                return null
            }
            return this to existing
        }
        return ensureCreateIdempotencyKey(payloadSignature, generator)
    }

    fun onCreateFailed(status: Int?): CustomRoleCreatorState {
        val keepKey = status == null || status >= 500
        return if (keepKey) {
            this
        } else {
            copy(
                pendingCreateIdempotencyKey = null,
                pendingCreatePayloadSignature = null,
                pendingCreateSnapshot = null,
            )
        }
    }

    fun onCreateSucceeded(created: CustomRoleCreateResult): CustomRoleCreatorState = copy(
        preview = null,
        previewedRoleNameInput = null,
        previewedJdInput = null,
        editableRoleName = "",
        editableSkills = emptyList(),
        invalidationNotice = null,
        pendingCreateIdempotencyKey = null,
        pendingCreatePayloadSignature = null,
        pendingCreateSnapshot = null,
        pendingSyncResult = created,
        syncError = null,
    )

    fun onRoleListSyncFailed(message: String): CustomRoleCreatorState = copy(syncError = message)

    fun onRoleListSyncSucceeded(): CustomRoleCreatorState = copy(
        pendingSyncResult = null,
        syncError = null,
    )
}

internal fun encodeCustomRoleCreatorState(
    state: CustomRoleCreatorState,
    userScope: String,
): String {
    val root = JSONObject()
        .put("user_scope", userScope)
        .put("role_name_input", state.roleNameInput)
        .put("jd_input", state.jdInput)
        .put("previewed_role_name_input", state.previewedRoleNameInput ?: JSONObject.NULL)
        .put("previewed_jd_input", state.previewedJdInput ?: JSONObject.NULL)
        .put("editable_role_name", state.editableRoleName)
        .put("invalidation_notice", state.invalidationNotice ?: JSONObject.NULL)
        .put("pending_create_idempotency_key", state.pendingCreateIdempotencyKey ?: JSONObject.NULL)
        .put("pending_create_payload_signature", state.pendingCreatePayloadSignature ?: JSONObject.NULL)
        .put("sync_error", state.syncError ?: JSONObject.NULL)

    val editableSkillsJson = JSONArray()
    state.editableSkills.forEach { s ->
        editableSkillsJson.put(
            JSONObject()
                .put("name", s.name)
                .put("weight", s.weight)
                .put("target_mastery", s.targetMastery)
                .put("rationale", s.rationale),
        )
    }
    root.put("editable_skills", editableSkillsJson)

    state.preview?.let { preview ->
        val highlights = JSONArray()
        preview.jdHighlights.forEach { highlights.put(it) }
        val previewSkills = JSONArray()
        preview.skills.forEach { s ->
            previewSkills.put(
                JSONObject()
                    .put("name", s.name)
                    .put("weight", s.weight)
                    .put("target_mastery", s.targetMastery)
                    .put("rationale", s.rationale),
            )
        }
        root.put(
            "preview",
            JSONObject()
                .put("role_name", preview.roleName)
                .put("summary", preview.summary)
                .put("jd_highlights", highlights)
                .put("skills", previewSkills),
        )
    }

    state.pendingCreateSnapshot?.let { snap ->
        val snapHighlights = JSONArray()
        snap.preview.jdHighlights.forEach { snapHighlights.put(it) }
        val snapPreviewSkills = JSONArray()
        snap.preview.skills.forEach { s ->
            snapPreviewSkills.put(
                JSONObject()
                    .put("name", s.name)
                    .put("weight", s.weight)
                    .put("target_mastery", s.targetMastery)
                    .put("rationale", s.rationale),
            )
        }
        val snapEditableSkills = JSONArray()
        snap.editableSkills.forEach { s ->
            snapEditableSkills.put(
                JSONObject()
                    .put("name", s.name)
                    .put("weight", s.weight)
                    .put("target_mastery", s.targetMastery)
                    .put("rationale", s.rationale),
            )
        }
        root.put(
            "pending_create_snapshot",
            JSONObject()
                .put("role_name_input", snap.roleNameInput)
                .put("jd_input", snap.jdInput)
                .put("previewed_role_name_input", snap.previewedRoleNameInput)
                .put("previewed_jd_input", snap.previewedJdInput)
                .put("editable_role_name", snap.editableRoleName)
                .put("editable_skills", snapEditableSkills)
                .put(
                    "preview",
                    JSONObject()
                        .put("role_name", snap.preview.roleName)
                        .put("summary", snap.preview.summary)
                        .put("jd_highlights", snapHighlights)
                        .put("skills", snapPreviewSkills),
                ),
        )
    }

    state.pendingSyncResult?.let { created ->
        val skillsJson = JSONArray()
        created.skills.forEach { s ->
            skillsJson.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("weight", s.weight)
                    .put("target_mastery", s.targetMastery),
            )
        }
        root.put(
            "pending_sync_result",
            JSONObject()
                .put(
                    "role",
                    JSONObject()
                        .put("id", created.role.id)
                        .put("name", created.role.name)
                        .put("is_custom", created.role.isCustom)
                        .put("source_type", created.role.sourceType),
                )
                .put("skills", skillsJson)
                .put("question_count", created.questionCount)
                .put("document_count", created.documentCount)
                .put("switched_profile", created.switchedProfile),
        )
    }

    return root.toString()
}

internal fun decodeCustomRoleCreatorState(
    rawJson: String?,
    expectedUserScope: String,
): CustomRoleCreatorState {
    if (rawJson.isNullOrBlank()) return CustomRoleCreatorState()
    return try {
        val root = JSONObject(rawJson)
        if (root.optString("user_scope", "") != expectedUserScope) {
            return CustomRoleCreatorState()
        }
        val preview = root.optJSONObject("preview")?.let { p ->
            val highlightsArr = p.optJSONArray("jd_highlights") ?: JSONArray()
            val highlights = List(highlightsArr.length()) { idx -> highlightsArr.optString(idx, "") }
                .filter { it.isNotBlank() }
            val skillsArr = p.optJSONArray("skills") ?: JSONArray()
            val skills = List(skillsArr.length()) { idx ->
                val s = skillsArr.getJSONObject(idx)
                CustomSkillDraft(
                    name = s.optString("name", ""),
                    weight = s.optDouble("weight", 1.0),
                    targetMastery = s.optDouble("target_mastery", 0.8),
                    rationale = s.optString("rationale", ""),
                )
            }
            CustomRolePreviewResult(
                roleName = p.optString("role_name", ""),
                summary = p.optString("summary", ""),
                jdHighlights = highlights,
                skills = skills,
            )
        }

        val editableSkillsArr = root.optJSONArray("editable_skills") ?: JSONArray()
        val editableSkills = List(editableSkillsArr.length()) { idx ->
            val s = editableSkillsArr.getJSONObject(idx)
            CustomSkillDraft(
                name = s.optString("name", ""),
                weight = s.optDouble("weight", 1.0),
                targetMastery = s.optDouble("target_mastery", 0.8),
                rationale = s.optString("rationale", ""),
            )
        }

        val pendingCreateSnapshot = root.optJSONObject("pending_create_snapshot")?.let { snapObj ->
            val snapPreviewObj = snapObj.optJSONObject("preview") ?: return@let null
            val snapHighlightsArr = snapPreviewObj.optJSONArray("jd_highlights") ?: JSONArray()
            val snapHighlights = List(snapHighlightsArr.length()) { idx -> snapHighlightsArr.optString(idx, "") }
                .filter { it.isNotBlank() }
            val snapPreviewSkillsArr = snapPreviewObj.optJSONArray("skills") ?: JSONArray()
            val snapPreviewSkills = List(snapPreviewSkillsArr.length()) { idx ->
                val s = snapPreviewSkillsArr.getJSONObject(idx)
                CustomSkillDraft(
                    name = s.optString("name", ""),
                    weight = s.optDouble("weight", 1.0),
                    targetMastery = s.optDouble("target_mastery", 0.8),
                    rationale = s.optString("rationale", ""),
                )
            }
            val snapEditableSkillsArr = snapObj.optJSONArray("editable_skills") ?: JSONArray()
            val snapEditableSkills = List(snapEditableSkillsArr.length()) { idx ->
                val s = snapEditableSkillsArr.getJSONObject(idx)
                CustomSkillDraft(
                    name = s.optString("name", ""),
                    weight = s.optDouble("weight", 1.0),
                    targetMastery = s.optDouble("target_mastery", 0.8),
                    rationale = s.optString("rationale", ""),
                )
            }
            CustomRolePendingSnapshot(
                roleNameInput = snapObj.optString("role_name_input", ""),
                jdInput = snapObj.optString("jd_input", ""),
                preview = CustomRolePreviewResult(
                    roleName = snapPreviewObj.optString("role_name", ""),
                    summary = snapPreviewObj.optString("summary", ""),
                    jdHighlights = snapHighlights,
                    skills = snapPreviewSkills,
                ),
                previewedRoleNameInput = snapObj.optString("previewed_role_name_input", ""),
                previewedJdInput = snapObj.optString("previewed_jd_input", ""),
                editableRoleName = snapObj.optString("editable_role_name", ""),
                editableSkills = snapEditableSkills,
            )
        }

        val pendingSyncResult = root.optJSONObject("pending_sync_result")?.let { r ->
            val roleObj = r.getJSONObject("role")
            val skillsArr = r.optJSONArray("skills") ?: JSONArray()
            val skills = List(skillsArr.length()) { idx ->
                val s = skillsArr.getJSONObject(idx)
                SkillSummary(
                    id = s.optString("id", ""),
                    name = s.optString("name", ""),
                    weight = s.optDouble("weight", 1.0),
                    targetMastery = s.optDouble("target_mastery", 0.8),
                )
            }
            CustomRoleCreateResult(
                role = RoleSummary(
                    id = roleObj.getString("id"),
                    name = roleObj.getString("name"),
                    isCustom = roleObj.optBoolean("is_custom", true),
                    sourceType = roleObj.optString("source_type", "custom"),
                ),
                skills = skills,
                questionCount = r.optInt("question_count", 0),
                documentCount = r.optInt("document_count", 0),
                switchedProfile = r.optBoolean("switched_profile", false),
            )
        }

        CustomRoleCreatorState(
            roleNameInput = root.optString("role_name_input", ""),
            jdInput = root.optString("jd_input", ""),
            preview = preview,
            previewedRoleNameInput = root.optString("previewed_role_name_input", "").takeIf { it.isNotEmpty() && !root.isNull("previewed_role_name_input") },
            previewedJdInput = root.optString("previewed_jd_input", "").takeIf { it.isNotEmpty() && !root.isNull("previewed_jd_input") },
            editableRoleName = root.optString("editable_role_name", ""),
            editableSkills = editableSkills,
            invalidationNotice = root.optString("invalidation_notice", "").takeIf { it.isNotBlank() && !root.isNull("invalidation_notice") },
            pendingCreateIdempotencyKey = root.optString("pending_create_idempotency_key", "").takeIf { it.isNotBlank() && !root.isNull("pending_create_idempotency_key") },
            pendingCreatePayloadSignature = root.optString("pending_create_payload_signature", "").takeIf { it.isNotBlank() && !root.isNull("pending_create_payload_signature") },
            pendingCreateSnapshot = pendingCreateSnapshot,
            pendingSyncResult = pendingSyncResult,
            syncError = root.optString("sync_error", "").takeIf { it.isNotBlank() && !root.isNull("sync_error") },
        )
    } catch (_: JSONException) {
        CustomRoleCreatorState()
    }
}

internal class CustomRolePendingStore(private val storage: PendingKeyValueStore) {
    constructor(context: Context) : this(
        SharedPreferencesPendingStore(context, "careerpilot_custom_role_pending"),
    )

    private fun keyFor(accountScope: String): String = "$KEY_PREFIX$accountScope"

    fun read(accountScope: String, legacyTokenScope: String? = null): CustomRoleCreatorState {
        val rawPrimary = try {
            storage.getString(keyFor(accountScope))
        } catch (_: Exception) {
            null
        }
        val primary = decodeCustomRoleCreatorState(rawPrimary, accountScope)
        if (hasRecoveryState(primary)) {
            return primary
        }
        if (!legacyTokenScope.isNullOrBlank()) {
            val legacyRaw = try {
                storage.getString(LEGACY_KEY_SNAPSHOT)
            } catch (_: Exception) {
                null
            }
            if (!legacyRaw.isNullOrBlank()) {
                val decodedLegacy = decodeCustomRoleCreatorState(legacyRaw, legacyTokenScope)
                if (hasRecoveryState(decodedLegacy)) {
                    val migratedSignature = computeMigratedSignature(decodedLegacy, accountScope)
                    val migrated = if (migratedSignature != null) {
                        decodedLegacy.copy(pendingCreatePayloadSignature = migratedSignature)
                    } else {
                        decodedLegacy
                    }
                    val savedNew = try {
                        storage.putString(keyFor(accountScope), encodeCustomRoleCreatorState(migrated, accountScope))
                        true
                    } catch (_: IOException) {
                        false
                    }
                    if (savedNew) {
                        try {
                            if (storage.contains(LEGACY_KEY_SNAPSHOT)) {
                                storage.remove(LEGACY_KEY_SNAPSHOT)
                            }
                        } catch (_: IOException) {
                        }
                    }
                    return migrated
                }
            }
        }
        return primary
    }

    fun write(accountScope: String, state: CustomRoleCreatorState) {
        if (!hasRecoveryState(state)) {
            clear(accountScope)
            return
        }
        storage.putString(keyFor(accountScope), encodeCustomRoleCreatorState(state, accountScope))
    }

    fun clear(accountScope: String) {
        val key = keyFor(accountScope)
        if (storage.contains(key)) {
            storage.remove(key)
        }
    }

    private fun hasRecoveryState(state: CustomRoleCreatorState): Boolean =
        !state.pendingCreateIdempotencyKey.isNullOrBlank() || state.pendingSyncResult != null

    private fun computeMigratedSignature(
        state: CustomRoleCreatorState,
        targetAccountScope: String,
    ): String? {
        val snap = state.pendingCreateSnapshot
        return if (snap != null) {
            customRoleCreatePayloadSignature(
                userScope = targetAccountScope,
                roleName = snap.editableRoleName.trim(),
                jdText = snap.previewedJdInput,
                skills = snap.editableSkills.map { it.copy(name = it.name.trim()) },
                switchProfile = true,
            )
        } else if (state.preview != null && state.editableSkills.isNotEmpty()) {
            customRoleCreatePayloadSignature(
                userScope = targetAccountScope,
                roleName = state.editableRoleName.trim(),
                jdText = state.previewedJdInput.orEmpty(),
                skills = state.editableSkills.map { it.copy(name = it.name.trim()) },
                switchProfile = true,
            )
        } else {
            null
        }
    }

    private companion object {
        const val KEY_PREFIX = "snapshot_"
        const val LEGACY_KEY_SNAPSHOT = "snapshot"
    }
}

private fun customRoleCreatorStateSaver(userScope: String): Saver<CustomRoleCreatorState, String> =
    Saver(
        save = { state -> encodeCustomRoleCreatorState(state, userScope) },
        restore = { raw -> decodeCustomRoleCreatorState(raw, userScope) },
    )

internal fun mergeCreatedRole(existing: List<RoleSummary>, created: RoleSummary): List<RoleSummary> {
    return if (existing.any { it.id == created.id }) {
        existing.map { if (it.id == created.id) created else it }
    } else {
        existing + created
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomRoleCreatorScreen(
    api: CareerPilotApi,
    token: String,
    accountId: String,
    roles: List<RoleSummary>,
    currentRoleId: String,
    onRolesUpdated: (List<RoleSummary>) -> Unit,
    onApplySwitchedRole: (String) -> Unit,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val context = LocalContext.current
    val pendingStore = remember(context) { CustomRolePendingStore(context.applicationContext) }
    val userScope = remember(api.serverUrl, accountId) { customRoleAccountScope(api.serverUrl, accountId) }
    val scope = rememberCoroutineScope()
    var state by rememberSaveable(userScope, stateSaver = customRoleCreatorStateSaver(userScope)) {
        mutableStateOf(pendingStore.read(userScope, legacyTokenScope = legacyCustomRoleTokenScope(token)))
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var pendingCleanupNotice by rememberSaveable(userScope) { mutableStateOf<String?>(null) }
    var pendingCleanupSwitchedBack by rememberSaveable(userScope) { mutableStateOf(false) }
    var deleteSyncState by remember { mutableStateOf<DeleteSyncState?>(null) }
    var pendingDeleteRole by remember { mutableStateOf<RoleSummary?>(null) }

    BackHandler(enabled = !busy, onBack = onBack)

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val fieldShape = RoundedCornerShape(14.dp)
    val textColors = cpTextFieldColors()
    val customRoles = roles.filter { it.isCustom }
    val isQuotaFull = customRoles.size >= MAX_CUSTOM_ROLES

    suspend fun syncRoleListAfterCreate(created: CustomRoleCreateResult) {
        try {
            val updatedRoles = api.roles(token)
            onRolesUpdated(updatedRoles)
            val synced = state.onRoleListSyncSucceeded()
            state = synced
            when (clearPendingAfterSuccess { pendingStore.write(userScope, synced) }) {
                PendingPersistResult.Saved -> {
                    pendingCleanupNotice = null
                    if (created.switchedProfile) {
                        onBack()
                    } else {
                        statusNotice = "已创建「${created.role.name}」，生成 ${created.questionCount} 道初始题与学习大纲。"
                    }
                }
                is PendingPersistResult.Failed -> {
                    pendingCleanupSwitchedBack = created.switchedProfile
                    pendingCleanupNotice =
                        "岗位「${created.role.name}」已创建并核对到岗位列表，但本机临时记录清理失败；请勿重复创建，可点击重试清理。"
                }
            }
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
            } else {
                val failedSync = state.onRoleListSyncFailed(failure.message)
                state = failedSync
                try {
                    pendingStore.write(userScope, failedSync)
                } catch (_: IOException) {
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ScreenHeader(
            title = "新建自定义岗位",
            subtitle = "填岗位名称与可选招聘 JD，AI 一次建模并生成题库与大纲",
            onBack = onBack,
            backEnabled = !busy,
        )

        error?.let { ErrorBanner(it, onDismiss = { error = null }) }
        pendingCleanupNotice?.let { cleanupMsg ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.warningContainer,
                borderColor = cp.warning.copy(alpha = 0.35f),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = cleanupMsg,
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.onWarningContainer,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                when (clearPendingAfterSuccess { pendingStore.clear(userScope) }) {
                                    PendingPersistResult.Saved -> {
                                        pendingCleanupNotice = null
                                        if (pendingCleanupSwitchedBack) {
                                            onBack()
                                        } else {
                                            statusNotice = "本机临时记录已清理完成。"
                                        }
                                    }
                                    is PendingPersistResult.Failed -> {
                                        pendingCleanupNotice =
                                            "本机临时记录仍未能清理，请检查存储空间后重试（请勿重复创建岗位）。"
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("重试清理本机记录")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = onBack,
                        ) {
                            Text("返回")
                        }
                    }
                }
            }
        }
        state.invalidationNotice?.let { notice ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.warningContainer,
                borderColor = cp.warning.copy(alpha = 0.35f),
            ) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = cp.onWarningContainer,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }
        statusNotice?.let { msg ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.successContainer,
                borderColor = cp.success.copy(alpha = 0.30f),
            ) {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = cp.onSuccessContainer,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        state.pendingSyncResult?.let { created ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.successContainer,
                borderColor = cp.success.copy(alpha = 0.35f),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (created.switchedProfile) {
                            "已创建并切换到「${created.role.name}」"
                        } else {
                            "已创建私有岗位「${created.role.name}」"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = cp.onSuccessContainer,
                    )
                    Text(
                        text = "已生成 ${created.questionCount} 道初始题与学习大纲，无需重复创建。",
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.onSuccessContainer,
                    )
                    state.syncError?.let { syncMsg ->
                        Text(
                            text = "岗位列表同步暂未成功：$syncMsg",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.error,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                error = null
                                scope.launch {
                                    try {
                                        syncRoleListAfterCreate(created)
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (busy) "正在同步…" else "重试同步岗位列表")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                val cleared = state.onRoleListSyncSucceeded()
                                state = cleared
                                try {
                                    pendingStore.write(userScope, cleared)
                                } catch (_: IOException) {
                                }
                                onBack()
                            },
                        ) {
                            Text("直接返回")
                        }
                    }
                }
            }
        }

        deleteSyncState?.let { delSync ->
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = if (delSync.confirmedDeleted) cp.successContainer else cp.warningContainer,
                borderColor = (if (delSync.confirmedDeleted) cp.success else cp.warning).copy(alpha = 0.35f),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = delSync.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (delSync.confirmedDeleted) cp.onSuccessContainer else cp.onWarningContainer,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                error = null
                                scope.launch {
                                    try {
                                        val refreshed = api.roles(token)
                                        onRolesUpdated(refreshed)
                                        if (delSync.confirmedDeleted) {
                                            deleteSyncState = null
                                            statusNotice = "已删除私有岗位「${delSync.deletedRoleName}」，列表已同步。"
                                        } else {
                                            val (deleted, msg) = resolveDeleteTimeoutCheck(
                                                refreshed,
                                                delSync.deletedRoleId,
                                                delSync.deletedRoleName,
                                            )
                                            deleteSyncState = null
                                            if (deleted) statusNotice = msg else error = msg
                                        }
                                    } catch (failure: CareerPilotApiException) {
                                        if (failure.status == 401) {
                                            onUnauthorized(failure.message)
                                        } else {
                                            deleteSyncState = delSync.copy(
                                                message = if (delSync.confirmedDeleted) {
                                                    "岗位「${delSync.deletedRoleName}」已删除，列表刷新失败：${failure.message}"
                                                } else {
                                                    "暂无法核对删除结果：${failure.message}"
                                                },
                                            )
                                        }
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (delSync.confirmedDeleted) "重试刷新岗位列表" else "刷新核对岗位列表")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { deleteSyncState = null },
                        ) {
                            Text("知道了")
                        }
                    }
                }
            }
        }

        SurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            containerColor = if (isQuotaFull) cp.warningContainer else cp.subtleSurface,
            borderColor = (if (isQuotaFull) cp.warning else cp.cardBorder).copy(alpha = if (isQuotaFull) 0.40f else 1f),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "私有岗位名额：${customRoles.size} / $MAX_CUSTOM_ROLES",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isQuotaFull) cp.onWarningContainer else scheme.onSurface,
                    )
                    StatusBadge(
                        text = if (isQuotaFull) "已满额" else "还可建 ${MAX_CUSTOM_ROLES - customRoles.size} 个",
                        tone = if (isQuotaFull) BadgeTone.WARNING else BadgeTone.NEUTRAL,
                    )
                }
                if (isQuotaFull) {
                    val hasPendingRetry = state.hasPendingCreateRetry()
                    val matchesPending = state.matchesPendingCreatePayload(userScope)
                    Text(
                        text = when {
                            hasPendingRetry && matchesPending ->
                                "已达 5 个上限。已禁止新解析，当前仅允许按原请求同键重试未确认创建或同步列表；如需新建其他岗位，请先在下方删除不用的私有岗位。"
                            hasPendingRetry ->
                                "已达 5 个上限。你修改了原待确认请求内容，满额时禁止新解析与换键提交；请恢复原值后同键重试，或先在下方删除不用的私有岗位。"
                            else ->
                                "已达 5 个私有岗位上限，请先在下方管理并删除不用的岗位，避免白白填写与解析。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.onWarningContainer,
                    )
                    if (hasPendingRetry && !matchesPending && state.pendingCreateSnapshot != null) {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                val restored = state.restorePendingCreateSnapshot()
                                state = restored
                                try {
                                    pendingStore.write(userScope, restored)
                                } catch (_: IOException) {
                                }
                                error = null
                            },
                            modifier = Modifier.padding(top = 6.dp),
                        ) {
                            Text("恢复原待确认请求")
                        }
                    }
                }
            }
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = state.roleNameInput,
                    onValueChange = { raw -> state = state.onOriginalRoleNameChanged(raw) },
                    label = { Text("目标岗位名称（若仅贴 JD 可留空）") },
                    placeholder = { Text("例如：Java 后端开发工程师") },
                    singleLine = true,
                    enabled = !busy,
                    shape = fieldShape,
                    colors = textColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = state.jdInput,
                    onValueChange = { raw -> state = state.onOriginalJdChanged(raw) },
                    label = { Text("招聘 JD 文本（选填，贴入后更贴合真实考点）") },
                    placeholder = { Text("粘贴岗位职责、任职要求、必备技术栈…") },
                    supportingText = {
                        Text(
                            text = if (state.jdTruncatedWarning) {
                                "已超出 $MAX_JD_LENGTH 字上限，已自动截断，仅分析前 $MAX_JD_LENGTH 字（${state.jdInput.length}/$MAX_JD_LENGTH）"
                            } else {
                                "${state.jdInput.length} / $MAX_JD_LENGTH 字"
                            },
                            color = if (state.jdTruncatedWarning) cp.warning else scheme.onSurfaceVariant,
                        )
                    },
                    minLines = 4,
                    maxLines = 8,
                    enabled = !busy,
                    shape = fieldShape,
                    colors = textColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                PrimaryGradientButton(
                    text = if (busy && state.preview == null && state.pendingSyncResult == null) {
                        "正在调用 DeepSeek 解析…"
                    } else if (isQuotaFull) {
                        "已达 5 个岗位上限，禁止新解析"
                    } else {
                        "AI 解析能力模型"
                    },
                    enabled = !busy && pendingCleanupNotice == null && state.canStartNewParse(customRoles.size),
                    onClick = {
                        val submittedRoleName = state.roleNameInput.trim()
                        val submittedJd = state.jdInput.trim()
                        busy = true
                        error = null
                        statusNotice = null
                        state = state.onPreviewStarted()
                        scope.launch {
                            try {
                                val parsed = api.previewCustomRole(
                                    token = token,
                                    roleName = submittedRoleName,
                                    jdText = submittedJd,
                                )
                                state = state.onPreviewSucceeded(
                                    parsed = parsed,
                                    submittedRoleName = submittedRoleName,
                                    submittedJd = submittedJd,
                                )
                            } catch (failure: CareerPilotApiException) {
                                state = state.onPreviewFailed()
                                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        state.preview?.let { parsed ->
            SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("确认岗位与 4 项核心能力", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (parsed.summary.isNotBlank()) {
                        Text(
                            parsed.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    if (parsed.jdHighlights.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            parsed.jdHighlights.forEach { tag ->
                                StatusBadge(tag, BadgeTone.PRIMARY)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = state.editableRoleName,
                        onValueChange = { raw -> state = state.onEditableRoleNameChanged(raw) },
                        label = { Text("最终岗位名称") },
                        singleLine = true,
                        enabled = !busy,
                        shape = fieldShape,
                        colors = textColors,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    state.editableSkills.forEachIndexed { idx, skill ->
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = skill.name,
                                    onValueChange = { nextName ->
                                        val nextSkills = state.editableSkills.mapIndexed { i, item ->
                                            if (i == idx) item.copy(name = nextName.take(60)) else item
                                        }
                                        state = state.onEditableSkillsChanged(nextSkills)
                                    },
                                    label = { Text("能力项 ${idx + 1}") },
                                    singleLine = true,
                                    enabled = !busy,
                                    shape = RoundedCornerShape(10.dp),
                                    colors = textColors,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (skill.rationale.isNotBlank()) {
                                    Text(
                                        skill.rationale,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("目标：", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                                    listOf(0.7, 0.8, 0.9).forEach { target ->
                                        val selected = kotlin.math.abs(skill.targetMastery - target) < 0.03
                                        Surface(
                                            onClick = {
                                                if (!busy) {
                                                    val nextSkills = state.editableSkills.mapIndexed { i, item ->
                                                        if (i == idx) item.copy(targetMastery = target) else item
                                                    }
                                                    state = state.onEditableSkillsChanged(nextSkills)
                                                }
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (selected) scheme.primary else cp.cardSurface,
                                            border = BorderStroke(1.dp, if (selected) scheme.primary else cp.cardBorder),
                                        ) {
                                            Text(
                                                text = formatPercent(target),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (selected) scheme.onPrimary else scheme.onSurface,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val canSubmitNow = state.canSubmitCreate(customRoles.size, userScope)
                    PrimaryGradientButton(
                        text = when {
                            busy -> "正在创建题库与大纲…"
                            isQuotaFull && state.hasPendingCreateRetry() && state.matchesPendingCreatePayload(userScope) ->
                                "原样重试未确认创建"
                            isQuotaFull ->
                                "已达 5 个上限，仅支持原样重试"
                            else -> "确认创建并切换"
                        },
                        enabled = !busy && pendingCleanupNotice == null && canSubmitNow,
                        onClick = {
                            val prepared = state.prepareCreateSubmit(
                                customRoleCount = customRoles.size,
                                userScope = userScope,
                                switchProfile = true,
                            ) ?: return@PrimaryGradientButton
                            val (nextState, idemKey) = prepared
                            val submittedRoleName = nextState.editableRoleName.trim()
                            val submittedJd = nextState.previewedJdInput.orEmpty()
                            val submittedSkills = nextState.editableSkills.map { it.copy(name = it.name.trim()) }
                            when (val persisted = persistCustomRoleBeforeCreate(pendingStore, userScope, nextState)) {
                                is PendingPersistResult.Failed -> {
                                    error = persisted.message
                                    return@PrimaryGradientButton
                                }
                                PendingPersistResult.Saved -> Unit
                            }
                            state = nextState
                            busy = true
                            error = null
                            statusNotice = null
                            scope.launch {
                                try {
                                    val created = api.createCustomRole(
                                        token = token,
                                        roleName = submittedRoleName,
                                        jdText = submittedJd,
                                        skills = submittedSkills,
                                        switchProfile = true,
                                        idempotencyKey = idemKey,
                                    )
                                    onRolesUpdated(mergeCreatedRole(roles, created.role))
                                    if (created.switchedProfile) {
                                        onApplySwitchedRole(created.role.id)
                                    }
                                    val succeeded = state.onCreateSucceeded(created)
                                    state = succeeded
                                    try {
                                        pendingStore.write(userScope, succeeded)
                                    } catch (_: IOException) {
                                        pendingCleanupSwitchedBack = created.switchedProfile
                                        pendingCleanupNotice =
                                            "岗位「${created.role.name}」已创建成功，但本机临时记录更新失败；请勿重复创建，正在核对岗位列表。"
                                    }
                                    syncRoleListAfterCreate(created)
                                } catch (failure: CareerPilotApiException) {
                                    val failed = state.onCreateFailed(failure.status)
                                    state = failed
                                    try {
                                        pendingStore.write(userScope, failed)
                                    } catch (_: IOException) {
                                    }
                                    if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        if (customRoles.isNotEmpty()) {
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("已创建的私有岗位（${customRoles.size}/5）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    customRoles.forEach { role ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(role.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (role.sourceType == "jd_import") "来源于招聘 JD" else "自定义建模",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                            if (role.id == currentRoleId) {
                                StatusBadge("当前使用", BadgeTone.PRIMARY)
                            } else {
                                TextButton(
                                    enabled = !busy,
                                    onClick = { pendingDeleteRole = role },
                                ) {
                                    Text("删除", color = scheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDeleteRole?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!busy) pendingDeleteRole = null },
            title = { Text("确认删除私有岗位？") },
            text = {
                Text(
                    "确定要删除「${target.name}」吗？\n\n" +
                        "删除后将永久清除该岗位下的训练计划、诊断与实战作答、错题本、能力画像变化及助教对话记录，且不可恢复。",
                )
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { pendingDeleteRole = null },
                ) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        pendingDeleteRole = null
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                api.deleteCustomRole(token, target.id)
                                onRolesUpdated(removeDeletedRole(roles, target.id))
                                deleteSyncState = null
                                try {
                                    val updated = api.roles(token)
                                    onRolesUpdated(updated)
                                    statusNotice = "已删除私有岗位「${target.name}」。"
                                } catch (syncFailure: CareerPilotApiException) {
                                    if (syncFailure.status == 401) {
                                        onUnauthorized(syncFailure.message)
                                    } else {
                                        deleteSyncState = DeleteSyncState(
                                            deletedRoleId = target.id,
                                            deletedRoleName = target.name,
                                            confirmedDeleted = true,
                                            message = "岗位「${target.name}」已删除，列表刷新失败：${syncFailure.message}",
                                        )
                                    }
                                }
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) {
                                    onUnauthorized(failure.message)
                                } else if (failure.status == null) {
                                    try {
                                        val refreshed = api.roles(token)
                                        onRolesUpdated(refreshed)
                                        val (deleted, msg) = resolveDeleteTimeoutCheck(
                                            refreshed,
                                            target.id,
                                            target.name,
                                        )
                                        if (deleted) {
                                            deleteSyncState = null
                                            statusNotice = msg
                                        } else {
                                            error = msg
                                        }
                                    } catch (checkFailure: CareerPilotApiException) {
                                        if (checkFailure.status == 401) {
                                            onUnauthorized(checkFailure.message)
                                        } else {
                                            deleteSyncState = DeleteSyncState(
                                                deletedRoleId = target.id,
                                                deletedRoleName = target.name,
                                                confirmedDeleted = false,
                                                message = "删除请求超时，暂无法确认是否成功：${checkFailure.message}",
                                            )
                                        }
                                    }
                                } else {
                                    error = failure.message
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text("确认删除", color = scheme.error, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JdMatchScreen(
    api: CareerPilotApi,
    token: String,
    accountId: String,
    profile: LearningProfile,
    roleName: String,
    onPlanReplanned: () -> Unit,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val context = LocalContext.current
    val pendingStore = remember(context) { JdMatchPendingStore(context.applicationContext) }
    val scopeKey = remember(api.serverUrl, accountId, profile.roleId) {
        jdMatchScopeKey(api.serverUrl, accountId, profile.roleId)
    }
    val scope = rememberCoroutineScope()
    var uiState by rememberSaveable(scopeKey, stateSaver = jdMatchUiStateSaver(scopeKey)) {
        mutableStateOf(pendingStore.read(scopeKey, legacyScopeKey = legacyJdMatchTokenScopeKey(token, profile.roleId)))
    }
    var busy by remember { mutableStateOf(false) }

    BackHandler(enabled = !busy, onBack = onBack)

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
        ScreenHeader(
            title = "导入 JD 匹配当前岗位",
            subtitle = "目标岗位：$roleName · 对比能力差距并按优先项重排计划",
            onBack = onBack,
            backEnabled = !busy,
        )

        uiState.error?.let { ErrorBanner(it, onDismiss = { uiState = uiState.copy(error = null) }) }
        if (uiState.pendingCleanupAfterSuccess) {
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = cp.warningContainer,
                borderColor = cp.warning.copy(alpha = 0.35f),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = uiState.expiredNotice
                            ?: "计划已按 JD 重排成功，但本机暂存记录清理失败。请先核对新版计划，切勿重复提交重排。",
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.onWarningContainer,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                when (clearPendingAfterSuccess { pendingStore.clear(scopeKey) }) {
                                    PendingPersistResult.Saved -> {
                                        uiState = uiState.copy(pendingCleanupAfterSuccess = false, expiredNotice = null)
                                        onPlanReplanned()
                                    }
                                    is PendingPersistResult.Failed -> {
                                        uiState = uiState.copy(
                                            expiredNotice = "本机暂存记录仍未能清理，请检查存储空间后重试（请勿重复重排）。",
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("重试清理本机记录")
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = onPlanReplanned,
                        ) {
                            Text("前往核对计划")
                        }
                    }
                }
            }
        } else {
            uiState.expiredNotice?.let { notice ->
                SurfaceCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = cp.warningContainer,
                    borderColor = cp.warning.copy(alpha = 0.35f),
                ) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = cp.onWarningContainer,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = uiState.jdInput,
                    onValueChange = { raw ->
                        val hadPending = !uiState.pendingReplanIdempotencyKey.isNullOrBlank()
                        val next = uiState.onJdChanged(raw)
                        uiState = next
                        if (hadPending) {
                            try {
                                pendingStore.write(scopeKey, next)
                            } catch (_: IOException) {
                            }
                        }
                    },
                    label = { Text("粘贴招聘 JD（至少 20 字）") },
                    placeholder = { Text("将心仪公司岗位的岗位职责与任职要求粘贴到这里…") },
                    supportingText = {
                        Text(
                            text = if (uiState.jdTruncatedWarning) {
                                "已超出 $MAX_JD_LENGTH 字上限，已自动截断，仅分析前 $MAX_JD_LENGTH 字（${uiState.jdInput.length}/$MAX_JD_LENGTH）"
                            } else {
                                "${uiState.jdInput.length} / $MAX_JD_LENGTH 字"
                            },
                            color = if (uiState.jdTruncatedWarning) cp.warning else scheme.onSurfaceVariant,
                        )
                    },
                    minLines = 5,
                    maxLines = 10,
                    enabled = !busy && !uiState.pendingCleanupAfterSuccess,
                    shape = RoundedCornerShape(14.dp),
                    colors = cpTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )

                PrimaryGradientButton(
                    text = if (busy && uiState.result == null) "正在调用 DeepSeek 分析差距…" else "AI 分析能力差距",
                    enabled = !busy && uiState.canAnalyze(),
                    onClick = {
                        val trimmedJd = uiState.jdInput.trim()
                        busy = true
                        uiState = uiState.copy(error = null, expiredNotice = null)
                        scope.launch {
                            try {
                                val parsed = api.matchJobDescription(
                                    token = token,
                                    roleId = profile.roleId,
                                    jdText = trimmedJd,
                                    applyReplan = false,
                                )
                                val next = uiState.onAnalyzeSucceeded(parsed, trimmedJd)
                                uiState = next
                                try {
                                    pendingStore.write(scopeKey, next)
                                } catch (_: IOException) {
                                }
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) {
                                    onUnauthorized(failure.message)
                                } else {
                                    uiState = uiState.copy(error = failure.message)
                                }
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        uiState.result?.let { match ->
            SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("岗位匹配评估", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (match.recommendedFocus.isNotBlank()) {
                                Text(
                                    "优先方向：${match.recommendedFocus}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.primary,
                                )
                            }
                        }
                        StatusBadge("${match.overallMatchScore}%", BadgeTone.PRIMARY, showDot = true)
                    }

                    if (match.summary.isNotBlank()) {
                        Text(match.summary, style = MaterialTheme.typography.bodyMedium)
                    }

                    match.skillGaps.forEach { gap ->
                        val (priorityLabel, tone) = when (gap.jdPriority) {
                            "high" -> "高优先" to BadgeTone.WARNING
                            "medium" -> "中优先" to BadgeTone.PRIMARY
                            else -> "常规" to BadgeTone.NEUTRAL
                        }
                        Surface(
                            color = cp.subtleSurface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, cp.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        gap.skillName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    StatusBadge(priorityLabel, tone)
                                }
                                Text(
                                    "当前掌握度 ${formatPercent(gap.currentScore)} / 目标 ${formatPercent(gap.targetMastery)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                                if (gap.matchedPoints.isNotEmpty()) {
                                    Text(
                                        "已匹配：${gap.matchedPoints.joinToString("；")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cp.success,
                                    )
                                }
                                if (gap.gapPoints.isNotEmpty()) {
                                    Text(
                                        "需补齐：${gap.gapPoints.joinToString("；")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    PrimaryGradientButton(
                        text = if (busy) "正在重排 7 天计划…" else "按 JD 差距重排 7 天计划",
                        enabled = !busy && uiState.canReplan(),
                        onClick = {
                            val submittedJd = uiState.analyzedJdText ?: uiState.jdInput.trim()
                            val effectiveMinutes = uiState.pendingReplanDailyMinutes ?: profile.dailyMinutes
                            val replanSig = jdReplanPayloadSignature(
                                roleId = profile.roleId,
                                analysisId = match.analysisId,
                                dailyMinutes = effectiveMinutes,
                                jdText = submittedJd,
                            )
                            val (nextState, replanIdemKey) = uiState.ensureReplanIdempotencyKey(
                                replanSig,
                                dailyMinutes = effectiveMinutes,
                            )
                            val persisted = nextState.copy(error = null, expiredNotice = null)
                            when (val saveResult = persistJdReplanBeforeSubmit(pendingStore, scopeKey, persisted)) {
                                is PendingPersistResult.Failed -> {
                                    uiState = uiState.copy(error = saveResult.message)
                                    return@PrimaryGradientButton
                                }
                                PendingPersistResult.Saved -> Unit
                            }
                            uiState = persisted
                            busy = true
                            scope.launch {
                                try {
                                    api.matchJobDescription(
                                        token = token,
                                        roleId = profile.roleId,
                                        jdText = submittedJd,
                                        applyReplan = true,
                                        dailyMinutes = effectiveMinutes,
                                        analysisId = match.analysisId,
                                        idempotencyKey = replanIdemKey,
                                    )
                                    val cleared = uiState.onReplanSucceeded(cleanupFailed = false)
                                    when (clearPendingAfterSuccess { pendingStore.write(scopeKey, cleared) }) {
                                        PendingPersistResult.Saved -> {
                                            uiState = cleared
                                            onPlanReplanned()
                                        }
                                        is PendingPersistResult.Failed -> {
                                            uiState = uiState.onReplanSucceeded(cleanupFailed = true)
                                        }
                                    }
                                } catch (failure: CareerPilotApiException) {
                                    if (failure.status == 401) {
                                        onUnauthorized(failure.message)
                                    } else {
                                        val failed = uiState.onReplanFailed(
                                            status = failure.status,
                                            errorCode = failure.errorCode,
                                            message = failure.message,
                                        )
                                        uiState = failed
                                        try {
                                            pendingStore.write(scopeKey, failed)
                                        } catch (_: IOException) {
                                        }
                                    }
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
