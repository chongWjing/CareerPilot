package com.careerpilot.app

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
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
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("实战训练中心", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    StatusBadge(roleName, BadgeTone.PRIMARY, showDot = true)
                }
                Text(
                    "诊断短板 · 岗位实战 · 强化巩固 · 智能精讲",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        item {
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 20.dp,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(144.dp),
                ) {
                    Image(
                        painter = painterResource(roleCoverDrawableRes(roleName)),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Surface(
                        color = cp.cardSurface.copy(alpha = 0.88f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, cp.cardBorder),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = "推荐实战 · Case + Rubric",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TactileIconBadge(
                            drawableRes = R.drawable.cp_icon_case,
                            size = 48.dp,
                            cornerRadius = 14.dp,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "岗位实战任务",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = scheme.onSurface,
                            )
                            Text(
                                "围绕真实业务场景提交方案，依据 20 分制 Rubric 获取分项评分与改进建议。",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    Button(
                        onClick = onOpenPracticalCases,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.primary,
                            contentColor = scheme.onPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp),
                    ) {
                        Text("进入实战案例", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        item {
            CompactTrainingCard(
                iconDrawableRes = R.drawable.cp_icon_diagnostic,
                badge = "摸底诊断",
                badgeTone = BadgeTone.PRIMARY,
                title = "能力诊断",
                description = "8 道结构化摸底题，定位短板并生成七天训练计划。",
                onClick = onOpenDiagnostic,
            )
        }

        item {
            CompactTrainingCard(
                iconDrawableRes = R.drawable.cp_icon_quiz,
                badge = "强化巩固",
                badgeTone = BadgeTone.SUCCESS,
                title = "阶段强化测验",
                description = "按薄弱项与错题加权组卷（最多 5 题），实时更新掌握度。",
                onClick = onOpenQuiz,
            )
        }

        item {
            CompactTrainingCard(
                iconDrawableRes = R.drawable.cp_icon_agents,
                badge = "多智能体",
                badgeTone = BadgeTone.WARNING,
                title = "智能讲义与运行记录",
                description = "发起讲义与指南生成，追踪审核返工并展开引用原文。",
                onClick = onOpenRunResource,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactTrainingCard(
    @DrawableRes iconDrawableRes: Int,
    badge: String,
    badgeTone: BadgeTone,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    val cp = CpTheme.colors
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = cp.cardSurface,
        border = BorderStroke(1.dp, cp.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TactileIconBadge(
                drawableRes = iconDrawableRes,
                size = 50.dp,
                cornerRadius = 14.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    StatusBadge(badge, badgeTone)
                }
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = CareerPilotIcons.ChevronRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
