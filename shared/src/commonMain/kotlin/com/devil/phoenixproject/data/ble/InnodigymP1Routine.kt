package com.devil.phoenixproject.data.ble

import com.devil.phoenixproject.domain.model.ProgramMode
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import com.devil.phoenixproject.domain.model.RoutineItem
import com.devil.phoenixproject.domain.powerloss.TargetMode

/** The prescription stays visible even when it requires an explicit P1 adjustment. All kg are per cable. */
internal data class InnodigymP1Set(
    val exerciseName: String,
    val setNumber: Int,
    val setCount: Int,
    val reps: Int?,
    val durationSeconds: Int?,
    val restSeconds: Int,
    val isBodyweight: Boolean,
    val isWarmup: Boolean,
    val prescribedKg: Float?,
    val kg: Int?,
    val mode: InnodigymP1Mode = InnodigymP1Mode.Standard,
    val exerciseId: String? = null,
    val routineExerciseId: String? = null,
)

/** A session-local plan. Advancing a set or expiring a rest never writes to the machine. */
internal class InnodigymP1Routine private constructor(
    val sets: List<InnodigymP1Set>,
    val index: Int = 0,
    val restSeconds: Int = 0,
) {
    val current: InnodigymP1Set? get() = sets.getOrNull(index)

    fun completeSet(elapsedRestSeconds: Int = 0): InnodigymP1Routine {
        val completed = current ?: return this
        if (restSeconds > 0) return this
        val rest = if (index == sets.lastIndex) 0 else
            (completed.restSeconds - elapsedRestSeconds.coerceAtLeast(0)).coerceAtLeast(0)
        return InnodigymP1Routine(sets, index + 1, rest)
    }

    fun finishRest(): InnodigymP1Routine =
        if (restSeconds == 0) this else InnodigymP1Routine(sets, index)

    fun withOverride(mode: InnodigymP1Mode, kg: Int): InnodigymP1Routine {
        val target = current ?: return this
        if (target.isBodyweight || !mode.supportsKg(kg)) return this
        val updated = sets.toMutableList()
        updated[index] = target.copy(mode = mode, kg = kg)
        return InnodigymP1Routine(updated, index, restSeconds)
    }

    companion object {
        fun from(routine: Routine): InnodigymP1Routine = InnodigymP1Routine(
            buildList {
                for (item in routine.getItems()) {
                    when (item) {
                        is RoutineItem.Single -> {
                            val exercise = item.exercise
                            for (round in exercise.setReps.indices) {
                                addRound(exercise, round, exercise.getRestForSet(round))
                            }
                        }
                        is RoutineItem.SupersetItem -> {
                            val group = item.superset
                            val rounds = group.exercises.maxOfOrNull { it.sets } ?: 0
                            for (round in 0 until rounds) {
                                val active = group.exercises.filter { round < it.sets }
                                for ((position, exercise) in active.withIndex()) {
                                    val rest = if (position == active.lastIndex) {
                                        active.first().getRestForSet(round)
                                    } else {
                                        group.restBetweenSeconds
                                    }
                                    addRound(exercise, round, rest)
                                }
                            }
                        }
                    }
                }
            },
        )
    }
}

private fun MutableList<InnodigymP1Set>.addRound(exercise: RoutineExercise, round: Int, rest: Int) {
    val bodyweight = exercise.exercise.isBodyweight
    val prescribed = if (bodyweight || exercise.usePercentOfPR) {
        null
    } else {
        (exercise.setWeightsPerCableKg.getOrNull(round) ?: exercise.weightPerCableKg)
            .takeIf { it.isFinite() && it > 0f }
    }
    // Phoenix's per-rep progression and eccentric-only programs have no equivalent P1 command.
    val directLoad = exercise.programMode == ProgramMode.OldSchool && exercise.progressionKg == 0f &&
        exercise.defaultRackItemIds.isEmpty() && exercise.powerLoss.targetMode == TargetMode.REP_TARGET

    fun supportedKg(value: Float?): Int? = value?.toInt()?.takeIf {
        directLoad && it.toFloat() == value && InnodigymP1Mode.Standard.supportsKg(it)
    }

    val working = InnodigymP1Set(
        exerciseName = exercise.exercise.displayName,
        exerciseId = exercise.exercise.id,
        routineExerciseId = exercise.id,
        setNumber = round + 1,
        setCount = exercise.sets,
        reps = exercise.setReps[round].takeUnless { exercise.isAmrapSet(round) },
        durationSeconds = exercise.executionTimedDurationSeconds,
        restSeconds = rest.coerceAtLeast(0),
        isBodyweight = bodyweight,
        isWarmup = false,
        prescribedKg = prescribed,
        kg = supportedKg(prescribed),
    )
    if (round == 0 && !bodyweight) {
        exercise.warmupSets.forEachIndexed { index, warmup ->
            val weight = prescribed?.let { it * warmup.percentOfWorking / 100f }
            add(working.copy(
                setNumber = index + 1,
                setCount = exercise.warmupSets.size,
                reps = warmup.reps,
                durationSeconds = null,
                restSeconds = 0,
                isWarmup = true,
                prescribedKg = weight,
                kg = supportedKg(weight),
            ))
        }
    }
    add(working)
}
