package com.careerpilot.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun TrainingHubScreen(
    roleName: String,
    onOpenDiagnostic: () -> Unit,
    onOpenPracticalCases: () -> Unit,
    onOpenQuiz: () -> Unit,
    onOpenRunResource: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("实战训练中心", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                StatusBadge(roleName, BadgeTone.PRIMARY)
            }
        }

        item {
            TrainingModeCard(
                badge = "摸底诊断",
                title = "能力诊断",
                description = "8 道结构化诊断题，定位薄弱能力项与错因并生成/刷新七天训练计划。",
                buttonText = "进入能力诊断",
                primary = true,
                onClick = onOpenDiagnostic,
            )
        }

        item {
            TrainingModeCard(
                badge = "岗位实战",
                title = "岗位实战任务（Case + Rubric）",
                description = "浏览已审核的真实岗位案例与评分规范（Rubric），提交方案获取逐条分项评分与改进建议。",
                buttonText = "进入实战案例",
                primary = true,
                onClick = onOpenPracticalCases,
            )
        }

        item {
            TrainingModeCard(
                badge = "强化巩固",
                title = "阶段强化测验（Quiz）",
                description = "按薄弱能力项或错题复训组卷（最多 5 题），交卷后实时更新掌握度并重排后续计划。",
                buttonText = "进入阶段测验",
                primary = false,
                onClick = onOpenQuiz,
            )
        }

        item {
            TrainingModeCard(
                badge = "多智能体生成",
                title = "训练运行与资源阅读（SSE）",
                description = "从训练任务发起讲义/实战指南/练习生成，实时追踪审核与返工进度，支持断线续播与引用原文展开。",
                buttonText = "打开运行与资源",
                primary = false,
                onClick = onOpenRunResource,
            )
        }
    }
}

@Composable
private fun TrainingModeCard(
    badge: String,
    title: String,
    description: String,
    buttonText: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusBadge(badge, if (primary) BadgeTone.PRIMARY else BadgeTone.NEUTRAL)
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            if (primary) {
                Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(buttonText) }
            } else {
                OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(buttonText) }
            }
        }
    }
}
