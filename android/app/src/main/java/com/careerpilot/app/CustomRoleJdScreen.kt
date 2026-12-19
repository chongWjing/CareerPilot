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
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal fun customRoleUserScope(token: String): String =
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

internal data class CustomRoleCreatorState(
    val roleNameInput: String = "",
    val jdInput: String = "",
    val preview: CustomRolePreviewResult? = null,
    val previewedRoleNameInput: String? = null,
    val previewedJdInput: String? = null,
    val editableRoleName: String = "",
    val editableSkills: List<CustomSkillDraft> = emptyList(),
    val invalidationNotice: String? = null,
    val pendingCreateIdempotencyKey: String? = null,
    val pendingCreatePayloadSignature: String? = null,
    val pendingSyncResult: CustomRoleCreateResult? = null,
    val syncError: String? = null,
) {
    fun canSubmitCreate(): Boolean {
        return preview != null &&
            roleNameInput.trim() == previewedRoleNameInput &&
            jdInput.trim() == previewedJdInput &&
            editableRoleName.isNotBlank() &&
            editableSkills.size in 3..6 &&
            editableSkills.all { it.name.isNotBlank() }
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
        val next = raw.take(8000)
        val trimmed = next.trim()
        val invalidated = preview != null && trimmed != previewedJdInput
        return if (invalidated) {
            copy(
                jdInput = next,
                preview = null,
                previewedRoleNameInput = null,
                previewedJdInput = null,
                editableRoleName = "",
                editableSkills = emptyList(),
                invalidationNotice = "招聘 JD 已变更，旧能力预览已失效，请重新 AI 解析后再创建。",
            )
        } else {
            copy(jdInput = next)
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
        val existing = pendingCreateIdempotencyKey
        if (!existing.isNullOrBlank() && pendingCreatePayloadSignature == payloadSignature) {
            return this to existing
        }
        val created = generator()
        return copy(
            pendingCreateIdempotencyKey = created,
            pendingCreatePayloadSignature = payloadSignature,
        ) to created
    }

    fun onCreateFailed(status: Int?): CustomRoleCreatorState {
        val keepKey = status == null || status >= 500
        return if (keepKey) {
            this
        } else {
            copy(
                pendingCreateIdempotencyKey = null,
                pendingCreatePayloadSignature = null,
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
            pendingSyncResult = pendingSyncResult,
            syncError = root.optString("sync_error", "").takeIf { it.isNotBlank() && !root.isNull("sync_error") },
        )
    } catch (_: JSONException) {
        CustomRoleCreatorState()
    }
}

private class CustomRolePendingStore(context: Context) {
    private val prefs = context.getSharedPreferences("careerpilot_custom_role_pending", Context.MODE_PRIVATE)

    fun read(expectedUserScope: String): CustomRoleCreatorState =
        decodeCustomRoleCreatorState(prefs.getString(KEY_SNAPSHOT, null), expectedUserScope)

    fun write(userScope: String, state: CustomRoleCreatorState) {
        val hasRecoveryState = !state.pendingCreateIdempotencyKey.isNullOrBlank() || state.pendingSyncResult != null
        if (!hasRecoveryState) {
            clear()
            return
        }
        prefs.edit().putString(KEY_SNAPSHOT, encodeCustomRoleCreatorState(state, userScope)).commit()
    }

    fun clear() {
        prefs.edit().remove(KEY_SNAPSHOT).commit()
    }

    private companion object {
        const val KEY_SNAPSHOT = "snapshot"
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
    roles: List<RoleSummary>,
    currentRoleId: String,
    onRolesUpdated: (List<RoleSummary>) -> Unit,
    onApplySwitchedRole: (String) -> Unit,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val context = LocalContext.current
    val pendingStore = remember(context) { CustomRolePendingStore(context.applicationContext) }
    val userScope = remember(token) { customRoleUserScope(token) }
    val scope = rememberCoroutineScope()
    var state by rememberSaveable(userScope, stateSaver = customRoleCreatorStateSaver(userScope)) {
        mutableStateOf(pendingStore.read(userScope))
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var pendingDeleteRole by remember { mutableStateOf<RoleSummary?>(null) }

    BackHandler(enabled = !busy, onBack = onBack)

    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    val fieldShape = RoundedCornerShape(14.dp)
    val textColors = cpTextFieldColors()

    suspend fun syncRoleListAfterCreate(created: CustomRoleCreateResult) {
        try {
            val updatedRoles = api.roles(token)
            onRolesUpdated(updatedRoles)
            val synced = state.onRoleListSyncSucceeded()
            state = synced
            pendingStore.write(userScope, synced)
            if (created.switchedProfile) {
                onBack()
            } else {
                statusNotice = "已创建「${created.role.name}」，生成 ${created.questionCount} 道初始题与学习大纲。"
            }
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
            } else {
                val failedSync = state.onRoleListSyncFailed(failure.message)
                state = failedSync
                pendingStore.write(userScope, failedSync)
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
                                pendingStore.write(userScope, cleared)
                                onBack()
                            },
                        ) {
                            Text("直接返回")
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
                    } else {
                        "AI 解析能力模型"
                    },
                    enabled = !busy && (state.roleNameInput.isNotBlank() || state.jdInput.isNotBlank()),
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

                    PrimaryGradientButton(
                        text = if (busy) "正在创建题库与大纲…" else "确认创建并切换",
                        enabled = !busy && state.canSubmitCreate(),
                        onClick = {
                            val submittedRoleName = state.editableRoleName.trim()
                            val submittedJd = state.previewedJdInput.orEmpty()
                            val submittedSkills = state.editableSkills.map { it.copy(name = it.name.trim()) }
                            val payloadSignature = customRoleCreatePayloadSignature(
                                userScope = userScope,
                                roleName = submittedRoleName,
                                jdText = submittedJd,
                                skills = submittedSkills,
                                switchProfile = true,
                            )
                            val (nextState, idemKey) = state.ensureCreateIdempotencyKey(payloadSignature)
                            state = nextState
                            pendingStore.write(userScope, nextState)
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
                                    pendingStore.write(userScope, succeeded)
                                    syncRoleListAfterCreate(created)
                                } catch (failure: CareerPilotApiException) {
                                    val failed = state.onCreateFailed(failure.status)
                                    state = failed
                                    pendingStore.write(userScope, failed)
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

        val customRoles = roles.filter { it.isCustom }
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
                                val updated = api.roles(token)
                                onRolesUpdated(updated)
                                statusNotice = "已删除私有岗位「${target.name}」。"
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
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
    profile: LearningProfile,
    roleName: String,
    onPlanReplanned: () -> Unit,
    onBack: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var jdInput by rememberSaveable { mutableStateOf("") }
    var analyzedJdText by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<JdMatchResult?>(null) }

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

        error?.let { ErrorBanner(it, onDismiss = { error = null }) }

        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = jdInput,
                    onValueChange = { raw ->
                        val next = raw.take(8000)
                        jdInput = next
                        if (result != null && next.trim() != analyzedJdText) {
                            result = null
                        }
                    },
                    label = { Text("粘贴招聘 JD（至少 20 字）") },
                    placeholder = { Text("将心仪公司岗位的岗位职责与任职要求粘贴到这里…") },
                    minLines = 5,
                    maxLines = 10,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = cpTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )

                PrimaryGradientButton(
                    text = if (busy && result == null) "正在调用 DeepSeek 分析差距…" else "AI 分析能力差距",
                    enabled = !busy && jdInput.trim().length >= 20,
                    onClick = {
                        val trimmedJd = jdInput.trim()
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                val parsed = api.matchJobDescription(
                                    token = token,
                                    roleId = profile.roleId,
                                    jdText = trimmedJd,
                                    applyReplan = false,
                                )
                                analyzedJdText = trimmedJd
                                result = parsed
                            } catch (failure: CareerPilotApiException) {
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

        result?.let { match ->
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
                        enabled = !busy && jdInput.trim().length >= 20 && jdInput.trim() == analyzedJdText,
                        onClick = {
                            busy = true
                            error = null
                            scope.launch {
                                try {
                                    api.matchJobDescription(
                                        token = token,
                                        roleId = profile.roleId,
                                        jdText = analyzedJdText ?: jdInput.trim(),
                                        applyReplan = true,
                                        dailyMinutes = profile.dailyMinutes,
                                        analysisId = match.analysisId,
                                    )
                                    onPlanReplanned()
                                } catch (failure: CareerPilotApiException) {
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
    }
}
