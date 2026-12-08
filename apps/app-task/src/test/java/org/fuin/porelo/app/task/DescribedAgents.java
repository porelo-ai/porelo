package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.agent.api.AgentDefinitionJson;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.wire.Json;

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
                                        AgentContracts.AGENT.version(),
                                        "functions",
                                        List.of("definition", "build-command"),
                                        "credentialKinds",
                                        List.of("api-key")))));
        said.put(
                "Definition",
                Map.of(
                        "definition",
                        AgentDefinitionJson.write(
                                AgentDefinitionReader.read(
                                        new StringReader(
                                                """
                                                name: %s
                                                binary: %s-cli
                                                git_identity:
                                                  name: Example
                                                  email: noreply@example.com
                                                headless:
                                                  prompt_flag: "-p"
                                                """
                                                        .formatted(name, name)),
                                        "test"))));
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
                    import json, os, socket, sys
                    answers = json.load(open("%s"))
                    if len(sys.argv) > 1 and sys.argv[1] == "describe":
                        print(json.dumps(answers["Describe"]))
                        sys.exit(0)
                    path = sys.argv[-1]
                    if os.path.exists(path):
                        os.unlink(path)
                    s = socket.socket(socket.AF_UNIX)
                    s.bind(path)
                    s.listen(4)
                    print("ready now", flush=True)
                    while True:
                        c, _ = s.accept()
                        buf = b""
                        while True:
                            d = c.recv(65536)
                            if not d:
                                break
                            buf += d
                            while b"\\0" in buf:
                                raw, buf = buf.split(b"\\0", 1)
                                m = json.loads(raw)["method"].rsplit(".", 1)[1]
                                if m in answers:
                                    c.sendall(json.dumps({"parameters": answers[m]}).encode() + b"\\0")
                                else:
                                    c.sendall(json.dumps({"error": "test.Unanswered", "parameters": {"method": m}}).encode() + b"\\0")
                    """
                            .formatted(answers));
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
