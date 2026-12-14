package com.devil.phoenixproject.presentation.screen

import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P1CoachTest {
    private val today = "2026-12-13"
    private val settings = MapSettings()
    private val plan = P1Day(today, "pull-b", "Pull B", listOf(P1Prescription("Row", 9, 20, 180, "1–2")))
    private val set = P1RecordedSet(
        "first", "Row", 20, 8, "2–3", "Standard", false, false, 1_000_000L, "Two cables",
    )
    private val log = P1DayLog(today, "Pull B", plan.id, "session", sets = listOf(set))
    private val squat = P1Day(today, "legs", "Gambe", List(2) {
        P1Prescription("Belt squat", 10, 8, 120, "2", "Belt")
    })
    private val first = set.copy(exercise = "Belt squat", kg = 6, reps = 9, setup = "Belt")
    private val inProgress = P1DayLog(today, squat.name, squat.id, "session", sets = listOf(first))
    private var owner = "one"
    private var pairStatus = HttpStatusCode.OK
    private var pairReply = "{}"
    private var planStatus = HttpStatusCode.OK
    private var planReply = Json.encodeToString(plan)
    private var receipt = """{"id":"session","sets":1,"complete":false}"""
    private var onUpload: () -> Unit = {}
    private var onPlan: () -> Unit = {}
    private val calls = mutableListOf<String>()
    private val submitted = mutableListOf<P1DayLog>()
    private val http = HttpClient(MockEngine { request ->
        assertEquals("example.invalid", request.url.host)
        assertTrue(request.headers[HttpHeaders.Authorization] == "Bearer abc")
        calls += request.url.encodedPath
        when (request.url.encodedPath) {
            "/p1/v1/pair" -> {
                assertEquals(HttpMethod.Post, request.method)
                respond(pairReply, pairStatus)
            }
            "/p1/v1/workout" -> {
                assertEquals(HttpMethod.Put, request.method)
                submitted += Json.decodeFromString<P1DayLog>(request.body.toByteArray().decodeToString())
                onUpload()
                respond(receipt)
            }
            "/p1/v1/plan" -> {
                assertEquals(HttpMethod.Get, request.method)
                assertEquals(today, request.url.parameters["date"])
                onPlan()
                respond(planReply, planStatus)
            }
            else -> error("Unexpected route")
        }
    })

    private fun coach(profile: String = "one", endpoint: String? = "https://example.invalid/", key: String? = "abc") =
        P1Coach(settings, profile, today, endpoint, token = { key }, client = { http }) { owner == profile }

    @After fun closeClient() = http.close()

    @Test fun watchSeedRequiresTodaysConfirmedOwnerAndNeverExportsDrafts() {
        val date = java.time.LocalDate.now().toString()
        val current = squat.copy(date = date)
        val cached = inProgress.copy(date = date)
        val source = P1Coach(settings, "one", date, "https://example.invalid", token = {
            error("A read-only seed cannot request credentials")
        }) { owner == "one" }
        val prefix = "p1.coach.v1.one."
        fun seed() = source.watchSeed { true }
        settings.putString(prefix + "plan", Json.encodeToString(current))
        assertTrue(seed().isEmpty())
        settings.putBoolean(prefix + "paired", true)
        assertTrue(seed().isEmpty())
        settings.putString("p1.activity.primary", "one")
        assertTrue(source.watchSeed { false }.isEmpty())
        owner = "two"
        assertTrue(seed().isEmpty())
        owner = "one"
        assertEquals(setOf("planJSON"), seed().keys)
        assertEquals(current, Json.decodeFromString<P1Day>(seed().getValue("planJSON")))
        settings.putBoolean(prefix + "watch.revoked", true)
        assertTrue(seed().isEmpty())
        settings.remove(prefix + "watch.revoked")
        source.record(cached, current)
        assertTrue(seed().isEmpty())
        settings.remove(prefix + "pending.session")
        assertTrue(seed().isEmpty())
        val done = cached.copy(complete = true)
        source.record(done, current)
        assertTrue(seed().isEmpty())
        settings.remove(prefix + "pending.session")
        assertEquals(setOf("planJSON", "completedJSON"), seed().keys)
        assertEquals(done, Json.decodeFromString<P1DayLog>(seed().getValue("completedJSON")))
        settings.putString(prefix + "plan", Json.encodeToString(current.copy(date = "2001-01-01")))
        assertTrue(seed().isEmpty())
        assertTrue(calls.isEmpty())
    }

    @Test fun unpairedAndInsecureClientsDoNotSendAnything() = runBlocking {
        assertEquals(P1Sync.Unpaired, coach().sync())
        assertEquals(P1Sync.Offline, coach(endpoint = null).sync(enroll = true))
        assertEquals(P1Sync.Offline, coach(endpoint = "http://example.invalid").sync(enroll = true))
        assertEquals(P1Sync.Failed, coach(key = null).sync(enroll = true))
        assertTrue(calls.isEmpty())
        coach().record(log)
        assertEquals(log, coach().latest())
        assertFalse(coach().waiting)
    }

    @Test fun onlyAConfirmedEnrollmentCanReadTodaysPlan() = runBlocking {
        val source = coach()
        pairStatus = HttpStatusCode.Accepted
        pairReply = """{"code":"00000000"}"""
        assertEquals(P1Sync.Failed, source.sync(enroll = true))
        assertFalse(source.paired)
        pairReply = """{"code":"ba7816bf"}"""
        assertEquals(P1Sync.Pair("ba7816bf"), source.sync(enroll = true))
        assertFalse(source.paired)
        assertNull(source.cachedPlan())
        assertTrue(calls.all { it == "/p1/v1/pair" })
        pairStatus = HttpStatusCode.OK
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        assertTrue(coach().paired)
        assertEquals(plan, coach().cachedPlan())
        assertNull(source.latest())
        assertTrue(submitted.isEmpty())
    }

    @Test fun wrongIdCountOrCompletionKeepsTheSameSnapshotForRetry() = runBlocking {
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        source.record(log)
        for (bad in listOf(
            """{"id":"wrong","sets":1,"complete":false}""",
            """{"id":"session","sets":2,"complete":false}""",
            """{"id":"session","sets":1,"complete":true}""",
        )) {
            receipt = bad
            assertEquals(P1Sync.Failed, coach().sync())
            assertTrue(source.waiting)
        }
        receipt = """{"id":"session","sets":1,"complete":false}"""
        assertEquals(P1Sync.Ok, coach().sync())
        assertFalse(source.waiting)
        assertEquals(P1Sync.Ok, source.sync())
        assertEquals(List(4) { log }, submitted)
    }

    @Test fun anOlderReceiptCannotEraseANewerRevisionOfTheWorkout() = runBlocking {
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        val newer = log.copy(complete = true, sets = listOf(set, set.copy(id = "second", reps = 7, rir = null)))
        source.record(log)
        onUpload = { source.record(newer) }
        assertEquals(P1Sync.Ok, source.sync())
        assertTrue(source.waiting)
        assertEquals(newer, source.latest())
        onUpload = {}
        receipt = """{"id":"session","sets":2,"complete":true}"""
        assertEquals(P1Sync.Ok, coach().sync())
        assertEquals(listOf(log, newer), submitted)
        assertFalse(source.waiting)
    }

    @Test fun aLostResponseRetriesTheSameIdBeforeTheNextQueuedWorkout() = runBlocking {
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        val second = log.copy(id = "session2", complete = true, sets = listOf(set.copy(id = "second")))
        source.record(log)
        source.record(second)
        onUpload = { throw IOException("lost connection") }
        assertEquals(P1Sync.Failed, source.sync())
        assertTrue(source.waiting)
        assertEquals(second, coach().latest())
        assertEquals(listOf(log), submitted)
        onUpload = {
            val current = submitted.last()
            receipt = """{"id":"${current.id}","sets":1,"complete":${current.complete}}"""
        }
        assertEquals(P1Sync.Ok, coach().sync())
        assertEquals(listOf(log, log, second), submitted)
        assertFalse(source.waiting)
    }

    @Test fun profileSwitchKeepsPendingSetsAndPlansPrivate() = runBlocking {
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        source.record(log)
        owner = "two"
        val other = coach("two")
        assertFalse(other.paired)
        assertFalse(other.waiting)
        assertNull(other.latest())
        assertNull(other.cachedPlan())
        assertEquals(P1Sync.Offline, source.sync())
        assertEquals(P1Sync.Unpaired, other.sync())
        assertFailsWith<IllegalArgumentException> { source.record(log) }
        other.clearPairing()
        assertTrue(source.waiting)
        assertTrue(submitted.isEmpty())
    }

    @Test fun aPlanArrivingAfterHandoffDoesNotEnterTheCache() = runBlocking {
        val source = coach()
        onPlan = { owner = "two" }
        assertEquals(P1Sync.Offline, source.sync(enroll = true))
        assertNull(source.cachedPlan())
        assertNull(coach("two").cachedPlan())
    }

    @Test fun invalidOrStaleTargetsCannotReplaceAValidPlan() = runBlocking {
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        for (bad in listOf(
            plan.copy(date = "2026-12-12"),
            plan.copy(sets = emptyList()),
            plan.copy(sets = listOf(plan.sets.first().copy(bodyweight = true))),
            plan.copy(sets = listOf(plan.sets.first().copy(kg = 76))),
            plan.copy(sets = listOf(plan.sets.first().copy(reps = 0))),
        )) {
            planReply = Json.encodeToString(bad)
            assertEquals(P1Sync.Failed, source.sync())
            assertEquals(plan, source.cachedPlan())
        }
        planStatus = HttpStatusCode.NotFound
        assertEquals(P1Sync.Ok, source.sync())
        assertNull(source.cachedPlan())
    }

    @Test fun frozenPlanSurvivesReplacementRemovalOfflineAndProfileSwitch() = runBlocking {
        planReply = Json.encodeToString(squat)
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        source.record(inProgress, source.activePlan())
        // Even a same-ID edit changing only the *next* exercise must wait.
        val changed = squat.copy(sets = listOf(squat.sets.first(), P1Prescription("Row")))
        for (replacement in listOf(changed, plan)) {
            planReply = Json.encodeToString(replacement)
            assertEquals(P1Sync.Ok, source.sync())
            assertEquals(replacement, source.cachedPlan())
            assertEquals(squat, coach().activePlan())
        }
        planStatus = HttpStatusCode.NotFound
        assertEquals(P1Sync.Ok, source.sync())
        assertNull(coach().cachedPlan())
        owner = "two"
        assertNull(source.activePlan())
        assertNull(coach("two").activePlan())
        owner = "one"
        val offline = coach(endpoint = null)
        val resumed = P1Turn(today, "Free", 90, plan = offline.activePlan(), previous = offline.latest())
        assertEquals(inProgress, resumed.log)
        assertEquals(squat.sets.last(), resumed.next)
        assertEquals(119, resumed.remaining(first.endedAtMs + 1_000))
        assertEquals(listOf(inProgress), submitted)
    }

    @Test fun finalPrescribedSetIsCompleteOnDiskAndOnTheWireBeforeExplicitDismissal() = runBlocking {
        planReply = Json.encodeToString(squat)
        val source = coach()
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        val turn = P1Turn(today, "Free", 90, plan = squat, previous = inProgress.copy(sets = emptyList()))
        val projected = turn.projected(first)
        assertEquals(inProgress, projected)
        assertEquals(0, turn.index)
        source.record(projected, turn.day)
        turn.append(first)
        assertEquals(projected, turn.log)
        val second = first.copy(id = "second", reps = 8)
        val finished = turn.projected(second)
        assertTrue(finished.complete)
        source.record(finished, turn.day)
        turn.append(second)
        assertEquals(finished, turn.log)
        assertTrue(turn.finished)
        assertFailsWith<IllegalStateException> { turn.projected(second) }
        assertEquals(finished, coach().latest())
        assertNull(coach().activePlan())
        receipt = """{"id":"session","sets":2,"complete":false}"""
        assertEquals(P1Sync.Failed, source.sync())
        assertTrue(source.waiting)
        receipt = """{"id":"session","sets":2,"complete":true}"""
        assertEquals(P1Sync.Ok, coach().sync())
        assertFalse(source.waiting)
        assertEquals(listOf(finished, finished), submitted)
        assertNull(coach().activePlan())
    }

    @Test fun completionIsScopedToThePlanProfileAndLocalDateEvenAfterFreeTraining() = runBlocking {
        val source = coach()
        planReply = Json.encodeToString(squat)
        source.record(inProgress.copy(date = "2026-12-12", complete = true))
        assertEquals(P1Sync.Ok, source.sync(enroll = true))
        assertEquals(squat, source.activePlan())
        source.record(inProgress.copy(complete = true), squat)
        assertNull(source.activePlan())
        val free = P1Turn(today, "Free", 90)
        free.append(set)
        assertFalse(free.log.complete)
        source.record(free.log)
        assertEquals(free.log, P1Turn(today, "Free", 90, previous = coach().latest()).log)
        source.record(free.log.copy(complete = true))
        assertNull(coach().activePlan())
        owner = "two"
        val other = coach("two")
        assertEquals(P1Sync.Ok, other.sync(enroll = true))
        assertEquals(squat, other.activePlan())
    }

    @Test fun legacyLogKeepsItsOriginalPrescriptionWithoutRewritingHistory() = runBlocking {
        val prefix = "p1.coach.v1.one."
        val raw = Json.encodeToString(inProgress)
        settings.putString(prefix + "last", raw)
        settings.putString(prefix + "plan", Json.encodeToString(squat))
        assertEquals(P1Sync.Ok, coach().sync(enroll = true))
        assertEquals(plan, coach().cachedPlan())
        assertEquals(squat, coach().activePlan())
        assertEquals(raw, settings.getStringOrNull(prefix + "last"))
        assertTrue(submitted.isEmpty())
    }

    @Test fun progressNeverSkipsAnUnrelatedExerciseOrCrossesDatesOrPlanIds() {
        for (unrelated in listOf(
            inProgress.copy(date = "2026-12-12"),
            inProgress.copy(planId = "different"),
            inProgress.copy(sets = listOf(first.copy(exercise = "Row"))),
            inProgress.copy(sets = listOf(first.copy(warmup = true))),
            inProgress.copy(sets = listOf(first.copy(setup = "Bar"))),
            inProgress.copy(complete = true),
        )) {
            val turn = P1Turn(today, "Free", 90, plan = squat, previous = unrelated)
            assertEquals(0, turn.index)
            assertFalse(turn.log.id == unrelated.id)
        }
    }
}
