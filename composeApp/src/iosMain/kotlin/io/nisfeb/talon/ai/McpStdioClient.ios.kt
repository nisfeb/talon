package io.nisfeb.talon.ai

actual fun createStdioMcpConnection(
    command: String,
    args: List<String>,
    env: Map<String, String>,
): McpConnection? = null
