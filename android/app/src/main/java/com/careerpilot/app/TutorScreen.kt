package com.careerpilot.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TutorScreen(
    api: CareerPilotApi,
    token: String,
    profile: LearningProfile,
    roleName: String,
    requestedPrompt: String? = null,
    onPromptConsumed: () -> Unit = {},
    onUnauthorized: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var conversations by remember { mutableStateOf<List<TutorConversation>>(emptyList()) }
    var activeConversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var messages by remember { mutableStateOf<List<TutorMessage>>(emptyList()) }
    var convReloadKey by remember { mutableIntStateOf(0) }
    var msgReloadKey by remember { mutableIntStateOf(0) }

    var loadingConvs by remember { mutableStateOf(true) }
    var loadingMessages by remember { mutableStateOf(false) }
    var creatingConv by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var inputText by rememberSaveable { mutableStateOf("") }
    var promptBridgeNotice by rememberSaveable { mutableStateOf<String?>(null) }
    var tutorContext by remember(profile.roleId) { mutableStateOf<TutorContextSummary?>(null) }
    var lastFailedPrompt by rememberSaveable { mutableStateOf<String?>(null) }
    var streamJob by remember { mutableStateOf<Job?>(null) }
    var streaming by remember { mutableStateOf(false) }
    var activeCitation by remember { mutableStateOf<CitationItem?>(null) }

    LaunchedEffect(requestedPrompt) {
        val incoming = requestedPrompt?.trim().orEmpty()
        if (incoming.isNotEmpty()) {
            inputText = incoming.take(1500)
            promptBridgeNotice = "已带入错题补救问题，点击右下角发送即可结合岗位资料讲解。"
            onPromptConsumed()
        }
    }

    suspend fun syncMessages(convId: String): List<TutorMessage> {
        val fetched = api.getMessages(token, convId)
        messages = fetched
        return fetched
    }

    LaunchedEffect(profile.roleId, convReloadKey) {
        loadingConvs = true
        error = null
        tutorContext = runCatching { api.tutorContext(token, profile.roleId) }.getOrNull()
        try {
            val list = api.listConversations(token)
            conversations = list
            val active = activeConversationId
            if (active == null || list.none { it.id == active }) {
                activeConversationId = list.firstOrNull()?.id
            }
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            error = failure.message
        } finally {
            loadingConvs = false
        }
    }

    LaunchedEffect(activeConversationId, msgReloadKey) {
        val convId = activeConversationId
        if (convId == null) {
            messages = emptyList()
            return@LaunchedEffect
        }
        loadingMessages = true
        error = null
        try {
            syncMessages(convId)
        } catch (failure: CareerPilotApiException) {
            if (failure.status == 401) {
                onUnauthorized(failure.message)
                return@LaunchedEffect
            }
            error = failure.message
        } finally {
            loadingMessages = false
        }
    }

    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
        if (messages.isNotEmpty()) {
            try {
                listState.scrollToItem(messages.lastIndex)
            } catch (_: Exception) {
            }
        }
    }

    fun startNewConversation(initialTitle: String? = null) {
        if (streaming || creatingConv) return
        creatingConv = true
        error = null
        scope.launch {
            try {
                val created = api.createConversation(
                    token = token,
                    roleId = profile.roleId,
                    title = initialTitle ?: "$roleName 助教对话",
                )
                conversations = listOf(created) + conversations
                activeConversationId = created.id
                messages = emptyList()
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) onUnauthorized(failure.message) else error = failure.message
            } finally {
                creatingConv = false
            }
        }
    }

    fun sendQuestion(rawQuestion: String) {
        val question = rawQuestion.trim()
        if (question.isEmpty() || streaming) return
        error = null
        promptBridgeNotice = null
        lastFailedPrompt = null
        inputText = ""

        val clientMessageId = UUID.randomUUID().toString()
        val placeholderAssistantId = "stream-$clientMessageId"

        streamJob = scope.launch {
            streaming = true
            var convId = activeConversationId
            try {
                if (convId == null) {
                    val created = api.createConversation(
                        token = token,
                        roleId = profile.roleId,
                        title = question.take(24),
                    )
                    conversations = listOf(created) + conversations
                    activeConversationId = created.id
                    convId = created.id
                }

                val userMsg = TutorMessage(
                    id = "local-u-$clientMessageId",
                    conversationId = convId,
                    clientMessageId = clientMessageId,
                    role = "user",
                    content = question,
                    citations = emptyList(),
                    retrievalMode = null,
                    status = "completed",
                    errorDetail = null,
                    createdAt = "",
                )
                val assistantDraft = TutorMessage(
                    id = placeholderAssistantId,
                    conversationId = convId,
                    clientMessageId = clientMessageId,
                    role = "assistant",
                    content = "",
                    citations = emptyList(),
                    retrievalMode = null,
                    status = "streaming",
                    errorDetail = null,
                    createdAt = "",
                )
                messages = messages + userMsg + assistantDraft

                var receivedTerminal = false
                var bufferText = ""
                var metaCitations: List<CitationItem> = emptyList()
                var retrievalMode: String? = null
                var serverMessageId = placeholderAssistantId

                fun updateAssistantDraft(
                    status: String = "streaming",
                    citations: List<CitationItem> = metaCitations,
                    errDetail: String? = null,
                ) {
                    messages = messages.map { msg ->
                        if (msg.id == placeholderAssistantId || msg.id == serverMessageId) {
                            msg.copy(
                                id = serverMessageId,
                                content = bufferText,
                                citations = citations,
                                retrievalMode = retrievalMode,
                                status = status,
                                errorDetail = errDetail,
                            )
                        } else {
                            msg
                        }
                    }
                }

                api.streamTutorMessage(token, convId, clientMessageId, question).collect { ev ->
                    when (ev) {
                        is TutorStreamEvent.Meta -> {
                            if (ev.messageId.isNotBlank()) serverMessageId = ev.messageId
                            retrievalMode = ev.retrievalMode
                            metaCitations = ev.citations
                            updateAssistantDraft()
                        }
                        is TutorStreamEvent.Delta -> {
                            bufferText += ev.text
                            updateAssistantDraft()
                        }
                        is TutorStreamEvent.Done -> {
                            receivedTerminal = true
                            val finalCitations = ev.citations.ifEmpty { metaCitations }
                            updateAssistantDraft(status = ev.status.ifBlank { "completed" }, citations = finalCitations)
                            try {
                                syncMessages(convId)
                            } catch (failure: CareerPilotApiException) {
                                if (failure.status == 401) throw failure
                            }
                        }
                        is TutorStreamEvent.Error -> {
                            receivedTerminal = true
                            lastFailedPrompt = question
                            updateAssistantDraft(status = "failed", errDetail = ev.message)
                            error = ev.message
                        }
                    }
                }

                if (!receivedTerminal) {
                    val synced = runCatching { syncMessages(convId) }.getOrNull()
                    val persisted = synced?.firstOrNull {
                        it.clientMessageId == clientMessageId && it.role == "assistant"
                    }
                    if (persisted == null || persisted.status != "completed") {
                        lastFailedPrompt = question
                        if (synced == null) {
                            updateAssistantDraft(
                                status = "interrupted",
                                errDetail = "流式响应意外中断，点击「同步历史」或重试",
                            )
                        }
                        error = "流式回复中断，请同步历史确认或重试"
                    }
                }
            } catch (cancel: CancellationException) {
                messages = messages.map { msg ->
                    if (msg.status == "streaming") {
                        msg.copy(status = "interrupted", errorDetail = "已停止生成，可点击同步历史核对")
                    } else {
                        msg
                    }
                }
                throw cancel
            } catch (failure: CareerPilotApiException) {
                if (failure.status == 401) {
                    onUnauthorized(failure.message)
                    return@launch
                }
                val targetConvId = convId
                if (failure.status == 409 && targetConvId != null) {
                    runCatching { syncMessages(targetConvId) }.onFailure { err ->
                        error = err.message ?: failure.message
                    }
                } else {
                    lastFailedPrompt = question
                    if (targetConvId != null) {
                        val synced = runCatching { syncMessages(targetConvId) }.getOrNull()
                        val completed = synced?.any {
                            it.clientMessageId == clientMessageId && it.role == "assistant" && it.status == "completed"
                        } == true
                        if (!completed) {
                            messages = messages.map { msg ->
                                if (msg.status == "streaming") {
                                    msg.copy(status = "interrupted", errorDetail = failure.message)
                                } else {
                                    msg
                                }
                            }
                            error = failure.message
                        }
                    } else {
                        error = failure.message
                    }
                }
            } finally {
                streaming = false
                streamJob = null
            }
        }
    }

    activeCitation?.let { citation ->
        SourceChunkDialog(
            api = api,
            token = token,
            citation = citation,
            onUnauthorized = onUnauthorized,
            onDismiss = { activeCitation = null },
        )
    }

    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TactileIconBadge(
                        drawableRes = R.drawable.cp_icon_agents,
                        size = 44.dp,
                        cornerRadius = 13.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("AI 助教", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(
                            "基于 $roleName 知识库检索与引用问答",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    enabled = !streaming && activeConversationId != null,
                    onClick = { msgReloadKey++ },
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "同步历史")
                }
                OutlinedButton(
                    enabled = !streaming && !creatingConv,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, cp.cardBorder),
                    onClick = { startNewConversation() },
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("新对话")
                }
            }

            if (conversations.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(conversations, key = { it.id }) { conv ->
                        FilterChip(
                            selected = conv.id == activeConversationId,
                            shape = CircleShape,
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = scheme.primaryContainer,
                                selectedLabelColor = scheme.onPrimaryContainer,
                            ),
                            onClick = {
                                if (!streaming) activeConversationId = conv.id
                            },
                            label = {
                                Text(conv.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                        )
                    }
                }
            }

            if (loadingConvs || loadingMessages || creatingConv) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            error?.let { msg ->
                ErrorBanner(
                    message = msg,
                    onRetry = if (lastFailedPrompt != null && !streaming) {
                        { val retryText = lastFailedPrompt!!; sendQuestion(retryText) }
                    } else if (activeConversationId != null) {
                        { msgReloadKey++ }
                    } else {
                        { convReloadKey++ }
                    },
                    onDismiss = { error = null },
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (messages.isEmpty() && !loadingMessages) {
                item {
                    SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(168.dp),
                                shape = RoundedCornerShape(14.dp),
                                color = cp.subtleSurface,
                                border = BorderStroke(1.dp, cp.cardBorder),
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.cp_tutor_art),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                StatusBadge("RAG 引用溯源", BadgeTone.PRIMARY, showDot = true)
                                StatusBadge(roleName, BadgeTone.NEUTRAL)
                                val hasMemory = tutorContext?.let {
                                    it.weakSkills.isNotEmpty() || it.dueMistakeCount > 0 || it.nextTaskTitle != null
                                } == true
                                if (hasMemory) {
                                    StatusBadge("学习者记忆已接入", BadgeTone.SUCCESS)
                                }
                            }
                            Text(
                                "向 AI 助教提问岗位知识",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "回答基于当前岗位资料检索生成并附带可点击原文出处。若服务端未配置模型密钥将如实提示。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                            )
                            tutorContext?.let { ctx ->
                                val memoryBits = buildList {
                                    if (ctx.weakSkills.isNotEmpty()) {
                                        add("薄弱项：${ctx.weakSkills.joinToString("、") { it.skillName }}")
                                    }
                                    if (ctx.dueMistakeCount > 0) {
                                        add("FSRS 待复训：${ctx.dueMistakeCount} 题")
                                    }
                                    ctx.nextTaskTitle?.let { add("当前任务：$it") }
                                }
                                if (memoryBits.isNotEmpty()) {
                                    Surface(
                                        color = cp.subtleSurface,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            memoryBits.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                            modifier = Modifier.padding(10.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Text(
                        "个性化引导问题（点击直接提问）：",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                    )
                }
                val defaultRolePrompts = if (profile.roleId.contains("eval") || profile.roleId.contains("llm")) {
                    listOf(
                        "如何设计覆盖幻觉、拒答边界和推理鲁棒性的大模型评测集？",
                        "模型对比实验中，如何减少人工与 LLM-as-a-Judge 的评分偏误？",
                    )
                } else {
                    listOf(
                        "如何把业务场景拆解为可验证的 AI 产品验收条件？",
                        "上线后一次解决率和引用有效性同时下降应该先查什么？",
                    )
                }
                val suggestions = tutorContext?.suggestedPrompts?.takeIf { it.isNotEmpty() } ?: defaultRolePrompts
                items(suggestions) { sample ->
                    Surface(
                        onClick = { sendQuestion(sample) },
                        enabled = !streaming,
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.surface,
                        border = BorderStroke(1.dp, cp.cardBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                color = scheme.primaryContainer,
                                shape = CircleShape,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = CareerPilotIcons.Sparkles,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                text = sample,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = CareerPilotIcons.ChevronRight,
                                contentDescription = null,
                                tint = scheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            } else {
                items(messages, key = { it.id.ifBlank { "${it.role}_${it.clientMessageId}_${it.content.hashCode()}" } }) { msg ->
                    val isUser = msg.role == "user"
                    if (isUser) {
                        val bubbleShape = RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 48.dp),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Surface(
                                shape = bubbleShape,
                                color = Color.Transparent,
                                contentColor = Color.White,
                                shadowElevation = if (isSystemInDarkTheme()) 0.dp else 2.dp,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .background(
                                            Brush.linearGradient(
                                                listOf(cp.primaryGradientStart, cp.primaryGradientEnd),
                                            ),
                                            bubbleShape,
                                        )
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        "我",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.82f),
                                    )
                                    Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    } else {
                        SurfaceCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        TactileIconBadge(
                                            drawableRes = R.drawable.cp_icon_agents,
                                            size = 26.dp,
                                            cornerRadius = 8.dp,
                                        )
                                        Text(
                                            "AI 助教",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        msg.retrievalMode?.let { mode ->
                                            StatusBadge("检索：$mode", BadgeTone.NEUTRAL)
                                        }
                                        if (msg.status != "completed") {
                                            val label = when (msg.status) {
                                                "streaming" -> "生成中…"
                                                "interrupted" -> "已中断"
                                                "failed" -> "失败"
                                                else -> msg.status
                                            }
                                            val tone = when (msg.status) {
                                                "streaming" -> BadgeTone.PRIMARY
                                                "failed" -> BadgeTone.ERROR
                                                else -> BadgeTone.WARNING
                                            }
                                            StatusBadge(label, tone, showDot = true)
                                        }
                                    }
                                }

                                if (msg.content.isNotBlank()) {
                                    MarkdownLiteText(msg.content)
                                } else if (msg.status == "streaming") {
                                    Text(
                                        "正在检索资料并生成回答…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }

                                msg.errorDetail?.let { detail ->
                                    Surface(
                                        color = scheme.errorContainer,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onErrorContainer,
                                            modifier = Modifier.padding(10.dp),
                                        )
                                    }
                                }

                                if (msg.citations.isNotEmpty()) {
                                    CitationChipsRow(msg.citations, onSelect = { activeCitation = it })
                                }
                                if (msg.status == "interrupted" && activeConversationId != null && !streaming) {
                                    TextButton(onClick = { msgReloadKey++ }) {
                                        Text("同步服务端历史")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            promptBridgeNotice?.let { notice ->
                Surface(
                    color = cp.aiAccentContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = cp.onAiAccentContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { promptBridgeNotice = null }) {
                            Text("知道了")
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = cp.cardBorder)
            Surface(color = scheme.surface, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it.take(1500) },
                        placeholder = { Text("输入问题（支持多轮追问）…") },
                        maxLines = 4,
                        enabled = !streaming,
                        shape = RoundedCornerShape(24.dp),
                        colors = cpTextFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    if (streaming) {
                        FilledIconButton(
                            onClick = { streamJob?.cancel() },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = scheme.error,
                                contentColor = scheme.onError,
                            ),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "停止")
                        }
                    } else {
                        FilledIconButton(
                            enabled = inputText.isNotBlank() && !creatingConv,
                            onClick = { sendQuestion(inputText) },
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = scheme.primary,
                                contentColor = scheme.onPrimary,
                            ),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                        }
                    }
                }
            }
        }
    }
}
