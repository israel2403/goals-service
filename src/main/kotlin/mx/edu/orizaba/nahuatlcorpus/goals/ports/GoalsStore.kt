package mx.edu.orizaba.nahuatlcorpus.goals.ports

import java.time.Instant
import java.util.UUID
import mx.edu.orizaba.nahuatlcorpus.goals.domain.*
import mx.edu.orizaba.nahuatlcorpus.shared.domain.ContributionKind

interface GoalsStore {
    fun <T> transaction(block: () -> T): T
    fun markProcessed(event: UUID): Boolean
    fun saveProfile(profile: Profile, status: String)
    fun profile(id: UUID): Profile?
    fun profiles(): List<Profile>
    fun announced(id: UUID, owner: UUID, kind: ContributionKind, at: Instant)
    fun submitted(id: UUID, at: Instant)
    fun deleted(id: UUID, at: Instant)
    fun verdict(id: UUID, number: Int, specialist: UUID, at: Instant)
    fun closed(id: UUID, at: Instant)
    fun correction(value: Correction)
    fun corrections(user: UUID): List<Correction>
    fun clearCorrections(user: UUID)
    fun settings(): Settings
    fun progress(profile: Profile, now: Instant, settings: Settings): Progress
    fun activity(profile: Profile, now: Instant, settings: Settings): Activity
    fun enqueue(notification: Notification, at: Instant)
}

data class PendingNotification(val seq: Long, val eventId: UUID, val at: Instant, val notification: Notification)

interface NotificationOutbox {
    fun tryAcquireRelay(): Boolean
    fun unpublished(limit: Int): List<PendingNotification>
    fun markPublished(sequences: List<Long>)
}

fun interface NotificationPublisher {
    fun publish(event: PendingNotification)
}

fun interface RelayTransaction {
    fun run(block: () -> Unit)
}
