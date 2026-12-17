package mx.edu.orizaba.nahuatlcorpus.goals.config

import mx.edu.orizaba.nahuatlcorpus.goals.adapters.KafkaNotificationPublisher
import mx.edu.orizaba.nahuatlcorpus.goals.application.OutboxRelay
import mx.edu.orizaba.nahuatlcorpus.goals.ports.NotificationOutbox
import mx.edu.orizaba.nahuatlcorpus.goals.ports.RelayTransaction
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.common.serialization.StringSerializer
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.transaction.support.TransactionTemplate

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "goals.kafka", name = ["publish-enabled"], havingValue = "true")
@EnableConfigurationProperties(KafkaGoalsProperties::class)
class KafkaRelayConfiguration {
    @Bean(destroyMethod = "close")
    fun kafkaNotificationProducer(properties: KafkaGoalsProperties): KafkaProducer<String, String> = KafkaProducer(
        properties.connection() + mapOf(
            "enable.idempotence" to true,
            "acks" to "all",
            "max.in.flight.requests.per.connection" to 5,
            "max.block.ms" to 10_000,
            "request.timeout.ms" to 10_000,
            "delivery.timeout.ms" to 30_000,
        ), StringSerializer(), StringSerializer(),
    )

    @Bean
    fun notificationSchedule(
        properties: KafkaGoalsProperties, outbox: NotificationOutbox,
        producer: KafkaProducer<String, String>, transactions: TransactionTemplate,
    ): NotificationRelaySchedule {
        require(properties.batchSize in 1..1000 && properties.publishTopic.isNotBlank())
        return NotificationRelaySchedule(OutboxRelay(
            outbox, KafkaNotificationPublisher(producer, properties.publishTopic),
            RelayTransaction { work -> transactions.executeWithoutResult { work() } }, properties.batchSize,
        ))
    }
}

class NotificationRelaySchedule(private val relay: OutboxRelay) {
    @Scheduled(fixedDelayString = "\${goals.kafka.publish-interval:2s}")
    fun publish() = relay.publishBatch()
}
