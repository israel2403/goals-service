package mx.edu.orizaba.nahuatlcorpus.goals.application

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import mx.edu.orizaba.nahuatlcorpus.goals.domain.*
import mx.edu.orizaba.nahuatlcorpus.goals.ports.GoalsStore
import mx.edu.orizaba.nahuatlcorpus.shared.domain.ContributionKind

@Serializable
data class Envelope(val eventId: String, val type: String, val version: Int, val occurredAt: String, val data: JsonObject)

class GoalsEvents(private val store: GoalsStore, private val clock: Clock) {
    fun accept(topic: String, key: String, value: String) {
        val event = json.decodeFromString<Envelope>(value)
        if (event.type !in supported[topic].orEmpty()) return
        require(event.version == 1)
        val eventId = UUID.fromString(event.eventId)
        val at = Instant.parse(event.occurredAt)
        val data = event.data
        val id = data.uuid(when (event.type) {
            "UserRegistered", "UserUpdated" -> "userId"
            "ContributionAnnounced" -> "id"
            else -> "contributionId"
        })
        require(id.toString() == key)

        store.transaction {
            if (!store.markProcessed(eventId)) return@transaction
            when (event.type) {
                "UserRegistered", "UserUpdated" -> {
                    val roles = json.decodeFromJsonElement<List<Role>>(requireNotNull(data["roles"])).toSet()
                    val zone = data.optional("timeZone")?.let(ZoneId::of) ?: mexicoCity
                    val status = data.text("status")
                    val profile = Profile(id, roles, status == "ACTIVE", zone, data.instant("createdAt"))
                    store.saveProfile(profile, status)
                    store.corrections(id).forEach { deliver(profile, it) }
                    store.clearCorrections(id)
                }
                "ContributionAnnounced" -> store.announced(id, data.uuid("contributorId"),
                    ContributionKind.valueOf(data.text("kind")), data.instant("createdAt"))
                "ContributionSubmitted" -> store.submitted(id, data.instant("submittedAt"))
                "ContributionDeleted" -> store.deleted(id, at)
                "TakeVerdictGiven" -> store.verdict(id, data.takeNumber(), data.uuid("specialistId"), data.instant("decidedAt"))
                "ReviewClosed" -> store.closed(id, data.instant("closedAt"))
                "CorrectionRequested" -> {
                    val correction = Correction(id, data.uuid("contributorId"), data.takeNumber(),
                        data.instant("requestedAt"), data.optional("nahuatlText"))
                    val profile = store.profile(correction.user)
                    if (profile == null) store.correction(correction) else deliver(profile, correction)
                }
            }
        }
    }

    private fun deliver(profile: Profile, correction: Correction) {
        ReminderRules.correction(profile, correction)?.let { store.enqueue(it, clock.instant()) }
    }

    private fun JsonObject.optional(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.text(name: String) = requireNotNull(optional(name))
    private fun JsonObject.uuid(name: String) = UUID.fromString(text(name))
    private fun JsonObject.instant(name: String) = Instant.parse(text(name))
    private fun JsonObject.takeNumber() = text("takeNumber").toInt().also { require(it in 1..3) }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val supported = mapOf(
            "identity.users" to setOf("UserRegistered", "UserUpdated"),
            "recording.contributions" to setOf("ContributionAnnounced", "ContributionSubmitted", "ContributionDeleted"),
            "review.verdicts" to setOf("TakeVerdictGiven", "ReviewClosed", "CorrectionRequested"),
        )
    }
}

class Reminders(private val store: GoalsStore, private val clock: Clock) {
    fun evaluate() {
        val now = clock.instant()
        store.transaction {
            val settings = store.settings()
            for (profile in store.profiles()) {
                ReminderRules.due(profile, settings, store.activity(profile, now, settings), now)
                    .forEach { store.enqueue(it, now) }
            }
        }
    }
}

class ReadGoals(private val store: GoalsStore, private val clock: Clock) {
    fun me(id: UUID): Progress? = store.transaction {
        val profile = store.profile(id)?.takeIf { it.active && it.roles.any { role -> role != Role.ADMIN } }
            ?: return@transaction null
        store.progress(profile, clock.instant(), store.settings())
    }
}
