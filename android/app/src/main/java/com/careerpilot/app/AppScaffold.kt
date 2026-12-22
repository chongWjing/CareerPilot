package com.careerpilot.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

private enum class ProfileSubRoute {
    MAIN,
    CATALOG,
    CUSTOM_ROLE,
    JD_MATCH,
}

@Composable
internal fun AppScaffold(
    api: CareerPilotApi,
    sessions: SessionPersistence,
    token: String,
    account: LearnerAccount,
    roles: List<RoleSummary>,
    profile: LearningProfile,
    onAccountUpdated: (LearnerAccount) -> Unit,
    onTokenRotated: suspend (String) -> Unit,
    onPasswordRecoveryToLogin: suspend (String, Boolean) -> Unit,
    onProfileUpdated: (LearningProfile) -> Unit,
    onRolesUpdated: (List<RoleSummary>) -> Unit,
    onOpenSwitchAccount: () -> Unit,
    onRequestLogout: () -> Unit,
    onUnauthorized: suspend (String) -> Unit,
) {
    var currentTabName by rememberSaveable { mutableStateOf(MainTab.TODAY.name) }
    val currentTab = MainTab.entries.firstOrNull { it.name == currentTabName } ?: MainTab.TODAY
    var trainingRoute by rememberSaveable(stateSaver = TrainingRouteSaver) { mutableStateOf(TrainingRoute.Hub) }
    var returnTabName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlanDay by rememberSaveable(profile.roleId) { mutableIntStateOf(0) }
    var profileSubRouteName by rememberSaveable { mutableStateOf(ProfileSubRoute.MAIN.name) }
    val profileSubRoute = ProfileSubRoute.entries.firstOrNull { it.name == profileSubRouteName }
        ?: ProfileSubRoute.MAIN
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
        !(currentTab == MainTab.PROFILE && profileSubRoute != ProfileSubRoute.MAIN)
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val showBottomBar = isAtTabRoot && !imeOpen

    BackHandler(enabled = isAtTabRoot && currentTab != MainTab.TODAY) {
        currentTabName = MainTab.TODAY.name
    }

    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            if (showBottomBar) {
                FloatingBottomNavBar(
                    currentTab = currentTab,
                    onSelectTab = { tab ->
                        returnTabName = null
                        if (tab != currentTab) {
                            currentTabName = tab.name
                        }
                        if (tab == MainTab.TRAINING) {
                            trainingRoute = TrainingRoute.Hub
                        }
                        if (tab == MainTab.PROFILE) {
                            profileSubRouteName = ProfileSubRoute.MAIN.name
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        AppScreenBackdrop {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
            ) {
                Crossfade(
                    targetState = currentTab,
                    animationSpec = tween(durationMillis = 220),
                    label = "mainTabCrossfade",
                ) { tab ->
                    when (tab) {
                MainTab.TODAY -> TodayScreen(
                    api = api,
                    token = token,
                    accountId = account.id,
                    profile = profile,
                    roleName = roleName,
                    dataVersion = dataVersion,
                    selectedDay = selectedPlanDay,
                    onSelectDay = { selectedPlanDay = it },
                    onProfileUpdated = onProfileUpdated,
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

                MainTab.PROFILE -> when (profileSubRoute) {
                    ProfileSubRoute.CATALOG -> RoleCatalogScreen(
                        api = api,
                        token = token,
                        initialRoleId = profile.roleId,
                        onBack = { profileSubRouteName = ProfileSubRoute.MAIN.name },
                    )
                    ProfileSubRoute.CUSTOM_ROLE -> CustomRoleCreatorScreen(
                        api = api,
                        token = token,
                        accountId = account.id,
                        roles = roles,
                        currentRoleId = profile.roleId,
                        onRolesUpdated = onRolesUpdated,
                        onApplySwitchedRole = { newRoleId ->
                            onProfileUpdated(profile.copy(roleId = newRoleId))
                            dataVersion++
                        },
                        onBack = { profileSubRouteName = ProfileSubRoute.MAIN.name },
                        onUnauthorized = onUnauthorized,
                    )
                    ProfileSubRoute.JD_MATCH -> JdMatchScreen(
                        api = api,
                        token = token,
                        accountId = account.id,
                        profile = profile,
                        roleName = roleName,
                        onPlanReplanned = {
                            dataVersion++
                            profileSubRouteName = ProfileSubRoute.MAIN.name
                            currentTabName = MainTab.TODAY.name
                        },
                        onBack = { profileSubRouteName = ProfileSubRoute.MAIN.name },
                        onUnauthorized = onUnauthorized,
                    )
                    ProfileSubRoute.MAIN -> ProfileTabScreen(
                        api = api,
                        sessions = sessions,
                        token = token,
                        account = account,
                        roles = roles,
                        profile = profile,
                        onAccountUpdated = onAccountUpdated,
                        onTokenRotated = onTokenRotated,
                        onPasswordRecoveryToLogin = onPasswordRecoveryToLogin,
                        onProfileUpdated = { updated ->
                            onProfileUpdated(updated)
                            dataVersion++
                        },
                        onOpenCatalog = { profileSubRouteName = ProfileSubRoute.CATALOG.name },
                        onOpenCustomRole = { profileSubRouteName = ProfileSubRoute.CUSTOM_ROLE.name },
                        onOpenJdMatch = { profileSubRouteName = ProfileSubRoute.JD_MATCH.name },
                        onOpenSwitchAccount = onOpenSwitchAccount,
                        onRequestLogout = onRequestLogout,
                        onUnauthorized = onUnauthorized,
                    )
                }
            }
                }
            }
        }
    }
}

@Composable
internal fun FloatingBottomNavBar(
    currentTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val cp = CpTheme.colors
    val dark = isSystemInDarkTheme()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = cp.cardSurface.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, cp.cardBorder),
            shadowElevation = if (dark) 2.dp else 4.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MainTab.entries.forEach { tab ->
                    val isSelected = currentTab == tab
                    val pillColor by animateColorAsState(
                        targetValue = if (isSelected) cp.subtleSurface else Color.Transparent,
                        animationSpec = tween(durationMillis = 180),
                        label = "navPillBg_${tab.name}",
                    )
                    val contentColor by animateColorAsState(
                        targetValue = if (isSelected) scheme.onSurface else scheme.onSurfaceVariant,
                        animationSpec = tween(durationMillis = 180),
                        label = "navPillFg_${tab.name}",
                    )
                    Surface(
                        onClick = { onSelectTab(tab) },
                        shape = RoundedCornerShape(12.dp),
                        color = pillColor,
                        modifier = Modifier
                            .weight(1f)
                            .semantics {
                                selected = isSelected
                            },
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                                tint = contentColor,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = tab.label,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = contentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
