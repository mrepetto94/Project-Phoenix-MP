package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.BarChart
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import projectphoenix.shared.generated.resources.action_preview
import projectphoenix.shared.generated.resources.p1_free
import projectphoenix.shared.generated.resources.routines_more_options
import projectphoenix.shared.generated.resources.nav_choose_workout
import projectphoenix.shared.generated.resources.routine_overview_sets_count
import projectphoenix.shared.generated.resources.exercise_count_one
import projectphoenix.shared.generated.resources.exercise_count_other
import projectphoenix.shared.generated.resources.recent_sessions_state_expanded
import projectphoenix.shared.generated.resources.recent_sessions_state_collapsed
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.devil.phoenixproject.data.repository.ActiveCycleAction
import com.devil.phoenixproject.data.repository.TrainingCycleRepository
import com.devil.phoenixproject.domain.model.CycleProgress
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.TrainingCycle
import com.devil.phoenixproject.domain.model.WeightUnit
import com.devil.phoenixproject.domain.model.WorkoutSession
import com.devil.phoenixproject.presentation.manager.GroupedRoutineHistoryItem
import com.devil.phoenixproject.presentation.manager.HistoryItem
import com.devil.phoenixproject.presentation.manager.SingleSessionHistoryItem
import com.devil.phoenixproject.presentation.util.AchievedLoadPresentation
import com.devil.phoenixproject.presentation.util.rememberBodyweightExerciseIds
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.presentation.components.PhoenixGroupCard
import com.devil.phoenixproject.presentation.components.PhoenixMutedText
import com.devil.phoenixproject.presentation.components.PhoenixNavRow
import com.devil.phoenixproject.presentation.components.PhoenixScreenBackground
import com.devil.phoenixproject.presentation.components.PhoenixActivityRow
import com.devil.phoenixproject.presentation.components.PhoenixScreenDefaults
import com.devil.phoenixproject.presentation.components.PhoenixSectionTitle
import com.devil.phoenixproject.presentation.navigation.NavigationRoutes
import com.devil.phoenixproject.presentation.viewmodel.MainViewModel
import com.devil.phoenixproject.presentation.viewmodel.RoutineResumeEntryPoint
import com.devil.phoenixproject.ui.theme.Spacing
import com.devil.phoenixproject.util.KmpUtils
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import projectphoenix.shared.generated.resources.Res
import projectphoenix.shared.generated.resources.p1_connect_direct
import projectphoenix.shared.generated.resources.cd_strength_assessment_cta
import projectphoenix.shared.generated.resources.strength_assessment_cta_title
import projectphoenix.shared.generated.resources.cd_start_workout
import projectphoenix.shared.generated.resources.cd_streak
import projectphoenix.shared.generated.resources.cd_workout_completed
import projectphoenix.shared.generated.resources.insights_this_week
import projectphoenix.shared.generated.resources.cycles_day_numbered
import projectphoenix.shared.generated.resources.home_action_cycles
import projectphoenix.shared.generated.resources.home_action_routines
import projectphoenix.shared.generated.resources.home_cd_open_cycles
import projectphoenix.shared.generated.resources.home_cd_open_just_lift
import projectphoenix.shared.generated.resources.home_cd_open_routines
import projectphoenix.shared.generated.resources.home_cd_open_single_exercise
import projectphoenix.shared.generated.resources.home_no_recent_workouts
import projectphoenix.shared.generated.resources.home_no_routine_assigned
import projectphoenix.shared.generated.resources.home_recent_activity
import projectphoenix.shared.generated.resources.home_recent_activity_date_pattern
import projectphoenix.shared.generated.resources.home_recent_activity_date_time_separator
import projectphoenix.shared.generated.resources.home_recent_activity_group_detail
import projectphoenix.shared.generated.resources.home_recent_activity_many_reps
import projectphoenix.shared.generated.resources.home_recent_activity_many_sets
import projectphoenix.shared.generated.resources.home_recent_activity_one_rep
import projectphoenix.shared.generated.resources.home_recent_activity_one_set
import projectphoenix.shared.generated.resources.home_recent_activity_time_pattern
import projectphoenix.shared.generated.resources.home_workout_session_fallback
import projectphoenix.shared.generated.resources.just_lift
import projectphoenix.shared.generated.resources.nav_single_exercise
import projectphoenix.shared.generated.resources.start_workout
import projectphoenix.shared.generated.resources.weekday_initial_fri
import projectphoenix.shared.generated.resources.weekday_initial_mon
import projectphoenix.shared.generated.resources.weekday_initial_sat
import projectphoenix.shared.generated.resources.weekday_initial_sun
import projectphoenix.shared.generated.resources.weekday_initial_thu
import projectphoenix.shared.generated.resources.weekday_initial_tue
import projectphoenix.shared.generated.resources.weekday_initial_wed

private val HOME_CONTENT_MAX_WIDTH = PhoenixScreenDefaults.MaxContentWidth

@Composable
fun HomeScreen(
    navController: NavController,
    viewModel: MainViewModel,
    assessmentProfileId: String?,
    onNavigateToStrengthAssessment: (String) -> Unit,
    onConnectP1: ((String?) -> Unit)? = null,
) {
    val routines by viewModel.routines.collectAsState()
    val workoutStreak by viewModel.workoutStreak.collectAsState()
    val recentSessions by viewModel.allWorkoutSessions.collectAsState()
    val recentActivityHistory by viewModel.groupedWorkoutHistory.collectAsState()
    val weightUnit by viewModel.weightUnit.collectAsState()

    val cycleRepository: TrainingCycleRepository = koinInject()
    val userProfileRepository: com.devil.phoenixproject.data.repository.UserProfileRepository = koinInject()
    val activeProfile by userProfileRepository.activeProfile.collectAsState()
    val profileId = activeProfile?.id ?: "default"
    val activeCycle by cycleRepository.getActiveCycle(profileId).collectAsState(initial = null)
    var cycleProgress by remember(profileId, activeCycle?.id) { mutableStateOf<CycleProgress?>(null) }
    val routineResume = rememberRoutineResumeLauncher()

    LaunchedEffect(profileId, activeCycle) {
        cycleProgress = activeCycle?.takeIf { it.profileId == profileId }?.let { cycle ->
            try {
                loadHomeCycleProgress(cycleRepository, cycle)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                co.touchlab.kermit.Logger.w(e) { "Home cycle refresh failed for ${cycle.id}" }
                null
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.updateTopBarTitle("")
    }

    val currentCycleDayNumber = cycleProgress?.currentDayNumber ?: 1
    val currentCycleDay = remember(activeCycle, currentCycleDayNumber) {
        activeCycle?.days?.find { it.dayNumber == currentCycleDayNumber }
    }
    val currentCycleRoutine = remember(currentCycleDay?.routineId, routines) {
        currentCycleDay?.routineId?.let { routineId ->
            routines.find { it.id == routineId }
        }
    }
    val cycle = activeCycle
    val runnableCycleStart = if (
        cycle != null && cycle.profileId == profileId &&
        currentCycleDay?.isRestDay != true &&
        currentCycleDay?.routineId != null &&
        currentCycleRoutine != null
    ) {
        CycleStartRequest(
            routineId = currentCycleRoutine.id,
            cycleId = cycle.id,
            dayNumber = currentCycleDayNumber,
        )
    } else {
        null
    }

    fun startCycleWorkout(request: CycleStartRequest) {
        val routine = routines.find { it.id == request.routineId } ?: return
        routineResume.launchCycleRoutine(
            routine = routine,
            cycleId = request.cycleId,
            dayNumber = request.dayNumber,
        )
    }

    PhoenixScreenBackground {
        LazyColumn(
            modifier = Modifier.widthIn(max = HOME_CONTENT_MAX_WIDTH).fillMaxSize(),
            contentPadding = PhoenixScreenDefaults.ContentPadding,
            verticalArrangement = Arrangement.spacedBy(Spacing.large),
        ) {
            item(key = "launch-pad") {
                HomeLaunchPad(
                    onConnectP1 = onConnectP1,
                    choices = remember(routines, activeProfile?.id) {
                        routines.filter { it.profileId == activeProfile?.id && it.exercises.isNotEmpty() }
                    },
                    activeCycle = activeCycle?.takeIf { it.profileId == profileId },
                    currentDayNumber = currentCycleDayNumber,
                    currentDayName = currentCycleDay?.name,
                    currentRoutine = currentCycleRoutine,
                    runnableCycleStart = runnableCycleStart,
                    onStartCycleWorkout = ::startCycleWorkout,
                    onJustLift = { navController.navigate(NavigationRoutes.JustLift.route) },
                    assessmentProfileId = assessmentProfileId,
                    onNavigateToStrengthAssessment = onNavigateToStrengthAssessment,
                    onSingleExercise = { navController.navigate(NavigationRoutes.SingleExercise.route) },
                    onRoutines = { navController.navigate(NavigationRoutes.DailyRoutines.route) },
                    onCycles = { navController.navigate(NavigationRoutes.TrainingCycles.route) },
                )
            }

            item(key = "weekly-compliance") {
                WeeklyComplianceStrip(history = recentSessions, workoutStreak = workoutStreak)
            }

            if (recentActivityHistory.isNotEmpty()) item(key = "recent-activity") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    PhoenixSectionTitle(stringResource(Res.string.home_recent_activity))
                    HomeRecentActivityContent(
                        history = recentActivityHistory,
                        bodyweightExerciseIds = rememberBodyweightExerciseIds(
                            viewModel.exerciseRepository,
                            projectHomeRecentActivities(recentActivityHistory)
                                .filterIsInstance<SingleSessionHistoryItem>()
                                .mapNotNull { it.session.exerciseId },
                        ),
                        weightUnit = weightUnit,
                        onExerciseClick = { exerciseId ->
                            navController.navigate(NavigationRoutes.SingleExerciseForExercise.createRoute(exerciseId))
                        },
                    )
                }
            }
        }

        // Home resumes the cycle day into the active workout or set-ready screen.
        RoutineResumeDialogHost(
            launcher = routineResume,
            viewModel = viewModel,
            entryPoint = RoutineResumeEntryPoint.HOME_CYCLE,
            onNavigateActiveWorkout = {
                navController.navigate(NavigationRoutes.ActiveWorkout.route)
            },
            onNavigateSetReady = {
                navController.navigate(NavigationRoutes.SetReady.route)
            },
        )
    }
}

@Composable
internal fun HomeLaunchPad(
    activeCycle: TrainingCycle?,
    currentDayNumber: Int,
    currentDayName: String?,
    currentRoutine: Routine?,
    runnableCycleStart: CycleStartRequest?,
    onStartCycleWorkout: (CycleStartRequest) -> Unit,
    onJustLift: () -> Unit,
    assessmentProfileId: String?,
    onNavigateToStrengthAssessment: (String) -> Unit,
    onSingleExercise: () -> Unit,
    onRoutines: () -> Unit,
    onCycles: () -> Unit,
    onConnectP1: ((String?) -> Unit)? = null,
    choices: List<Routine> = emptyList(),
) {
    var pickedId by remember(choices.map { it.id }) { mutableStateOf<String?>(null) }
    val picked = choices.firstOrNull { it.id == pickedId }
    var choosing by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val canStartCycle = runnableCycleStart != null
    val connect = onConnectP1.takeUnless { canStartCycle }
    val launchDescription = stringResource(
        when {
            canStartCycle -> Res.string.cd_start_workout
            connect != null -> Res.string.p1_connect_direct
            else -> Res.string.home_cd_open_just_lift
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.SectionSpacing)) {
        if (activeCycle != null) {
            PhoenixNavRow(
                title = activeCycle.name,
                detail = listOfNotNull(
                    stringResource(Res.string.cycles_day_numbered, currentDayNumber),
                    currentDayName,
                    currentRoutine?.name ?: stringResource(Res.string.home_no_routine_assigned),
                ).distinct().joinToString(" • "),
                onClick = onCycles,
            )
        }

        if (connect != null && choices.isNotEmpty()) {
            val plan = remember(picked) { picked?.let { InnodigymP1Routine.from(it) } }
            val title = picked?.name ?: stringResource(Res.string.p1_free)
            val detail = if (picked == null || plan == null) stringResource(Res.string.nav_choose_workout) else {
                val count = picked.exercises.size
                val exercises = if (count == 1) stringResource(Res.string.exercise_count_one)
                    else stringResource(Res.string.exercise_count_other, count)
                val sets = if (plan.sets.size == 1) stringResource(Res.string.home_recent_activity_one_set)
                    else stringResource(Res.string.routine_overview_sets_count, plan.sets.size)
                exercises + " • " + sets
            }
            PhoenixGroupCard(contentPadding = PaddingValues(0.dp), verticalArrangement = Arrangement.Top) {
                HomeDisclosure(title, detail, choosing) { choosing = !choosing }
                if (!choosing && plan != null && plan.sets.isNotEmpty()) {
                    var preview by remember(pickedId) { mutableStateOf(false) }
                    HomeSeparator()
                    HomeDisclosure(stringResource(Res.string.action_preview), null, preview) { preview = !preview }
                    if (preview) P1RoutinePreview(plan)
                }
                if (choosing) {
                    for (choice in listOf(null) + choices) {
                        HomeSeparator()
                        PhoenixNavRow(
                            title = choice?.name ?: stringResource(Res.string.p1_free),
                            endIcon = if (choice?.id == pickedId) Icons.Default.Check else null,
                            onClick = {
                                pickedId = choice?.id
                                choosing = false
                            },
                        )
                    }
                }
            }
        }

        PhoenixButton(
            label = if (connect != null) launchDescription else stringResource(
                if (canStartCycle) Res.string.start_workout else Res.string.just_lift,
            ),
            onClick = {
                when {
                    runnableCycleStart != null -> onStartCycleWorkout(runnableCycleStart)
                    connect != null -> connect(picked?.id)
                    else -> onJustLift()
                }
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = launchDescription },
            style = PhoenixButtonStyle.Primary,
            icon = if (connect != null) Icons.Default.Bluetooth else Icons.Default.PlayArrow,
            height = Spacing.huge + Spacing.small,
        )

        val actions = buildHomeShortcutActions(
            onSingleExercise = onSingleExercise,
            onRoutines = onRoutines,
            onCycles = onCycles,
            singleExerciseLabel = stringResource(Res.string.nav_single_exercise),
            singleExerciseContentDescription = stringResource(Res.string.home_cd_open_single_exercise),
            routinesLabel = stringResource(Res.string.home_action_routines),
            routinesContentDescription = stringResource(Res.string.home_cd_open_routines),
            cyclesLabel = stringResource(Res.string.home_action_cycles),
            cyclesContentDescription = stringResource(Res.string.home_cd_open_cycles),
        )
        PhoenixGroupCard(contentPadding = PaddingValues(0.dp), verticalArrangement = Arrangement.Top) {
            val routinesAction = actions[1]
            HomeShortcutRow(routinesAction.label, routinesAction.contentDescription, routinesAction.icon, routinesAction.onClick)
            HomeSeparator()
            if (canStartCycle || connect != null) {
                HomeShortcutRow(
                    label = stringResource(Res.string.just_lift),
                    description = stringResource(Res.string.home_cd_open_just_lift),
                    icon = Icons.Default.PlayArrow,
                    onClick = onJustLift,
                )
                HomeSeparator()
            }
            HomeDisclosure(stringResource(Res.string.routines_more_options), null, more) { more = !more }
            if (more) {
                for (action in listOf(actions.first(), actions.last())) {
                    HomeSeparator()
                    HomeShortcutRow(action.label, action.contentDescription, action.icon, action.onClick, action.enabled)
                }
                HomeSeparator()
                HomeAssessmentShortcut(assessmentProfileId, onNavigateToStrengthAssessment)
            }
        }
    }
}

@Composable
private fun HomeDisclosure(title: String, detail: String?, expanded: Boolean, toggle: () -> Unit) {
    val state = stringResource(
        if (expanded) Res.string.recent_sessions_state_expanded else Res.string.recent_sessions_state_collapsed,
    )
    PhoenixNavRow(
        title = title,
        detail = detail,
        modifier = Modifier.semantics { stateDescription = state },
        endIcon = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
        onClick = toggle,
    )
}

@Composable
private fun HomeSeparator() {
    HorizontalDivider(
        modifier = Modifier.padding(start = Spacing.huge, end = Spacing.medium),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun HomeShortcutRow(
    label: String,
    description: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    PhoenixNavRow(
        title = label,
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description },
        enabled = enabled,
        leadingIcon = icon,
        leadingTint = if (enabled) MaterialTheme.colorScheme.primary else null,
    )
}

@Composable
internal fun HomeAssessmentShortcut(profileId: String?, onNavigate: (String) -> Unit) {
    HomeShortcutRow(
        label = stringResource(Res.string.strength_assessment_cta_title),
        description = stringResource(Res.string.cd_strength_assessment_cta),
        icon = Icons.Default.BarChart,
        onClick = { profileId?.takeIf { it.isNotBlank() }?.let(onNavigate) },
        enabled = !profileId.isNullOrBlank(),
    )
}

@Composable
internal fun WeeklyComplianceStrip(history: List<WorkoutSession>, workoutStreak: Int?) {
    val zone = TimeZone.currentSystemDefault()
    val today = Clock.System.now().toLocalDateTime(zone).date
    val monday = today.toEpochDays() - today.dayOfWeek.ordinal
    val activeDates = remember(history, zone, monday) {
        history.mapNotNullTo(mutableSetOf()) { session ->
            val date = Instant.fromEpochMilliseconds(session.timestamp).toLocalDateTime(zone).date
            date.takeIf { it.toEpochDays() - monday in 0..6 }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(Res.string.insights_this_week),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (workoutStreak != null && workoutStreak > 0) {
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
                ) {
                    Icon(
                        Icons.Default.LocalFireDepartment,
                        contentDescription = stringResource(Res.string.cd_streak),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(Spacing.medium),
                    )
                    Text(
                        workoutStreak.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            repeat(7) { offset ->
                val date = LocalDate.fromEpochDays(monday + offset)
                WeekDate(
                    date = date,
                    isActive = date in activeDates,
                    isToday = date == today,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun WeekDate(date: LocalDate, isActive: Boolean, isToday: Boolean, modifier: Modifier) {
    val letter = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> Res.string.weekday_initial_mon
        DayOfWeek.TUESDAY -> Res.string.weekday_initial_tue
        DayOfWeek.WEDNESDAY -> Res.string.weekday_initial_wed
        DayOfWeek.THURSDAY -> Res.string.weekday_initial_thu
        DayOfWeek.FRIDAY -> Res.string.weekday_initial_fri
        DayOfWeek.SATURDAY -> Res.string.weekday_initial_sat
        DayOfWeek.SUNDAY -> Res.string.weekday_initial_sun
    }
    val completed = stringResource(Res.string.cd_workout_completed)
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            if (isToday) selected = true
            if (isActive) stateDescription = completed
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
    ) {
        Text(
            text = stringResource(letter),
            style = MaterialTheme.typography.labelSmall,
            color = if (isToday) colors.primary else colors.onSurfaceVariant,
        )
        Box(
            modifier = Modifier
                .sizeIn(minWidth = Spacing.extraLarge, minHeight = Spacing.extraLarge)
                .background(if (isToday) colors.primary else Color.Transparent, CircleShape)
                .padding(Spacing.extraSmall),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = date.day.toString(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                color = if (isToday) colors.onPrimary else colors.onSurface,
                maxLines = 1,
            )
        }
        Spacer(
            Modifier.size(Spacing.extraSmall)
                .background(if (isActive) colors.primary else Color.Transparent, CircleShape),
        )
    }
}

@Composable
internal fun HomeRecentActivityContent(
    history: List<HistoryItem>,
    weightUnit: WeightUnit = WeightUnit.KG,
    onExerciseClick: (String) -> Unit,
    bodyweightExerciseIds: Set<String> = emptySet(),
) {
    RecentActivitySummary(
        history = projectHomeRecentActivities(history),
        bodyweightExerciseIds = bodyweightExerciseIds,
        weightUnit = weightUnit,
        onExerciseClick = onExerciseClick,
    )
}

@Composable
private fun RecentActivitySummary(
    history: List<HistoryItem>,
    bodyweightExerciseIds: Set<String>,
    weightUnit: WeightUnit = WeightUnit.KG,
    onExerciseClick: (String) -> Unit,
) {
    if (history.isEmpty()) {
        PhoenixMutedText(stringResource(Res.string.home_no_recent_workouts))
    } else {
        PhoenixGroupCard(contentPadding = PaddingValues(0.dp), verticalArrangement = Arrangement.Top) {
            history.forEachIndexed { index, item ->
                if (index > 0) HomeSeparator()
                when (item) {
                    is GroupedRoutineHistoryItem -> {
                        val setCount = item.sessions.size
                        val setCountLabel = if (setCount == 1) {
                            stringResource(Res.string.home_recent_activity_one_set)
                        } else {
                            stringResource(Res.string.home_recent_activity_many_sets, setCount)
                        }
                        val repCountLabel = if (item.totalReps == 1) {
                            stringResource(Res.string.home_recent_activity_one_rep)
                        } else {
                            stringResource(Res.string.home_recent_activity_many_reps, item.totalReps)
                        }
                        val detail = stringResource(
                            Res.string.home_recent_activity_group_detail,
                            setCountLabel,
                            repCountLabel,
                        )
                        PhoenixActivityRow(
                            title = item.routineName,
                            leadingIcon = Icons.AutoMirrored.Filled.FormatListBulleted,
                            details = listOf(detail, recentActivityTimestamp(item.timestamp)),
                        )
                    }
                    is SingleSessionHistoryItem -> {
                        val session = item.session
                        val replayExerciseId = session.replayExerciseId()
                        PhoenixActivityRow(
                            title = session.exerciseName ?: stringResource(Res.string.home_workout_session_fallback),
                            leadingIcon = Icons.Outlined.FitnessCenter,
                            details = listOf(
                                AchievedLoadPresentation.homeRecentActivityLine(
                                    session,
                                    weightUnit,
                                    isBodyweight = session.exerciseId in bodyweightExerciseIds,
                                ),
                                recentActivityTimestamp(session.timestamp),
                            ),
                            showChevron = replayExerciseId != null,
                            onClick = replayExerciseId?.let { exerciseId ->
                                { onExerciseClick(exerciseId) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun recentActivityTimestamp(timestamp: Long): String = formatRecentActivityDateTime(
    timestamp = timestamp,
    datePattern = stringResource(Res.string.home_recent_activity_date_pattern),
    timePattern = stringResource(Res.string.home_recent_activity_time_pattern),
    separator = stringResource(Res.string.home_recent_activity_date_time_separator),
)

internal fun formatRecentActivityDateTime(
    timestamp: Long,
    datePattern: String,
    timePattern: String,
    separator: String,
): String =
    "${KmpUtils.formatTimestamp(timestamp, datePattern)}$separator${KmpUtils.formatTimestamp(timestamp, timePattern)}"

internal data class CycleStartRequest(
    val routineId: String,
    val cycleId: String,
    val dayNumber: Int,
)

/** Reconcile the Home banner's calendar day under the same ownership check as the Cycles tab. */
internal suspend fun loadHomeCycleProgress(
    repository: TrainingCycleRepository,
    cycle: TrainingCycle,
): CycleProgress? = repository.applyActiveCycleAction(cycle.profileId, cycle.id, ActiveCycleAction.Refresh)

internal fun buildHomeShortcutActions(
    onSingleExercise: () -> Unit,
    onRoutines: () -> Unit,
    onCycles: () -> Unit,
    singleExerciseLabel: String = "Single Exercise",
    singleExerciseContentDescription: String = "Open Single Exercise workout",
    routinesLabel: String = "Routines",
    routinesContentDescription: String = "Open Routines",
    cyclesLabel: String = "Cycles",
    cyclesContentDescription: String = "Open Training Cycles",
): List<HomeActionSpec> = listOf(
    HomeActionSpec(
        label = singleExerciseLabel,
        contentDescription = singleExerciseContentDescription,
        icon = Icons.Outlined.FitnessCenter,
        onClick = onSingleExercise,
    ),
    HomeActionSpec(
        label = routinesLabel,
        contentDescription = routinesContentDescription,
        icon = Icons.AutoMirrored.Filled.FormatListBulleted,
        onClick = onRoutines,
    ),
    HomeActionSpec(
        label = cyclesLabel,
        contentDescription = cyclesContentDescription,
        icon = Icons.Default.Loop,
        onClick = onCycles,
    ),
)

internal data class HomeActionSpec(
    val label: String,
    val contentDescription: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
)
