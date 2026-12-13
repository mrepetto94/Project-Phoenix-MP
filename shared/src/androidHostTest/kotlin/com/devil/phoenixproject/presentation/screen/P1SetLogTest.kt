package com.devil.phoenixproject.presentation.screen

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.data.repository.SqlDelightCompletedSetRepository
import com.devil.phoenixproject.data.repository.SqlDelightWorkoutRepository
import com.devil.phoenixproject.database.PhoenixDatabase
import com.devil.phoenixproject.domain.model.Exercise
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import com.devil.phoenixproject.domain.model.SetType
import com.devil.phoenixproject.domain.model.WarmupSet
import com.devil.phoenixproject.presentation.manager.GroupedRoutineHistoryItem
import com.devil.phoenixproject.presentation.manager.HistoryManager
import com.devil.phoenixproject.testutil.FakeExerciseRepository
import com.devil.phoenixproject.testutil.FakePersonalRecordRepository
import com.devil.phoenixproject.testutil.FakeUserProfileRepository
import com.devil.phoenixproject.testutil.createTestSchema
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Exercise the production SQL transaction and the read path used on Home and Progress. */
class P1SetLogTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { createTestSchema(it) }
    private val database = PhoenixDatabase(driver)
    private val workouts = SqlDelightWorkoutRepository(database, FakeExerciseRepository())
    private val sets = SqlDelightCompletedSetRepository(database)
    private val standard = InnodigymP1Mode.Standard

    @After fun close() = driver.close()

    private fun free(end: Long, reps: Int = 8) =
        P1SetDraft(null, null, reps, 8, standard, durationMs = 28_000, endedAtMs = end)

    @Test fun freeSetsGroupAcrossBreaksAndDifferentSessionsRemainSeparate() = runTest {
        val log = P1SetLog(workouts, this, "athlete", "Libero") { it == "athlete" }
        val first = free(100_000)
        val second = free(190_000, reps = 6)
        val a = log.submit(first)
        val b = log.submit(first)
        a.await().getOrThrow()
        b.await().getOrThrow()
        log.save(second).getOrThrow()

        val history = HistoryManager(
            workouts,
            FakePersonalRecordRepository(),
            FakeUserProfileRepository().apply { setActiveProfileForTest("athlete") },
            backgroundScope,
        )
        val group = assertIs<GroupedRoutineHistoryItem>(history.groupedWorkoutHistory.first { it.isNotEmpty() }.single())
        assertEquals("Libero", group.routineName)
        assertEquals(14, group.totalReps)
        assertEquals(118_000L, group.totalDuration)
        assertEquals(listOf(first.sessionId, second.sessionId), group.sessions.map { it.id })
        assertTrue(group.sessions.all { it.routineId == null && it.isJustLift && it.profileId == "athlete" })
        assertEquals(0, sets.getCompletedSets(first.sessionId).single().setNumber)
        assertEquals(1, sets.getCompletedSets(second.sessionId).single().setNumber)
        assertTrue(workouts.getHistoryVisibleSessions("default").first().isEmpty())

        val another = free(215_000)
        P1SetLog(workouts, this, "athlete", "Libero") { true }.save(another).getOrThrow()
        assertNotEquals(group.routineSessionId, assertNotNull(workouts.getSession(another.sessionId)).routineSessionId)
    }

    @Test fun persistedExerciseIdsAndActualLoadSurviveWarmupAndBodyweightTransitions() = runTest {
        val row = RoutineExercise(
            id = "routine-row", exercise = Exercise("Row", "Back", equipment = "HANDLES", id = "row"),
            orderIndex = 0, weightPerCableKg = 6f, setReps = listOf(10), warmupSets = listOf(WarmupSet(8, 50)),
        )
        val squat = RoutineExercise(
            id = "routine-squat", exercise = Exercise("Squat", "Legs", id = "squat"),
            orderIndex = 1, weightPerCableKg = 0f, setReps = listOf(12),
        )
        val routine = Routine("r", "Routine", createdAt = 0, exercises = listOf(row, squat), profileId = "athlete")
        val plan = InnodigymP1Routine.from(routine)
        val log = P1SetLog(workouts, this, "athlete", "Libero") { true }
        val warmup = P1SetDraft(routine, plan.sets[0], 7, 3, standard, 20_000, 100_000)
        val working = P1SetDraft(routine, plan.sets[1], 8, 5, standard, 40_000, 170_000)
        val body = P1SetDraft(routine, plan.sets[2], 11, null, null, 22_000, 220_000)
        for (draft in listOf(warmup, working, body)) log.save(draft).getOrThrow()
        val saved = assertNotNull(workouts.getSession(working.sessionId))
        assertEquals("P1 Standard", saved.mode)
        assertEquals("r", saved.routineId)
        assertEquals("Routine", saved.routineName)
        assertEquals("row", saved.exerciseId)
        assertEquals("Row", saved.exerciseName)
        assertEquals(10, saved.reps)
        assertEquals(8, saved.workingReps)
        assertEquals(130_000L, saved.timestamp)
        assertEquals(40_000L, saved.duration)
        assertEquals(5f, saved.weightPerCableKg)
        assertNull(saved.heaviestLiftKg)
        val child = sets.getCompletedSets(saved.id).single()
        assertEquals("routine-row", child.routineExerciseId)
        assertEquals(8, child.actualReps)
        assertEquals(5f, child.actualWeightKg)
        assertEquals(170_000L, child.completedAt)
        assertEquals(SetType.WARMUP, sets.getCompletedSets(warmup.sessionId).single().setType)
        assertEquals(0, workouts.getSession(warmup.sessionId)?.workingReps)
        assertEquals(7, workouts.getSession(warmup.sessionId)?.warmupReps)
        assertEquals(0f, sets.getCompletedSets(body.sessionId).single().actualWeightKg)
        assertEquals("squat", workouts.getSession(body.sessionId)?.exerciseId)
        assertEquals(3, workouts.getSessionsForRoutineSession("athlete", assertNotNull(saved.routineSessionId)).size)
        assertTrue(P1SetLog(workouts, this, "someone", "Free") { true }.save(working).isFailure)
    }

    @Test fun transactionFailureRollsBackAndRetryIsIdempotent() = runTest {
        val log = P1SetLog(workouts, this, "athlete", "Libero") { true }
        val draft = free(100_000)
        driver.execute(
            null,
            "CREATE TRIGGER fail_set BEFORE INSERT ON CompletedSet BEGIN SELECT RAISE(ABORT, 'no space'); END;",
            0,
        )
        assertTrue(log.save(draft).isFailure)
        assertNull(workouts.getSession(draft.sessionId))
        driver.execute(null, "DROP TRIGGER fail_set", 0)
        log.save(draft).getOrThrow()
        log.save(draft).getOrThrow()
        assertEquals(draft.sessionId, workouts.getHistoryVisibleSessions("athlete").first().single().id)
        assertEquals(draft.completedSetId, sets.getCompletedSets(draft.sessionId).single().id)
    }

    @Test fun switchingOwnerAndInvalidEntriesDoNotCreateGhostWorkouts() = runTest {
        var ready = false
        val log = P1SetLog(workouts, this, "athlete", "Libero") { ready }
        assertTrue(log.save(free(100_000)).isFailure)
        ready = true
        assertTrue(log.save(free(100_000, 0)).isFailure)
        assertTrue(log.save(P1SetDraft(null, null, 5, null, standard, 1000)).isFailure)
        assertTrue(log.save(P1SetDraft(null, null, 5, 8, null, 1000)).isFailure)
        assertTrue(workouts.getAllSessions("athlete").first().isEmpty())
    }

    @Test fun leavingThePanelCancelsTheObserverButNotTheConfirmedWrite() = runTest {
        val log = P1SetLog(workouts, this, "athlete", "Libero") { true }
        val draft = free(100_000)
        val commit = log.submit(draft)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { commit.await() }
        observer.cancelAndJoin()
        commit.await().getOrThrow()
        assertEquals(8, sets.getCompletedSets(draft.sessionId).single().actualReps)
    }
}
