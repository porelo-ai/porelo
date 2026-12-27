package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.OpeningRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start without a gate of a project whose row has no file, is not carried and names repositories:
 * the host names it for this person and has not finished its own copies.
 *
 * <p>The harm guarded: an interface offers such a project for a start without a gate, and the start
 * is refused.
 */
@ExtendWith(WatcherStandIn.class)
class StartBeforeTheHostsCopyTest {

    private static final String PROJECT = "demo";

    @TempDir Path dir;

    private final FakeCommandRunner fake = new FakeCommandRunner();

    private final CommandRunner real = new org.fuin.porelo.core.process.ProcessCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    @Test
    void theQuestionIsReadyAndTheStartBeginsWithNoGateAndNoRepositoryNamed() throws Exception {
        final PoreloContext context = context();
        hosted();

        final ProjectSummary row = row(context);
        assertThat(row.file()).as("no file yet").isNull();
        assertThat(row.carried()).as("not carried yet").isFalse();
        assertThat(row.repositories()).as("its repositories").isNotEmpty();

        // What both calls do first on a host. A test cannot lay out the host's own directory,
        // which Porelo reads only as root's, so the host's files lie beside it here.
        new ProjectTaking(
                        context,
                        IdentityOrganization::real,
                        OrganizationAccess.lent(context),
                        new OrganizationProjects(
                                context.paths().projects().organizationProjects(),
                                dir.resolve("host/organization/projects")))
                .taken(PROJECT);

        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                final Map<String, Object> ready =
                        client.call("CanStart", Map.of("project", PROJECT, "noGate", true));
                assertThat(ready).as("%s", ready).containsEntry("ready", true);

                final Map<String, Object> started =
                        client.call(
                                "Start",
                                Map.of(
                                        "project", PROJECT, "task", "t1", "noGate", true, "noAgent",
                                        true));
                assertThat(started).as("%s", started).containsEntry("exitCode", 0L);
                assertThat(runtime.state().tasks).containsKey("porelo-demo_t1");
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private PoreloContext context() throws Exception {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir.resolve("home"));
        runtime.state().version = "5.8.1";
        final PoreloContext context =
                new PoreloContext(
                                new OpeningRunner(
                                        real,
                                        command ->
                                                List.of("git", "ssh-keygen")
                                                                .contains(command.program())
                                                        ? real.run(command)
                                                        : fake.run(command)),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime)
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
        PoreloDaemonTest.installedExample(context);
        return context;
    }

    /** What a host's files say of the project to a person it is named for. */
    private void hosted() throws Exception {
        final Path key = dir.resolve("michael");
        real.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString()));
        final Path repository = Files.createDirectory(dir.resolve("repository"));
        Files.writeString(
                repository.resolve("project.yml"),
                """
                project:
                  name: "demo"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);
        git(repository, "init", "-q", "-b", "main");
        git(repository, "config", "user.name", "Project");
        git(repository, "config", "user.email", "project@example.org");
        git(repository, "config", "gpg.format", "ssh");
        git(repository, "config", "user.signingkey", key.toString());
        git(repository, "add", "-A");
        git(repository, "commit", "-q", "-S", "-m", "a change");

        final Map<String, Object> member = new LinkedHashMap<>();
        member.put("login", "michael");
        member.put("role", "admin");
        member.put("key", String.join(" ", publicKey(key)));
        member.put("valid_from", "2000-01-01");
        member.put("valid_until", "2999-01-01");
        member.put("revoked_since", null);
        final Map<String, Object> file = new LinkedHashMap<>();
        file.put("project", PROJECT);
        file.put("revision", "the-organizations");
        file.put("address", "git@forge.example.org:acme/demo.git");
        file.put("fetch_from", "file://" + repository);
        file.put("repositories", List.of(PROJECT));
        file.put("signing_keys", List.of(member));
        final Path organization = dir.resolve("host/organization");
        write(organization.resolve("projects/demo.json"), Json.write(file));
        write(
                organization.resolve("persons").resolve(System.getProperty("user.name") + ".json"),
                Json.write(Map.of("projects", List.of(PROJECT))));
        write(
                organization.resolve("central/demo.json"),
                """
                {"project":"demo","read_at":"2026-11-09T10:00:00Z","repositories":[],
                 "state":"pending"}
                """);
    }

    /** The key's type and body, without its comment. */
    private static List<String> publicKey(final Path key) throws Exception {
        return List.of(Files.readString(Path.of(key + ".pub")).strip().split(" ")).subList(0, 2);
    }

    private static void write(final Path file, final String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    /** The project's row, the host's files read from where this test has them. */
    private ProjectSummary row(final PoreloContext context) {
        final Path organization = dir.resolve("host/organization");
        final ProjectInventory.Parts parts = ProjectInventory.Parts.of(context);
        return new ProjectInventory(
                        new ProjectInventory.Parts(
                                parts.paths(),
                                parts.runner(),
                                parts.tasks(),
                                parts.writtenNames(),
                                parts.projectFile(),
                                parts.images(),
                                parts.recipe(),
                                parts.limits(),
                                parts.mirror(),
                                organization.resolve("projects"),
                                organization.resolve("central"),
                                // As root's own files read, which no test can lay out.
                                path ->
                                        Map.of(
                                                "uid",
                                                0,
                                                "mode",
                                                Files.isDirectory(path) ? 040755 : 0100644),
                                parts.followProcesses(),
                                parts.projectReader()))
                .projects().stream()
                        .filter(project -> project.name().equals(PROJECT))
                        .findFirst()
                        .orElseThrow();
    }

    private void git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        real.runOrFail(
                Command.of(all)
                        .in(where)
                        .withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1")));
    }
}
