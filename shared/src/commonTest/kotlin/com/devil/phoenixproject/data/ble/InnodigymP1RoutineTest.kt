package com.devil.phoenixproject.data.ble

import com.devil.phoenixproject.domain.model.Exercise
import com.devil.phoenixproject.domain.model.ProgramMode
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import com.devil.phoenixproject.domain.model.Superset
import com.devil.phoenixproject.domain.model.WarmupSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InnodigymP1RoutineTest {
    private fun lift(name: String, index: Int = 0) = RoutineExercise(
        id = name,
        exercise = Exercise(name, "Chest", equipment = "HANDLES"),
        orderIndex = index,
        weightPerCableKg = 6f,
        setReps = listOf(10, 8),
    )

    private fun plan(vararg exercises: RoutineExercise, supersets: List<Superset> = emptyList()) =
        InnodigymP1Routine.from(Routine("r", "Test", exercises = exercises.toList(), supersets = supersets, createdAt = 0))

    @Test
    fun restIncludesTimeAlreadySpentWaitingForLateReps() {
        val routine = plan(lift("Press").copy(setRestSeconds = listOf(30, 30)))
        assertEquals(24, routine.completeSet(6).restSeconds)
        assertEquals(0, routine.completeSet(32).restSeconds)
        assertEquals(30, routine.completeSet(-1).restSeconds)
    }

    @Test
    fun followsPerCablePrescriptionAndOnlyAdvancesManually() {
        val original = plan(lift("Press").copy(
            setWeightsPerCableKg = listOf(7f, 9f),
            setRestSeconds = listOf(75, 40),
            isAMRAP = true,
        ))
        assertEquals(listOf(7, 9), original.sets.map { it.kg })
        assertEquals(listOf(10, null), original.sets.map { it.reps })
        val resting = original.completeSet()
        assertEquals(75, resting.restSeconds)
        assertEquals(2, resting.current?.setNumber)
        assertSame(resting, resting.completeSet())
        val finished = resting.finishRest().completeSet()
        assertNull(finished.current)
        assertEquals(0, finished.restSeconds)
        assertSame(finished, finished.completeSet())
        assertEquals(0, original.index)
    }

    @Test
    fun interleavesUnequalRoundsInSupersetOrderAndKeepsStandaloneSets() {
        val a = lift("A", 2).copy(supersetId = "s", orderInSuperset = 0, setRestSeconds = listOf(45, 50))
        val b = lift("B", 1).copy(supersetId = "s", orderInSuperset = 1, setReps = listOf(12))
        val c = lift("C", 3).copy(supersetId = "missing", setReps = listOf(null))
        val group = Superset("s", "r", "Pair", restBetweenSeconds = 8)
        val sets = plan(c, b, a, supersets = listOf(group)).sets
        assertEquals(listOf("A", "B", "A", "C"), sets.map { it.exerciseName })
        assertEquals(listOf(8, 45, 50), sets.take(3).map { it.restSeconds })
        assertNull(sets.last().reps)
    }

    @Test
    fun warmupUsesFirstWorkingWeightAndDoesNotChangeSetNumbers() {
        val exercise = lift("Press").copy(
            warmupSets = listOf(WarmupSet(12, 50)),
            setWeightsPerCableKg = listOf(8f),
            duration = 25,
        )
        val sets = plan(exercise).sets
        assertEquals(listOf(4, 8, 6), sets.map { it.kg })
        assertEquals(listOf(1, 1, 2), sets.map { it.setNumber })
        assertTrue(sets.first().isWarmup)
        assertEquals(12, sets.first().reps)
        assertNull(sets.first().durationSeconds)
        assertEquals(25, sets.last().durationSeconds)
    }

    @Test
    fun neverRoundsOrInfersUnsupportedWeightsOrModes() {
        val press = lift("Press")
        val variants = listOf(
            press.copy(usePercentOfPR = true),
            press.copy(weightPerCableKg = 6.5f),
            press.copy(weightPerCableKg = Float.NaN),
            press.copy(weightPerCableKg = 18f),
            press.copy(progressionKg = 1f),
            press.copy(defaultRackItemIds = listOf("belt")),
            press.copy(programMode = ProgramMode.EccentricOnly),
        )
        for (exercise in variants) assertNull(plan(exercise).current?.kg)
        assertNull(plan(variants.first()).current?.prescribedKg)
        assertEquals(6.5f, plan(variants[1]).current?.prescribedKg)
    }

    @Test
    fun overridesApplyOnlyToTheCurrentCableSet() {
        val original = plan(lift("Press"))
        for (mode in InnodigymP1Mode.entries) {
            val kg = mode.allowedKg.first
            val updated = original.withOverride(mode, kg)
            assertEquals(mode, updated.current?.mode)
            assertEquals(kg, updated.current?.kg)
            assertEquals(6, updated.completeSet().current?.kg)
            assertEquals(6, original.current?.kg)
        }
        assertSame(original, original.withOverride(InnodigymP1Mode.Standard, 11))
        val body = plan(lift("Plank").copy(exercise = Exercise("Plank", "Core", isBodyweightOverride = true)))
        assertTrue(body.current!!.isBodyweight)
        assertNull(body.current?.kg)
        assertSame(body, body.withOverride(InnodigymP1Mode.Standard, 6))
        assertTrue(plan(lift("Empty").copy(setReps = emptyList())).sets.isEmpty())
    }
}
