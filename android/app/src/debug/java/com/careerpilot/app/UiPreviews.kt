package com.careerpilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
internal fun LoginHeroAndFormPreview() {
    CareerPilotTheme(darkTheme = false) {
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BrandLogoMark(size = 40.dp)
                    Column {
                        Text("CareerPilot", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("AI 岗位实战训练平台", style = MaterialTheme.typography.bodySmall)
                    }
                }
                AccountEditorialHero(
                    badgeText = "AI 岗位能力驾驶舱",
                    headline = "精准诊断短板，实战进阶更快",
                )
                SurfaceCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SignInForm(busy = false, onModeChange = {}) { _, _, _, _ -> }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
internal fun TrainingHubLightPreview() {
    CareerPilotTheme(darkTheme = false) {
        AppScreenBackdrop {
            TrainingHubScreen(
                roleName = "AI 产品经理",
                onOpenDiagnostic = {},
                onOpenPracticalCases = {},
                onOpenQuiz = {},
                onOpenRunResource = {},
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
internal fun TrainingHubDarkPreview() {
    CareerPilotTheme(darkTheme = true) {
        AppScreenBackdrop {
            TrainingHubScreen(
                roleName = "大模型评测工程师",
                onOpenDiagnostic = {},
                onOpenPracticalCases = {},
                onOpenQuiz = {},
                onOpenRunResource = {},
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
internal fun CapabilityRadarPreview() {
    val mockSkills = listOf(
        SkillMasteryItem(
            skillId = "s1",
            skillName = "场景与需求拆解",
            score = 0.72,
            targetMastery = 0.80,
            weight = 1.0,
            sampleCount = 4,
            confidence = "medium",
            updatedAt = "",
        ),
        SkillMasteryItem(
            skillId = "s2",
            skillName = "AI 功能设计",
            score = 0.85,
            targetMastery = 0.80,
            weight = 1.0,
            sampleCount = 6,
            confidence = "high",
            updatedAt = "",
        ),
        SkillMasteryItem(
            skillId = "s3",
            skillName = "质量与风险评估",
            score = 0.48,
            targetMastery = 0.80,
            weight = 1.0,
            sampleCount = 2,
            confidence = "low",
            updatedAt = "",
        ),
        SkillMasteryItem(
            skillId = "s4",
            skillName = "上线指标设计",
            score = 0.65,
            targetMastery = 0.80,
            weight = 1.0,
            sampleCount = 3,
            confidence = "medium",
            updatedAt = "",
        ),
    )
    CareerPilotTheme(darkTheme = false) {
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                HeroBannerCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("岗位综合胜任度", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("1 / 4 项达标 · 目标 80%", style = MaterialTheme.typography.bodySmall)
                        }
                        ProgressRing(progress = 0.675f, centerLabel = "68%", subLabel = "当前")
                    }
                }
                SkillRadarChart(items = mockSkills, modifier = Modifier.fillMaxWidth())
                MasteryBarWithTarget(
                    score = 0.72f,
                    target = 0.80f,
                    fillColor = MaterialTheme.colorScheme.primary,
                    trackColor = CpTheme.colors.subtleSurface,
                    tickColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 760)
@Preview(showBackground = true, widthDp = 360, heightDp = 760, fontScale = 1.3f)
@Composable
internal fun TodayScreenCompactPreview() {
    val sampleTasks = listOf(
        TrainingTask(
            id = "t1",
            day = 1,
            skillId = "s1",
            skillName = "场景与需求拆解",
            taskType = "study",
            title = "知识库助理入职场景拆解",
            activity = "整理拒答边界与可验证验收条件",
            minutes = 15,
            difficulty = "basic",
            sourcePath = "knowledge/ai-product-manager/requirements-discovery.md",
            status = "completed",
        ),
        TrainingTask(
            id = "t2",
            day = 2,
            skillId = "s2",
            skillName = "上线指标",
            taskType = "practical_case",
            title = "设计灰度验收与护栏方案",
            activity = "编写 14 天灰度采样窗口、基线对照与回滚触发指标",
            minutes = 25,
            difficulty = "challenge",
            sourcePath = null,
            status = "pending",
        ),
    )
    val plan = TrainingPlan(
        id = "p-preview",
        roleId = "ai-product-manager",
        version = 2,
        dailyMinutes = 45,
        replanReason = "",
        tasks = sampleTasks,
    )
    val overview = summarizeTodayPlan(plan, selectedDay = 2)
    CareerPilotTheme(darkTheme = false) {
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TodayFocusTaskCard(
                    overview = overview,
                    busyTaskId = null,
                    onStartTask = {},
                    onMarkCompleted = {},
                    onSelectDay = {},
                    onOpenReplan = {},
                )
                TodayWeeklyProgressStrip(
                    plan = plan,
                    remainingMinutes = overview.remainingMinutes,
                    syncing = false,
                )
                TodayTaskRowCard(
                    task = sampleTasks[1],
                    isFeatured = true,
                    busyTaskId = null,
                    onStartTask = {},
                    onChangeStatus = { _, _ -> },
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
internal fun EmptyAndComponentsPreview() {
    CareerPilotTheme(darkTheme = false) {
        AppScreenBackdrop {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TactileIconBadge(R.drawable.cp_icon_diagnostic)
                    TactileIconBadge(R.drawable.cp_icon_case)
                    TactileIconBadge(R.drawable.cp_icon_quiz)
                    TactileIconBadge(R.drawable.cp_icon_agents)
                    TactileIconBadge(R.drawable.cp_icon_knowledge)
                }
                PrimaryGradientButton(
                    text = "立即开始实战训练",
                    onClick = {},
                    modifier = Modifier.fillMaxWidth(),
                )
                EmptyStateCard(
                    title = "当前筛选下没有错题记录",
                    description = "答题产生的错题会自动沉淀到这里，供阶段强化测验复训。",
                    actionLabel = "开始阶段测验",
                    onAction = {},
                )
                FloatingBottomNavBar(
                    currentTab = MainTab.TODAY,
                    onSelectTab = {},
                )
            }
        }
    }
}
