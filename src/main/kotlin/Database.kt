package market

import org.h2.jdbcx.JdbcConnectionPool
import java.sql.Connection
import java.sql.ResultSet

class Database(path: String) {
    private val pool = JdbcConnectionPool.create(
        "jdbc:h2:file:$path;WRITE_DELAY=0;LOCK_TIMEOUT=10000", "sa", ""
    )

    fun <T> transaction(action: Connection.() -> T): T = pool.connection.use { db ->
        db.autoCommit = false
        try {
            val result = db.action()
            db.commit()
            result
        } catch (e: Exception) {
            db.rollback()
            throw e
        }
    }

    fun initialize(schema: String) = transaction {
        executeSql(schema)
        executeSql("""CREATE TABLE IF NOT EXISTS outbox (
            order_id UUID PRIMARY KEY, payload VARCHAR NOT NULL,
            created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
        )""")
    }
}

fun Connection.executeSql(sql: String, vararg args: Any): Int =
    prepareStatement(sql).use { stmt ->
        args.forEachIndexed { i, value -> stmt.setObject(i + 1, value) }
        stmt.executeUpdate()
    }

fun <T> Connection.rows(sql: String, vararg args: Any, read: ResultSet.() -> T): List<T> =
    prepareStatement(sql).use { stmt ->
        args.forEachIndexed { i, value -> stmt.setObject(i + 1, value) }
        stmt.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.read()) } }
    }

fun Connection.enqueue(id: java.util.UUID, data: Map<String, Any>) {
    executeSql("INSERT INTO outbox(order_id,payload) VALUES (?,?)", id, json.writeValueAsString(data))
}
