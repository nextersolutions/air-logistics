package com.nextersolutions.airlogistics.mcp.data

import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

object Database {
    private const val DB_PATH = "jdbc:sqlite:warehouse.db"

    fun connect(): Connection = DriverManager.getConnection(DB_PATH)

    fun init() {
        connect().use { conn ->
            conn.createStatement().executeUpdate("""
                CREATE TABLE IF NOT EXISTS containers (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    max_weight_kg REAL NOT NULL,
                    max_volume_cm3 REAL NOT NULL,
                    used_weight_kg REAL NOT NULL DEFAULT 0,
                    used_volume_cm3 REAL NOT NULL DEFAULT 0,
                    status TEXT NOT NULL DEFAULT 'open'
                )
            """.trimIndent())

            conn.createStatement().executeUpdate("""
                CREATE TABLE IF NOT EXISTS parcels (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    tracking_no TEXT NOT NULL UNIQUE,
                    length_cm REAL NOT NULL,
                    width_cm REAL NOT NULL,
                    height_cm REAL NOT NULL,
                    weight_kg REAL NOT NULL,
                    priority INTEGER NOT NULL DEFAULT 3, -- 1=highest, 5=lowest
                    status TEXT NOT NULL DEFAULT 'pending', -- pending | assigned
                    container_id INTEGER,
                    FOREIGN KEY(container_id) REFERENCES containers(id)
                )
            """.trimIndent())

            // Seed sample data only if empty
            val count = conn.createStatement()
                .executeQuery("SELECT COUNT(*) c FROM containers").use { it.next(); it.getInt("c") }
            if (count == 0) seed(conn)
        }
    }

    private fun seed(conn: Connection) {
        conn.createStatement().executeUpdate("""
            INSERT INTO containers (name, max_weight_kg, max_volume_cm3) VALUES
            ('CONT-A', 500, 2000000),
            ('CONT-B', 800, 3500000),
            ('CONT-C', 300, 1000000)
        """.trimIndent())

        conn.createStatement().executeUpdate("""
            INSERT INTO parcels (tracking_no, length_cm, width_cm, height_cm, weight_kg, priority) VALUES
            ('TRK-1001', 40, 30, 20, 12.5, 1),
            ('TRK-1002', 60, 40, 40, 25.0, 3),
            ('TRK-1003', 20, 20, 10, 3.2, 2),
            ('TRK-1004', 100, 80, 60, 90.0, 4),
            ('TRK-1005', 30, 30, 30, 15.0, 1)
        """.trimIndent())
    }

    fun <T> query(sql: String, vararg params: Any?, mapper: (ResultSet) -> T): List<T> {
        connect().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                params.forEachIndexed { i, p -> stmt.setObject(i + 1, p) }
                stmt.executeQuery().use { rs ->
                    val results = mutableListOf<T>()
                    while (rs.next()) results.add(mapper(rs))
                    return results
                }
            }
        }
    }

    fun update(sql: String, vararg params: Any?): Int {
        connect().use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                params.forEachIndexed { i, p -> stmt.setObject(i + 1, p) }
                return stmt.executeUpdate()
            }
        }
    }
}
