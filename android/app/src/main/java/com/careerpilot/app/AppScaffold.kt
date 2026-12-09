package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity

internal enum class MainTab(val label: String, val icon: ImageVector) {
    TODAY("今日", Icons.Default.Home),
    TRAINING("训练", Icons.Default.PlayArrow),
    TUTOR("助教", Icons.Default.Email),
    CAPABILITY("能力", Icons.Default.Star),
    PROFILE("我的", Icons.Default.Person),
}

internal sealed interface TrainingRoute {
    data object Hub : TrainingRoute
    data object Diagnostic : TrainingRoute
    data class PracticalCase(
        val skillId: String? = null,
        val taskId: String? = null,
        val questionId: String? = null,
    ) : TrainingRoute

    data class Quiz(
        val skillId: String? = null,
        val taskId: String? = null,
    ) : TrainingRoute

    data class RunResource(
        val taskId: String? = null,
        val taskTitle: String? = null,
        val runId: String? = null,
        val autoStart: Boolean = false,
    ) : TrainingRoute
}

private val TrainingRouteSaver = listSaver<TrainingRoute, String>(
    save = { route ->
        when (route) {
            TrainingRoute.Hub -> listOf("hub")
            TrainingRoute.Diagnostic -> listOf("diagnostic")
            is TrainingRoute.PracticalCase -> listOf(
                "case",
                route.skillId.orEmpty(),
                route.taskId.orEmpty(),
                route.questionId.orEmpty(),
            )
            is TrainingRoute.Quiz -> listOf(
                "quiz",
                route.skillId.orEmpty(),
                route.taskId.orEmpty(),
            )
            is TrainingRoute.RunResource -> listOf(
                "run",
                route.taskId.orEmpty(),
                route.taskTitle.orEmpty(),
                route.runId.orEmpty(),
                route.autoStart.toString(),
            )
        }
    },
    restore = { list ->
        when (list.firstOrNull()) {
            "diagnostic" -> TrainingRoute.Diagnostic
            "case" -> TrainingRoute.PracticalCase(
                skillId = list.getOrNull(1)?.ifBlank { null },
                taskId = list.getOrNull(2)?.ifBlank { null },
                questionId = list.getOrNull(3)?.ifBlank { null },
            )
            "quiz" -> TrainingRoute.Quiz(
                skillId = list.getOrNull(1)?.ifBlank { null },
                taskId = list.getOrNull(2)?.ifBlank { null },
            )
            "run" -> TrainingRoute.RunResource(
                taskId = list.getOrNull(1)?.ifBlank { null },
                taskTitle = list.getOrNull(2)?.ifBlank { null },
                runId = list.getOrNull(3)?.ifBlank { null },
                autoStart = list.getOrNull(4)?.toBoolean() ?: false,
            )
            else -> TrainingRoute.Hub
        }
    },
)

@Composable
internal fun AppScaffold(
    api: CareerPilotApi,
    token: String,
    roles: List<RoleSummary>,
    profile: LearningProfile,
    onProfileUpdated: (LearningProfile) -> Unit,
    onLogout: suspend () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    var currentTabName by rememberSaveable { mutableStateOf(MainTab.TODAY.name) }
    val currentTab = MainTab.entries.firstOrNull { it.name == currentTabName } ?: MainTab.TODAY
    var trainingRoute by rememberSaveable(stateSaver = TrainingRouteSaver) { mutableStateOf(TrainingRoute.Hub) }
    var showCatalog by rememberSaveable { mutableStateOf(false) }
    var dataVersion by remember { mutableIntStateOf(0) }
    var requestedCapabilitySection by remember { mutableStateOf<Int?>(null) }

    val roleName = roles.firstOrNull { it.id == profile.roleId }?.name ?: profile.roleId
    val isAtTabRoot = !(currentTab == MainTab.TRAINING && trainingRoute != TrainingRoute.Hub) &&
        !(currentTab == MainTab.PROFILE && showCatalog)
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showBottomBar = isAtTabRoot && !imeOpen

    BackHandler(enabled = isAtTabRoot && currentTab != MainTab.TODAY) {
        currentTabName = MainTab.TODAY.name
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    MainTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = {
                                if (tab != currentTab) {
                                    currentTabName = tab.name
                                }
                                if (tab == MainTab.TRAINING) {
                                    trainingRoute = TrainingRoute.Hub
                                }
                                if (tab == MainTab.PROFILE) {
                                    showCatalog = false
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            when (currentTab) {
                MainTab.TODAY -> TodayScreen(
                    api = api,
                    token = token,
                    profile = profile,
                    roleName = roleName,
                    dataVersion = dataVersion,
                    onDataChanged = { dataVersion++ },
                    onGoDiagnostic = {
                        currentTabName = MainTab.TRAINING.name
                        trainingRoute = TrainingRoute.Diagnostic
                    },
                    onStartTask = { task ->
                        currentTabName = MainTab.TRAINING.name
                        trainingRoute = when (task.taskType) {
                            "practical_case" -> TrainingRoute.PracticalCase(
                                skillId = task.skillId.ifBlank { null },
                                taskId = task.id.ifBlank { null },
                            )
                            "quiz" -> TrainingRoute.Quiz(
                                skillId = task.skillId.ifBlank { null },
                                taskId = task.id.ifBlank { null },
                            )
                            else -> TrainingRoute.RunResource(
                                taskId = task.id.ifBlank { null },
                                taskTitle = task.title,
                                autoStart = true,
                            )
                        }
                    },
                    onUnauthorized = onUnauthorized,
                )

                MainTab.TRAINING -> when (val route = trainingRoute) {
                    TrainingRoute.Hub -> TrainingHubScreen(
                        roleName = roleName,
                        onOpenDiagnostic = { trainingRoute = TrainingRoute.Diagnostic },
                        onOpenPracticalCases = { trainingRoute = TrainingRoute.PracticalCase() },
                        onOpenQuiz = { trainingRoute = TrainingRoute.Quiz() },
                        onOpenRunResource = { trainingRoute = TrainingRoute.RunResource() },
                    )
                    TrainingRoute.Diagnostic -> DiagnosticScreen(
                        api = api,
                        token = token,
                        onBack = { trainingRoute = TrainingRoute.Hub },
                        onPlanUpdated = { dataVersion++ },
                        onViewPlan = {
                            trainingRoute = TrainingRoute.Hub
                            currentTabName = MainTab.TODAY.name
                        },
                        onUnauthorized = onUnauthorized,
                    )
                    is TrainingRoute.PracticalCase -> PracticalCaseScreen(
                        api = api,
                        token = token,
                        roleId = profile.roleId,
                        initialSkillId = route.skillId,
                        initialTaskId = route.taskId,
                        initialQuestionId = route.questionId,
                        onBack = { trainingRoute = TrainingRoute.Hub },
                        onDataChanged = { dataVersion++ },
                        onViewPlan = {
                            trainingRoute = TrainingRoute.Hub
                            currentTabName = MainTab.TODAY.name
                        },
                        onUnauthorized = onUnauthorized,
                    )
                    is TrainingRoute.Quiz -> QuizScreen(
                        api = api,
                        token = token,
                        roleId = profile.roleId,
                        initialSkillId = route.skillId,
                        initialTaskId = route.taskId,
                        onBack = { trainingRoute = TrainingRoute.Hub },
                        onDataChanged = { dataVersion++ },
                        onViewPlan = {
                            trainingRoute = TrainingRoute.Hub
                            currentTabName = MainTab.TODAY.name
                        },
                        onViewMistakes = {
                            trainingRoute = TrainingRoute.Hub
                            requestedCapabilitySection = 1
                            currentTabName = MainTab.CAPABILITY.name
                        },
                        onUnauthorized = onUnauthorized,
                    )
                    is TrainingRoute.RunResource -> RunResourceScreen(
                        api = api,
                        token = token,
                        initialTaskId = route.taskId,
                        initialTaskTitle = route.taskTitle,
                        initialRunId = route.runId,
                        autoStart = route.autoStart,
                        onBack = { trainingRoute = TrainingRoute.Hub },
                        onUnauthorized = onUnauthorized,
                    )
                }

                MainTab.TUTOR -> TutorScreen(
                    api = api,
                    token = token,
                    profile = profile,
                    roleName = roleName,
                    onUnauthorized = onUnauthorized,
                )

                MainTab.CAPABILITY -> CapabilityScreen(
                    api = api,
                    token = token,
                    profile = profile,
                    roleName = roleName,
                    dataVersion = dataVersion,
                    requestedSection = requestedCapabilitySection,
                    onSectionConsumed = { requestedCapabilitySection = null },
                    onGoDiagnostic = {
                        currentTabName = MainTab.TRAINING.name
                        trainingRoute = TrainingRoute.Diagnostic
                    },
                    onUnauthorized = onUnauthorized,
                )

                MainTab.PROFILE -> if (showCatalog) {
                    RoleCatalogScreen(
                        api = api,
                        initialRoleId = profile.roleId,
                        onBack = { showCatalog = false },
                    )
                } else {
                    ProfileTabScreen(
                        api = api,
                        token = token,
                        roles = roles,
                        profile = profile,
                        onProfileUpdated = { updated ->
                            onProfileUpdated(updated)
                            dataVersion++
                        },
                        onOpenCatalog = { showCatalog = true },
                        onLogout = onLogout,
                        onUnauthorized = onUnauthorized,
                    )
                }
            }
        }
    }
}
