package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins the reason Start's reply names: whenever a start over the daemon ends because something was
 * refused, the reply carries that reason's word beside the exit code, and a start that ran or only
 * previewed names none.
 */
class StartReasonPinTest {

    private static final String PROJECT = "uc";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aDryRunRefusedForItsSubagentsNamesWrongUse(@TempDir Path dir) throws Exception {
        final Map<String, Object> reply = dryRun(dir, Map.of("subagents", 2));

        assertThat(reply)
                .as("the agent can only switch its subagents off, so 2 is refused")
                .containsEntry("exitCode", 64L)
                .containsEntry("reason", "wrong_use");
    }

    @Test
    void aDryRunRefusedForItsEffortNamesWrongUse(@TempDir Path dir) throws Exception {
        final Map<String, Object> reply = dryRun(dir, Map.of("effort", "high"));

        assertThat(reply)
                .as("the agent lists no effort, so one asked for is refused")
                .containsEntry("exitCode", 64L)
                .containsEntry("reason", "wrong_use");
    }

    @Test
    void aDryRunRefusedForItsModelNamesAgentRefused(@TempDir Path dir) throws Exception {
        final Map<String, Object> reply = dryRun(dir, Map.of("model", "some-model"));

        assertThat(reply)
                .as("the agent has no flag for a model, so one asked for is refused")
                .containsEntry("exitCode", 2L)
                .containsEntry("reason", "agent_refused");
    }

    @Test
    void aGivenFileTheFilterCannotJudgeNamesGivenUnscreenedAndTheFileAlone(@TempDir Path dir)
            throws Exception {
        final Map<String, Object> reply = dryRun(dir, Map.of("given", Map.of("f.txt", "marker")));

        assertThat(reply)
                .as("no message filter runs here, so the file cannot be judged and is not given")
                .containsEntry("exitCode", 69L)
                .containsEntry("reason", "given_unscreened")
                .containsEntry("givenRefused", "f.txt");
    }

    @Test
    void aGivenFileOfAStartThatSwitchedScreeningOffIsPassedUnchanged(@TempDir Path dir)
            throws Exception {
        final Map<String, Object> reply =
                dryRun(dir, Map.of("given", Map.of("f.txt", "marker"), "screenGiven", false));

        assertThat(reply)
                .containsEntry("exitCode", 0L)
                .doesNotContainKey("reason")
                .doesNotContainKey("givenRefused");
    }

    @Test
    void aDryRunThatPreviewsNamesNoReason(@TempDir Path dir) throws Exception {
        final Map<String, Object> reply = dryRun(dir, Map.of());

        assertThat(reply).containsEntry("exitCode", 0L).doesNotContainKey("reason");
    }

    @Test
    void aStartWhoseContainerCannotBeMadeNamesStartFailed(@TempDir Path dir) throws Exception {
        // The fake podman gives back no container id: the start fails after its image, with the
        // failure's line before the reply and the failure's reason in it.
        final Map<String, Object> reply =
                start(dir, Map.of("project", PROJECT, "task", "t1", "repository", "uc"), false);

        assertThat(reply)
                .containsEntry("container", "")
                .containsEntry("exitCode", 70L)
                .containsEntry("reason", "start_failed");
        assertThat(reply.get("output"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .contains("porelo: java.io.IOException: podman gave back no container id: ''");
    }

    @Test
    void anOrganizationsRefusalNamesItWithTheOrganizationsOwnCode(@TempDir Path dir)
            throws Exception {
        Files.createDirectories(dir.resolve("config/porelo"));
        Files.writeString(
                dir.resolve("config/porelo/organization.yml"),
                "adapter: git\nsettings:\n  repository:"
                        + " https://forge.example.org/acme/organization.git\n");
        runner.failing("git", 128, "fatal: unable to access the forge");

        final Map<String, Object> reply =
                start(dir, Map.of("project", "not-here-yet", "task", "t1"), false);

        assertThat(reply)
                .containsEntry("container", "")
                .containsEntry("exitCode", 69L)
                .containsEntry("reason", "organization_refused");
    }

    private Map<String, Object> dryRun(final Path dir, final Map<String, Object> more)
            throws Exception {
        final java.util.Map<String, Object> asked = new java.util.LinkedHashMap<>(more);
        asked.put("project", PROJECT);
        asked.put("task", "t1");
        asked.put("repository", "uc");
        asked.put("dryRun", true);
        return start(dir, asked, true);
    }

    /** One Start call over a real socket, on a machine with or without the fixture agent. */
    private Map<String, Object> start(
            final Path dir, final Map<String, Object> asked, final boolean agent) throws Exception {
        final PoreloContext context = hooked(dir);
        projectFile(dir);
        runner.answering("podman version", "5.8.1");
        runner.answering("ps", "");
        if (agent) {
            PoreloDaemonTest.installedExample(context);
        }
        final Path socket = dir.resolve("porelod.sock");
        try (VarlinkServer server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(socket)) {
                return client.call(PoreloDaemon.INTERFACE + ".Start", asked);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private PoreloContext hooked(final Path dir) throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        return context;
    }

    private static void projectFile(final Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(PROJECT), file.toAbsolutePath() + "\n");
    }
}
