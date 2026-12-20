package market

import jakarta.jms.DeliveryMode
import jakarta.jms.Session
import jakarta.jms.TextMessage
import org.apache.activemq.ActiveMQConnectionFactory
import kotlin.concurrent.thread

class Messaging(private val db: Database, private val service: Service) {
    private val broker = ActiveMQConnectionFactory(
        System.getenv("BROKER_URL") ?: "tcp://localhost:61616"
    ).apply {
        redeliveryPolicy.maximumRedeliveries = -1
        prefetchPolicy.queuePrefetch = 1
        isAlwaysSyncSend = true
    }

    private fun worker(name: String, run: (Session) -> Unit) = thread(name = name, isDaemon = true) {
        while (true) {
            try {
                broker.createConnection().use { connection ->
                    connection.start()
                    connection.createSession(true, Session.SESSION_TRANSACTED).use { session ->
                        run(session)
                    }
                }
            } catch (e: Exception) {
                System.err.println("$name: $e")
                Thread.sleep(1000)
            }
        }
    }

    fun start(incoming: String, outgoing: String) {
        worker("publisher") { session ->
            val producer = session.createProducer(session.createQueue(outgoing))
            producer.deliveryMode = DeliveryMode.PERSISTENT
            while (true) {
                val next = db.transaction {
                    rows("SELECT order_id,payload FROM outbox ORDER BY created_at LIMIT 1") {
                        getObject(1) to getString(2)
                    }.firstOrNull()
                }
                if (next == null) {
                    Thread.sleep(100)
                    continue
                }
                producer.send(session.createTextMessage(next.second))
                session.commit()
                // При сбое между commit и DELETE возможна повторная отправка.
                db.transaction { executeSql("DELETE FROM outbox WHERE order_id=?", next.first) }
            }
        }
        worker("consumer") { session ->
            val consumer = session.createConsumer(session.createQueue(incoming))
            while (true) {
                val msg = consumer.receive(1000) ?: continue
                try {
                    service.process(json.readTree((msg as TextMessage).text))
                    session.commit()
                } catch (e: Exception) {
                    session.rollback()
                    throw e
                }
            }
        }
    }
}
