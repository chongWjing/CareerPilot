package com.careerpilot.app

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class ApiParsingTest {

    @Test
    fun sseLineParser_parsesEventsCommentsMultilineDataAndLastEventId() {
        val parser = SseLineParser()

        // Heartbeat comment and empty line should emit nothing
        assertNull(parser.onLine(": keep-alive\r"))
        assertNull(parser.onLine(""))

        // First event with id, event, multi-line data
        assertNull(parser.onLine("id: 1"))
        assertNull(parser.onLine("event: progress"))
        assertNull(parser.onLine("data: {\"run_id\":\"r1\","))
        assertNull(parser.onLine("data: \"stage\":\"generating\"}"))
        val first = parser.onLine("")
        assertNotNull(first)
        assertEquals("1", first?.id)
        assertEquals("progress", first?.event)
        assertEquals("{\"run_id\":\"r1\",\n\"stage\":\"generating\"}", first?.data)
        assertEquals("1", parser.lastEventId)

        // Second event omits id -> lastEventId remains "1"
        assertNull(parser.onLine("event: delta"))
        assertNull(parser.onLine("data:{\"text\":\"hello\"}"))
        val second = parser.onLine("")
        assertNotNull(second)
        assertNull(second?.id)
        assertEquals("delta", second?.event)
        assertEquals("{\"text\":\"hello\"}", second?.data)
        assertEquals("1", parser.lastEventId)

        // Third event updates id and flushes on EOF finish()
        assertNull(parser.onLine("id: 2"))
        assertNull(parser.onLine("event: done"))
        assertNull(parser.onLine("data: {\"status\":\"published\"}"))
        val third = parser.finish()
        assertNotNull(third)
        assertEquals("2", third?.id)
        assertEquals("done", third?.event)
        assertEquals("2", parser.lastEventId)
    }

    @Test
    fun decodeMasteryResponse_parsesScoresConfidenceAndWeights() {
        val json = """
            {
              "role_id": "ai-product-manager",
              "items": [
                {
                  "skill_id": "requirements-discovery",
                  "skill_name": "场景与需求拆解",
                  "score": 0.65,
                  "target_mastery": 0.85,
                  "weight": 1.2,
                  "sample_count": 4,
                  "confidence": "medium",
                  "updated_at": "2026-12-09T01:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val result = decodeMasteryResponse(json)
        assertEquals("ai-product-manager", result.roleId)
        assertEquals(1, result.items.size)
        val item = result.items[0]
        assertEquals("requirements-discovery", item.skillId)
        assertEquals("场景与需求拆解", item.skillName)
        assertEquals(0.65, item.score, 0.001)
        assertEquals(0.85, item.targetMastery, 0.001)
        assertEquals(1.2, item.weight, 0.001)
        assertEquals(4, item.sampleCount)
        assertEquals("medium", item.confidence)
    }

    @Test
    fun decodeTrainingPlan_parsesV1FieldsAndTasks() {
        val json = JSONObject(
            """
            {
              "id": "plan-1",
              "role_id": "ai-product-manager",
              "version": 3,
              "daily_minutes": 60,
              "replan_reason": "阶段测验后优先补齐上线指标",
              "tasks": [
                {
                  "id": "task-1",
                  "day": 1,
                  "skill_id": "launch-metrics",
                  "skill_name": "上线指标",
                  "task_type": "practical_case",
                  "title": "设计灰度方案",
                  "activity": "结合知识库助理编写灰度门槛与回滚指标",
                  "minutes": 35,
                  "difficulty": "challenge",
                  "source_path": "knowledge/ai-product-manager/launch-metrics.md",
                  "status": "pending"
                },
                {
                  "id": "task-2",
                  "day": 2,
                  "skill_id": "ai-feature-design",
                  "skill_name": "AI 功能设计",
                  "task_type": "study",
                  "title": "不确定性呈现设计",
                  "activity": "阅读讲义并整理拒答边界",
                  "minutes": 25,
                  "difficulty": "basic",
                  "source_path": null,
                  "status": "completed"
                }
              ]
            }
            """.trimIndent(),
        )

        val plan = decodeTrainingPlan(json)
        assertEquals("plan-1", plan.id)
        assertEquals(3, plan.version)
        assertEquals(60, plan.dailyMinutes)
        assertEquals("阶段测验后优先补齐上线指标", plan.replanReason)
        assertEquals(2, plan.tasks.size)
        assertEquals("practical_case", plan.tasks[0].taskType)
        assertEquals("challenge", plan.tasks[0].difficulty)
        assertEquals("pending", plan.tasks[0].status)
        assertEquals("knowledge/ai-product-manager/launch-metrics.md", plan.tasks[0].sourcePath)
        assertNull(plan.tasks[1].sourcePath)
        assertEquals("completed", plan.tasks[1].status)
    }

    @Test
    fun decodePracticalCaseResult_parsesRubricBreakdownAndGradingMode() {
        val attemptJson = """
            {
              "id": "attempt-9",
              "role_id": "ai-product-manager",
              "kind": "practical_case",
              "task_id": "task-1",
              "status": "completed",
              "questions": [
                {
                  "id": "case-q1",
                  "skill_id": "launch-metrics",
                  "skill_name": "上线指标",
                  "difficulty": "medium",
                  "prompt": "分析引用有效性下降后的排查动作",
                  "rubric": [
                    {"criterion": "定位质量退化", "max_score": 5, "guidance": "不得判为受欢迎"}
                  ]
                }
              ],
              "result": {
                "total_score": 14.5,
                "max_score": 20,
                "grading_mode": "rule_pending_review",
                "rubric_breakdown": [
                  {"criterion": "定位质量退化", "score": 4.5, "max_score": 5, "comment": "准确指出质量退化"},
                  {"criterion": "灰度与回滚", "score": 3.0, "max_score": 5, "comment": "建议补充采样窗口"}
                ],
                "suggestions": [
                  "明确对比上线前人工基线",
                  "补充触发回滚的定量护栏"
                ]
              }
            }
        """.trimIndent()

        val attempt = decodeTrainingAttempt(attemptJson)
        assertEquals("practical_case", attempt.kind)
        assertEquals("completed", attempt.status)
        assertEquals(1, attempt.questions.size)
        assertEquals(1, attempt.questions[0].rubric.size)
        val result = attempt.result
        assertNotNull(result)
        assertEquals("rule_pending_review", result?.gradingMode)
        assertEquals(14.5, result?.totalScore ?: 0.0, 0.001)
        assertEquals(20.0, result?.maxScore ?: 0.0, 0.001)
        assertEquals(2, result?.rubricBreakdown?.size)
        assertEquals("准确指出质量退化", result?.rubricBreakdown?.get(0)?.comment)
        assertEquals(2, result?.suggestions?.size)
    }

    @Test
    fun decodeTutorEventsAndResource_parsesMetaDoneAndCitations() {
        val meta = decodeTutorMetaEvent(
            """
            {
              "conversation_id": "conv-1",
              "message_id": "msg-2",
              "client_message_id": "c-1",
              "retrieval_mode": "hybrid",
              "citations": [
                {
                  "id": "cit-1",
                  "citation_index": 1,
                  "chunk_id": 12,
                  "source_path": "knowledge/ai-product-manager/launch-metrics.md",
                  "title": "上线指标",
                  "heading": "指标分三层",
                  "start_line": 18,
                  "snippet": "护栏指标用于兜底安全线"
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("conv-1", meta.conversationId)
        assertEquals("msg-2", meta.messageId)
        assertEquals("hybrid", meta.retrievalMode)
        assertEquals(1, meta.citations.size)
        assertEquals(12, meta.citations[0].chunkId)

        val done = decodeTutorDoneEvent(
            """
            {
              "message_id": "msg-2",
              "status": "completed",
              "citations": [
                {
                  "citation_index": 1,
                  "chunk_id": 12,
                  "source_path": "knowledge/ai-product-manager/launch-metrics.md",
                  "title": "上线指标",
                  "heading": "指标分三层",
                  "start_line": 18,
                  "snippet": "护栏指标用于兜底安全线"
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("completed", done.status)
        assertEquals(1, done.citations.size)

        val resource = decodeLearningResourceDetail(
            """
            {
              "id": "res-7",
              "run_id": "run-7",
              "title": "上线指标讲义",
              "lecture_markdown": "# 指标分层\n正文内容",
              "case_guide_markdown": "## 实战步骤\n1. 先看驱动指标",
              "exercise_json": {"questions": [{"id": "ex-1", "prompt": "测试题"}]},
              "review_report": {"passed": true, "rework_count": 0},
              "published": true,
              "manual_review_note": null,
              "citations": [
                {
                  "id": "rc-1",
                  "citation_index": 1,
                  "chunk_id": 12,
                  "source_path": "knowledge/ai-product-manager/launch-metrics.md",
                  "title": "上线指标",
                  "heading": "北极星指标",
                  "start_line": 42,
                  "snippet": "不能只看会话量增长"
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("res-7", resource.id)
        assertTrue(resource.published)
        assertTrue(resource.lectureMarkdown.contains("指标分层"))
        assertTrue(resource.exerciseJsonText.contains("ex-1"))
        assertTrue(resource.reviewReportText.contains("passed"))
        assertNull(resource.manualReviewNote)
        assertEquals(1, resource.citations.size)
        assertEquals(42, resource.citations[0].startLine)
    }

    @Test
    fun parseApiError_supportsMessageAndFastApiDetailShapes() {
        val codeMsg = parseApiError(
            503,
            """{"code":"llm_not_configured","message":"模型密钥未配置，请设置 .env 中的 LLM_API_KEY"}""",
            "/runs",
            true,
        )
        assertEquals("模型密钥未配置，请设置 .env 中的 LLM_API_KEY", codeMsg.message)
        assertEquals("llm_not_configured", codeMsg.code)

        val detailString = parseApiError(409, """{"detail":"该诊断已经提交"}""", "/attempts/1/submit", true)
        assertEquals("该诊断已经提交", detailString.message)

        val conflictMsgId = parseApiError(
            409,
            """{"code":"duplicate_message","message":"消息已存在","message_id":"msg-88"}""",
            "/conversations/1/messages",
            true,
        )
        assertEquals("msg-88", conflictMsgId.messageId)

        val validationArr = parseApiError(
            422,
            """{"detail":[{"loc":["body","daily_minutes"],"msg":"Input should be <= 480"}]}""",
            "/plans/recalculate",
            true,
        )
        assertEquals("Input should be <= 480", validationArr.message)
    }

    @Test
    fun api_streamsRunAndTutorSseWithReconnectAndExecutesPatch() = runBlocking {
        val seenLastEventIds = mutableListOf<String?>()
        val seenMethods = mutableListOf<String>()
        val seenBodies = mutableListOf<String>()

        val serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            while (!serverSocket.isClosed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                client.use { sock ->
                    val input = BufferedInputStream(sock.getInputStream())
                    val requestLine = readLineAscii(input) ?: return@use
                    val parts = requestLine.split(' ')
                    val method = parts.getOrElse(0) { "" }
                    val path = parts.getOrElse(1) { "" }
                    seenMethods += method

                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = readLineAscii(input) ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] =
                                line.substring(colon + 1).trim()
                        }
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val reqBody = if (contentLength > 0) {
                        readExact(input, contentLength).toString(Charsets.UTF_8)
                    } else {
                        ""
                    }
                    seenBodies += reqBody

                    val (contentType, respBody) = when {
                        path.endsWith("/runs/run-1/events") -> {
                            val lastId = headers["last-event-id"]
                            seenLastEventIds += lastId
                            val sse = if (lastId == null) {
                                "id: 1\nevent: progress\ndata: {\"run_id\":\"run-1\",\"seq\":1,\"status\":\"running\",\"stage\":\"retrieving\"}\n\n"
                            } else {
                                "id: 1\nevent: progress\ndata: {\"run_id\":\"run-1\",\"seq\":1,\"status\":\"running\",\"stage\":\"retrieving\"}\n\n" +
                                    "id: 2\nevent: done\ndata: {\"run_id\":\"run-1\",\"seq\":2,\"status\":\"published\",\"stage\":\"done\",\"resource_id\":\"res-1\"}\n\n"
                            }
                            "text/event-stream; charset=utf-8" to sse
                        }
                        path.endsWith("/conversations/c-1/messages") -> {
                            val sse = "event: meta\ndata: {\"conversation_id\":\"c-1\",\"message_id\":\"m-1\",\"client_message_id\":\"cm-1\",\"retrieval_mode\":\"hybrid\",\"citations\":[]}\n\n" +
                                "event: delta\ndata: {\"text\":\"你好\"}\n\n" +
                                "event: delta\ndata: {\"text\":\"，请看引用\"}\n\n" +
                                "event: done\ndata: {\"message_id\":\"m-1\",\"status\":\"completed\",\"citations\":[]}\n\n"
                            "text/event-stream; charset=utf-8" to sse
                        }
                        path.endsWith("/tasks/t-1") -> {
                            "application/json; charset=utf-8" to """
                                {
                                  "id": "t-1",
                                  "day": 1,
                                  "skill_id": "s-1",
                                  "skill_name": "上线指标",
                                  "task_type": "quiz",
                                  "title": "阶段测验",
                                  "activity": "完成测验",
                                  "minutes": 20,
                                  "difficulty": "medium",
                                  "source_path": null,
                                  "status": "completed"
                                }
                            """.trimIndent()
                        }
                        else -> "application/json" to "{}"
                    }

                    val bodyBytes = respBody.toByteArray(Charsets.UTF_8)
                    val head = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: $contentType\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII)
                    sock.getOutputStream().apply {
                        write(head)
                        write(bodyBytes)
                        flush()
                    }
                }
            }
        }

        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")

            // 1. Run SSE drop + Last-Event-ID reconnect deduplication
            val firstPass = api.streamRunEvents("tok", "run-1", lastEventId = 0).toList()
            assertEquals(2, firstPass.size)
            assertEquals(1, (firstPass[0] as RunStreamEvent.Frame).event.seq)
            val firstEnd = firstPass[1] as RunStreamEvent.End
            assertEquals(1, firstEnd.lastSeq)
            assertFalse(firstEnd.reachedTerminal)

            val secondPass = api.streamRunEvents("tok", "run-1", lastEventId = firstEnd.lastSeq).toList()
            assertEquals(listOf(null, "1"), seenLastEventIds)
            assertEquals(2, secondPass.size)
            val frame2 = (secondPass[0] as RunStreamEvent.Frame).event
            assertEquals(2, frame2.seq)
            assertEquals("published", frame2.status)
            assertEquals("res-1", frame2.resourceId)
            assertTrue((secondPass[1] as RunStreamEvent.End).reachedTerminal)

            // 2. Tutor SSE streaming meta/delta/done
            val tutorEvents = api.streamTutorMessage("tok", "c-1", "cm-1", "hi").toList()
            assertEquals(4, tutorEvents.size)
            assertTrue(tutorEvents[0] is TutorStreamEvent.Meta)
            assertEquals("你好", (tutorEvents[1] as TutorStreamEvent.Delta).text)
            assertEquals("，请看引用", (tutorEvents[2] as TutorStreamEvent.Delta).text)
            assertEquals("completed", (tutorEvents[3] as TutorStreamEvent.Done).status)

            // 3. PATCH task status via fallback socket transport
            val updatedTask = api.updateTaskStatus("tok", "t-1", "completed")
            assertEquals("completed", updatedTask.status)
            assertTrue("PATCH" in seenMethods)
            assertTrue(seenBodies.last().contains("\"completed\""))
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun summarizeTodayPlan_prioritizesNextPendingCalculatesDurationAndKeepsValidDay() {
        val tasks = listOf(
            TrainingTask(
                id = "t-done",
                day = 1,
                skillId = "s1",
                skillName = "需求拆解",
                taskType = "study",
                title = "已完成任务",
                activity = "完成",
                minutes = 20,
                difficulty = "basic",
                sourcePath = null,
                status = "completed",
            ),
            TrainingTask(
                id = "t-skip",
                day = 1,
                skillId = "s1",
                skillName = "需求拆解",
                taskType = "quiz",
                title = "已跳过测验",
                activity = "跳过",
                minutes = 15,
                difficulty = "medium",
                sourcePath = null,
                status = "skipped",
            ),
            TrainingTask(
                id = "t-next",
                day = 2,
                skillId = "s2",
                skillName = "上线指标",
                taskType = "practical_case",
                title = "下一步实战任务",
                activity = "撰写指标",
                minutes = 25,
                difficulty = "challenge",
                sourcePath = null,
                status = "pending",
            ),
            TrainingTask(
                id = "t-later",
                day = 3,
                skillId = "s3",
                skillName = "风险评估",
                taskType = "study",
                title = "后续学习任务",
                activity = "学习",
                minutes = 15,
                difficulty = "basic",
                sourcePath = null,
                status = "pending",
            ),
        )
        val plan = TrainingPlan(
            id = "p-1",
            roleId = "ai-product-manager",
            version = 2,
            dailyMinutes = 30,
            replanReason = "",
            tasks = tasks,
        )

        val dayTwoView = summarizeTodayPlan(plan, selectedDay = 2)
        assertEquals(listOf(1, 2, 3), dayTwoView.availableDays)
        assertEquals(2, dayTwoView.effectiveSelectedDay)
        assertEquals("t-next", dayTwoView.nextPendingTask?.id)
        assertEquals(40, dayTwoView.remainingMinutes)
        assertEquals(1, dayTwoView.filteredTasks.size)
        assertEquals(25, dayTwoView.filteredRemainingMinutes)

        val invalidDayView = summarizeTodayPlan(plan, selectedDay = 9)
        assertEquals(0, invalidDayView.effectiveSelectedDay)
        assertEquals(RecommendedTaskScope.ALL_PLAN, invalidDayView.recommendedScope)
        assertEquals("t-next", invalidDayView.nextPendingTask?.id)
        assertEquals(4, invalidDayView.filteredTasks.size)
        assertEquals(2, invalidDayView.filteredPendingCount)
    }

    @Test
    fun summarizeTodayPlan_alignsRecommendationWithSelectedDayFallbackAndCompletion() {
        val tasks = listOf(
            TrainingTask(
                id = "day1-pending",
                day = 1,
                skillId = "s1",
                skillName = "需求拆解",
                taskType = "study",
                title = "第1天待办",
                activity = "学习讲义",
                minutes = 15,
                difficulty = "basic",
                sourcePath = null,
                status = "pending",
            ),
            TrainingTask(
                id = "day2-done",
                day = 2,
                skillId = "s2",
                skillName = "AI 功能设计",
                taskType = "quiz",
                title = "第2天已完成",
                activity = "测验",
                minutes = 20,
                difficulty = "medium",
                sourcePath = null,
                status = "completed",
            ),
            TrainingTask(
                id = "day3-pending",
                day = 3,
                skillId = "s3",
                skillName = "上线指标",
                taskType = "practical_case",
                title = "第3天实战",
                activity = "设计指标",
                minutes = 30,
                difficulty = "challenge",
                sourcePath = null,
                status = "pending",
            ),
        )
        val plan = TrainingPlan(
            id = "p-2",
            roleId = "ai-product-manager",
            version = 4,
            dailyMinutes = 45,
            replanReason = "",
            tasks = tasks,
        )

        // Cross-day: Day 1 is still pending, but user selects Day 3 -> recommends Day 3 task
        val dayThree = summarizeTodayPlan(plan, selectedDay = 3)
        assertEquals(3, dayThree.effectiveSelectedDay)
        assertEquals(RecommendedTaskScope.SELECTED_DAY, dayThree.recommendedScope)
        assertEquals("day3-pending", dayThree.nextPendingTask?.id)
        assertEquals("day3-pending", dayThree.selectedDayNextPendingTask?.id)
        assertEquals("day1-pending", dayThree.weekNextPendingTask?.id)

        // Selected day has no pending tasks -> falls back to earliest pending task in week
        val dayTwo = summarizeTodayPlan(plan, selectedDay = 2)
        assertEquals(2, dayTwo.effectiveSelectedDay)
        assertNull(dayTwo.selectedDayNextPendingTask)
        assertEquals(RecommendedTaskScope.FALLBACK_WEEK, dayTwo.recommendedScope)
        assertEquals("day1-pending", dayTwo.nextPendingTask?.id)

        // Restore all -> ALL_PLAN points to earliest pending task in week
        val allDays = summarizeTodayPlan(plan, selectedDay = 0)
        assertEquals(0, allDays.effectiveSelectedDay)
        assertNull(allDays.selectedDayNextPendingTask)
        assertEquals(RecommendedTaskScope.ALL_PLAN, allDays.recommendedScope)
        assertEquals("day1-pending", allDays.nextPendingTask?.id)

        // Replan removes old day (e.g. selectedDay = 5 not in availableDays) -> resets to 0
        val replannedMissingDay = summarizeTodayPlan(plan, selectedDay = 5)
        assertEquals(0, replannedMissingDay.effectiveSelectedDay)
        assertEquals(RecommendedTaskScope.ALL_PLAN, replannedMissingDay.recommendedScope)
        assertEquals("day1-pending", replannedMissingDay.nextPendingTask?.id)

        // All completed or skipped -> NONE
        val finishedPlan = plan.copy(
            tasks = tasks.mapIndexed { idx, task ->
                task.copy(status = if (idx == 0) "completed" else "skipped")
            },
        )
        val noneAll = summarizeTodayPlan(finishedPlan, selectedDay = 0)
        assertNull(noneAll.nextPendingTask)
        assertNull(noneAll.weekNextPendingTask)
        assertNull(noneAll.selectedDayNextPendingTask)
        assertEquals(RecommendedTaskScope.NONE, noneAll.recommendedScope)

        val noneDayThree = summarizeTodayPlan(finishedPlan, selectedDay = 3)
        assertNull(noneDayThree.nextPendingTask)
        assertEquals(RecommendedTaskScope.NONE, noneDayThree.recommendedScope)
    }

    @Test
    fun decodeMistakeItemsAndTutorContext_parsesFsrsAndMemoryFieldsWithFallbacks() {
        val mistakes = decodeMistakeItems(
            """
            {
              "items": [
                {
                  "id": "m-fsrs",
                  "skill_id": "s1",
                  "skill_name": "上线指标",
                  "question_id": "q-1",
                  "prompt": "护栏指标异常时怎么做？",
                  "selected_answer": "A. 忽略",
                  "correct_answer": "D. 立即回滚",
                  "explanation": "优先止损",
                  "error_tags": ["护栏门槛误判"],
                  "resolved": false,
                  "stability_days": 3.5,
                  "difficulty": 6.2,
                  "retrievability": 0.72,
                  "reps": 2,
                  "lapses": 2,
                  "next_review_at": "2026-12-15T00:00:00Z",
                  "due_for_review": true,
                  "created_at": "2026-12-13T00:00:00Z"
                },
                {
                  "id": "m-legacy",
                  "prompt": "旧格式错题",
                  "resolved": true,
                  "created_at": "2026-12-10T00:00:00Z"
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals(2, mistakes.size)
        assertEquals(3.5, mistakes[0].stabilityDays, 0.001)
        assertEquals(6.2, mistakes[0].difficulty, 0.001)
        assertEquals(0.72, mistakes[0].retrievability, 0.001)
        assertEquals(2, mistakes[0].reps)
        assertEquals(2, mistakes[0].lapses)
        assertTrue(mistakes[0].dueForReview)

        assertEquals(0.4, mistakes[1].stabilityDays, 0.001)
        assertEquals(1.0, mistakes[1].retrievability, 0.001)
        assertFalse(mistakes[1].dueForReview)

        val ctx = decodeTutorContext(
            """
            {
              "role_id": "ai-product-manager",
              "weak_skills": [
                {"skill_id": "s1", "skill_name": "场景与需求拆解", "score": 0.25, "target_mastery": 0.8}
              ],
              "error_focus": ["指标混淆"],
              "due_mistake_count": 3,
              "next_task": {"id": "t1", "day": 1, "title": "需求拆解讲义"},
              "suggested_prompts": ["个性化引导问题 1"]
            }
            """.trimIndent(),
        )
        assertEquals("ai-product-manager", ctx.roleId)
        assertEquals(1, ctx.weakSkills.size)
        assertEquals("场景与需求拆解", ctx.weakSkills[0].skillName)
        assertEquals(listOf("指标混淆"), ctx.errorFocus)
        assertEquals(3, ctx.dueMistakeCount)
        assertEquals("需求拆解讲义", ctx.nextTaskTitle)
        assertEquals(listOf("个性化引导问题 1"), ctx.suggestedPrompts)
    }

    @Test
    fun decodeCustomRoleAndJdMatchPayloads_parsesCustomFlagsAndGaps() {
        val roles = decodeRoleList(
            """
            [
              {"id": "ai-application-engineer", "name": "AI 应用开发工程师", "is_custom": false, "source_type": "official"},
              {"id": "custom-abc123", "name": "Java 后端工程师", "is_custom": true, "source_type": "jd_import"}
            ]
            """.trimIndent(),
        )
        assertEquals(2, roles.size)
        assertFalse(roles[0].isCustom)
        assertEquals("official", roles[0].sourceType)
        assertTrue(roles[1].isCustom)
        assertEquals("jd_import", roles[1].sourceType)

        val preview = decodeCustomRolePreview(
            """
            {
              "role_name": "Java 后端开发工程师",
              "summary": "高并发服务与分布式存储开发",
              "jd_highlights": ["Spring Boot", "MySQL 索引调优"],
              "skills": [
                {"name": "并发编程与 JVM", "weight": 1.2, "target_mastery": 0.85, "rationale": "核心面试考点"}
              ]
            }
            """.trimIndent(),
        )
        assertEquals("Java 后端开发工程师", preview.roleName)
        assertEquals(2, preview.jdHighlights.size)
        assertEquals(1, preview.skills.size)
        assertEquals(0.85, preview.skills[0].targetMastery, 0.001)

        val jdMatch = decodeJdMatchResult(
            """
            {
              "analysis_id": "jd-ana-001",
              "role_id": "ai-application-engineer",
              "role_name": "AI 应用开发工程师",
              "overall_match_score": 78,
              "summary": "检索基础较好，需重点补齐安全防护与流式容错",
              "recommended_focus": "AI 应用可观测与安全防护",
              "skill_gaps": [
                {
                  "skill_id": "ai-app-observability-security",
                  "skill_name": "AI 应用可观测与安全防护",
                  "current_score": 0.45,
                  "target_mastery": 0.8,
                  "jd_priority": "high",
                  "matched_points": ["了解基础日志追踪"],
                  "gap_points": ["补充提示词注入域隔离方案"]
                }
              ],
              "plan": null
            }
            """.trimIndent(),
        )
        assertEquals("jd-ana-001", jdMatch.analysisId)
        assertEquals(78, jdMatch.overallMatchScore)
        assertEquals("AI 应用可观测与安全防护", jdMatch.recommendedFocus)
        assertEquals(1, jdMatch.skillGaps.size)
        assertEquals("high", jdMatch.skillGaps[0].jdPriority)
        assertNull(jdMatch.plan)
    }

    @Test
    fun customRoleCreatorState_cp49InvalidatesPreviewOnInputChangeAndFailedReparse() {
        val parsed = CustomRolePreviewResult(
            roleName = "后端架构师",
            summary = "高并发系统设计",
            jdHighlights = listOf("缓存"),
            skills = listOf(
                CustomSkillDraft("并发控制", 1.1, 0.85, "锁与无锁"),
                CustomSkillDraft("缓存架构", 1.0, 0.8, "多级缓存"),
                CustomSkillDraft("数据库调优", 1.0, 0.8, "索引与慢查"),
            ),
        )

        var state = CustomRoleCreatorState(
            roleNameInput = "后端架构师",
            jdInput = "熟悉高并发缓存与分布式锁",
        )
        state = state.onPreviewSucceeded(parsed, submittedRoleName = "后端架构师", submittedJd = "熟悉高并发缓存与分布式锁")
        assertTrue(state.canSubmitCreate())

        // Editing editable fields inside preview keeps preview valid
        state = state.onEditableRoleNameChanged("Java 后端架构师")
        state = state.onEditableSkillsChanged(
            state.editableSkills.mapIndexed { idx, s -> if (idx == 0) s.copy(name = "高并发编程") else s },
        )
        assertTrue(state.canSubmitCreate())

        // Modifying original role name invalidates preview
        val afterNameEdit = state.onOriginalRoleNameChanged("Go 后端工程师")
        assertNull(afterNameEdit.preview)
        assertFalse(afterNameEdit.canSubmitCreate())
        assertNotNull(afterNameEdit.invalidationNotice)

        // Modifying original JD invalidates preview
        val afterJdEdit = state.onOriginalJdChanged("熟悉 Kubernetes 与微服务治理")
        assertNull(afterJdEdit.preview)
        assertFalse(afterJdEdit.canSubmitCreate())
        assertNotNull(afterJdEdit.invalidationNotice)

        // Failed re-parse keeps preview null and prevents submitting stale preview
        var reparsing = state.onPreviewStarted()
        assertNull(reparsing.preview)
        assertFalse(reparsing.canSubmitCreate())
        reparsing = reparsing.onPreviewFailed()
        assertNull(reparsing.preview)
        assertFalse(reparsing.canSubmitCreate())

        // Successful subsequent parse re-enables creation
        reparsing = reparsing.onPreviewSucceeded(
            parsed.copy(roleName = "平台工程师"),
            submittedRoleName = "后端架构师",
            submittedJd = "熟悉高并发缓存与分布式锁",
        )
        assertTrue(reparsing.canSubmitCreate())
    }

    @Test
    fun customRoleCreatorState_cp50IdempotencyKeyAndSyncRetryRecovery() {
        val parsed = CustomRolePreviewResult(
            roleName = "测试架构师",
            summary = "稳定性工程",
            jdHighlights = emptyList(),
            skills = listOf(
                CustomSkillDraft("幂等设计", 1.2, 0.85, "核心"),
                CustomSkillDraft("容错降级", 1.0, 0.8, "稳定性"),
                CustomSkillDraft("链路追踪", 0.9, 0.75, "观测"),
            ),
        )
        var counter = 0
        val nextKey = { "idem-${++counter}" }

        var state = CustomRoleCreatorState(roleNameInput = "测试架构师", jdInput = "JD 内容")
            .onPreviewSucceeded(parsed, "测试架构师", "JD 内容")
        val userScope = customRoleAccountScope("http://127.0.0.1:8012/api/v1", "user-a")
        val sig1 = customRoleCreatePayloadSignature(
            userScope = userScope,
            roleName = state.editableRoleName,
            jdText = state.previewedJdInput.orEmpty(),
            skills = state.editableSkills,
            switchProfile = true,
        )

        val (withKey1, key1) = state.ensureCreateIdempotencyKey(sig1, nextKey)
        assertEquals("idem-1", key1)
        // Timeout (status == null) and 5xx preserve the same key
        state = withKey1.onCreateFailed(status = null)
        assertEquals("idem-1", state.ensureCreateIdempotencyKey(sig1, nextKey).second)
        state = state.onCreateFailed(status = 502)
        assertEquals("idem-1", state.ensureCreateIdempotencyKey(sig1, nextKey).second)

        // Editing payload produces a new signature and rotates the key automatically
        state = state.onEditableRoleNameChanged("新名字")
        val sig2 = customRoleCreatePayloadSignature(
            userScope = userScope,
            roleName = state.editableRoleName,
            jdText = state.previewedJdInput.orEmpty(),
            skills = state.editableSkills,
            switchProfile = true,
        )
        val (withKey2, key2) = state.ensureCreateIdempotencyKey(sig2, nextKey)
        assertEquals("idem-2", key2)
        state = withKey2.onCreateFailed(status = 409)
        assertNull(state.pendingCreateIdempotencyKey)
        assertNull(state.pendingCreatePayloadSignature)

        // Creation success clears preview & stores receipt; list sync failure preserves receipt
        val createdRole = RoleSummary(id = "custom-xyz", name = "新名字", isCustom = true, sourceType = "jd_import")
        val createResult = CustomRoleCreateResult(
            role = createdRole,
            skills = listOf(SkillSummary("custom-xyz-s1", "幂等设计", 1.2, 0.85)),
            questionCount = 10,
            documentCount = 1,
            switchedProfile = true,
        )
        state = state.onCreateSucceeded(createResult)
        assertNull(state.preview)
        assertNull(state.pendingCreateIdempotencyKey)
        assertNull(state.pendingCreatePayloadSignature)
        assertEquals(createResult, state.pendingSyncResult)

        val mergedOnce = mergeCreatedRole(
            listOf(RoleSummary("ai-product-manager", "AI 产品经理")),
            createdRole,
        )
        assertEquals(2, mergedOnce.size)
        val mergedTwice = mergeCreatedRole(mergedOnce, createdRole.copy(name = "新名字-更新"))
        assertEquals(2, mergedTwice.size)
        assertEquals("新名字-更新", mergedTwice[1].name)

        state = state.onRoleListSyncFailed("网络超时")
        assertEquals(createResult, state.pendingSyncResult)
        assertEquals("网络超时", state.syncError)

        state = state.onRoleListSyncSucceeded()
        assertNull(state.pendingSyncResult)
        assertNull(state.syncError)
    }

    @Test
    fun customRoleCreatorState_cp52RestoresIdempotencyKeyAndPendingSyncAcrossRecreation() {
        val parsed = CustomRolePreviewResult(
            roleName = "恢复测试岗",
            summary = "模拟页面重建后防重复建岗",
            jdHighlights = listOf("幂等"),
            skills = listOf(
                CustomSkillDraft("幂等设计", 1.2, 0.85, "核心"),
                CustomSkillDraft("容错降级", 1.0, 0.8, "稳定性"),
                CustomSkillDraft("观测告警", 0.9, 0.75, "监控"),
            ),
        )
        var counter = 0
        val nextKey = { "idem-rec-${++counter}" }
        val userA = customRoleAccountScope("http://127.0.0.1:8012/api/v1", "user-a")
        val userB = customRoleAccountScope("http://127.0.0.1:8012/api/v1", "user-b")

        var initial = CustomRoleCreatorState(roleNameInput = "恢复测试岗", jdInput = "JD-A")
            .onPreviewSucceeded(parsed, "恢复测试岗", "JD-A")
        val sig1 = customRoleCreatePayloadSignature(
            userScope = userA,
            roleName = initial.editableRoleName,
            jdText = initial.previewedJdInput.orEmpty(),
            skills = initial.editableSkills,
            switchProfile = true,
        )
        val (inFlight, key1) = initial.ensureCreateIdempotencyKey(sig1, nextKey)
        assertEquals("idem-rec-1", key1)

        // 1. Simulate lost response + Activity recreation -> immediate retry reuses key1
        val savedInFlight = encodeCustomRoleCreatorState(inFlight, userA)
        val restoredForA = decodeCustomRoleCreatorState(savedInFlight, userA)
        assertEquals(key1, restoredForA.ensureCreateIdempotencyKey(sig1, nextKey).second)

        // 2. Re-parsing the same inputs after recreation still reuses key1
        val reparsed = restoredForA
            .onPreviewStarted()
            .onPreviewSucceeded(parsed, "恢复测试岗", "JD-A")
        assertEquals(key1, reparsed.ensureCreateIdempotencyKey(sig1, nextKey).second)

        // 3. Modified payload gets a brand-new key
        val modified = reparsed.onEditableRoleNameChanged("修改后岗位名")
        val sig2 = customRoleCreatePayloadSignature(
            userScope = userA,
            roleName = modified.editableRoleName,
            jdText = modified.previewedJdInput.orEmpty(),
            skills = modified.editableSkills,
            switchProfile = true,
        )
        assertEquals("idem-rec-2", modified.ensureCreateIdempotencyKey(sig2, nextKey).second)

        // 4. Different user cannot inherit userA's persisted key or receipt
        val restoredForB = decodeCustomRoleCreatorState(savedInFlight, userB)
        assertNull(restoredForB.pendingCreateIdempotencyKey)
        assertNull(restoredForB.pendingSyncResult)
        assertNull(restoredForB.preview)

        // 5. Creation succeeded + list sync failed -> recreate preserves receipt only
        val created = CustomRoleCreateResult(
            role = RoleSummary("custom-rec1", "恢复测试岗", isCustom = true, sourceType = "jd_import"),
            skills = listOf(SkillSummary("custom-rec1-s1", "幂等设计", 1.2, 0.85)),
            questionCount = 10,
            documentCount = 1,
            switchedProfile = true,
        )
        val syncFailed = inFlight
            .onCreateSucceeded(created)
            .onRoleListSyncFailed("列表刷新超时")
        val savedSync = encodeCustomRoleCreatorState(syncFailed, userA)
        val restoredSync = decodeCustomRoleCreatorState(savedSync, userA)
        assertNull(restoredSync.preview)
        assertFalse(restoredSync.canSubmitCreate())
        assertEquals(created, restoredSync.pendingSyncResult)
        assertEquals("列表刷新超时", restoredSync.syncError)
        assertNull(decodeCustomRoleCreatorState(savedSync, userB).pendingSyncResult)
    }

    @Test
    fun api_createCustomRoleSendsIdempotencyKeyHeader() = runBlocking {
        var seenIdempotencyKey: String? = null
        val serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            serverSocket.accept().use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                readLineAscii(input)
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                if (contentLength > 0) readExact(input, contentLength)
                seenIdempotencyKey = headers["idempotency-key"]

                val body = """
                    {
                      "role": {"id": "custom-idem1", "name": "幂等岗", "is_custom": true, "source_type": "custom"},
                      "question_count": 10,
                      "document_count": 1,
                      "switched_profile": true
                    }
                """.trimIndent().toByteArray(Charsets.UTF_8)
                val head = (
                    "HTTP/1.1 201 Created\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                sock.getOutputStream().apply {
                    write(head)
                    write(body)
                    flush()
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            val result = api.createCustomRole(
                token = "tok",
                roleName = "幂等岗",
                jdText = "",
                skills = listOf(
                    CustomSkillDraft("能力一", 1.0, 0.8, ""),
                    CustomSkillDraft("能力二", 1.0, 0.8, ""),
                    CustomSkillDraft("能力三", 1.0, 0.8, ""),
                ),
                switchProfile = true,
                idempotencyKey = "11111111-2222-3333-4444-555555555555",
            )
            assertEquals("11111111-2222-3333-4444-555555555555", seenIdempotencyKey)
            assertEquals("custom-idem1", result.role.id)
            assertTrue(result.switchedProfile)
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun parseApiError_extractsNestedFastApiDetailCode() {
        val expired = parseApiError(
            409,
            """{"detail":{"code":"jd_analysis_expired","message":"JD 内容已变更或分析结果已失效，请重新执行 AI 匹配分析"}}""",
            "/me/jd-match",
            true,
        )
        assertEquals("jd_analysis_expired", expired.code)
        assertEquals("JD 内容已变更或分析结果已失效，请重新执行 AI 匹配分析", expired.message)
    }

    @Test
    fun customRoleDelete_cp56HandlesRefreshFailureWithoutDuplicateDelete() = runBlocking {
        val methods = mutableListOf<String>()
        var roleGetCount = 0
        val serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            repeat(3) {
                serverSocket.accept().use { sock ->
                    val input = BufferedInputStream(sock.getInputStream())
                    val reqLine = readLineAscii(input) ?: return@use
                    val method = reqLine.split(' ').getOrElse(0) { "" }
                    methods += method
                    while (true) {
                        val line = readLineAscii(input) ?: break
                        if (line.isEmpty()) break
                    }
                    val (statusLine, body) = when {
                        method == "DELETE" -> "HTTP/1.1 204 No Content" to ""
                        roleGetCount++ == 0 -> "HTTP/1.1 503 Service Unavailable" to """{"detail":"临时刷新失败"}"""
                        else -> "HTTP/1.1 200 OK" to """[{"id":"ai-product-manager","name":"AI 产品经理","is_custom":false,"source_type":"official"}]"""
                    }
                    val bodyBytes = body.toByteArray(Charsets.UTF_8)
                    val head = (
                        "$statusLine\r\n" +
                            "Content-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII)
                    sock.getOutputStream().apply {
                        write(head)
                        write(bodyBytes)
                        flush()
                    }
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            val initialRoles = listOf(
                RoleSummary("ai-product-manager", "AI 产品经理"),
                RoleSummary("custom-del1", "待删岗位", isCustom = true, sourceType = "custom"),
            )
            api.deleteCustomRole("tok", "custom-del1")
            val locallyRemoved = removeDeletedRole(initialRoles, "custom-del1")
            assertEquals(1, locallyRemoved.size)
            val firstGetFailed = runCatching { api.roles("tok") }.isFailure
            assertTrue(firstGetFailed)
            val recovered = api.roles("tok")
            assertEquals(1, recovered.size)
            assertEquals(listOf("DELETE", "GET", "GET"), methods)

            val (gone, goneMsg) = resolveDeleteTimeoutCheck(recovered, "custom-del1", "待删岗位")
            assertTrue(gone)
            assertTrue(goneMsg.contains("已删除"))
            val (stillThere, stillMsg) = resolveDeleteTimeoutCheck(initialRoles, "custom-del1", "待删岗位")
            assertFalse(stillThere)
            assertTrue(stillMsg.contains("仍在列表中"))
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun jdMatchAndCustomRole_cp56ExpiredGuidanceTruncationAndQuotaGuard() {
        val sampleJd = "岗位职责：负责企业级 RAG 知识库产品设计与评测体系搭建，具备跨团队协作能力。"
        val sampleResult = JdMatchResult(
            roleId = "ai-product-manager",
            roleName = "AI 产品经理",
            overallMatchScore = 76,
            summary = "基础扎实",
            recommendedFocus = "评测体系",
            skillGaps = emptyList(),
            plan = null,
            analysisId = "ana-old-1",
        )

        var jdState = JdMatchUiState().onJdChanged(sampleJd).onAnalyzeSucceeded(sampleResult, sampleJd)
        assertTrue(jdState.canReplan())

        // 409 role_skills_missing keeps result and shows error
        val missingSkills = jdState.onReplanFailed(409, "role_skills_missing", "该岗位暂未配置能力项")
        assertNotNull(missingSkills.result)
        assertEquals("该岗位暂未配置能力项", missingSkills.error)
        assertNull(missingSkills.expiredNotice)

        // Network failure keeps result for retry
        val networkErr = jdState.onReplanFailed(null, null, "无法连接服务")
        assertNotNull(networkErr.result)
        assertEquals("无法连接服务", networkErr.error)
        assertNull(networkErr.expiredNotice)

        // 409 jd_analysis_expired preserves jdInput, clears old result/analysisId, guides re-analysis
        val expired = jdState.onReplanFailed(409, "jd_analysis_expired", "分析结果已失效")
        assertEquals(sampleJd, expired.jdInput)
        assertNull(expired.result)
        assertNull(expired.analyzedJdText)
        assertFalse(expired.canReplan())
        assertNotNull(expired.expiredNotice)

        // > 8000 char truncation warning on both screens
        val overLimit = "测".repeat(MAX_JD_LENGTH + 12)
        val jdTruncated = JdMatchUiState().onJdChanged(overLimit)
        assertTrue(jdTruncated.jdTruncatedWarning)
        assertEquals(MAX_JD_LENGTH, jdTruncated.jdInput.length)

        val creatorTruncated = CustomRoleCreatorState(roleNameInput = "测试岗").onOriginalJdChanged(overLimit)
        assertTrue(creatorTruncated.jdTruncatedWarning)
        assertEquals(MAX_JD_LENGTH, creatorTruncated.jdInput.length)

        // Quota full ALWAYS disables new parse, even when a pending retry key exists (CP-58)
        assertFalse(creatorTruncated.canStartNewParse(customRoleCount = MAX_CUSTOM_ROLES))
        val withPendingKey = creatorTruncated.copy(pendingCreateIdempotencyKey = "idem-pending")
        assertFalse(withPendingKey.canStartNewParse(customRoleCount = MAX_CUSTOM_ROLES))
    }

    @Test
    fun customRoleCreatorState_cp58FullQuotaOnlyAllowsExactPendingRetryAndPreservesSnapshot() {
        val userScope = customRoleAccountScope("http://127.0.0.1:8012/api/v1", "user-cp58")
        val initialSkills = listOf(
            CustomSkillDraft("分布式事务", 1.2, 0.85, "核心能力"),
            CustomSkillDraft("限流降级", 1.0, 0.80, "稳定性"),
            CustomSkillDraft("可观测性", 1.0, 0.80, "监控"),
        )
        val preview = CustomRolePreviewResult(
            roleName = "后端架构师",
            summary = "偏高并发架构",
            jdHighlights = listOf("高并发"),
            skills = initialSkills,
        )
        val jdText = "负责高并发分布式系统设计与限流降级治理，要求三年以上大型服务经验。"

        val readyState = CustomRoleCreatorState()
            .onOriginalRoleNameChanged("后端架构师")
            .onOriginalJdChanged(jdText)
            .onPreviewSucceeded(preview, "后端架构师", jdText)

        // Submit at 4/5 allocates key1 and saves snapshot; simulate timeout and state recreation
        val (submitted, key1) = requireNotNull(
            readyState.prepareCreateSubmit(customRoleCount = 4, userScope = userScope) { "idem-cp58-1" },
        )
        assertEquals("idem-cp58-1", key1)
        val afterTimeout = submitted.onCreateFailed(status = null)
        val restored = decodeCustomRoleCreatorState(
            encodeCustomRoleCreatorState(afterTimeout, userScope),
            userScope,
        )

        // List refreshed to 5/5: exact replay allowed with key1, new parse forbidden
        assertFalse(restored.canStartNewParse(MAX_CUSTOM_ROLES))
        assertTrue(restored.canSubmitCreate(MAX_CUSTOM_ROLES, userScope))
        val (retryState, retryKey) = requireNotNull(
            restored.prepareCreateSubmit(MAX_CUSTOM_ROLES, userScope) { "should-not-generate" },
        )
        assertEquals(key1, retryKey)
        assertEquals(key1, retryState.pendingCreateIdempotencyKey)

        // Modifying only skill targetMastery blocks submit and preserves key1 + snapshot
        val editedSkills = restored.editableSkills.mapIndexed { idx, s ->
            if (idx == 0) s.copy(targetMastery = 0.90) else s
        }
        val modifiedSkillState = restored.onEditableSkillsChanged(editedSkills)
        assertFalse(modifiedSkillState.canSubmitCreate(MAX_CUSTOM_ROLES, userScope))
        assertNull(modifiedSkillState.prepareCreateSubmit(MAX_CUSTOM_ROLES, userScope) { "new-key-bad" })
        assertEquals(key1, modifiedSkillState.pendingCreateIdempotencyKey)
        assertNotNull(modifiedSkillState.pendingCreateSnapshot)

        // Manually restoring original skill value re-enables exact retry with key1
        val manualBack = modifiedSkillState.onEditableSkillsChanged(initialSkills)
        assertTrue(manualBack.canSubmitCreate(MAX_CUSTOM_ROLES, userScope))
        assertEquals(key1, manualBack.prepareCreateSubmit(MAX_CUSTOM_ROLES, userScope)?.second)

        // Modifying JD invalidates preview, blocks parse & submit, preserves key1 + snapshot
        val modifiedJdState = restored.onOriginalJdChanged("全新的招聘 JD 内容用于测试满额修改限制。")
        assertNull(modifiedJdState.preview)
        assertFalse(modifiedJdState.canStartNewParse(MAX_CUSTOM_ROLES))
        assertFalse(modifiedJdState.canSubmitCreate(MAX_CUSTOM_ROLES, userScope))
        assertEquals(key1, modifiedJdState.pendingCreateIdempotencyKey)
        assertNotNull(modifiedJdState.pendingCreateSnapshot)

        // One-click snapshot restore brings back exact pending retry payload
        val snappedBack = modifiedJdState.restorePendingCreateSnapshot()
        assertEquals(jdText, snappedBack.jdInput)
        assertTrue(snappedBack.canSubmitCreate(MAX_CUSTOM_ROLES, userScope))
        assertEquals(key1, snappedBack.prepareCreateSubmit(MAX_CUSTOM_ROLES, userScope)?.second)

        // Independent role-list sync recovery remains present after create succeeds
        val created = CustomRoleCreateResult(
            role = RoleSummary("custom-cp58", "后端架构师", isCustom = true, sourceType = "jd_import"),
            skills = listOf(SkillSummary("s1", "分布式事务", 1.2, 0.85)),
            questionCount = 8,
            documentCount = 1,
            switchedProfile = true,
        )
        val syncedPending = snappedBack.onCreateSucceeded(created).onRoleListSyncFailed("网络超时")
        assertNotNull(syncedPending.pendingSyncResult)
        assertEquals("网络超时", syncedPending.syncError)
    }

    @Test
    fun jdMatchReplan_cp59ReusesKeyOnTimeoutRotatesAfterSuccessAndSendsHeader() = runBlocking {
        val sampleJd = "岗位职责：负责企业级 RAG 知识库产品设计与评测体系搭建，具备跨团队协作能力。"
        val sampleResult = JdMatchResult(
            roleId = "ai-product-manager",
            roleName = "AI 产品经理",
            overallMatchScore = 76,
            summary = "基础扎实",
            recommendedFocus = "评测体系",
            skillGaps = emptyList(),
            plan = null,
            analysisId = "ana-cp59-1",
        )
        val sig = jdReplanPayloadSignature("ai-product-manager", "ana-cp59-1", 45, sampleJd)
        var state = JdMatchUiState().onJdChanged(sampleJd).onAnalyzeSucceeded(sampleResult, sampleJd)
        val (s1, key1) = state.ensureReplanIdempotencyKey(sig) { "replan-k1" }
        assertEquals("replan-k1", key1)

        // Timeout and 503 preserve key
        val afterTimeout = s1.onReplanFailed(null, null, "超时")
        assertEquals("replan-k1", afterTimeout.ensureReplanIdempotencyKey(sig) { "replan-new" }.second)
        val after503 = afterTimeout.onReplanFailed(503, null, "服务不可用")
        assertEquals("replan-k1", after503.ensureReplanIdempotencyKey(sig) { "replan-new" }.second)

        // Success clears key so next intentional replan generates a fresh key
        val afterOk = after503.onReplanSucceeded()
        assertEquals("replan-k2", afterOk.ensureReplanIdempotencyKey(sig) { "replan-k2" }.second)

        // Expired 409 clears result and key
        val afterExpired = after503.onReplanFailed(409, "jd_analysis_expired", "分析失效")
        assertNull(afterExpired.result)
        assertNull(afterExpired.pendingReplanIdempotencyKey)

        // Wire check: Idempotency-Key header is sent on POST /me/jd-match
        val headersReceived = mutableMapOf<String, String>()
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            serverSocket.accept().use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                readLineAscii(input)
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headersReceived[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                }
                val contentLen = headersReceived["content-length"]?.toIntOrNull() ?: 0
                if (contentLen > 0) readExact(input, contentLen)
                val body = """{"analysis_id":"ana-cp59-1","role_id":"ai-product-manager","role_name":"AI 产品经理","overall_match_score":76,"summary":"ok","recommended_focus":"评测体系","skill_gaps":[],"plan":null}"""
                val bodyBytes = body.toByteArray(Charsets.UTF_8)
                val head = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                sock.getOutputStream().apply {
                    write(head)
                    write(bodyBytes)
                    flush()
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            api.matchJobDescription(
                token = "tok",
                roleId = "ai-product-manager",
                jdText = sampleJd,
                applyReplan = true,
                dailyMinutes = 45,
                analysisId = "ana-cp59-1",
                idempotencyKey = "replan-wire-key-1",
            )
            assertEquals("replan-wire-key-1", headersReceived["idempotency-key"])
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun jdMatchUiState_cp60PersistsAndIsolatesPendingReplanAcrossRecreation() {
        val sampleJd = "岗位职责：负责企业级 AI 产品评估体系建设、指标回归门禁与线上风险监测。"
        val sampleResult = JdMatchResult(
            roleId = "ai-product-manager",
            roleName = "AI 产品经理",
            overallMatchScore = 82,
            summary = "需重点补齐评测门禁",
            recommendedFocus = "评测体系",
            skillGaps = listOf(
                JdSkillGapItem(
                    skillId = "ai-pm-eval",
                    skillName = "质量与风险评估",
                    currentScore = 0.45,
                    targetMastery = 0.80,
                    jdPriority = "high",
                    matchedPoints = listOf("指标拆解"),
                    gapPoints = listOf("回归门禁"),
                ),
            ),
            plan = null,
            analysisId = "ana-cp60-1",
        )
        val scopeUserARole1 = jdMatchScopeKey("http://127.0.0.1:8012/api/v1", "user-a", "ai-product-manager")
        val scopeUserBRole1 = jdMatchScopeKey("http://127.0.0.1:8012/api/v1", "user-b", "ai-product-manager")
        val scopeUserARole2 = jdMatchScopeKey("http://127.0.0.1:8012/api/v1", "user-a", "llm-evaluation-engineer")
        val sig = jdReplanPayloadSignature("ai-product-manager", "ana-cp60-1", 50, sampleJd)

        val (pending, key) = JdMatchUiState()
            .onJdChanged(sampleJd)
            .onAnalyzeSucceeded(sampleResult, sampleJd)
            .ensureReplanIdempotencyKey(sig, dailyMinutes = 50) { "replan-cp60-k1" }
        assertEquals("replan-cp60-k1", key)

        val encoded = encodeJdMatchUiState(pending.onReplanFailed(null, null, "超时"), scopeUserARole1)

        // Matching (token, roleId) restores full pending replan state
        val restored = decodeJdMatchUiState(encoded, scopeUserARole1)
        assertEquals("replan-cp60-k1", restored.pendingReplanIdempotencyKey)
        assertEquals(sig, restored.pendingReplanPayloadSignature)
        assertEquals(50, restored.pendingReplanDailyMinutes)
        assertEquals("ana-cp60-1", restored.result?.analysisId)
        assertEquals(sampleJd, restored.analyzedJdText)
        assertEquals(sampleJd, restored.jdInput)
        assertEquals(1, restored.result?.skillGaps?.size)

        // Different token or different roleId cannot see another scope's pending replan
        assertNull(decodeJdMatchUiState(encoded, scopeUserBRole1).pendingReplanIdempotencyKey)
        assertNull(decodeJdMatchUiState(encoded, scopeUserARole2).pendingReplanIdempotencyKey)

        // Success, new analysis, or JD change clear pending replan fields
        assertNull(restored.onReplanSucceeded().pendingReplanIdempotencyKey)
        assertNull(restored.onReplanSucceeded().pendingReplanDailyMinutes)
        assertNull(restored.onAnalyzeSucceeded(sampleResult, sampleJd).pendingReplanIdempotencyKey)
        assertNull(restored.onJdChanged("更改后的招聘 JD 内容，长度超过二十个字用于触发重置。").pendingReplanIdempotencyKey)
    }

    @Test
    fun jdMatchPendingStore_cp61IsolatesMultipleRolesAndAvoidsNoOpDiskWrites() {
        val backing = mutableMapOf<String, String>()
        var putCount = 0
        var removeCount = 0
        val countingStorage = object : PendingKeyValueStore {
            override fun contains(key: String): Boolean = backing.containsKey(key)
            override fun getString(key: String): String? = backing[key]
            override fun putString(key: String, value: String) {
                putCount += 1
                backing[key] = value
            }
            override fun remove(key: String) {
                removeCount += 1
                backing.remove(key)
            }
        }
        val store = JdMatchPendingStore(countingStorage)

        val scopeUser1RoleA = jdMatchScopeKey("http://127.0.0.1:8012/api/v1", "user-1", "ai-product-manager")
        val scopeUser1RoleB = jdMatchScopeKey("http://127.0.0.1:8012/api/v1", "user-1", "llm-evaluation-engineer")
        val scopeUser2RoleA = jdMatchScopeKey("http://127.0.0.1:8012/api/v1", "user-2", "ai-product-manager")

        val jdA = "岗位 A 职责：负责企业级 AI 产品需求拆解与评测门禁建设。"
        val jdB = "岗位 B 职责：负责大模型离线基准评测、幻觉监控与自动化回归。"
        val resultA = JdMatchResult(
            roleId = "ai-product-manager",
            roleName = "AI 产品经理",
            overallMatchScore = 79,
            summary = "A 匹配评估",
            recommendedFocus = "评测门禁",
            skillGaps = emptyList(),
            plan = null,
            analysisId = "ana-role-a",
        )
        val resultB = JdMatchResult(
            roleId = "llm-evaluation-engineer",
            roleName = "大模型评测工程师",
            overallMatchScore = 74,
            summary = "B 匹配评估",
            recommendedFocus = "自动化回归",
            skillGaps = emptyList(),
            plan = null,
            analysisId = "ana-role-b",
        )

        // 1. Role A starts replan and times out -> persisted under scopeUser1RoleA
        val sigA = jdReplanPayloadSignature("ai-product-manager", "ana-role-a", 50, jdA)
        val (pendingA, keyA) = JdMatchUiState()
            .onJdChanged(jdA)
            .onAnalyzeSucceeded(resultA, jdA)
            .ensureReplanIdempotencyKey(sigA, dailyMinutes = 50) { "replan-a-k1" }
        store.write(scopeUser1RoleA, pendingA.onReplanFailed(null, null, "超时"))
        assertEquals("replan-a-k1", keyA)
        assertEquals(1, putCount)
        assertEquals(0, removeCount)

        // 2. Switch to Role B and type JD without pending replan -> zero disk writes, Role A untouched
        val typingB = JdMatchUiState().onJdChanged(jdB)
        store.write(scopeUser1RoleB, typingB)
        assertEquals(1, putCount)
        assertEquals(0, removeCount)
        assertEquals("replan-a-k1", store.read(scopeUser1RoleA).pendingReplanIdempotencyKey)

        // 3. Role B submits its own replan and times out -> stored separately under scopeUser1RoleB
        val sigB = jdReplanPayloadSignature("llm-evaluation-engineer", "ana-role-b", 30, jdB)
        val (pendingB, keyB) = typingB
            .onAnalyzeSucceeded(resultB, jdB)
            .ensureReplanIdempotencyKey(sigB, dailyMinutes = 30) { "replan-b-k1" }
        store.write(scopeUser1RoleB, pendingB.onReplanFailed(null, null, "超时"))
        assertEquals("replan-b-k1", keyB)
        assertEquals(2, putCount)

        // 4. Activity recreation returning to Role A still restores Role A's exact retry payload
        val restoredA = store.read(scopeUser1RoleA)
        assertEquals("replan-a-k1", restoredA.pendingReplanIdempotencyKey)
        assertEquals("ana-role-a", restoredA.result?.analysisId)
        assertEquals(50, restoredA.pendingReplanDailyMinutes)
        assertEquals(jdA, restoredA.jdInput)

        // 5. Role A succeeds -> clears ONLY scopeUser1RoleA; Role B remains intact
        store.write(scopeUser1RoleA, restoredA.onReplanSucceeded())
        assertEquals(1, removeCount)
        assertNull(store.read(scopeUser1RoleA).pendingReplanIdempotencyKey)
        val restoredB = store.read(scopeUser1RoleB)
        assertEquals("replan-b-k1", restoredB.pendingReplanIdempotencyKey)
        assertEquals("ana-role-b", restoredB.result?.analysisId)
        assertEquals(30, restoredB.pendingReplanDailyMinutes)

        // 6. Another user cannot read or clear User 1's Role A/B entries
        assertNull(store.read(scopeUser2RoleA).pendingReplanIdempotencyKey)
        store.write(scopeUser2RoleA, JdMatchUiState())
        assertEquals(1, removeCount)
        assertEquals("replan-b-k1", store.read(scopeUser1RoleB).pendingReplanIdempotencyKey)
    }

    @Test
    fun decodeLearnerAccountAndChangePassword_andLocalizesEmailValidationError() {
        val acc = decodeLearnerAccount(
            """{"id":"u-1","email":"pilot@example.com","display_name":"  ","account_role":"learner"}""",
        )
        assertEquals("u-1", acc.id)
        assertEquals("pilot@example.com", acc.email)
        assertEquals("pilot", acc.displayName)
        assertEquals("learner", acc.accountRole)

        val rotated = decodeChangePasswordResult(
            """{"access_token":"tok-rotated","token_type":"bearer","expires_at":"2026-12-28T00:00:00Z","revoked_sessions":2}""",
        )
        assertEquals("tok-rotated", rotated.accessToken)
        assertEquals(2, rotated.revokedSessions)

        val err = parseApiError(
            status = 422,
            body = """{"detail":[{"msg":"value is not a valid email address: The part after the @-sign is a special-use or reserved name"}]}""",
            path = "/auth/register",
            hasToken = false,
        )
        assertTrue(err.message.contains("请输入有效的邮箱地址"))
    }

    @Test
    fun api_accountUpdateAndPasswordChangeWireRequests() = runBlocking {
        val requests = mutableListOf<String>()
        val serverSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            repeat(3) {
                serverSocket.accept().use { sock ->
                    val input = BufferedInputStream(sock.getInputStream())
                    val requestLine = readLineAscii(input) ?: return@use
                    val parts = requestLine.split(" ")
                    val method = parts.getOrElse(0) { "" }
                    val path = parts.getOrElse(1) { "" }
                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = readLineAscii(input) ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                        }
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val reqBody = if (contentLength > 0) {
                        readExact(input, contentLength).toString(Charsets.UTF_8)
                    } else {
                        ""
                    }
                    requests += "$method $path $reqBody"
                    val (statusText, resp) = when {
                        method == "GET" && path == "/api/v1/me/account" ->
                            "200 OK" to """{"id":"u-1","email":"pilot@example.com","display_name":"小航","account_role":"learner"}"""
                        method == "PATCH" && path == "/api/v1/me/account" ->
                            "200 OK" to """{"id":"u-1","email":"pilot@example.com","display_name":"QA_Pilot","account_role":"learner"}"""
                        method == "POST" && path == "/api/v1/me/password" ->
                            "200 OK" to """{"access_token":"tok-new-123","token_type":"bearer","expires_at":"2026-12-28T00:00:00Z","revoked_sessions":3}"""
                        else -> "404 Not Found" to """{"message":"not found"}"""
                    }
                    val bodyBytes = resp.toByteArray(Charsets.UTF_8)
                    val head = (
                        "HTTP/1.1 $statusText\r\n" +
                            "Content-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII)
                    sock.getOutputStream().apply {
                        write(head)
                        write(bodyBytes)
                        flush()
                    }
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            val me = api.account("tok-old")
            assertEquals("小航", me.displayName)
            val updated = api.updateDisplayName("tok-old", "  QA_Pilot  ")
            assertEquals("QA_Pilot", updated.displayName)
            val rotated = api.changePassword("tok-old", "OldPass123456!", "NewPass123456!")
            assertEquals("tok-new-123", rotated.accessToken)
            assertEquals(3, rotated.revokedSessions)
            serverThread.join(2_000)
            assertTrue(requests.any { it.startsWith("PATCH /api/v1/me/account") && it.contains("QA_Pilot") })
            assertTrue(requests.any { it.startsWith("POST /api/v1/me/password") && it.contains("NewPass123456!") })
        } finally {
            serverSocket.close()
        }
    }

    @Test
    fun cp66_rejectedRunClearsResourceAndStreamsTrailingDecisionAfterDone() = runBlocking {
        // 1. Decoder strips resource_id when status is rejected even if present in summary or events
        val rejectedRun = decodeAgentRunDetail(
            """
            {
              "run_id": "run-rej-1",
              "task_id": "task-1",
              "status": "rejected",
              "stage": "manual_rejected",
              "rework_count": 0,
              "error_message": "引用不足",
              "resource_id": null,
              "result_summary": {"resource_id": "res-old", "published": false},
              "events": [
                {"seq": 1, "kind": "done", "stage": "published", "data": {"status": "published", "resource_id": "res-old"}},
                {"seq": 2, "kind": "decision", "stage": "manual_rejected", "data": {"status": "rejected", "note": "引用不足"}}
              ]
            }
            """.trimIndent(),
        )
        assertEquals("rejected", rejectedRun.status)
        assertNull(rejectedRun.resourceId)
        assertEquals("已驳回", formatRunStatusLabel(rejectedRun.status))
        assertEquals("引用不足", rejectedRun.events.last().message)

        // 2. streamRunEvents delivers intermediate decision, done, AND trailing rejected decision without truncating
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            serverSocket.accept().use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                readLineAscii(input)
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                }
                val sse = (
                    "id: 1\nevent: decision\ndata: {\"run_id\":\"r-1\",\"seq\":1,\"status\":\"running\",\"stage\":\"arbitrating\",\"message\":\"继续返工\"}\n\n" +
                        "id: 2\nevent: done\ndata: {\"run_id\":\"r-1\",\"seq\":2,\"status\":\"published\",\"stage\":\"published\",\"resource_id\":\"res-1\"}\n\n" +
                        "id: 3\nevent: decision\ndata: {\"run_id\":\"r-1\",\"seq\":3,\"status\":\"rejected\",\"stage\":\"manual_rejected\",\"note\":\"人工驳回\"}\n\n"
                    ).toByteArray(Charsets.UTF_8)
                val head = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream; charset=utf-8\r\n" +
                        "Content-Length: ${sse.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                sock.getOutputStream().apply {
                    write(head)
                    write(sse)
                    flush()
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            val signals = api.streamRunEvents("tok", "r-1", lastEventId = 0).toList()
            val frames = signals.filterIsInstance<RunStreamEvent.Frame>().map { it.event }
            assertEquals(listOf(1, 2, 3), frames.map { it.seq })
            assertEquals("rejected", frames.last().status)
            assertEquals("人工驳回", frames.last().message)
            val end = signals.last() as RunStreamEvent.End
            assertEquals(3, end.lastSeq)
            assertTrue(end.reachedTerminal)
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun cp65_nextRoundPendingStoreAndWireIdempotencyHeader() = runBlocking {
        val backing = mutableMapOf<String, String>()
        val storage = object : PendingKeyValueStore {
            override fun contains(key: String): Boolean = backing.containsKey(key)
            override fun getString(key: String): String? = backing[key]
            override fun putString(key: String, value: String) {
                backing[key] = value
            }
            override fun remove(key: String) {
                backing.remove(key)
            }
        }
        val store = NextRoundPendingStore(storage)
        val scopeA = nextRoundScopeKey("http://127.0.0.1:8012/api/v1", "user-a", "ai-product-manager")
        val scopeB = nextRoundScopeKey("http://127.0.0.1:8012/api/v1", "user-b", "ai-product-manager")
        val first = store.resolveIdempotencyKey(scopeA, "plan-v1", "ai-product-manager", 45, "第二轮") { "nr-k1" }
        assertEquals("plan-v1", first.sourcePlanId)
        assertEquals("nr-k1", first.idempotencyKey)
        // Same sourcePlanId and payload reuses exact same key
        val retry = store.resolveIdempotencyKey(scopeA, "plan-v1", "ai-product-manager", 45, "第二轮") { "nr-k2" }
        assertEquals("nr-k1", retry.idempotencyKey)
        // Other account isolated
        assertNull(store.read(scopeB))
        // Changing budget allocates fresh key
        val changed = store.resolveIdempotencyKey(scopeA, "plan-v1", "ai-product-manager", 60, "第二轮") { "nr-k3" }
        assertEquals("nr-k3", changed.idempotencyKey)
        // Advancing to a new completed plan ID with identical budget and reason allocates a brand-new key
        val nextCompletedRound = store.resolveIdempotencyKey(scopeA, "plan-v2", "ai-product-manager", 60, "第二轮") { "nr-k4" }
        assertEquals("plan-v2", nextCompletedRound.sourcePlanId)
        assertEquals("nr-k4", nextCompletedRound.idempotencyKey)

        // Wire check: POST /plans/next-round sends Idempotency-Key, role_id, and source_plan_id
        var seenKey: String? = null
        var seenPath: String? = null
        var seenBody = ""
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            serverSocket.accept().use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val reqLine = readLineAscii(input) ?: return@use
                seenPath = reqLine.split(' ').getOrNull(1)
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                if (contentLen > 0) {
                    seenBody = readExact(input, contentLen).toString(Charsets.UTF_8)
                }
                seenKey = headers["idempotency-key"]
                val body = """{"plan":{"id":"p-r2","role_id":"ai-product-manager","version":2,"daily_minutes":45,"replan_reason":"next","tasks":[]}}""".toByteArray(Charsets.UTF_8)
                val head = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                sock.getOutputStream().apply {
                    write(head)
                    write(body)
                    flush()
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            val plan = api.startNextRoundPlan(
                token = "tok",
                idempotencyKey = "nr-wire-1",
                dailyMinutes = 45,
                reason = "第二轮",
                roleId = "ai-product-manager",
                sourcePlanId = "plan-v1",
            )
            assertEquals("/api/v1/plans/next-round", seenPath)
            assertEquals("nr-wire-1", seenKey)
            assertTrue(seenBody.contains(""""role_id":"ai-product-manager""""))
            assertTrue(seenBody.contains(""""source_plan_id":"plan-v1""""))
            assertEquals("p-r2", plan?.id)
            assertEquals(2, plan?.version)
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    @Test
    fun cp73_recalculatePlanWireBindsRoleAndSourcePlan_andSyncHelperPrefersServerRole() = runBlocking {
        // 1. Sync helper prefers fetchedPlan.roleId over stale profile.roleId
        val staleProfile = LearningProfile("ai-product-manager", "beginner", "g", 45, "")
        val serverPlanB = TrainingPlan("plan-b2", "llm-evaluation-engineer", 2, 24, "r", emptyList())
        assertEquals(
            "llm-evaluation-engineer",
            resolveSyncedRoleId("ai-product-manager", staleProfile, serverPlanB),
        )
        val syncedProfileB = LearningProfile("llm-evaluation-engineer", "beginner", "g", 24, "")
        assertEquals(
            "llm-evaluation-engineer",
            resolveSyncedRoleId("ai-product-manager", syncedProfileB, null),
        )

        // 2. Wire check: POST /plans/recalculate sends role_id and source_plan_id
        var seenPath: String? = null
        var seenBody = ""
        val serverSocket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            serverSocket.accept().use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val reqLine = readLineAscii(input) ?: return@use
                seenPath = reqLine.split(' ').getOrNull(1)
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                if (contentLen > 0) {
                    seenBody = readExact(input, contentLen).toString(Charsets.UTF_8)
                }
                val body = """{"plan":{"id":"plan-a2","role_id":"ai-product-manager","version":2,"daily_minutes":60,"replan_reason":"ok","tasks":[]}}""".toByteArray(Charsets.UTF_8)
                val head = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                sock.getOutputStream().apply {
                    write(head)
                    write(body)
                    flush()
                }
            }
        }
        try {
            val api = CareerPilotApi("http://127.0.0.1:${serverSocket.localPort}/api/v1")
            val plan = api.recalculatePlan(
                token = "tok",
                dailyMinutes = 60,
                reason = "调整时长",
                roleId = "ai-product-manager",
                sourcePlanId = "plan-a1",
            )
            assertEquals("/api/v1/plans/recalculate", seenPath)
            assertTrue(seenBody.contains(""""role_id":"ai-product-manager""""))
            assertTrue(seenBody.contains(""""source_plan_id":"plan-a1""""))
            assertEquals("plan-a2", plan?.id)
            assertEquals(60, plan?.dailyMinutes)
        } finally {
            serverSocket.close()
            serverThread.join(1_000)
        }
    }

    private fun readLineAscii(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toByteArray().toString(Charsets.US_ASCII)
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toByteArray().toString(Charsets.US_ASCII)
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n == -1) break
            offset += n
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }
}
