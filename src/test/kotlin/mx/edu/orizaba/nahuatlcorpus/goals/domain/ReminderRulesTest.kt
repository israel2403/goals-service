package mx.edu.orizaba.nahuatlcorpus.goals.domain

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ReminderRulesTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-15T00:30:00Z"), ZoneOffset.UTC)
    private val now = clock.instant()
    private val settings = Settings(Counts(5, 3), LocalTime.of(18, 0), Duration.ofHours(24),
        Duration.ofHours(24), Duration.ofHours(48), 3, LocalTime.of(21, 0), LocalTime.of(8, 0))
    private val contributor = profile(Role.CONTRIBUTOR)
    private val specialist = profile(Role.SPECIALIST)
    private val threshold = activity()

    @Test
    fun c1UsesEveningAndCappedCombinedProgress() {
        assertEquals("Hoy llevas 1 de 5 palabras y 0 de 3 frases. ¡Aún estás a tiempo!",
            rule(contributor, Rule.C1)?.body)
        assertNull(rule(contributor, Rule.C1, threshold.copy(today = Counts(4, 0))))
        assertFalse(ReminderRules.due(contributor, settings, threshold, now.minusSeconds(1801)).any { it.rule == Rule.C1 })
        assertNull(rule(specialist, Rule.C1))
    }

    @Test
    fun c2RequiresBothPartsOfYesterdaysGoal() {
        assertEquals("Ayer no completaste tu meta diaria.", rule(contributor, Rule.C2)?.body)
        assertNull(rule(contributor, Rule.C2, threshold.copy(yesterday = Counts(5, 3))))
        assertNull(rule(specialist, Rule.C2))
    }

    @Test
    fun c3CountsLocalCalendarDaysSinceTheLastSave() {
        assertEquals("Hace 4 días que no grabas. Te esperamos.", rule(contributor, Rule.C3)?.body)
        assertNull(rule(contributor, Rule.C3, threshold.copy(lastSaved = now.minus(Duration.ofDays(2)))))
        assertNull(rule(specialist, Rule.C3))
    }

    @Test
    fun c4UsesTheNumberOfStaleDrafts() {
        assertEquals("Tienes 4 registros sin enviar. Toca Sincronizar.", rule(contributor, Rule.C4)?.body)
        assertEquals("Tienes 1 registro sin enviar. Toca Sincronizar.",
            rule(contributor, Rule.C4, threshold.copy(unsent = 1))?.body)
        assertNull(rule(contributor, Rule.C4, threshold.copy(unsent = 0)))
        assertNull(rule(specialist, Rule.C4))
    }

    @Test
    fun c5CanArriveDuringQuietHoursWithOrWithoutExpression() {
        val value = Correction(UUID.randomUUID(), contributor.id, 2, now.plusSeconds(3 * 3600), null)
        val notification = requireNotNull(ReminderRules.correction(contributor, value))
        assertEquals("El especialista pidió corregir la toma 2.", notification.body)
        assertEquals("tepetl://contributions/${value.contribution}", notification.deepLink)
        assertEquals("C5:${contributor.id}:2026-12-14", notification.dedupKey)
        assertEquals("El especialista pidió corregir «atl», toma 2.",
            ReminderRules.correction(contributor, value.copy(text = "atl"))?.body)
        assertNull(ReminderRules.correction(specialist, value))
        assertNull(ReminderRules.correction(contributor.copy(active = false), value))
    }

    @Test
    fun s1UsesTheAgeAndCountOfPendingRecords() {
        assertEquals("Tienes 12 registros pendientes de validar; el más antiguo es de hace 2 días.",
            rule(specialist, Rule.S1)?.body)
        assertNull(rule(contributor, Rule.S1))
    }

    @Test
    fun s2UsesTheLongerDelayBucket() {
        assertEquals("Tienes 1 registro pendiente de validar; es de hace 3 días.", rule(specialist, Rule.S2)?.body)
        assertNull(rule(specialist, Rule.S2, threshold.copy(escalated = Pending(0, null))))
        assertNull(rule(contributor, Rule.S2))
    }

    @Test
    fun s3ReportsTheActualValidationTotal() {
        assertEquals("Ayer validaste 2 de 8 registros.", rule(specialist, Rule.S3)?.body)
        assertNull(rule(specialist, Rule.S3, threshold.copy(validatedYesterday = Counts(5, 3))))
        assertNull(rule(contributor, Rule.S3))
    }

    @Test
    fun scheduledRulesRespectTheUserZoneQuietHoursAndEligibility() {
        for (user in listOf(contributor, specialist)) {
            assertTrue(ReminderRules.due(user, settings, threshold, now.plusSeconds(9000)).isEmpty())
            assertTrue(ReminderRules.due(user.copy(active = false), settings, threshold, now).isEmpty())
            assertTrue(ReminderRules.due(user.copy(zone = ZoneOffset.UTC), settings, threshold, now).isEmpty())
            for (notification in ReminderRules.due(user, settings, threshold, now)) {
                assertEquals("${notification.rule}:${user.id}:2026-12-14", notification.dedupKey)
            }
        }
    }

    private fun profile(role: Role) = Profile(UUID.randomUUID(), setOf(role), true, mexicoCity, now.minus(Duration.ofDays(10)))
    private fun activity() = Activity(Counts(1, 0), Counts(0, 1), Counts(1, 1), now.minus(Duration.ofDays(4)), 4,
        Pending(12, now.minus(Duration.ofDays(2))), Pending(1, now.minus(Duration.ofDays(3))))
    private fun rule(user: Profile, rule: Rule, activity: Activity = threshold) =
        ReminderRules.due(user, settings, activity, now).singleOrNull { it.rule == rule }
}
