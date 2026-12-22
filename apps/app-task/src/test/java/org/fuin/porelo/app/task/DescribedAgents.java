package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.contracts.base.Json;

/**
 * Stand-in agent adapters that answer a description and a definition and nothing else, so a choice
 * has agents to hold. Each is a small program that listens on the socket it is given.
 */
final class DescribedAgents {

    private DescribedAgents() {}

    /**
     * Installs agents of these names under a directory and opens them.
     *
     * @param dir An empty directory of the test's own.
     * @param names The agents' names.
     * @return The installed agents; the caller closes them.
     */
    static InstalledAgents installed(final Path dir, final String... names) {
        for (final String name : names) {
            install(dir, name);
        }
        final InstalledAgents installed =
                new InstalledAgents(
                        new AgentDirectory(List.of(dir.resolve("agents"))), dir.resolve("run"));
        if (installed.size() != names.length) {
            throw new AssertionError("agents did not start: " + installed.failures());
        }
        return installed;
    }

    private static void install(final Path dir, final String name) {
        final Map<String, Object> said = new HashMap<>();
        said.put(
                "Describe",
                Map.of(
                        "adapter",
                        name,
                        "services",
                        List.of(
                                Map.of(
                                        "name",
                                        "agent",
                                        "contract",
                                        "Agent",
                                        "version",
                                        AgentContracts.AGENT.major()
                                                + "."
                                                + AgentContracts.AGENT.minor(),
                                        "functions",
                                        List.of("definition", "build-command"),
                                        "credentialKinds",
                                        List.of("api-key")))));
        said.put(
                "Definition",
                Map.of(
                        "definition",
                        Map.of(
                                "name",
                                name,
                                "label",
                                name,
                                "binary",
                                name + "-cli",
                                "gitIdentity",
                                Map.of("name", "Example", "email", "noreply@example.com"),
                                "headless",
                                Map.of("promptFlag", "-p"))));
        try {
            final Path answers = dir.resolve(name + ".json");
            Files.writeString(answers, Json.write(said));
            final Path folder = Files.createDirectories(dir.resolve("agents").resolve(name));
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
            final Path file = folder.resolve("adapter");
            Files.writeString(
                    file,
                    """
                    #!/usr/bin/python3
                    import http.server, json, os, socketserver, sys
                    answers = json.load(open("%s"))
                    if len(sys.argv) > 1 and sys.argv[1] == "describe":
                        print(json.dumps(answers["Describe"]))
                        sys.exit(0)
                    path = sys.argv[-1]
                    if os.path.exists(path):
                        os.unlink(path)
                    class Calls(http.server.BaseHTTPRequestHandler):
                        protocol_version = "HTTP/1.1"
                        def log_message(self, *said):
                            pass
                        def do_POST(self):
                            self.rfile.read(int(self.headers.get("Content-Length", "0")))
                            m = self.path.rsplit("/", 1)[1]
                            status, answer = 200, answers.get(m)
                            if answer is None:
                                status, answer = 404, {"error": "MethodNotFound", "parameters": {"method": m}}
                            body = json.dumps(answer).encode()
                            self.send_response(status)
                            self.send_header("Content-Type", "application/json")
                            self.send_header("Content-Length", str(len(body)))
                            self.end_headers()
                            self.wfile.write(body)
                    class Server(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
                        daemon_threads = True
                        def handle_error(self, request, client):
                            pass
                    server = Server(path, Calls)
                    os.chmod(path, 0o600)
                    print("ready now", flush=True)
                    server.serve_forever()
                    """
                            .formatted(answers));
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
