package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal enum class MainTab(val label: String, val icon: ImageVector) {
    TODAY("今日", CareerPilotIcons.CalendarCheck),
    TRAINING("训练", CareerPilotIcons.Target),
    TUTOR("助教", CareerPilotIcons.Sparkles),
    CAPABILITY("能力", CareerPilotIcons.BarChart),
    PROFILE("我的", CareerPilotIcons.UserCircle),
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
    var returnTabName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlanDay by rememberSaveable(profile.roleId) { mutableIntStateOf(0) }
    var showCatalog by rememberSaveable { mutableStateOf(false) }
    var dataVersion by remember { mutableIntStateOf(0) }
    var requestedCapabilitySection by remember { mutableStateOf<Int?>(null) }
    var requestedTutorPrompt by remember { mutableStateOf<String?>(null) }

    fun openTrainingRoute(route: TrainingRoute, originTab: MainTab? = null) {
        returnTabName = originTab?.name
        trainingRoute = route
        currentTabName = MainTab.TRAINING.name
    }

    fun closeTrainingRoute() {
        val backTo = returnTabName?.let { saved ->
            MainTab.entries.firstOrNull { it.name == saved }
        }
        trainingRoute = TrainingRoute.Hub
        returnTabName = null
        if (backTo != null) {
            currentTabName = backTo.name
        }
    }

    val roleName = roles.firstOrNull { it.id == profile.roleId }?.name ?: profile.roleId
    val isAtTabRoot = !(currentTab == MainTab.TRAINING && trainingRoute != TrainingRoute.Hub) &&
        !(currentTab == MainTab.PROFILE && showCatalog)
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showBottomBar = isAtTabRoot && !imeOpen

    BackHandler(enabled = isAtTabRoot && currentTab != MainTab.TODAY) {
        currentTabName = MainTab.TODAY.name
    }

    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors

    Scaffold(
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            if (showBottomBar) {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = cp.cardBorder)
                    NavigationBar(
                        containerColor = scheme.surface,
                        tonalElevation = 0.dp,
                    ) {
                        MainTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    returnTabName = null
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
                                icon = {
                                    Icon(
                                        tab.icon,
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                                label = {
                                    Text(
                                        tab.label,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = scheme.primary,
                                    selectedTextColor = scheme.primary,
                                    indicatorColor = scheme.primaryContainer,
                                    unselectedIconColor = scheme.onSurfaceVariant,
                                    unselectedTextColor = scheme.onSurfaceVariant,
                                ),
                            )
                        }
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
                    selectedDay = selectedPlanDay,
                    onSelectDay = { selectedPlanDay = it },
                    onDataChanged = { dataVersion++ },
                    onGoDiagnostic = {
                        openTrainingRoute(TrainingRoute.Diagnostic, originTab = MainTab.TODAY)
                    },
                    onStartTask = { task ->
                        val targetRoute = when (task.taskType) {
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
                        openTrainingRoute(targetRoute, originTab = MainTab.TODAY)
                    },
                    onUnauthorized = onUnauthorized,
                )

                MainTab.TRAINING -> when (val route = trainingRoute) {
                    TrainingRoute.Hub -> TrainingHubScreen(
                        roleName = roleName,
                        onOpenDiagnostic = { openTrainingRoute(TrainingRoute.Diagnostic) },
                        onOpenPracticalCases = { openTrainingRoute(TrainingRoute.PracticalCase()) },
                        onOpenQuiz = { openTrainingRoute(TrainingRoute.Quiz()) },
                        onOpenRunResource = { openTrainingRoute(TrainingRoute.RunResource()) },
                    )
                    TrainingRoute.Diagnostic -> DiagnosticScreen(
                        api = api,
                        token = token,
                        onBack = { closeTrainingRoute() },
                        onPlanUpdated = { dataVersion++ },
                        onViewPlan = {
                            returnTabName = null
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
                        onBack = { closeTrainingRoute() },
                        onDataChanged = { dataVersion++ },
                        onViewPlan = {
                            returnTabName = null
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
                        onBack = { closeTrainingRoute() },
                        onDataChanged = { dataVersion++ },
                        onViewPlan = {
                            returnTabName = null
                            trainingRoute = TrainingRoute.Hub
                            currentTabName = MainTab.TODAY.name
                        },
                        onViewMistakes = {
                            returnTabName = null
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
                        onBack = { closeTrainingRoute() },
                        onUnauthorized = onUnauthorized,
                    )
                }

                MainTab.TUTOR -> TutorScreen(
                    api = api,
                    token = token,
                    profile = profile,
                    roleName = roleName,
                    requestedPrompt = requestedTutorPrompt,
                    onPromptConsumed = { requestedTutorPrompt = null },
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
                        openTrainingRoute(TrainingRoute.Diagnostic, originTab = MainTab.CAPABILITY)
                    },
                    onAskTutor = { prompt ->
                        requestedTutorPrompt = prompt
                        currentTabName = MainTab.TUTOR.name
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
