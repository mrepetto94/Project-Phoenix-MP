package com.devil.phoenixproject.presentation.screen

import androidx.lifecycle.viewModelScope
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Set
import com.devil.phoenixproject.data.repository.WorkoutRepository
import com.devil.phoenixproject.domain.model.CompletedSet
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.SetType
import com.devil.phoenixproject.domain.model.WorkoutSession
import com.devil.phoenixproject.domain.model.currentTimeMillis
import com.devil.phoenixproject.domain.model.generateUUID
import com.devil.phoenixproject.presentation.viewmodel.MainViewModel
import com.devil.phoenixproject.util.rethrowIfCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Freeze a single confirmed effort. The two keys travel with the effort, including
 * retries after an ambiguous commit. Neither a counter update nor a target is a save.
 */
internal class P1SetDraft(
    val routine: Routine?,
    val set: InnodigymP1Set?,
    val reps: Int,
    val kgPerCable: Int?,
    val mode: InnodigymP1Mode?,
    val durationMs: Long,
    val endedAtMs: Long = currentTimeMillis(),
    val observed: P1RecordedSet? = null,
    val group: P1DayLog? = null,
    val plannedReps: Int? = null,
) {
    val sessionId = generateUUID()
    val completedSetId = observed?.id ?: generateUUID()
}

/** One history group per training session, including free training without a routine ID. */
internal class P1SetLog(
    private val repository: WorkoutRepository,
    private val scope: CoroutineScope,
    private val profileId: String,
    private val freeName: String,
    private val isOwnerReady: (String) -> Boolean,
) {
    constructor(viewModel: MainViewModel, profileId: String, freeName: String) : this(
        viewModel.workoutRepository,
        viewModel.viewModelScope,
        profileId,
        freeName,
        viewModel::isRoutineResumeProfileCurrent,
    )

    private val groupId = generateUUID()
    private val mutex = Mutex()
    private val committed = mutableSetOf<String>()

    // Submit synchronously on confirmation. Leaving the panel only cancels the UI's
    // awaiter. The app's view model owns the write and the SQL transaction runs on IO.
    fun submit(draft: P1SetDraft): Deferred<Result<Unit>> = scope.async {
        try {
            mutex.withLock {
                if (draft.sessionId !in committed) {
                    persist(draft)
                    committed.add(draft.sessionId)
                }
            }
            Result.success(Unit)
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            Result.failure(error)
        }
    }

    suspend fun save(draft: P1SetDraft): Result<Unit> = submit(draft).await()

    private suspend fun persist(draft: P1SetDraft) {
        val plan = draft.routine
        val target = draft.set
        require((plan == null) == (target == null))
        require(plan == null || plan.profileId == profileId)
        require(draft.reps in 1..999 && draft.durationMs in 0L..draft.endedAtMs)
        val bodyweight = target?.isBodyweight == true || draft.observed?.bodyweight == true
        val warmup = target?.isWarmup == true || draft.observed?.warmup == true
        // Bodyweight entries never inherit the last machine setting. A prescribed
        // load is not evidence of what the user actually lifted.
        val kg = if (bodyweight) 0f else requireNotNull(draft.kgPerCable).also { require(it > 0) }.toFloat()
        val mode = if (bodyweight) "Bodyweight" else "P1 " + (draft.observed?.mode ?: requireNotNull(draft.mode).name)
        val session = WorkoutSession(
            id = draft.sessionId,
            timestamp = draft.endedAtMs - draft.durationMs,
            duration = draft.durationMs,
            profileId = profileId,
            mode = mode,
            reps = target?.reps ?: draft.plannedReps ?: 0,
            totalReps = draft.reps,
            warmupReps = if (warmup) draft.reps else 0,
            workingReps = if (warmup) 0 else draft.reps,
            weightPerCableKg = kg,
            isJustLift = plan == null,
            exerciseId = target?.exerciseId,
            exerciseName = target?.exerciseName ?: draft.observed?.exercise ?: freeName,
            routineSessionId = draft.group?.id ?: groupId,
            routineName = plan?.name ?: draft.group?.name ?: freeName,
            routineId = plan?.id,
        )
        val completed = CompletedSet(
            id = draft.completedSetId,
            sessionId = session.id,
            plannedSetId = null,
            routineExerciseId = target?.routineExerciseId,
            // Routine labels count from one, Phoenix's stored set index starts at zero.
            setNumber = target?.let { it.setNumber - 1 } ?: draft.group?.sets?.size ?: committed.size,
            setType = when {
                warmup -> SetType.WARMUP
                target?.reps == null && target?.durationSeconds == null && draft.plannedReps == null -> SetType.AMRAP
                else -> SetType.STANDARD
            },
            actualReps = draft.reps,
            actualWeightKg = kg,
            completedAt = draft.endedAtMs,
            loggedRpe = null,
            isPr = false,
        )
        check(profileId.isNotBlank() && isOwnerReady(profileId))
        repository.commitCompletedSet(
            session = session,
            metrics = emptyList(),
            completedSet = completed,
            repMetrics = emptyList(),
            repBiomechanics = emptyList(),
        )
    }
}
