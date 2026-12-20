package market

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors

val json = ObjectMapper().enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
data class Reply(val code: Int, val data: Any)
class ApiError(val code: Int, val reason: String) : RuntimeException(reason)

interface Service {
    fun request(method: String, path: String, user: Long, body: JsonNode): Reply
    fun process(event: JsonNode)
}

fun amountOf(body: JsonNode): Long {
    val amount = body.path("amount")
    require(amount.isIntegralNumber && amount.canConvertToLong() && amount.longValue() > 0)
    return amount.longValue()
}

private fun respond(exchange: HttpExchange, service: Service) {
    val reply = try {
        val user = exchange.requestHeaders.getFirst("user_id")?.toLongOrNull()
        require(user != null && user > 0)
        val bytes = exchange.requestBody.readNBytes(16385)
        if (bytes.size > 16384) throw ApiError(413, "Request too large")
        val body = if (bytes.isEmpty()) json.createObjectNode() else json.readTree(bytes)
        service.request(exchange.requestMethod, exchange.requestURI.path, user, body)
    } catch (e: ApiError) {
        Reply(e.code, mapOf("error" to e.reason))
    } catch (e: JsonProcessingException) {
        Reply(400, mapOf("error" to "Invalid JSON"))
    } catch (e: IllegalArgumentException) {
        Reply(400, mapOf("error" to "Check user_id, order UUID, amount or description"))
    } catch (e: Exception) {
        e.printStackTrace()
        Reply(500, mapOf("error" to "Internal error"))
    }
    val data = json.writeValueAsBytes(reply.data)
    exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
    exchange.sendResponseHeaders(reply.code, data.size.toLong())
    exchange.responseBody.use { it.write(data) }
}

fun main() {
    val role = System.getenv("SERVICE") ?: error("Set SERVICE to orders or payments")
    val db = Database(System.getenv("DB_PATH") ?: "./data/$role")
    val service = when (role) {
        "orders" -> Orders(db)
        "payments" -> Payments(db)
        else -> error("Unknown SERVICE")
    }
    val bus = Messaging(db, service)
    if (role == "orders") bus.start("payment.results", "payment.requests")
    else bus.start("payment.requests", "payment.results")
    val port = System.getenv("PORT")?.toInt() ?: 8080
    HttpServer.create(InetSocketAddress(port), 128).apply {
        executor = Executors.newFixedThreadPool(16)
        createContext("/") { exchange -> exchange.use { respond(it, service) } }
        start()
    }
    println("$role listening on $port")
}
