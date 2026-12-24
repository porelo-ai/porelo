package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * Stand-in MCP servers on the machine, outside of Porelo as a real one is: one loopback https
 * process that serves each server a scenario names at {@code /<name>/mcp}, its certificate signed
 * by a throwaway authority the account trusts while it runs.
 *
 * <p>A server's address and key lie on the machine for the scenario's scripts, as {@code
 * $HOME/porelo-stub-mcp-server/servers/<name>.url} and {@code <name>.key}. The key is made there
 * and never leaves the machine.
 */
final class StubMcpServer {

    /** Where the files lie on the machine while it runs. */
    static final String WORK = "\"$HOME/porelo-stub-mcp-server\"";

    /** The server, as a resource beside this class. */
    private static final String SERVER = "stub-mcp-server.py";

    /** The revisions of the protocol it speaks, each server one of them. */
    private static final List<String> REVISIONS = List.of("2025-11-25", "2026-07-28");

    /** Takes the authority out of the account's again, and the file when nothing else is in it. */
    private static final String FORGET_AUTHORITY =
            "python3 -I -c 'import os, sys\n"
                    + "path, own = sys.argv[1], open(sys.argv[2]).read()\n"
                    + "left = open(path).read().replace(own, \"\", 1)\n"
                    + "open(path, \"w\").write(left) if left else os.remove(path)' ";

    /**
     * One request a server received.
     *
     * @param server The server, or {@code null} for an address none has.
     * @param target The address asked, without the host.
     * @param key {@code right}, {@code wrong} or {@code none}.
     * @param said Each message's method, a call's followed by its tool.
     */
    record Request(@Nullable String server, String target, String key, List<String> said) {}

    private final ForgeStub.Script script;

    private final Map<String, Map<String, Object>> servers = new LinkedHashMap<>();

    private @Nullable String origin;

    /**
     * Creates the servers over a scenario's connection; nothing runs until {@link #serve}.
     *
     * @param script What runs a command on the machine.
     */
    StubMcpServer(ForgeStub.Script script) {
        this.script = Objects.requireNonNull(script, "script");
    }

    /**
     * Adds a server, and starts the process with the first one.
     *
     * @param name The server's name.
     * @param revision The revision it speaks.
     * @param key Whether it wants a key.
     * @param tools The names of its tools.
     * @throws IOException If the machine cannot be reached.
     */
    void serve(String name, String revision, boolean key, List<String> tools) throws IOException {
        if (!name.matches("[a-z0-9][a-z0-9-]{0,30}")) {
            throw new AssertionError("no name of a stand-in MCP server: " + name);
        }
        if (!REVISIONS.contains(revision)) {
            throw new AssertionError("a stand-in MCP server speaks one of " + REVISIONS);
        }
        if (origin == null) {
            start();
        }
        final Map<String, Object> server = new LinkedHashMap<>();
        server.put("revision", revision);
        server.put("key", key);
        server.put("tools", tools.stream().map(StubMcpServer::tool).toList());
        server.put("page", 0);
        server.put("events", false);
        must(
                script.run(
                        "set -e; umask 077; cd "
                                + WORK
                                + "/servers; "
                                + (key ? "openssl rand -hex 24 > " + name + ".key; " : "")
                                + "cat > "
                                + name
                                + ".url",
                        origin + "/" + name + "/mcp\n"),
                "its address and key written");
        servers.put(name, server);
        write(name);
    }

    /**
     * Changes one thing of a server's description while it runs.
     *
     * @param name The server.
     * @param member The member, as the server's script names it.
     * @param value Its value.
     * @throws IOException If the machine cannot be reached.
     */
    void change(String name, String member, Object value) throws IOException {
        server(name).put(member, value);
        write(name);
    }

    /**
     * Reads every request received so far, by any server or at an address none has.
     *
     * @return The requests, in their order.
     * @throws IOException If the machine cannot be reached.
     */
    List<Request> requests() throws IOException {
        if (origin == null) {
            throw new AssertionError("no stand-in MCP server was started");
        }
        final Ssh.Output read =
                script.run("cd " + WORK + "; [ ! -e requests.jsonl ] || cat requests.jsonl");
        must(read, "its requests read");
        final List<Request> requests = new ArrayList<>();
        for (final String line : read.out().lines().toList()) {
            final Map<?, ?> request = (Map<?, ?>) Objects.requireNonNull(Json.parse(line));
            final List<String> said = new ArrayList<>();
            for (final Object each : (List<?>) Objects.requireNonNull(request.get("messages"))) {
                final Map<?, ?> message = (Map<?, ?>) each;
                final Object tool = message.get("tool");
                said.add(message.get("method") + (tool == null ? "" : " " + tool));
            }
            requests.add(
                    new Request(
                            (String) request.get("server"),
                            String.valueOf(request.get("target")),
                            String.valueOf(request.get("key")),
                            said));
        }
        return requests;
    }

    /**
     * Tells whether the process was started and not stopped since.
     *
     * @return {@code true} while it runs.
     */
    boolean running() {
        return origin != null;
    }

    /**
     * Stops the process by its id, takes its authority out of the account's and removes its files.
     *
     * @throws IOException If the machine cannot be reached.
     */
    void stop() throws IOException {
        must(
                script.run(
                        "w="
                                + WORK
                                + "; a="
                                + StubGitForge.AUTHORITIES
                                + "; [ -d \"$w\" ] || exit 0;"
                                + " if [ -s \"$w/pid\" ]; then kill \"$(cat \"$w/pid\")\" 2>/dev/null || true; fi;"
                                + " if [ -e \"$w/trusted\" ] && [ -e \"$a\" ]; then "
                                + FORGET_AUTHORITY
                                + "\"$a\" \"$w/ca.pem\" || exit 1; fi;"
                                + " rm -rf -- \"$w\""),
                "stopped");
        origin = null;
        servers.clear();
    }

    private void start() throws IOException {
        must(
                script.run(
                        "set -e; w="
                                + WORK
                                + "; [ ! -e \"$w\" ] || { echo \"a stand-in MCP server is there already: $w\" >&2; exit 1; };"
                                + " umask 077; mkdir -p \"$w/servers\"; cat > \"$w/"
                                + SERVER
                                + "\"",
                        resource()),
                "its script written");
        // From here on there is something to stop, also when a later step fails.
        origin = "";
        must(
                script.run(
                        "set -e; umask 077; cd "
                                + WORK
                                + "; a="
                                + StubGitForge.AUTHORITIES
                                + "; "
                                + StubGitForge.certificate("porelo-stub-mcp-server-authority")
                                + " mkdir -p \"$(dirname \"$a\")\"; cat ca.pem >> \"$a\"; : > trusted"),
                "its authority and certificate made and trusted");
        final Ssh.Output port =
                script.run(
                        "cd "
                                + WORK
                                + "; setsid python3 -I "
                                + SERVER
                                + " \"$PWD\" > server.log 2>&1 < /dev/null & cd "
                                + WORK
                                + "; echo $! > pid; for i in $(seq 1 200); do [ -s port ] && break;"
                                + " kill -0 \"$(cat pid)\" 2>/dev/null || break; sleep 0.05; done;"
                                + " if [ -s port ]; then cat port; else cat server.log >&2; exit 1; fi");
        must(port, "listening");
        origin = "https://127.0.0.1:" + port.out().strip();
    }

    private void write(String name) throws IOException {
        must(
                script.run(
                        "set -e; umask 077; cd "
                                + WORK
                                + "/servers; cat > "
                                + name
                                + ".new; mv "
                                + name
                                + ".new "
                                + name
                                + ".json",
                        Json.write(server(name))),
                "its description written");
    }

    private Map<String, Object> server(String name) {
        final Map<String, Object> server = servers.get(name);
        if (server == null) {
            throw new AssertionError("no stand-in MCP server " + name + " was started");
        }
        return server;
    }

    private static Map<String, Object> tool(String name) {
        final Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", "Runs " + name);
        tool.put("inputSchema", Map.of("type", "object"));
        return tool;
    }

    private static String resource() {
        try (InputStream in = StubMcpServer.class.getResourceAsStream(SERVER)) {
            if (in == null) {
                throw new AssertionError("no " + SERVER + " on the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new AssertionError(SERVER + " could not be read", ex);
        }
    }

    private static void must(Ssh.Output output, String what) {
        if (output.status() != 0) {
            throw new AssertionError(
                    "the stand-in MCP server failed: " + what + "\n" + output.all());
        }
    }
}
