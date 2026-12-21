package com.careerpilot.app

internal data class RoleSummary(
    val id: String,
    val name: String,
    val isCustom: Boolean = false,
    val sourceType: String = "official",
)

internal data class CustomSkillDraft(
    val name: String,
    val weight: Double = 1.0,
    val targetMastery: Double = 0.8,
    val rationale: String = "",
)

internal data class CustomRolePreviewResult(
    val roleName: String,
    val summary: String,
    val jdHighlights: List<String>,
    val skills: List<CustomSkillDraft>,
)

internal data class CustomRoleCreateResult(
    val role: RoleSummary,
    val skills: List<SkillSummary>,
    val questionCount: Int,
    val documentCount: Int,
    val switchedProfile: Boolean,
)

internal data class JdSkillGapItem(
    val skillId: String,
    val skillName: String,
    val currentScore: Double,
    val targetMastery: Double,
    val jdPriority: String,
    val matchedPoints: List<String>,
    val gapPoints: List<String>,
)

internal data class JdMatchResult(
    val roleId: String,
    val roleName: String,
    val overallMatchScore: Int,
    val summary: String,
    val recommendedFocus: String,
    val skillGaps: List<JdSkillGapItem>,
    val plan: TrainingPlan?,
    val analysisId: String? = null,
)

internal data class SkillSummary(
    val id: String,
    val name: String,
    val weight: Double,
    val targetMastery: Double,
)

internal data class LearningProfile(
    val roleId: String,
    val level: String,
    val goal: String,
    val dailyMinutes: Int,
    val preferences: String,
)

internal data class LearnerAccount(
    val id: String,
    val email: String,
    val displayName: String,
    val accountRole: String,
)

internal data class ChangePasswordResult(
    val accessToken: String,
    val expiresAt: String,
    val revokedSessions: Int,
)

internal data class RecentAccountEntry(
    val email: String,
    val displayName: String,
)

internal data class SkillMasteryItem(
    val skillId: String,
    val skillName: String,
    val score: Double,
    val targetMastery: Double,
    val weight: Double,
    val sampleCount: Int,
    val confidence: String,
    val updatedAt: String,
)

internal data class MasteryResponse(
    val roleId: String,
    val items: List<SkillMasteryItem>,
)

internal data class MasteryChangeItem(
    val id: String,
    val skillId: String,
    val skillName: String,
    val sourceType: String,
    val beforeScore: Double,
    val afterScore: Double,
    val reason: String,
    val createdAt: String,
)

internal data class PlanHistoryItem(
    val id: String,
    val version: Int,
    val dailyMinutes: Int,
    val active: Boolean,
    val replanReason: String,
    val createdAt: String,
)

internal data class LearningReport(
    val roleId: String,
    val mastery: List<SkillMasteryItem>,
    val changes: List<MasteryChangeItem>,
    val planHistory: List<PlanHistoryItem>,
    val completedTasks: Int,
    val totalTasks: Int,
)

internal data class MistakeItem(
    val id: String,
    val skillId: String,
    val skillName: String,
    val questionId: String,
    val prompt: String,
    val selectedAnswer: String,
    val correctAnswer: String,
    val explanation: String,
    val errorTags: List<String>,
    val resolved: Boolean,
    val createdAt: String,
    val stabilityDays: Double = 0.4,
    val difficulty: Double = 5.5,
    val retrievability: Double = 1.0,
    val reps: Int = 0,
    val lapses: Int = 1,
    val nextReviewAt: String? = null,
    val dueForReview: Boolean = !resolved,
)

internal data class TutorContextWeakSkill(
    val skillId: String,
    val skillName: String,
    val score: Double,
    val targetMastery: Double,
)

internal data class TutorContextSummary(
    val roleId: String,
    val weakSkills: List<TutorContextWeakSkill>,
    val errorFocus: List<String>,
    val dueMistakeCount: Int,
    val nextTaskTitle: String?,
    val suggestedPrompts: List<String>,
)

internal data class TrainingTask(
    val id: String,
    val day: Int,
    val skillId: String,
    val skillName: String,
    val taskType: String,
    val title: String,
    val activity: String,
    val minutes: Int,
    val difficulty: String,
    val sourcePath: String?,
    val status: String,
)

internal data class TrainingPlan(
    val id: String,
    val roleId: String,
    val version: Int,
    val dailyMinutes: Int,
    val replanReason: String,
    val tasks: List<TrainingTask>,
)

internal data class RubricItem(
    val criterion: String,
    val maxScore: Int,
    val guidance: String,
)

internal data class PracticalCaseSummary(
    val id: String,
    val roleId: String,
    val skillId: String,
    val skillName: String,
    val difficulty: String,
    val prompt: String,
    val rubric: List<RubricItem>,
    val sourcePath: String?,
)

internal data class AttemptOption(val id: String, val text: String)

internal data class AttemptQuestion(
    val id: String,
    val prompt: String,
    val skillId: String,
    val skillName: String,
    val difficulty: String,
    val sourcePath: String?,
    val options: List<AttemptOption>,
    val rubric: List<RubricItem>,
)

internal data class AttemptSkillResult(
    val skillId: String,
    val skillName: String,
    val correct: Int,
    val total: Int,
    val score: Double?,
)

internal data class AttemptFeedback(
    val questionId: String,
    val selectedOptionId: String,
    val correctOptionId: String,
    val correct: Boolean,
    val explanation: String,
    val errorTags: List<String>,
)

internal data class RubricBreakdownItem(
    val criterion: String,
    val score: Double,
    val maxScore: Double,
    val comment: String,
)

internal data class AttemptResult(
    val correct: Int,
    val total: Int,
    val score: Double?,
    val skills: List<AttemptSkillResult>,
    val plan: TrainingPlan?,
    val errorFocus: List<String>,
    val feedback: List<AttemptFeedback>,
    val rubricBreakdown: List<RubricBreakdownItem>,
    val totalScore: Double?,
    val maxScore: Double?,
    val suggestions: List<String>,
    val gradingMode: String?,
    val reviewNotice: String? = null,
) {
    val corrections: List<String>
        get() = feedback.filter { !it.correct && it.explanation.isNotBlank() }.map { it.explanation }
}

internal data class TrainingAttempt(
    val id: String,
    val roleId: String,
    val kind: String,
    val taskId: String?,
    val status: String,
    val questions: List<AttemptQuestion>,
    val result: AttemptResult?,
)

internal data class CaseSubmissionSummary(
    val id: String,
    val submittedAt: String,
    val skillName: String,
    val gradingMode: String?,
    val score: Double?,
    val maxScore: Double?,
)

internal data class AgentRunEvent(
    val seq: Int,
    val kind: String,
    val stage: String,
    val status: String,
    val reworkCount: Int,
    val message: String?,
    val resourceId: String?,
    val errorMessage: String?,
    val createdAt: String?,
)

internal data class AgentRunDetail(
    val runId: String,
    val taskId: String,
    val status: String,
    val stage: String,
    val reworkCount: Int,
    val resourceId: String?,
    val errorMessage: String?,
    val resultSummaryText: String?,
    val events: List<AgentRunEvent>,
    val lastEventId: Int,
)

internal data class CitationItem(
    val id: String,
    val citationIndex: Int,
    val chunkId: Int?,
    val sourcePath: String,
    val title: String,
    val heading: String,
    val startLine: Int,
    val snippet: String,
)

internal data class LearningResourceDetail(
    val id: String,
    val runId: String,
    val title: String,
    val lectureMarkdown: String,
    val caseGuideMarkdown: String,
    val exerciseJsonText: String,
    val reviewReportText: String,
    val published: Boolean,
    val manualReviewNote: String?,
    val citations: List<CitationItem>,
)

internal data class SourceChunkDetail(
    val chunkId: Int,
    val documentId: Int?,
    val sourcePath: String,
    val title: String,
    val heading: String,
    val startLine: Int,
    val text: String,
    val contentSha256: String?,
)

internal data class TutorConversation(
    val id: String,
    val roleId: String,
    val title: String,
    val createdAt: String,
    val updatedAt: String,
)

internal data class TutorMessage(
    val id: String,
    val conversationId: String,
    val clientMessageId: String,
    val role: String,
    val content: String,
    val citations: List<CitationItem>,
    val retrievalMode: String?,
    val status: String,
    val errorDetail: String?,
    val createdAt: String,
)

internal sealed interface TutorStreamEvent {
    data class Meta(
        val conversationId: String,
        val messageId: String,
        val clientMessageId: String,
        val retrievalMode: String?,
        val citations: List<CitationItem>,
    ) : TutorStreamEvent

    data class Delta(val text: String) : TutorStreamEvent

    data class Done(
        val messageId: String,
        val status: String,
        val citations: List<CitationItem>,
    ) : TutorStreamEvent

    data class Error(val code: String?, val message: String) : TutorStreamEvent
}

internal sealed interface RunStreamEvent {
    data class Frame(val event: AgentRunEvent) : RunStreamEvent
    data class End(val lastSeq: Int, val reachedTerminal: Boolean) : RunStreamEvent
}

internal data class SseFrame(
    val id: String? = null,
    val event: String = "message",
    val data: String = "",
)
