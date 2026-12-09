package io.nisfeb.talon.ai

/**
 * Create a local `stdio` MCP connection (Desktop only — spawns a child process
 * speaking newline-delimited JSON-RPC over stdin/stdout). Returns null on
 * Android and iOS where [io.nisfeb.talon.ui.isLocalMcpSupported] is false.
 */
expect fun createStdioMcpConnection(
    command: String,
    args: List<String> = emptyList(),
    env: Map<String, String> = emptyMap(),
): McpConnection?
