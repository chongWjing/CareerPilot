package com.careerpilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun TutorScreen(
    api: CareerPilotApi,
    token: String,
    profile: LearningProfile,
    roleName: String,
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
    var lastFailedPrompt by rememberSaveable { mutableStateOf<String?>(null) }
    var streamJob by remember { mutableStateOf<Job?>(null) }
    var streaming by remember { mutableStateOf(false) }
    var activeCitation by remember { mutableStateOf<CitationItem?>(null) }

    suspend fun syncMessages(convId: String): List<TutorMessage> {
        val fetched = api.getMessages(token, convId)
        messages = fetched
        return fetched
    }

    LaunchedEffect(profile.roleId, convReloadKey) {
        loadingConvs = true
        error = null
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

                // EOF without done/error: reconcile with server history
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
                // User clicked Stop: keep received partial output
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
                    // Duplicate client_message_id: reconcile history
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
                Column(modifier = Modifier.weight(1f)) {
                    Text("AI 助教", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "基于 $roleName 知识库检索与引用问答",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    enabled = !streaming && activeConversationId != null,
                    onClick = { msgReloadKey++ },
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "同步历史")
                }
                OutlinedButton(
                    enabled = !streaming && !creatingConv,
                    onClick = { startNewConversation() },
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("新对话")
                }
            }

            if (conversations.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(conversations, key = { it.id }) { conv ->
                        FilterChip(
                            selected = conv.id == activeConversationId,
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty() && !loadingMessages) {
                item {
                    EmptyStateCard(
                        title = "向 AI 助教提问岗位知识",
                        description = "回答基于当前岗位资料检索生成并附带可点击原文出处。若服务端未配置模型密钥将如实提示。",
                    )
                }
                item {
                    Text("示例问题（点击直接提问）：", style = MaterialTheme.typography.labelLarge)
                }
                val suggestions = listOf(
                    "如何把业务场景拆解为可验证的 AI 产品验收条件？",
                    "上线后一次解决率和引用有效性同时下降应该先查什么？",
                )
                items(suggestions) { sample ->
                    OutlinedButton(
                        enabled = !streaming,
                        onClick = { sendQuestion(sample) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(sample)
                    }
                }
            } else {
                items(messages, key = { it.id.ifBlank { "${it.role}_${it.clientMessageId}_${it.content.hashCode()}" } }) { msg ->
                    val isUser = msg.role == "user"
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isUser) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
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
                                    if (isUser) "我" else "AI 助教",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    msg.retrievalMode?.let { mode ->
                                        StatusBadge("检索：$mode", BadgeTone.NEUTRAL)
                                    }
                                    if (!isUser && msg.status != "completed") {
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
                                        StatusBadge(label, tone)
                                    }
                                }
                            }

                            if (msg.content.isNotBlank()) {
                                if (isUser) {
                                    Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                                } else {
                                    MarkdownLiteText(msg.content)
                                }
                            } else if (msg.status == "streaming") {
                                Text("正在检索资料并生成回答…", style = MaterialTheme.typography.bodySmall)
                            }

                            msg.errorDetail?.let { detail ->
                                Text(
                                    detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }

                            if (!isUser && msg.citations.isNotEmpty()) {
                                CitationChipsRow(msg.citations, onSelect = { activeCitation = it })
                            }
                            if (!isUser && msg.status == "interrupted" && activeConversationId != null && !streaming) {
                                TextButton(onClick = { msgReloadKey++ }) {
                                    Text("同步服务端历史")
                                }
                            }
                        }
                    }
                }
            }
        }

        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it.take(1500) },
                    placeholder = { Text("输入问题（支持多轮追问）…") },
                    maxLines = 4,
                    enabled = !streaming,
                    modifier = Modifier.weight(1f),
                )
                if (streaming) {
                    Button(onClick = { streamJob?.cancel() }) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Text("停止")
                    }
                } else {
                    Button(
                        enabled = inputText.isNotBlank() && !creatingConv,
                        onClick = { sendQuestion(inputText) },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                        Text("发送")
                    }
                }
            }
        }
    }
}
