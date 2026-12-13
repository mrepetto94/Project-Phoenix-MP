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
    val available get() = endpoint?.startsWith("https://") == true && profile.isNotBlank()
    val paired get() = prefs.getBoolean(prefix + "paired", false)
    val waiting get() = prefs.keys.any { it.startsWith(queue) }
    fun cachedPlan(): P1Day? = runCatching {
        p1Json.decodeFromString<P1Day>(prefs.getString(prefix + "plan", "")).takeIf { it.validFor(today) }
    }.getOrNull()
    fun latest(): P1DayLog? = runCatching {
        p1Json.decodeFromString<P1DayLog>(prefs.getString(prefix + "last", ""))
    }.getOrNull()
    fun clearPairing() {
        prefs.remove(prefix + "paired")
        prefs.remove(prefix + "plan")
        prefs.keys.filter { it.startsWith(queue) }.forEach { prefs.remove(it) }
    }
    fun record(workout: P1DayLog) {
        require(isOwner() && workout.sets.isNotEmpty() && workout.sets.size <= 128)
        val json = p1Json.encodeToString(workout)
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
                if (result.status.value == 401) return@withLock P1Sync.Unpaired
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
                    if (isOwner() && paired) prefs.putString(prefix + "plan", p1Json.encodeToString(plan))
                }
                404 -> prefs.remove(prefix + "plan")
                401 -> return@withLock P1Sync.Unpaired
                else -> return@withLock P1Sync.Failed
            }
            P1Sync.Ok
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            P1Sync.Failed
        }
    }
}
