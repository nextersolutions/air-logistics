package com.nextersolutions.airlogistics.mcp

import com.nextersolutions.airlogistics.mcp.data.Database
import com.nextersolutions.airlogistics.mcp.data.WarehouseTools
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.routing.*
import io.modelcontextprotocol.kotlin.sdk.Implementation
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.mcp
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp

fun buildWarehouseServer(): Server {
    val server = Server(
        Implementation(name = "warehouse-packing-mcp", version = "1.0.0"),
        ServerOptions(
            capabilities = TODO(),
            enforceStrictCapabilities = TODO()
        )
    )
    WarehouseTools.register(server)
    return server
}

fun main() {
    Database.init()

    embeddedServer(CIO, host = "0.0.0.0", port = 3000) {
        routing {
            // Legacy SSE transport — mounts at "/" (GET stream + POST message)
            route("/sse") {
                mcp { buildWarehouseServer() }
            }

            // Modern Streamable HTTP transport — mounts GET/POST/DELETE at "/mcp"
            mcpStreamableHttp(path = "/mcp") { buildWarehouseServer() }
        }
    }.start(wait = true)
}