package mx.edu.orizaba.nahuatlcorpus.goals.domain

import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

object ReminderRules {
    fun daysSinceLastSave(profile: Profile, lastSaved: Instant?, now: Instant): Long =
        ChronoUnit.DAYS.between((lastSaved ?: profile.createdAt).atZone(profile.zone).toLocalDate(),
            now.atZone(profile.zone).toLocalDate())

    fun due(profile: Profile, settings: Settings, activity: Activity, now: Instant): List<Notification> {
        val current = now.atZone(profile.zone)
        val date = current.toLocalDate()
        val time = current.toLocalTime()
        if (!profile.active || settings.quiet(time)) return emptyList()
        val target = settings.target
        val total = target.words + target.phrases
        val yesterday = date.minusDays(1)
        val existedYesterday = profile.createdAt.atZone(profile.zone).toLocalDate() <= yesterday
        return buildList {
            if (Role.CONTRIBUTOR in profile.roles) {
                if (time >= settings.evening && activity.today.credited(target) * 2 < total) {
                    add(notice(profile, date, Rule.C1, "Meta diaria",
                        "Hoy llevas ${activity.today.words} de ${target.words} palabras y " +
                            "${activity.today.phrases} de ${target.phrases} frases. ¡Aún estás a tiempo!"))
                }
                if (existedYesterday && !activity.yesterday.meets(target)) {
                    add(notice(profile, date, Rule.C2, "Meta diaria", "Ayer no completaste tu meta diaria."))
                }
                val days = daysSinceLastSave(profile, activity.lastSaved, now)
                if (days >= settings.inactiveDays) {
                    add(notice(profile, date, Rule.C3, "Tiempo sin grabar", "Hace $days días que no grabas. Te esperamos."))
                }
                if (activity.unsent > 0) {
                    val body = if (activity.unsent == 1L) "Tienes 1 registro sin enviar. Toca Sincronizar."
                    else "Tienes ${activity.unsent} registros sin enviar. Toca Sincronizar."
                    add(notice(profile, date, Rule.C4, "Registros sin enviar", body))
                }
            }
            if (Role.SPECIALIST in profile.roles) {
                addPending(profile, date, Rule.S1, activity.pending)
                addPending(profile, date, Rule.S2, activity.escalated)
                if (existedYesterday && !activity.validatedYesterday.meets(target)) {
                    val done = activity.validatedYesterday.words + activity.validatedYesterday.phrases
                    add(notice(profile, date, Rule.S3, "Meta de validación", "Ayer validaste $done de $total registros."))
                }
            }
        }
    }

    fun correction(profile: Profile, correction: Correction): Notification? {
        if (!profile.active || Role.CONTRIBUTOR !in profile.roles) return null
        val subject = correction.text?.let { "«$it», toma ${correction.number}" } ?: "la toma ${correction.number}"
        return notice(profile, correction.at.atZone(profile.zone).toLocalDate(), Rule.C5, "Corrección solicitada",
            "El especialista pidió corregir $subject.", "tepetl://contributions/${correction.contribution}")
    }

    private fun MutableList<Notification>.addPending(profile: Profile, date: LocalDate, rule: Rule, pending: Pending) {
        val oldest = pending.oldest ?: return
        val days = ChronoUnit.DAYS.between(oldest.atZone(profile.zone).toLocalDate(), date)
        val age = when (days) {
            0L -> "de hoy"
            1L -> "de hace 1 día"
            else -> "de hace $days días"
        }
        val body = if (pending.count == 1L) "Tienes 1 registro pendiente de validar; es $age."
        else "Tienes ${pending.count} registros pendientes de validar; el más antiguo es $age."
        add(notice(profile, date, rule, "Validaciones pendientes", body, "tepetl://revision"))
    }

    private fun notice(
        profile: Profile, date: LocalDate, rule: Rule, title: String, body: String, link: String = "tepetl://inicio",
    ) = Notification(profile.id.toString(), rule, "$rule:${profile.id}:$date", title, body, link)
}
