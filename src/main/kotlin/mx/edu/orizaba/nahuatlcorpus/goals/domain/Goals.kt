package mx.edu.orizaba.nahuatlcorpus.goals.domain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.ErrorCode
import mx.edu.orizaba.nahuatlcorpus.shared.jsonapi.ErrorSource

val mexicoCity: ZoneId = ZoneId.of("America/Mexico_City")

enum class Role { CONTRIBUTOR, SPECIALIST, ADMIN }
enum class Rule { C1, C2, C3, C4, C5, S1, S2, S3 }

data class Profile(
    val id: UUID, val roles: Set<Role>, val active: Boolean, val zone: ZoneId, val createdAt: Instant,
)

data class Counts(val words: Long = 0, val phrases: Long = 0) {
    fun meets(target: Counts) = words >= target.words && phrases >= target.phrases
    fun credited(target: Counts) = minOf(words, target.words) + minOf(phrases, target.phrases)
}

data class Settings(
    val target: Counts, val evening: LocalTime, val unsentAge: Duration, val pendingAge: Duration,
    val escalationAge: Duration, val inactiveDays: Long, val quietStart: LocalTime, val quietEnd: LocalTime,
) {
    fun quiet(time: LocalTime): Boolean =
        if (quietStart > quietEnd) time >= quietStart || time < quietEnd
        else time >= quietStart && time < quietEnd
}

data class Pending(val count: Long, val oldest: Instant?)
data class Activity(
    val today: Counts = Counts(), val yesterday: Counts = Counts(), val validatedYesterday: Counts = Counts(),
    val lastSaved: Instant? = null, val unsent: Long = 0,
    val pending: Pending = Pending(0, null), val escalated: Pending = Pending(0, null),
)

data class Progress(
    val profile: Profile, val date: LocalDate, val target: Counts,
    val contributions: Counts, val validations: Counts,
)

@Serializable
data class Notification(
    val userId: String, val rule: Rule, val dedupKey: String, val title: String, val body: String, val deepLink: String,
)

data class Correction(val contribution: UUID, val user: UUID, val number: Int, val at: Instant, val text: String?)
data class Problem(val code: ErrorCode, val source: ErrorSource? = null, val meta: JsonObject? = null)
