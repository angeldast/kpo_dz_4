package market

import com.fasterxml.jackson.databind.JsonNode
import java.util.UUID

class Orders(private val db: Database) : Service {
    init {
        db.initialize("""CREATE TABLE IF NOT EXISTS orders (
            id UUID PRIMARY KEY, user_id BIGINT NOT NULL,
            amount BIGINT NOT NULL CHECK(amount > 0), description VARCHAR(500) NOT NULL,
            status VARCHAR(16) NOT NULL CHECK(status IN ('NEW','FINISHED','CANCELLED')),
            created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
        )""")
        db.transaction { executeSql("CREATE INDEX IF NOT EXISTS by_user ON orders(user_id,created_at)") }
    }

    override fun request(method: String, path: String, user: Long, body: JsonNode): Reply {
        return when {
            method == "POST" && path == "/orders" -> {
                val amount = amountOf(body)
                val description = body.path("description").textValue()?.trim()
                require(!description.isNullOrEmpty() && description.length <= 500)
                val id = UUID.randomUUID()
                db.transaction {
                    executeSql("INSERT INTO orders(id,user_id,amount,description,status) VALUES (?,?,?,?,'NEW')",
                        id, user, amount, description)
                    enqueue(id, mapOf("order_id" to id, "user_id" to user, "amount" to amount))
                }
                Reply(202, mapOf("id" to id, "status" to "NEW"))
            }
            method == "GET" && path == "/orders" -> Reply(200, list(user))
            method == "GET" && path.startsWith("/orders/") -> {
                val id = UUID.fromString(path.removePrefix("/orders/"))
                Reply(200, list(user, id).firstOrNull() ?: throw ApiError(404, "Order not found"))
            }
            else -> throw ApiError(404, "Unknown route")
        }
    }

    private fun list(user: Long, id: UUID? = null) = db.transaction {
        val filter = if (id == null) "" else " AND id=?"
        val params = listOfNotNull<Any>(user, id).toTypedArray()
        rows("SELECT * FROM orders WHERE user_id=?$filter ORDER BY created_at DESC", *params) {
            mapOf("id" to getString("id"), "user_id" to user, "amount" to getLong("amount"),
                "description" to getString("description"), "status" to getString("status"))
        }
    }

    override fun process(event: JsonNode) {
        val id = UUID.fromString(event.path("order_id").asText())
        val status = event.path("status").asText()
        require(status == "FINISHED" || status == "CANCELLED")
        db.transaction {
            executeSql("UPDATE orders SET status=? WHERE id=? AND status='NEW'", status, id)
        }
    }
}
