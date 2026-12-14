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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.derivedStateOf
import com.devil.phoenixproject.presentation.util.LocalWindowSizeClass
import kotlinx.coroutines.launch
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
import projectphoenix.shared.generated.resources.home_change_routine
import projectphoenix.shared.generated.resources.home_free_hint
import projectphoenix.shared.generated.resources.p1_training_hint
import projectphoenix.shared.generated.resources.home_last_session
import projectphoenix.shared.generated.resources.home_routine_hint
import projectphoenix.shared.generated.resources.cycles_day_of
import projectphoenix.shared.generated.resources.p1_free
import projectphoenix.shared.generated.resources.routines_more_options
import projectphoenix.shared.generated.resources.home_pick_routine
import projectphoenix.shared.generated.resources.home_recent_choice
import projectphoenix.shared.generated.resources.home_justlift_hint
import androidx.compose.material.icons.filled.History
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
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import projectphoenix.shared.generated.resources.Res
import projectphoenix.shared.generated.resources.p1_connect_direct
import projectphoenix.shared.generated.resources.cd_strength_assessment_cta
import projectphoenix.shared.generated.resources.strength_assessment_cta_title
import projectphoenix.shared.generated.resources.cd_rest_day
import projectphoenix.shared.generated.resources.home_start_phoenix_cycle
import projectphoenix.shared.generated.resources.home_p1_saved_plan
import projectphoenix.shared.generated.resources.home_choose_p1_plan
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
    val recentSessions by viewModel.historyManager.historyVisibleSessions.collectAsState()
    val recentActivityHistory by viewModel.groupedWorkoutHistory.collectAsState()
    val weightUnit by viewModel.weightUnit.collectAsState()

    val cycleRepository: TrainingCycleRepository = koinInject()
    val userProfileRepository: com.devil.phoenixproject.data.repository.UserProfileRepository = koinInject()
    val activeProfile by userProfileRepository.activeProfile.collectAsState()
    val profileId = activeProfile?.id ?: "default"
    val activeCycle by remember(cycleRepository, profileId) {
        cycleRepository.getActiveCycle(profileId)
    }.collectAsState(initial = null)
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

    // Wait for the repository to confirm ownership and position. A first-day placeholder
    // could otherwise launch an unrelated routine while the current cycle loads.
    val cycle = activeCycle?.takeIf { it.profileId == profileId && it.id == cycleProgress?.cycleId }
    val currentCycleDayNumber = cycleProgress?.currentDayNumber ?: 1
    val currentCycleDay = remember(cycle, currentCycleDayNumber) {
        cycle?.days?.find { it.dayNumber == currentCycleDayNumber }
    }
    val currentCycleRoutine = remember(currentCycleDay?.routineId, routines, profileId) {
        currentCycleDay?.routineId?.let { routineId ->
            routines.find { it.id == routineId && it.profileId == profileId }
        }
    }
    val zone = TimeZone.currentSystemDefault()
    val today = rememberP1Date()
    val daily = if (onConnectP1 != null && activeProfile != null && viewModel.isRoutineResumeProfileCurrent(profileId)) {
        rememberP1Home(viewModel, profileId, today)
    } else null
    val (trainingDays, lastUsed) = remember(recentSessions, today, zone, profileId) {
        homeHistory(recentSessions, today, zone, profileId)
    }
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
        val routine = routines.find { it.id == request.routineId && it.profileId == profileId } ?: return
        routineResume.launchCycleRoutine(
            routine = routine,
            cycleId = request.cycleId,
            dayNumber = request.dayNumber,
        )
    }

    PhoenixScreenBackground {
        HomeLaunchPad(
            onConnectP1 = onConnectP1,
            daily = daily,
            hasHistory = recentActivityHistory.isNotEmpty() || trainingDays.isNotEmpty(),
            completedCycleDays = cycleProgress?.completedDays.orEmpty(),
            lastUsed = lastUsed,
            choices = remember(routines, activeProfile?.id) {
                routines.filter { it.profileId == activeProfile?.id && it.exercises.isNotEmpty() }
            },
            activeCycle = cycle,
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
        ) {
            if (trainingDays.isNotEmpty() || (workoutStreak ?: 0) > 0) item(key = "weekly-compliance") {
                WeeklyComplianceStrip(trainingDays, workoutStreak, today)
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
    hasHistory: Boolean = false,
    completedCycleDays: Set<Int> = emptySet(),
    lastUsed: Map<String, Long> = emptyMap(),
    daily: P1HomePlan? = null,
    history: LazyListScope.() -> Unit = {},
) {
    var pickedId by rememberSaveable(assessmentProfileId) { mutableStateOf<String?>(null) }
    // Restore an ID only. A removed plan or a profile change must never restore stale set data.
    val picked = choices.firstOrNull { it.id == pickedId }
    var choosing by remember(assessmentProfileId, activeCycle?.id) { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val canStartCycle = runnableCycleStart != null
    val connect = onConnectP1
    val coaching = daily?.takeIf { picked == null }
    val native = LocalP1Phone.current
    var library by remember(assessmentProfileId) { mutableStateOf(false) }
    if (native != null && connect != null && !canStartCycle && !library && picked == null) {
        native(phoneHome(coaching, { connect(null) }, { library = true }), Modifier.fillMaxSize())
        return
    }
    if (library && native != null && connect != null) {
        com.devil.phoenixproject.presentation.components.BackHandler { library = false; pickedId = null }
    }
    val canChoose = choices.isNotEmpty()
    val picking = choosing && canChoose && connect != null
    val byRecency = remember(choices, lastUsed) { choices.sortedByDescending { lastUsed[it.id] } }
    val recent = byRecency.firstOrNull()?.takeIf { lastUsed.containsKey(it.id) }
    var preview by remember(pickedId) { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val titleOffset = with(LocalDensity.current) { (if (canStartCycle) 280.dp else 96.dp).roundToPx() }
    val titleScrolledAway by remember(scroll, titleOffset) {
        derivedStateOf { scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset >= titleOffset }
    }
    fun selectRoutine(id: String?) {
        pickedId = id
        choosing = false
        scope.launch { scroll.scrollToItem(0) }
    }
    val windowHeight = LocalWindowSizeClass.current.heightDp
    val illustrate = connect != null && coaching == null && activeCycle == null && !canChoose && !hasHistory &&
        windowHeight >= 700.dp && LocalDensity.current.fontScale <= 1.15f

    Column(Modifier.widthIn(max = HOME_CONTENT_MAX_WIDTH).fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            state = scroll,
            // The illustration gets breathing room on taller screens. Expanding the
            // menu must not shift the visible rows under the user's finger.
            contentPadding = if (illustrate) PaddingValues(
                start = PhoenixScreenDefaults.HorizontalPadding,
                end = PhoenixScreenDefaults.HorizontalPadding,
                top = ((windowHeight - 640.dp) * .28f).coerceIn(Spacing.medium, 72.dp),
                bottom = Spacing.large,
            ) else PhoenixScreenDefaults.ContentPadding,
            verticalArrangement = Arrangement.spacedBy(Spacing.large),
        ) {
            item(key = "launch-pad") {
                Column(verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.SectionSpacing)) {
                    if (activeCycle != null && runnableCycleStart != null && currentRoutine != null) {
                        HomeTrainingFocus(
                            title = currentRoutine.name,
                            detail = listOfNotNull(
                                stringResource(Res.string.cycles_day_of, currentDayNumber, activeCycle.days.size),
                                currentDayName?.takeUnless { it == currentRoutine.name },
                            ).joinToString(" • "),
                            cycleDay = currentDayNumber,
                            cycleLength = activeCycle.days.size,
                            completedCycleDays = completedCycleDays,
                            actionLabel = activeCycle.name,
                            onClick = onCycles,
                        )
                    } else if (activeCycle != null) {
                        val isRest = activeCycle.days.any { it.dayNumber == currentDayNumber && it.isRestDay }
                        PhoenixNavRow(
                            title = activeCycle.name,
                            detail = listOfNotNull(
                                stringResource(Res.string.cycles_day_numbered, currentDayNumber),
                                currentDayName?.takeUnless { isRest },
                                if (isRest) stringResource(Res.string.cd_rest_day)
                                else currentRoutine?.name ?: stringResource(Res.string.home_no_routine_assigned),
                            ).distinct().joinToString(" • "),
                            onClick = onCycles,
                        )
                    }

                    // Cycle progression and resume belong to Phoenix Trainer. The independent
                    // P1 picker below always starts in free mode, even on a scheduled day.
                    if (runnableCycleStart != null) {
                        PhoenixButton(
                            label = stringResource(Res.string.home_start_phoenix_cycle),
                            onClick = { onStartCycleWorkout(runnableCycleStart) },
                            modifier = Modifier.fillMaxWidth(),
                            style = if (connect == null) PhoenixButtonStyle.Primary else PhoenixButtonStyle.Secondary,
                            icon = Icons.Default.PlayArrow,
                            height = Spacing.huge + Spacing.small,
                        )
                    }
                    if (connect != null) {
                        val plan = remember(picked) { picked?.let { InnodigymP1Routine.from(it) } }
                        val title = picked?.name ?: coaching?.plan?.name ?: stringResource(Res.string.p1_free)
                        val detail = if (coaching != null) coaching.detail()
                        else if (picked == null || plan == null) stringResource(Res.string.home_free_hint) else {
                            val count = picked.exercises.size
                            val exercises = if (count == 1) stringResource(Res.string.exercise_count_one)
                                else stringResource(Res.string.exercise_count_other, count)
                            val sets = if (plan.sets.size == 1) stringResource(Res.string.home_recent_activity_one_set)
                                else stringResource(Res.string.routine_overview_sets_count, plan.sets.size)
                            exercises + " • " + sets
                        }
                        if (illustrate) {
                            P1DeviceIllustration(Modifier.fillMaxWidth().height((windowHeight * .184f).coerceIn(130.dp, 168.dp)))
                        }
                        if (canStartCycle) {
                            // Show just one dial. The cycle and the selected saved routine may have
                            // the same name, but only the stock route includes cycle adjustments.
                            val explanation = if (coaching != null) detail else if (picked == null) stringResource(Res.string.home_choose_p1_plan) else
                                detail + "\n" + stringResource(Res.string.home_p1_saved_plan)
                            if (canChoose) {
                                HomeDisclosure(title, explanation, choosing) { choosing = !choosing }
                            } else {
                                Text(title, style = MaterialTheme.typography.titleMedium)
                            }
                        } else {
                            HomeTrainingFocus(
                                title = title,
                                detail = detail,
                                expanded = if (canChoose) choosing else null,
                                actionLabel = if (coaching != null) "Daily Coach" else if (canChoose) stringResource(
                                    if (picked == null) Res.string.home_pick_routine else Res.string.home_change_routine,
                                ) else null,
                                onClick = if (canChoose) ({ choosing = !choosing }) else null,
                            )
                        }
                        if (picking) {
                            PhoenixGroupCard(contentPadding = PaddingValues(0.dp), verticalArrangement = Arrangement.Top) {
                                for ((index, choice) in (listOf(null) + byRecency).withIndex()) {
                                    if (index > 0) HomeSeparator()
                                    val last = choice?.let { lastUsed[it.id] }
                                    val selectedChoice = choice?.id == picked?.id
                                    PhoenixNavRow(
                                        title = choice?.name ?: daily?.plan?.name ?: stringResource(Res.string.p1_free),
                                        detail = last?.let {
                                            stringResource(Res.string.home_last_session, KmpUtils.formatTimestamp(
                                                it, stringResource(Res.string.home_recent_activity_date_pattern),
                                            ))
                                        },
                                        modifier = Modifier.semantics { selected = selectedChoice },
                                        endIcon = if (selectedChoice) Icons.Default.Check else null,
                                        onClick = { selectRoutine(choice?.id) },
                                    )
                                }
                            }
                        } else if (plan != null && plan.sets.isNotEmpty()) {
                            PhoenixGroupCard(contentPadding = PaddingValues(0.dp), verticalArrangement = Arrangement.Top) {
                                HomeDisclosure(stringResource(Res.string.action_preview), null, preview) { preview = !preview }
                                if (preview) P1RoutinePreview(plan)
                            }
                        } else if (recent != null && picked == null && coaching == null) {
                            // Selecting a previous workout only changes the offline preview.
                            PhoenixNavRow(
                                title = stringResource(Res.string.home_recent_choice, recent.name),
                                detail = stringResource(
                                    Res.string.home_last_session,
                                    KmpUtils.formatTimestamp(
                                        lastUsed.getValue(recent.id), stringResource(Res.string.home_recent_activity_date_pattern),
                                    ),
                                ),
                                leadingIcon = Icons.Default.History,
                                onClick = { selectRoutine(recent.id) },
                            )
                        }
                    }

                    if (connect == null && !canStartCycle) {
                        val description = stringResource(Res.string.home_cd_open_just_lift)
                        PhoenixButton(
                            label = stringResource(Res.string.just_lift),
                            onClick = onJustLift,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
                            style = PhoenixButtonStyle.Primary,
                            icon = Icons.Default.PlayArrow,
                            height = 58.dp,
                        )
                    }

                    HomeSecondaryActions(
                        showRoutineHint = connect != null && choices.isEmpty(),
                        showJustLift = canStartCycle || connect != null,
                        onJustLift = onJustLift,
                        onSingleExercise = onSingleExercise,
                        onRoutines = onRoutines,
                        onCycles = onCycles,
                        assessmentProfileId = assessmentProfileId,
                        onNavigateToStrengthAssessment = onNavigateToStrengthAssessment,
                        more = more,
                        onToggle = { more = !more },
                    )
                }
            }
            history()
        }

        // This thumb target belongs to P1 only. A change of trainer state cannot
        // replace it with a stock start button while the finger is coming down.
        if (connect != null) {
            val description = stringResource(Res.string.p1_connect_direct)
            Column(
                modifier = Modifier.fillMaxWidth().padding(
                    horizontal = PhoenixScreenDefaults.HorizontalPadding, vertical = Spacing.small,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.small),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (library && native != null) {
                    androidx.compose.material3.TextButton(onClick = { library = false; pickedId = null }) {
                        Text("Daily Coach")
                    }
                }
                val selectedName = picked?.name ?: coaching?.plan?.name
                if (selectedName != null && titleScrolledAway) {
                    Text(
                        selectedName,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = coaching?.progress() ?: stringResource(Res.string.p1_training_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                PhoenixButton(
                    label = description,
                    onClick = { connect(picked?.id) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
                    style = PhoenixButtonStyle.Primary,
                    enabled = !picking,
                    icon = Icons.Default.Bluetooth,
                    height = 58.dp,
                )
            }
        }
    }
}

@Composable
private fun HomeSecondaryActions(
    showRoutineHint: Boolean,
    showJustLift: Boolean,
    onJustLift: () -> Unit,
    onSingleExercise: () -> Unit,
    onRoutines: () -> Unit,
    onCycles: () -> Unit,
    assessmentProfileId: String?,
    onNavigateToStrengthAssessment: (String) -> Unit,
    more: Boolean,
    onToggle: () -> Unit,
) {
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
        HomeShortcutRow(
            routinesAction.label, routinesAction.contentDescription, routinesAction.icon, routinesAction.onClick,
            detail = if (showRoutineHint) stringResource(Res.string.home_routine_hint) else null,
        )
        HomeSeparator()
        HomeDisclosure(stringResource(Res.string.routines_more_options), null, more, onToggle)
        if (more) {
            if (showJustLift) {
                HomeSeparator()
                HomeShortcutRow(
                    label = stringResource(Res.string.just_lift),
                    description = stringResource(Res.string.home_cd_open_just_lift),
                    icon = Icons.Default.PlayArrow,
                    detail = stringResource(Res.string.home_justlift_hint),
                    onClick = onJustLift,
                )
            }
            for (action in listOf(actions.first(), actions.last())) {
                HomeSeparator()
                HomeShortcutRow(action.label, action.contentDescription, action.icon, action.onClick, action.enabled)
            }
            HomeSeparator()
            HomeAssessmentShortcut(assessmentProfileId, onNavigateToStrengthAssessment)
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
    detail: String? = null,
) {
    PhoenixNavRow(
        title = label,
        detail = detail,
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
internal fun WeeklyComplianceStrip(trainingDays: Set<Int>, workoutStreak: Int?, today: LocalDate) {
    val monday = today.toEpochDays() - today.dayOfWeek.ordinal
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
                    isActive = offset + 1 in trainingDays,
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
