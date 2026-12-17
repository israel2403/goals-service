package mx.edu.orizaba.nahuatlcorpus.goals.application

import mx.edu.orizaba.nahuatlcorpus.goals.ports.NotificationOutbox
import mx.edu.orizaba.nahuatlcorpus.goals.ports.NotificationPublisher
import org.slf4j.LoggerFactory
import mx.edu.orizaba.nahuatlcorpus.goals.ports.RelayTransaction

class OutboxRelay(
    private val outbox: NotificationOutbox,
    private val publisher: NotificationPublisher,
    private val transactions: RelayTransaction,
    private val batchSize: Int,
) {
    fun publishBatch() {
        try {
            transactions.run {
                if (!outbox.tryAcquireRelay()) return@run
                val events = outbox.unpublished(batchSize)
                events.forEach(publisher::publish)
                outbox.markPublished(events.map { it.seq })
            }
        } catch (_: Exception) {
            log.warn("Notification outbox publish failed")
        }
    }

    private companion object { val log = LoggerFactory.getLogger(OutboxRelay::class.java) }
}
