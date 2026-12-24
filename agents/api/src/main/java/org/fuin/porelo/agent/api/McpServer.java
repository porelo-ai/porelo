package org.fuin.porelo.agent.api;

/**
 * An outside MCP server a task may reach through Porelo's gateway.
 *
 * @param name The name the project file gives it, and the agent shows it by.
 * @param address The gateway's address, an {@code http} or {@code https} URL; every server may have
 *     the same one, since the token alone says which is meant.
 * @param token The task's own token for this server, never the server's key; the agent sends it as
 *     {@code Authorization: Bearer <token>}.
 */
public record McpServer(String name, String address, String token) {
    /** Without its token, as a line must never carry that. */
    @Override
    public String toString() {
        return "McpServer[" + name + ", " + address + "]";
    }
}
