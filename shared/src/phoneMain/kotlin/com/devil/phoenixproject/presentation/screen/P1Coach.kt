package com.devil.phoenixproject.presentation.screen

import com.devil.phoenixproject.domain.model.generateUUID
import com.russhwolf.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

internal expect fun p1DeviceToken(profile: String): String?
internal expect fun p1PairCode(token: String): String
internal expect fun p1CoachOrigin(): String?

@Serializable
internal data class P1Prescription(
    val exercise: String, val reps: Int? = null, val kg: Int? = null,
    val rest: Int = 90, val rir: String? = null, val setup: String = "",
    val bodyweight: Boolean = false, val warmup: Boolean = false,
)

@Serializable
internal data class P1Day(val date: String, val id: String, val name: String, val sets: List<P1Prescription>) {
    // Actual weight, reps and RIR may differ from the prescription.
    fun matches(log: P1DayLog): Boolean =
        date == log.date && id == log.planId && name == log.name && log.sets.size <= sets.size &&
            log.sets.indices.all { i ->
                val actual = log.sets[i]
                val target = sets[i]
                actual.exercise == target.exercise && actual.bodyweight == target.bodyweight &&
                    actual.warmup == target.warmup && actual.setup == target.setup
            }

    fun validFor(today: String) = date == today && id.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._:-]{0,95}")) && name.isNotBlank() && name.length <= 100 &&
        sets.size in 1..128 && sets.all {
            it.exercise.isNotBlank() && it.exercise.length <= 100 && it.setup.length <= 100 && it.rest in 0..900 &&
                (it.reps == null || it.reps in 1..999) && (it.kg == null || (!it.bodyweight && it.kg in 1..75)) &&
                (it.rir == null || it.rir.length <= 12 && it.rir.matches(Regex("(?:[0-9]|10)(?:[+]| *[-–] *(?:[0-9]|10))?")))
        }
}

@Serializable
internal data class P1RecordedSet(
    val id: String, val exercise: String, val kg: Int?, val reps: Int, val rir: String?,
    val mode: String, val bodyweight: Boolean, val warmup: Boolean, val endedAtMs: Long, val setup: String,
)

@Serializable
internal data class P1DayLog(
    val date: String, val name: String, val planId: String? = null,
    val id: String = generateUUID(), val complete: Boolean = false, val sets: List<P1RecordedSet> = emptyList(),
)

/** Local only. The queue and the server always receive the original P1DayLog schema. */
@Serializable
private data class P1Resume(
    val date: String, val workoutId: String, val plan: P1Day?, val completed: Set<String>,
)

internal sealed interface P1Sync {
    data object Offline : P1Sync
    data object Unpaired : P1Sync
    data object Ok : P1Sync
    data object Failed : P1Sync
    data class Pair(val code: String) : P1Sync
}

private val p1Json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
private val syncLock = Mutex()
private val p1Http by lazy {
    HttpClient {
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 8_000; connectTimeoutMillis = 5_000 }
    }
}

/** Only the active, paired profile can submit. A guest has no instance of this store.
 * The offline journal retains unsent snapshots and replaces each id only after receipt. */
internal class P1Coach(
    private val prefs: Settings,
    private val profile: String,
    private val today: String,
    private val endpoint: String? = p1CoachOrigin(),
    private val token: () -> String? = { p1DeviceToken(profile) },
    private val client: () -> HttpClient = { p1Http },
    private val isOwner: () -> Boolean,
) {
    private val prefix = "p1.coach.v1.$profile."
    private val queue = prefix + "pending."
    private val revoked = prefix + "watch.revoked"
    val available get() = endpoint?.startsWith("https://") == true && profile.isNotBlank()
    val paired get() = prefs.getBoolean(prefix + "paired", false)
    val waiting get() = prefs.keys.any { it.startsWith(queue) }
    fun cachedPlan(): P1Day? = runCatching {
        p1Json.decodeFromString<P1Day>(prefs.getString(prefix + "plan", "")).takeIf { it.validFor(today) }
    }.getOrNull()
    fun latest(): P1DayLog? = runCatching {
        p1Json.decodeFromString<P1DayLog>(prefs.getString(prefix + "last", ""))
    }.getOrNull()
    // Export typed data only, never the raw settings, queue, credentials or a
    // partially recorded workout. A locked phone must not prompt for a key.
    fun watchSeed(allowed: () -> Boolean): Map<String, String> {
        fun current() = allowed() && isOwner() && profile.isNotBlank() &&
            prefs.getStringOrNull("p1.activity.primary") == profile && paired &&
            !prefs.getBoolean(revoked, false) && !waiting &&
            Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date.toString() == today
        if (!current()) return emptyMap()
        val plan = cachedPlan() ?: return emptyMap()
        val last = latest()?.takeIf { it.date == today }
        if (last != null && !last.complete && last.sets.isNotEmpty()) return emptyMap()
        val completed = last?.takeIf { it.complete && it.sets.isNotEmpty() && plan.matches(it) }
        if (completed == null && activePlan() != plan) return emptyMap()
        val fields = mutableMapOf("planJSON" to p1Json.encodeToString(plan))
        if (completed != null) fields["completedJSON"] = p1Json.encodeToString(completed)
        return if (current()) fields else emptyMap()
    }

    private fun resume(date: String): P1Resume? = runCatching {
        p1Json.decodeFromString<P1Resume>(prefs.getString(prefix + "resume", "")).takeIf { it.date == date }
    }.getOrNull()

    fun activePlan(): P1Day? {
        if (!isOwner()) return null
        val last = latest()?.takeIf { it.date == today }
        val saved = resume(today)
        if (last != null && !last.complete && last.sets.isNotEmpty()) {
            // A newly downloaded plan must not interrupt a free session either.
            if (last.planId == null) return null
            if (saved?.workoutId == last.id) {
                saved.plan?.takeIf { it.validFor(today) && it.matches(last) }?.let { return it }
            }
        }
        return cachedPlan()?.takeUnless {
            (last?.complete == true && last.planId == it.id) || saved?.completed?.contains(it.id) == true
        }
    }

    private fun rememberSession(workout: P1DayLog, plan: P1Day?) {
        val saved = resume(workout.date)
        val previous = latest()?.takeIf { it.date == workout.date }
        val completed = buildSet<String> {
            saved?.let { addAll(it.completed) }
            if (previous?.complete == true) previous.planId?.let { add(it) }
            if (workout.complete) workout.planId?.let { add(it) }
        }
        val pinned = if (workout.complete || workout.planId == null) null else {
            val frozen = saved?.takeIf { it.workoutId == workout.id }?.plan
            (frozen ?: plan ?: cachedPlan())?.takeIf { it.validFor(workout.date) && it.matches(workout) }
        }
        val session = P1Resume(workout.date, workout.id, pinned, completed)
        prefs.putString(prefix + "resume", p1Json.encodeToString(session))
    }

    // Preserve a matching in-progress prescription from a pre-snapshot build before a GET replaces it.
    private fun preserveLegacySession() {
        val last = latest()?.takeIf { it.date == today && !it.complete && it.planId != null } ?: return
        if (resume(today)?.workoutId == last.id) return
        cachedPlan()?.takeIf { it.matches(last) }?.let { rememberSession(last, it) }
    }

    fun clearPairing() {
        prefs.remove(prefix + "paired")
        prefs.remove(prefix + "plan")
        prefs.keys.filter { it.startsWith(queue) }.forEach { prefs.remove(it) }
    }
    fun record(workout: P1DayLog, plan: P1Day? = null) {
        require(isOwner() && workout.sets.isNotEmpty() && workout.sets.size <= 128)
        val json = p1Json.encodeToString(workout)
        rememberSession(workout, plan)
        prefs.putString(prefix + "last", json)
        if (paired) prefs.putString(queue + workout.id, json)
    }

    suspend fun sync(enroll: Boolean = false): P1Sync = syncLock.withLock {
        if (!available || !isOwner()) return@withLock P1Sync.Offline
        if (!paired && !enroll) return@withLock P1Sync.Unpaired
        try {
            val bearer = token() ?: return@withLock P1Sync.Failed
            val root = endpoint!!.trimEnd('/') + "/p1/v1"
            if (enroll) {
                val result = client().post("$root/pair") { bearerAuth(bearer) }
                if (!isOwner()) return@withLock P1Sync.Offline
                if (result.status.value == 202) {
                    prefs.putBoolean(revoked, true)
                    val code = p1PairCode(bearer)
                    check(code.length == 8 && p1Json.parseToJsonElement(result.bodyAsText()).jsonObject["code"]?.jsonPrimitive?.content == code)
                    return@withLock P1Sync.Pair(code)
                }
                check(result.status.value == 200)
                prefs.putBoolean(prefix + "paired", true)
            }
            for (key in prefs.keys.filter { it.startsWith(queue) }.sorted()) {
                if (!isOwner() || !paired) return@withLock P1Sync.Offline
                val payload = prefs.getStringOrNull(key) ?: continue
                val data = p1Json.decodeFromString<P1DayLog>(payload)
                val result = client().put("$root/workout") {
                    bearerAuth(bearer)
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }
                if (result.status.value == 401) {
                    prefs.putBoolean(revoked, true)
                    return@withLock P1Sync.Unpaired
                }
                check(result.status.value == 200)
                val receipt = p1Json.parseToJsonElement(result.bodyAsText()).jsonObject
                check(receipt["id"]?.jsonPrimitive?.content == data.id &&
                    receipt["sets"]?.jsonPrimitive?.int == data.sets.size &&
                    receipt["complete"]?.jsonPrimitive?.boolean == data.complete)
                if (prefs.getStringOrNull(key) == payload) prefs.remove(key)
            }
            if (!isOwner() || !paired) return@withLock P1Sync.Offline
            val response = client().get("$root/plan") { bearerAuth(bearer); parameter("date", today) }
            if (!isOwner() || !paired) return@withLock P1Sync.Offline
            when (response.status.value) {
                200 -> {
                    val plan = p1Json.decodeFromString<P1Day>(response.bodyAsText())
                    check(plan.validFor(today))
                    if (isOwner() && paired) {
                        preserveLegacySession()
                        prefs.putString(prefix + "plan", p1Json.encodeToString(plan))
                    }
                }
                404 -> {
                    preserveLegacySession()
                    prefs.remove(prefix + "plan")
                }
                401 -> {
                    prefs.putBoolean(revoked, true)
                    return@withLock P1Sync.Unpaired
                }
                else -> return@withLock P1Sync.Failed
            }
            if (isOwner() && paired) prefs.remove(revoked)
            P1Sync.Ok
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            P1Sync.Failed
        }
    }
}
