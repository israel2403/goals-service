package mx.edu.orizaba.nahuatlcorpus.goals.application

import java.time.Clock
import java.time.Duration
import kotlinx.serialization.Serializable
import mx.edu.orizaba.nahuatlcorpus.goals.domain.ReminderRules
import mx.edu.orizaba.nahuatlcorpus.goals.domain.Role
import mx.edu.orizaba.nahuatlcorpus.goals.domain.mexicoCity
import mx.edu.orizaba.nahuatlcorpus.goals.ports.GoalsStore

@Serializable
data class InactiveContributor(val userId: String, val daysSinceLast: Long)

@Serializable
data class DelayedSpecialist(val userId: String, val pendingCount: Long, val oldestAgeHours: Long)

@Serializable
data class AdminSummary(
    val date: String,
    val timeZone: String,
    val contributors: List<InactiveContributor>,
    val specialists: List<DelayedSpecialist>,
    val totals: AdminSummaryTotals,
)

@Serializable
data class AdminSummaryTotals(val contributors: Int, val specialists: Int)

class ReadAdminSummary(private val store: GoalsStore, private val clock: Clock) {
    fun read(): AdminSummary = store.transaction {
        val now = clock.instant()
        val settings = store.settings()
        val contributors = mutableListOf<InactiveContributor>()
        val specialists = mutableListOf<DelayedSpecialist>()
        for (profile in store.profiles()) {
            if (!profile.active || profile.roles.none { it == Role.CONTRIBUTOR || it == Role.SPECIALIST }) continue
            val activity = store.activity(profile, now, settings)
            if (Role.CONTRIBUTOR in profile.roles) {
                val days = ReminderRules.daysSinceLastSave(profile, activity.lastSaved, now)
                if (days >= settings.inactiveDays) contributors += InactiveContributor(profile.id.toString(), days)
            }
            if (Role.SPECIALIST in profile.roles) {
                val oldest = activity.escalated.oldest
                if (oldest != null && activity.escalated.count > 0) {
                    specialists += DelayedSpecialist(profile.id.toString(), activity.escalated.count,
                        Duration.between(oldest, now).toHours())
                }
            }
        }
        AdminSummary(now.atZone(mexicoCity).toLocalDate().toString(), mexicoCity.id, contributors, specialists,
            AdminSummaryTotals(contributors.size, specialists.size))
    }
}
