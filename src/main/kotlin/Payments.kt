package market

import com.fasterxml.jackson.databind.JsonNode
import java.sql.SQLException
import java.util.UUID

class Payments(private val db: Database) : Service {
    init {
        db.initialize("""CREATE TABLE IF NOT EXISTS accounts (
            user_id BIGINT PRIMARY KEY, balance BIGINT DEFAULT 0 NOT NULL CHECK(balance >= 0)
        )""")
        db.transaction {
            executeSql("CREATE TABLE IF NOT EXISTS inbox (order_id UUID PRIMARY KEY)")
        }
    }

    override fun request(method: String, path: String, user: Long, body: JsonNode): Reply =
        db.transaction {
            val code = when ("$method $path") {
                "POST /accounts" -> {
                    try {
                        executeSql("INSERT INTO accounts(user_id) VALUES (?)", user)
                    } catch (e: SQLException) {
                        if (e.sqlState == "23505") throw ApiError(409, "Account exists")
                        throw e
                    }
                    201
                }
                "POST /accounts/top-up" -> {
                    val amount = amountOf(body)
                    val changed = executeSql(
                        "UPDATE accounts SET balance=balance+? WHERE user_id=? AND balance<=?",
                        amount, user, Long.MAX_VALUE - amount
                    )
                    if (changed == 0) {
                        if (rows("SELECT user_id FROM accounts WHERE user_id=?", user) { getLong(1) }.isEmpty())
                            throw ApiError(404, "Account not found")
                        throw ApiError(409, "Balance limit exceeded")
                    }
                    200
                }
                "GET /accounts/balance" -> 200
                else -> throw ApiError(404, "Unknown route")
            }
            val balance = rows("SELECT balance FROM accounts WHERE user_id=?", user) { getLong(1) }
                .firstOrNull() ?: throw ApiError(404, "Account not found")
            Reply(code, mapOf("user_id" to user, "balance" to balance))
        }

    override fun process(event: JsonNode) {
        val id = UUID.fromString(event.path("order_id").asText())
        val user = event.path("user_id").longValue()
        require(user > 0)
        val amount = amountOf(event)
        db.transaction {
            // Один ключ на заказ сохраняется и при отказе в оплате.
            try {
                executeSql("INSERT INTO inbox(order_id) VALUES (?)", id)
            } catch (e: SQLException) {
                if (e.sqlState == "23505") return@transaction
                throw e
            }
            val paid = executeSql(
                "UPDATE accounts SET balance=balance-? WHERE user_id=? AND balance>=?",
                amount, user, amount
            ) == 1
            enqueue(id, mapOf("order_id" to id, "status" to if (paid) "FINISHED" else "CANCELLED"))
        }
    }
}
