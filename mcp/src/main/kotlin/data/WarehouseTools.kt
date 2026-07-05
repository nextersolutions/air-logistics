package com.nextersolutions.airlogistics.mcp.data

import io.modelcontextprotocol.kotlin.sdk.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.TextContent
import io.modelcontextprotocol.kotlin.sdk.Tool
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlinx.serialization.json.*

data class Parcel(
    val id: Int, val trackingNo: String, val length: Double, val width: Double,
    val height: Double, val weight: Double, val priority: Int, val status: String, val containerId: Int?
) {
    val volume: Double get() = length * width * height
}

data class Container(
    val id: Int, val name: String, val maxWeight: Double, val maxVolume: Double,
    val usedWeight: Double, val usedVolume: Double, val status: String
) {
    val freeWeight: Double get() = maxWeight - usedWeight
    val freeVolume: Double get() = maxVolume - usedVolume
}

object WarehouseTools {

    private fun parcelFromRow(rs: java.sql.ResultSet) = Parcel(
        id = rs.getInt("id"),
        trackingNo = rs.getString("tracking_no"),
        length = rs.getDouble("length_cm"),
        width = rs.getDouble("width_cm"),
        height = rs.getDouble("height_cm"),
        weight = rs.getDouble("weight_kg"),
        priority = rs.getInt("priority"),
        status = rs.getString("status"),
        containerId = rs.getObject("container_id") as? Int
    )

    private fun containerFromRow(rs: java.sql.ResultSet) = Container(
        id = rs.getInt("id"),
        name = rs.getString("name"),
        maxWeight = rs.getDouble("max_weight_kg"),
        maxVolume = rs.getDouble("max_volume_cm3"),
        usedWeight = rs.getDouble("used_weight_kg"),
        usedVolume = rs.getDouble("used_volume_cm3"),
        status = rs.getString("status")
    )

    private fun parcelJson(p: Parcel) = buildJsonObject {
        put("id", p.id); put("trackingNo", p.trackingNo)
        put("dimensionsCm", "${p.length}x${p.width}x${p.height}")
        put("volumeCm3", p.volume); put("weightKg", p.weight)
        put("priority", p.priority); put("status", p.status)
        put("containerId", p.containerId)
    }

    private fun containerJson(c: Container) = buildJsonObject {
        put("id", c.id); put("name", c.name)
        put("maxWeightKg", c.maxWeight); put("maxVolumeCm3", c.maxVolume)
        put("usedWeightKg", c.usedWeight); put("usedVolumeCm3", c.usedVolume)
        put("freeWeightKg", c.freeWeight); put("freeVolumeCm3", c.freeVolume)
        put("utilizationPct", ((c.usedVolume / c.maxVolume) * 100).let { "%.1f".format(it) })
        put("status", c.status)
    }

    fun register(server: Server) {

        // --- list_pending_parcels ---
        server.addTool(
            name = "list_pending_parcels",
            description = "List parcels waiting to be assigned to a container, ordered by priority (1=highest).",
            inputSchema = Tool.Input(
                buildJsonObject {
                    put("type", "object")
                    putJsonObject("properties") {}
                }
            )
        ) {
            val parcels = Database.query(
                "SELECT * FROM parcels WHERE status = 'pending' ORDER BY priority ASC, weight_kg DESC",
                mapper = ::parcelFromRow
            )
            val json = buildJsonArray { parcels.forEach { add(parcelJson(it)) } }
            CallToolResult(content = listOf(TextContent(json.toString())))
        }

        // --- list_containers ---
        server.addTool(
            name = "list_containers",
            description = "List all containers with current free weight and volume capacity.",
            inputSchema = Tool.Input(
                properties = buildJsonObject {
                    putJsonObject("status") {
                        put("type", "string")
                        put("description", "Filter by status: 'open' or 'closed'. Omit for all.")
                    }
                }
            )
        ) { request ->
            val statusFilter = request.arguments["status"]?.jsonPrimitive?.contentOrNull
            val containers = if (statusFilter != null) {
                Database.query("SELECT * FROM containers WHERE status = ?", statusFilter, mapper = ::containerFromRow)
            } else {
                Database.query("SELECT * FROM containers", mapper = ::containerFromRow)
            }
            val json = buildJsonArray { containers.forEach { add(containerJson(it)) } }
            CallToolResult(content = listOf(TextContent(json.toString())))
        }

        // --- check_fit: does a parcel fit in a container? ---
        server.addTool(
            name = "check_fit",
            description = "Check whether a specific parcel fits (by weight and volume) into a specific container's remaining capacity.",
            inputSchema = Tool.Input(
                properties = buildJsonObject {
                    putJsonObject("parcelId") { put("type", "integer") }
                    putJsonObject("containerId") { put("type", "integer") }
                },
                required = listOf("parcelId", "containerId")
            )

        ) { request ->
            val parcelId = request.arguments["parcelId"]!!.jsonPrimitive.int
            val containerId = request.arguments["containerId"]!!.jsonPrimitive.int

            val parcel =
                Database.query("SELECT * FROM parcels WHERE id = ?", parcelId, mapper = ::parcelFromRow).firstOrNull()
            val container =
                Database.query("SELECT * FROM containers WHERE id = ?", containerId, mapper = ::containerFromRow)
                    .firstOrNull()

            if (parcel == null || container == null) {
                return@addTool CallToolResult(content = listOf(TextContent("""{"error": "parcel or container not found"}""")))
            }

            val fitsWeight = parcel.weight <= container.freeWeight
            val fitsVolume = parcel.volume <= container.freeVolume

            val result = buildJsonObject {
                put("fits", fitsWeight && fitsVolume)
                put("fitsWeight", fitsWeight)
                put("fitsVolume", fitsVolume)
                put("remainingWeightAfter", container.freeWeight - parcel.weight)
                put("remainingVolumeAfter", container.freeVolume - parcel.volume)
            }
            CallToolResult(content = listOf(TextContent(result.toString())))
        }

        // --- assign_parcel_to_container: performs the write ---
        server.addTool(
            name = "assign_parcel_to_container",
            description = "Assign a pending parcel to a container. Fails if it exceeds the container's remaining weight or volume capacity. Updates container's used weight/volume and marks parcel as assigned.",
            inputSchema = Tool.Input(
                buildJsonObject {
                    putJsonObject("parcelId") { put("type", "integer") }
                    putJsonObject("containerId") { put("type", "integer") }
                },
                required = listOf("parcelId", "containerId")
            )
        ) { request ->
            val parcelId = request.arguments["parcelId"]!!.jsonPrimitive.int
            val containerId = request.arguments["containerId"]!!.jsonPrimitive.int

            val parcel = Database.query(
                "SELECT * FROM parcels WHERE id = ? AND status = 'pending'",
                parcelId,
                mapper = ::parcelFromRow
            ).firstOrNull()
            val container =
                Database.query("SELECT * FROM containers WHERE id = ?", containerId, mapper = ::containerFromRow)
                    .firstOrNull()

            if (parcel == null) {
                return@addTool CallToolResult(content = listOf(TextContent("""{"error": "parcel not found or already assigned"}""")))
            }
            if (container == null) {
                return@addTool CallToolResult(content = listOf(TextContent("""{"error": "container not found"}""")))
            }
            if (parcel.weight > container.freeWeight || parcel.volume > container.freeVolume) {
                return@addTool CallToolResult(
                    content = listOf(
                        TextContent(
                            """{"error": "does not fit", "freeWeightKg": ${container.freeWeight}, "freeVolumeCm3": ${container.freeVolume}, "parcelWeightKg": ${parcel.weight}, "parcelVolumeCm3": ${parcel.volume}}"""
                        )
                    )
                )
            }

            Database.update(
                "UPDATE containers SET used_weight_kg = used_weight_kg + ?, used_volume_cm3 = used_volume_cm3 + ? WHERE id = ?",
                parcel.weight, parcel.volume, containerId
            )
            Database.update(
                "UPDATE parcels SET status = 'assigned', container_id = ? WHERE id = ?",
                containerId, parcelId
            )

            CallToolResult(
                content = listOf(
                    TextContent(
                        """{"success": true, "parcelId": $parcelId, "trackingNo": "${parcel.trackingNo}", "assignedTo": "${container.name}"}"""
                    )
                )
            )
        }

        // --- create_container ---
        server.addTool(
            name = "create_container",
            description = "Create a new empty container with given max weight (kg) and max volume (cm3).",
            inputSchema = Tool.Input(
                properties = buildJsonObject {
                    putJsonObject("name") { put("type", "string") }
                    putJsonObject("maxWeightKg") { put("type", "number") }
                    putJsonObject("maxVolumeCm3") { put("type", "number") }
                },
                required = listOf("name", "maxWeightKg", "maxVolumeCm3")
            )
        ) { request ->
            val name = request.arguments["name"]!!.jsonPrimitive.content
            val maxWeight = request.arguments["maxWeightKg"]!!.jsonPrimitive.double
            val maxVolume = request.arguments["maxVolumeCm3"]!!.jsonPrimitive.double

            Database.update(
                "INSERT INTO containers (name, max_weight_kg, max_volume_cm3) VALUES (?, ?, ?)",
                name, maxWeight, maxVolume
            )
            CallToolResult(content = listOf(TextContent("""{"success": true, "created": "$name"}""")))
        }

        // --- close_container ---
        server.addTool(
            name = "close_container",
            description = "Mark a container as closed/sealed so no more parcels can be assigned to it.",
            inputSchema = Tool.Input(
                properties = buildJsonObject {
                    putJsonObject("containerId") { put("type", "integer") }
                },
                required = listOf("containerId")
            )
        ) { request ->
            val containerId = request.arguments["containerId"]!!.jsonPrimitive.int
            Database.update("UPDATE containers SET status = 'closed' WHERE id = ?", containerId)
            CallToolResult(content = listOf(TextContent("""{"success": true, "closed": $containerId}""")))
        }
    }
}
