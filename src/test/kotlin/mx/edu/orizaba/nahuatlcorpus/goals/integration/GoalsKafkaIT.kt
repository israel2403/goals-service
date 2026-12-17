package mx.edu.orizaba.nahuatlcorpus.goals.integration

import java.time.*
import java.util.UUID
import kotlin.test.*
import kotlinx.serialization.json.*
import mx.edu.orizaba.nahuatlcorpus.goals.adapters.*
import mx.edu.orizaba.nahuatlcorpus.goals.application.*
import mx.edu.orizaba.nahuatlcorpus.goals.config.goalsTopics
import mx.edu.orizaba.nahuatlcorpus.goals.domain.*
import mx.edu.orizaba.nahuatlcorpus.goals.ports.RelayTransaction
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.postgresql.PostgreSQLContainer

class GoalsKafkaIT {
    @Test
    fun kafkaReplayCountsTheThirdVerdictAndPublishesEachRuleOnce() {
        PostgreSQLContainer("postgres:17-alpine").use { postgres ->
            KafkaContainer("apache/kafka:4.0.0").use { kafka ->
                postgres.start()
                kafka.start()
                verify(postgres, kafka.bootstrapServers)
            }
        }
    }

    private fun verify(postgres: PostgreSQLContainer, bootstrap: String) {
        val source = DriverManagerDataSource(postgres.jdbcUrl + (if ("?" in postgres.jdbcUrl) "&" else "?") + "currentSchema=goals_service", postgres.username, postgres.password)
        Flyway.configure().dataSource(source).schemas("goals_service").defaultSchema("goals_service").load().migrate()
        val db = JdbcClient.create(source)
        val tx = TransactionTemplate(DataSourceTransactionManager(source))
        val store = JdbcGoalsStore(db, tx)
        val now = Instant.parse("2026-12-15T00:30:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val events = GoalsEvents(store, clock)
        val sourceConfig = mapOf("bootstrap.servers" to bootstrap)
        val notifications = "notifications.requested"
        Admin.create(sourceConfig).use { admin ->
            admin.createTopics((goalsTopics + notifications).map { NewTopic(it, 1, 1.toShort()) }).all().get()
        }

        val user = UUID.randomUUID()
        val first = UUID.randomUUID()
        val third = UUID.randomUUID()
        val inactive = UUID.randomUUID()
        val done = UUID.randomUUID()
        val old = now.minus(Duration.ofDays(4))
        val records = mutableListOf<ProducerRecord<String, String>>()
        fun event(topic: String, id: UUID, type: String, at: Instant, data: JsonObjectBuilder.() -> Unit) {
            records += ProducerRecord(topic, id.toString(),
                Json.encodeToString(Envelope(UUID.randomUUID().toString(), type, 1, at.toString(), buildJsonObject(data))))
        }
        fun profile(id: UUID, role: Role, active: Boolean = true) = event("identity.users", id, "UserRegistered", old) {
            put("userId", id.toString()); putJsonArray("roles") { add(role.name) }
            put("status", if (active) "ACTIVE" else "DISABLED")
            put("createdAt", old.toString()); put("fullName", "Ignored fixture name")
        }
        fun announce(id: UUID, owner: UUID) = event("recording.contributions", id, "ContributionAnnounced", old) {
            put("id", id.toString()); put("contributorId", owner.toString()); put("kind", "WORD")
            put("createdAt", old.toString()); put("nahuatlText", "Ignored fixture expression")
        }
        fun submit(id: UUID, at: Instant) = event("recording.contributions", id, "ContributionSubmitted", at) {
            put("contributionId", id.toString()); put("submittedAt", at.toString())
        }

        // Run the third approval just after the Mexico City day boundary. The first
        // two verdicts belong to a different specialist and a different local day.
        val boundary = Instant.parse("2026-12-14T06:00:00Z")
        for (n in 1..3) {
            val at = if (n == 3) boundary else boundary.minusSeconds(1)
            event("review.verdicts", done, "TakeVerdictGiven", at) {
                put("contributionId", done.toString()); put("takeNumber", n); put("verdict", "CORRECT")
                put("specialistId", (if (n == 3) third else first).toString()); put("decidedAt", at.toString())
            }
        }
        event("review.verdicts", done, "ReviewClosed", boundary) {
            put("contributionId", done.toString()); put("closedAt", boundary.toString())
            put("result", "COMPLETE"); put("correctTakes", 3)
        }
        val pending = UUID.randomUUID()
        val draft = UUID.randomUUID()
        event("review.verdicts", pending, "CorrectionRequested", now) {
            put("contributionId", pending.toString()); put("contributorId", user.toString())
            put("takeNumber", 2); put("requestedAt", now.toString())
        }
        profile(user, Role.CONTRIBUTOR)
        profile(first, Role.SPECIALIST)
        profile(third, Role.SPECIALIST)
        profile(inactive, Role.CONTRIBUTOR, active = false)
        announce(done, user)
        submit(done, boundary.minusSeconds(3600))
        announce(pending, user)
        submit(pending, old)
        announce(draft, user)

        KafkaProducer(sourceConfig, StringSerializer(), StringSerializer()).use { producer ->
            records.forEach { producer.send(it).get() }
        }
        fun consume(group: String) {
            val consumer = KafkaConsumer(sourceConfig + mapOf("group.id" to group, "auto.offset.reset" to "earliest",
                "enable.auto.commit" to false, "max.poll.records" to 1), StringDeserializer(), StringDeserializer())
            KafkaGoalsConsumer(consumer, goalsTopics, events, 50).use { adapter ->
                val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
                var committed = 0L
                while (committed < records.size && System.nanoTime() < deadline) {
                    adapter.poll()
                    if (consumer.assignment().size == goalsTopics.size) {
                        committed = consumer.committed(consumer.assignment()).values.sumOf { it?.offset() ?: 0L }
                    }
                }
                assertEquals(records.size.toLong(), committed)
            }
        }
        consume("goals-test")
        consume("goals-replay")
        assertEquals(records.size.toLong(), db.sql("SELECT count(*) FROM processed_events").query(Long::class.javaObjectType).single())
        assertEquals(Counts(1, 0), ReadGoals(store, clock).me(third)?.validations)
        assertEquals(Counts(), ReadGoals(store, clock).me(first)?.validations)
        assertEquals(Counts(), ReadGoals(store, clock).me(user)?.contributions)

        val reminders = Reminders(store, clock)
        reminders.evaluate()
        val batch = store.unpublished(100)
        reminders.evaluate()
        assertEquals(batch, store.unpublished(100))
        val byUser = batch.groupBy { it.notification.userId }
        assertEquals(setOf(Rule.C1, Rule.C2, Rule.C3, Rule.C4, Rule.C5),
            byUser.getValue(user.toString()).map { it.notification.rule }.toSet())
        assertEquals(setOf(Rule.S1, Rule.S2, Rule.S3), byUser.getValue(third.toString()).map { it.notification.rule }.toSet())
        assertNull(byUser[inactive.toString()])

        KafkaProducer(sourceConfig + mapOf("enable.idempotence" to true, "acks" to "all"),
            StringSerializer(), StringSerializer()).use { producer ->
            val transaction = RelayTransaction { work -> tx.executeWithoutResult { work() } }
            OutboxRelay(store, KafkaNotificationPublisher(producer, notifications), transaction, 100).publishBatch()
        }
        assertTrue(store.unpublished(100).isEmpty())
        KafkaConsumer(sourceConfig + mapOf("group.id" to "notification-test", "auto.offset.reset" to "earliest"),
            StringDeserializer(), StringDeserializer()).use { sink ->
            sink.subscribe(listOf(notifications))
            val seen = mutableListOf<Envelope>()
            val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
            while (seen.size < batch.size && System.nanoTime() < deadline) {
                for (record in sink.poll(Duration.ofMillis(500))) {
                    val envelope = Json.decodeFromString<Envelope>(record.value())
                    assertEquals("NotificationRequested", envelope.type)
                    assertEquals(1, envelope.version)
                    assertEquals(record.key(), envelope.data.getValue("userId").jsonPrimitive.content)
                    seen += envelope
                }
            }
            assertEquals(batch.map { it.eventId.toString() }, seen.map { it.eventId })
            assertEquals(batch.map { Json.encodeToJsonElement(it.notification) }, seen.map { it.data })
        }
    }
}
