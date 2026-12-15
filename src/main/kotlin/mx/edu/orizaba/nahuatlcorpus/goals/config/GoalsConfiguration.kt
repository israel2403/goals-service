package mx.edu.orizaba.nahuatlcorpus.goals.config

import java.time.Clock
import mx.edu.orizaba.nahuatlcorpus.goals.adapters.JdbcGoalsStore
import mx.edu.orizaba.nahuatlcorpus.goals.application.ReadAdminSummary
import mx.edu.orizaba.nahuatlcorpus.goals.application.GoalsEvents
import mx.edu.orizaba.nahuatlcorpus.goals.application.ReadGoals
import mx.edu.orizaba.nahuatlcorpus.goals.application.Reminders
import mx.edu.orizaba.nahuatlcorpus.goals.ports.GoalsStore
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
class GoalsConfiguration {
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun goalsStore(db: JdbcClient, transactions: TransactionTemplate) = JdbcGoalsStore(db, transactions)
    @Bean fun goalsEvents(store: GoalsStore, clock: Clock) = GoalsEvents(store, clock)
    @Bean fun readAdminSummary(store: GoalsStore, clock: Clock) = ReadAdminSummary(store, clock)
    @Bean fun readGoals(store: GoalsStore, clock: Clock) = ReadGoals(store, clock)
    @Bean fun reminderSchedule(store: GoalsStore, clock: Clock) = ReminderSchedule(Reminders(store, clock))
}

class ReminderSchedule(private val reminders: Reminders) {
    @Scheduled(fixedDelayString = "\${goals.reminders.interval:15m}", initialDelayString = "\${goals.reminders.interval:15m}")
    fun evaluate() {
        try {
            reminders.evaluate()
        } catch (_: Exception) {
            log.warn("Reminder evaluation failed")
        }
    }

    private companion object { val log = LoggerFactory.getLogger(ReminderSchedule::class.java) }
}
