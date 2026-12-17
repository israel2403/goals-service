package mx.edu.orizaba.nahuatlcorpus.goals.adapters

import java.sql.ResultSet
import java.sql.Types
import java.time.*
import java.util.UUID
import kotlinx.serialization.json.Json
import mx.edu.orizaba.nahuatlcorpus.goals.domain.*
import mx.edu.orizaba.nahuatlcorpus.goals.ports.*
import mx.edu.orizaba.nahuatlcorpus.shared.domain.ContributionKind
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate

class JdbcGoalsStore(private val db: JdbcClient, private val transactions: TransactionTemplate) : GoalsStore, NotificationOutbox {
    // Serialize joins and counter changes across Kafka partitions and scheduler replicas.
    override fun <T> transaction(block: () -> T): T {
        data class Result<T>(val value: T)
        return requireNotNull(transactions.execute {
            db.sql("SELECT pg_advisory_xact_lock(hashtext('goals_service.projection'))").query { _, _ -> true }.single()
            Result(block())
        }).value
    }

    override fun markProcessed(event: UUID) =
        db.sql("INSERT INTO processed_events VALUES (:id) ON CONFLICT DO NOTHING").param("id", event).update() == 1

    override fun saveProfile(profile: Profile, status: String) {
        val previousZone = profile(profile.id)?.zone ?: mexicoCity
        db.sql("""
            INSERT INTO user_profile VALUES (:id, string_to_array(:roles, ','), :status, :zone, :created)
            ON CONFLICT (id) DO UPDATE SET roles = EXCLUDED.roles, status = EXCLUDED.status,
                time_zone = EXCLUDED.time_zone
        """).param("id", profile.id).param("roles", profile.roles.joinToString(",") { it.name })
            .param("status", status).param("zone", profile.zone.id).param("created", profile.createdAt.utc()).update()
        if (profile.zone != previousZone) {
            db.sql("SELECT contribution_id FROM unsent WHERE contributor_id = :id AND submitted_at IS NOT NULL")
                .param("id", profile.id).query { row, _ -> row.uuid("contribution_id") }.list().forEach(::reconcile)
        }
    }

    override fun profile(id: UUID) = db.sql("SELECT * FROM user_profile WHERE id = :id").param("id", id)
        .query { row, _ -> row.profile() }.optional().orElse(null)

    override fun profiles() = db.sql("SELECT * FROM user_profile WHERE status = 'ACTIVE' ORDER BY id")
        .query { row, _ -> row.profile() }.list()

    override fun announced(id: UUID, owner: UUID, kind: ContributionKind, at: Instant) {
        db.sql("""
            INSERT INTO unsent (contribution_id, contributor_id, saved_at) VALUES (:id, :owner, :at)
            ON CONFLICT (contribution_id) DO UPDATE SET contributor_id = EXCLUDED.contributor_id,
                saved_at = EXCLUDED.saved_at
        """).param("id", id).param("owner", owner).param("at", at.utc()).update()
        db.sql("""
            INSERT INTO pending_review (contribution_id, kind) VALUES (:id, :kind)
            ON CONFLICT (contribution_id) DO UPDATE SET kind = EXCLUDED.kind
        """).param("id", id).param("kind", kind.name).update()
        reconcile(id)
    }

    override fun submitted(id: UUID, at: Instant) {
        db.sql("""
            INSERT INTO unsent (contribution_id, submitted_at) VALUES (:id, :at)
            ON CONFLICT (contribution_id) DO UPDATE SET submitted_at = EXCLUDED.submitted_at
        """).param("id", id).param("at", at.utc()).update()
        db.sql("""
            INSERT INTO pending_review (contribution_id, submitted_at) VALUES (:id, :at)
            ON CONFLICT (contribution_id) DO UPDATE SET submitted_at = EXCLUDED.submitted_at
        """).param("id", id).param("at", at.utc()).update()
        reconcile(id)
    }

    override fun deleted(id: UUID, at: Instant) {
        db.sql("""
            INSERT INTO unsent (contribution_id, deleted_at) VALUES (:id, :at)
            ON CONFLICT (contribution_id) DO UPDATE SET deleted_at = EXCLUDED.deleted_at, submitted_at = NULL
        """).param("id", id).param("at", at.utc()).update()
        db.sql("UPDATE pending_review SET submitted_at = NULL WHERE contribution_id = :id").param("id", id).update()
        db.sql("DELETE FROM take_verdicts WHERE contribution_id = :id AND decided_at <= :at")
            .param("id", id).param("at", at.utc()).update()
        reconcile(id)
    }

    override fun verdict(id: UUID, number: Int, specialist: UUID, at: Instant) {
        db.sql("""
            INSERT INTO take_verdicts (contribution_id, number, specialist_id, decided_at)
            SELECT :id, :number, :specialist, :at
            WHERE NOT EXISTS (SELECT 1 FROM unsent WHERE contribution_id = :id AND deleted_at >= :at)
            ON CONFLICT DO NOTHING
        """).param("id", id).param("number", number).param("specialist", specialist).param("at", at.utc()).update()
        reconcile(id)
    }

    override fun closed(id: UUID, at: Instant) {
        db.sql("""
            INSERT INTO pending_review (contribution_id, closed_at) VALUES (:id, :at)
            ON CONFLICT (contribution_id) DO UPDATE SET closed_at = greatest(pending_review.closed_at, EXCLUDED.closed_at)
        """).param("id", id).param("at", at.utc()).update()
    }

    private data class Credit(val user: UUID, val date: LocalDate, val kind: ContributionKind)
    private enum class Counter(val table: String, val owner: String, val type: String) {
        RECORDING("daily_counts", "user_id", "recorded"),
        VALIDATION("daily_validations", "specialist_id", "validated"),
    }

    private fun reconcile(id: UUID) {
        val recording = db.sql("""
            SELECT u.contributor_id, u.submitted_at, p.kind FROM unsent u
            JOIN pending_review p USING (contribution_id)
            WHERE u.contribution_id = :id AND p.kind IS NOT NULL AND u.contributor_id IS NOT NULL
                AND u.saved_at IS NOT NULL AND u.submitted_at IS NOT NULL
                AND (u.deleted_at IS NULL OR u.saved_at > u.deleted_at)
        """).param("id", id).query { row, _ ->
            val user = row.uuid("contributor_id")
            val zone = profile(user)?.zone ?: mexicoCity
            Credit(user, requireNotNull(row.instant("submitted_at")).atZone(zone).toLocalDate(), row.kind())
        }.optional().orElse(null)
        val validation = recording?.let {
            db.sql("""
                SELECT specialist_id, decided_at FROM take_verdicts
                WHERE contribution_id = :id ORDER BY arrival OFFSET 2 LIMIT 1
            """).param("id", id).query { row, _ -> Credit(row.uuid("specialist_id"),
                requireNotNull(row.instant("decided_at")).atZone(mexicoCity).toLocalDate(), it.kind)
            }.optional().orElse(null)
        }
        credit(id, Counter.RECORDING, recording)
        credit(id, Counter.VALIDATION, validation)
    }

    private fun credit(id: UUID, counter: Counter, next: Credit?) {
        val previous = db.sql("SELECT * FROM contribution_credit WHERE contribution_id = :id AND type = :type")
            .param("id", id).param("type", counter.type)
            .query { row, _ -> Credit(row.uuid("user_id"), row.getObject("local_date", LocalDate::class.java), row.kind()) }
            .optional().orElse(null)
        if (previous == next) return
        if (previous != null) {
            val column = if (previous.kind == ContributionKind.WORD) "words" else "phrases"
            db.sql("UPDATE ${counter.table} SET $column = $column - 1 WHERE ${counter.owner} = :user AND local_date = :date")
                .param("user", previous.user).param("date", previous.date).update()
            db.sql("DELETE FROM contribution_credit WHERE contribution_id = :id AND type = :type")
                .param("id", id).param("type", counter.type).update()
        }
        if (next != null) {
            val words = if (next.kind == ContributionKind.WORD) 1 else 0
            db.sql("""
                INSERT INTO ${counter.table} VALUES (:user, :date, :words, :phrases)
                ON CONFLICT (${counter.owner}, local_date) DO UPDATE
                    SET words = ${counter.table}.words + EXCLUDED.words,
                        phrases = ${counter.table}.phrases + EXCLUDED.phrases
            """).param("user", next.user).param("date", next.date).param("words", words).param("phrases", 1 - words).update()
            db.sql("INSERT INTO contribution_credit VALUES (:id, :type, :user, :date, :kind)")
                .param("id", id).param("type", counter.type).param("user", next.user).param("date", next.date)
                .param("kind", next.kind.name).update()
        }
    }

    override fun correction(value: Correction) {
        db.sql("INSERT INTO pending_corrections VALUES (:id, :user, :number, :at, :text) ON CONFLICT DO NOTHING")
            .param("id", value.contribution).param("user", value.user).param("number", value.number)
            .param("at", value.at.utc()).param("text", value.text, Types.VARCHAR).update()
    }

    override fun corrections(user: UUID) =
        db.sql("SELECT * FROM pending_corrections WHERE user_id = :id ORDER BY requested_at, contribution_id, number")
            .param("id", user).query { row, _ -> Correction(row.uuid("contribution_id"), user, row.getInt("number"),
                requireNotNull(row.instant("requested_at")), row.getString("expression")) }.list()

    override fun clearCorrections(user: UUID) {
        db.sql("DELETE FROM pending_corrections WHERE user_id = :id").param("id", user).update()
    }

    override fun settings() = db.sql("SELECT * FROM goal_settings").query { row, _ ->
        Settings(Counts(row.getLong("words"), row.getLong("phrases")), row.time("evening"),
            Duration.ofHours(row.getLong("unsent_hours")), Duration.ofHours(row.getLong("pending_hours")),
            Duration.ofHours(row.getLong("escalation_hours")), row.getLong("inactive_days"),
            row.time("quiet_start"), row.time("quiet_end"))
    }.single()

    override fun progress(profile: Profile, now: Instant, settings: Settings): Progress {
        val date = now.atZone(profile.zone).toLocalDate()
        return Progress(profile, date, settings.target, counts(Counter.RECORDING, profile.id, date),
            counts(Counter.VALIDATION, profile.id, now.atZone(mexicoCity).toLocalDate()))
    }

    override fun activity(profile: Profile, now: Instant, settings: Settings): Activity {
        val date = now.atZone(profile.zone).toLocalDate()
        val id = profile.id
        val contributor = Role.CONTRIBUTOR in profile.roles
        val specialist = Role.SPECIALIST in profile.roles
        val lastSaved = if (contributor) db.sql("SELECT max(saved_at) AS saved FROM unsent WHERE contributor_id = :id")
            .param("id", id).query { row, _ -> listOfNotNull(row.instant("saved")) }.single().firstOrNull() else null
        val unsent = if (contributor) db.sql("""
            SELECT count(*) FROM unsent WHERE contributor_id = :id AND submitted_at IS NULL AND saved_at < :cutoff
                AND (deleted_at IS NULL OR saved_at > deleted_at)
        """).param("id", id).param("cutoff", now.minus(settings.unsentAge).utc()).query(Long::class.javaObjectType).single() else 0L
        return Activity(
            today = if (contributor) counts(Counter.RECORDING, id, date) else Counts(),
            yesterday = if (contributor) counts(Counter.RECORDING, id, date.minusDays(1)) else Counts(),
            validatedYesterday = if (specialist) counts(Counter.VALIDATION, id, now.atZone(mexicoCity).toLocalDate().minusDays(1)) else Counts(),
            lastSaved = lastSaved, unsent = unsent,
            pending = if (specialist) pending(now.minus(settings.pendingAge)) else Pending(0, null),
            escalated = if (specialist) pending(now.minus(settings.escalationAge)) else Pending(0, null),
        )
    }

    private fun pending(cutoff: Instant) = db.sql("""
        SELECT count(*) AS count, min(p.submitted_at) AS oldest
        FROM pending_review p JOIN unsent u USING (contribution_id)
        WHERE p.kind IS NOT NULL AND p.submitted_at < :cutoff AND (p.closed_at IS NULL OR p.closed_at < p.submitted_at)
            AND (u.deleted_at IS NULL OR u.saved_at > u.deleted_at)
    """).param("cutoff", cutoff.utc()).query { row, _ -> Pending(row.getLong("count"), row.instant("oldest")) }.single()

    private fun counts(counter: Counter, id: UUID, date: LocalDate) = db.sql(
        "SELECT words, phrases FROM ${counter.table} WHERE ${counter.owner} = :id AND local_date = :date",
    ).param("id", id).param("date", date).query { row, _ -> Counts(row.getLong("words"), row.getLong("phrases")) }
        .optional().orElse(Counts())

    override fun enqueue(notification: Notification, at: Instant) {
        val inserted = db.sql("INSERT INTO sent_reminders VALUES (:dedup) ON CONFLICT DO NOTHING")
            .param("dedup", notification.dedupKey).update()
        if (inserted == 0) return
        db.sql("INSERT INTO outbox (event_id, user_id, data, created_at) VALUES (:id, :user, CAST(:data AS jsonb), :at)")
            .param("id", UUID.randomUUID()).param("user", UUID.fromString(notification.userId))
            .param("data", Json.encodeToString(notification)).param("at", at.utc()).update()
    }

    override fun tryAcquireRelay() = db.sql("SELECT pg_try_advisory_xact_lock(hashtext('goals_service.outbox'))")
        .query(Boolean::class.javaObjectType).single()

    override fun unpublished(limit: Int) = db.sql("SELECT * FROM outbox WHERE published_at IS NULL ORDER BY seq LIMIT :limit")
        .param("limit", limit).query { row, _ -> PendingNotification(row.getLong("seq"), row.uuid("event_id"),
            requireNotNull(row.instant("created_at")), Json.decodeFromString<Notification>(row.getString("data"))) }.list()

    override fun markPublished(sequences: List<Long>) {
        if (sequences.isEmpty()) return
        check(db.sql("UPDATE outbox SET published_at = clock_timestamp() WHERE seq IN (:seq) AND published_at IS NULL")
            .param("seq", sequences).update() == sequences.size)
    }

    private fun Instant.utc() = atOffset(ZoneOffset.UTC)
    private fun ResultSet.instant(column: String) = getObject(column, OffsetDateTime::class.java)?.toInstant()
    private fun ResultSet.uuid(column: String) = getObject(column, UUID::class.java)
    private fun ResultSet.time(column: String) = getObject(column, LocalTime::class.java)
    private fun ResultSet.kind() = ContributionKind.valueOf(getString("kind"))
    private fun ResultSet.profile() = Profile(uuid("id"), (getArray("roles").array as Array<*>).map {
        Role.valueOf(it.toString())
    }.toSet(), getString("status") == "ACTIVE", ZoneId.of(getString("time_zone")), requireNotNull(instant("created_at")))
}
