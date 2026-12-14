package mx.edu.orizaba.nahuatlcorpus.goals.adapters

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import mx.edu.orizaba.nahuatlcorpus.goals.ports.NotificationPublisher
import mx.edu.orizaba.nahuatlcorpus.goals.ports.PendingNotification
import org.apache.kafka.clients.producer.Producer
import org.apache.kafka.clients.producer.ProducerRecord

class KafkaNotificationPublisher(private val producer: Producer<String, String>, private val topic: String) : NotificationPublisher {
    override fun publish(event: PendingNotification) {
        val envelope = buildJsonObject {
            put("eventId", event.eventId.toString())
            put("type", "NotificationRequested")
            put("version", 1)
            put("occurredAt", event.at.toString())
            put("data", Json.encodeToJsonElement(event.notification))
        }
        val record = ProducerRecord(topic, event.notification.userId, envelope.toString())
        record.headers().add("eventId", event.eventId.toString().encodeToByteArray())
            .add("type", "NotificationRequested".encodeToByteArray())
        try {
            producer.send(record).get()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw error
        }
    }
}
