package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins the complete lines a person reads, and the exit code, once a start's checks need its agents,
 * and when an agent's run is asked for: what a start says from its agent's choice on, and what a
 * run says before and after its agent.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class StartRunPinTest {

    static final String MINIMAL =
            """
            project:
              name: acme
              security_class: guarded
            image:
              from: ubuntu:24.04
            """;

    static final String CONTAINER = "porelo-acme_t1";

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aDryRunWithAnInstalledAgentSaysWhatItWouldStartAndEndsPreviewed(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL))
                                .agentName(FixtureAgent.name())
                                .dryRun(true)
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 0
                err:
                out:
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                agent stub, named with --agent
                reachable      provider.example.com  provider preview
                               ports 80 and 443; everything else is NXDOMAIN
                """);
        assertThat(ended).isEqualTo(new StartResult.Previewed());
        assertThat(runner.invocations()).as("a dry run asks nothing at all of podman").isEmpty();
    }

    @Test
    void aShellWhoseContainerGetsNoIdFails(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code = launch(context, request(projectFile(dir, MINIMAL)).build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: no git gate for this task: name the reviewed commit in full
                porelo: java.io.IOException: podman gave back no container id: ''
                out:
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                reachable      nothing - no agent, provider or project declared a host
                policy    <dir>/run/porelo/porelo-acme_t1/ruleset.nft
                resolver  <dir>/run/porelo/porelo-acme_t1/resolver.log (no domains allowed)
                sidecar   <dir>/run/porelo/porelo-acme_t1/sidecar.json
                image     porelo/acme
                limits    8g memory, 4 cpus, 2048 processes, files handed in up to 64 MiB
                """);
    }

    @Test
    void noAgentToAttach(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launch(context, request(projectFile(dir, MINIMAL)).mode(TaskMode.AGENT).build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: no agent to attach; none is installed here
                porelo: nothing was created; run with '--attach shell' for a terminal without one
                out:
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
    }

    @Test
    void aCredentialForADestinationNobodyDeclared(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL + "credentials:\n  marker: nowhere\n"))
                                .agentName(FixtureAgent.name())
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: the project names credential 'marker' for 'nowhere', and no destination or provider of that name is declared here
                porelo: nothing was created; declare it in <dir>/data/porelo/destinations, or correct what names it
                out:
                """);
    }

    @Test
    void anUnattendedStartWithoutTheProjectsCredential(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL + "credentials:\n  marker: preview\n"))
                                .agentName(FixtureAgent.name())
                                .mode(TaskMode.UNATTENDED)
                                .prompt("echo marker")
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: the project names credential 'marker', and the vault holds no credential for 'marker'
                porelo: nothing was created; an unattended run cannot ask anybody, so it is refused rather than started to fail
                out:
                """);
    }

    @Test
    void aCredentialTheRepositoryNamesForADestinationNobodyDeclared(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launch(
                        context,
                        request(judgedWithCredentials(context, dir, "{builds: elsewhere}\n"))
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: the project names credential 'builds' for 'elsewhere', and no destination or provider of that name is declared here
                porelo: nothing was created; declare it in <dir>/data/porelo/destinations, or correct the project file
                out:
                source         0123456789abcdef0123456789abcdef01234567 (the organization's, judged)
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
    }

    @Test
    void anUnattendedStartWithoutACredentialOnlyTheRepositoryNames(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(judgedWithCredentials(context, dir, "{forge: preview}\n"))
                                .agentName(FixtureAgent.name())
                                .mode(TaskMode.UNATTENDED)
                                .prompt("echo marker")
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: the project names credential 'forge', and the vault holds no credential for 'forge'
                porelo: nothing was created; an unattended run cannot ask anybody, so it is refused rather than started to fail
                out:
                source         0123456789abcdef0123456789abcdef01234567 (the organization's, judged)
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
    }

    @Test
    void aRunThatAddsACredentialForADestinationNobodyDeclaredBesideTheRepositorys(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(judgedWithCredentials(context, dir, "{builds: preview}\n"))
                                .credentials(Map.of("marker", "nowhere"))
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: the run names credential 'marker' for 'nowhere', and no destination or provider of that name is declared here
                porelo: nothing was created; declare it in <dir>/data/porelo/destinations, or correct what names it
                out:
                source         0123456789abcdef0123456789abcdef01234567 (the organization's, judged)
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
    }

    @Test
    void aRunThatPointsACredentialOfTheRepositoryElsewhere(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(judgedWithCredentials(context, dir, "{forge: elsewhere}\n"))
                                .credentials(Map.of("forge", "preview"))
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 2
                err:
                porelo: the project already names credential 'forge' for 'elsewhere'; a run adds credentials and cannot point one of the project's elsewhere
                out:
                source         0123456789abcdef0123456789abcdef01234567 (the organization's, judged)
                agent stub, the only one installed, cannot say whether it is signed in
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.PROJECT_REFUSED);
    }

    @Test
    void aRunThatNamesACredentialBesideOneOfTheRepositoryThatBecomesTheSameVariable(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(judgedWithCredentials(context, dir, "{a-b: preview}\n"))
                                .credentials(Map.of("a_b", "preview"))
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 2
                err:
                porelo: credentials 'a-b' and 'a_b' become one variable in a task, PORELO_TOKEN_A_B; name only one of them
                porelo: nothing was created
                out:
                source         0123456789abcdef0123456789abcdef01234567 (the organization's, judged)
                agent stub, the only one installed, cannot say whether it is signed in
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.PROJECT_REFUSED);
    }

    @Test
    void anUpstreamAtAHostNeverMet(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL))
                                .agentName(FixtureAgent.name())
                                .upstream("ssh://git@forge.example/acme.git")
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: this machine has never met forge.example, where the repository is, so it stops rather than deciding for you. See what it offers with 'porelo credentials trust-host forge.example', confirm one against what its owner publishes, and start again.
                porelo: nothing was created
                out:
                agent stub, named with --agent
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme), as it stands before the fetch)
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
    }

    /** A vault of this context that holds an authorization nobody granted, opened for the start. */
    private static void vaultWithUngrantedAuthorization(final PoreloContext context)
            throws IOException {
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of(
                                "marker",
                                new org.fuin.porelo.vault.VaultEntry("fixture", "oauth-device")),
                        "test passphrase".toCharArray());
        assertThat(context.openerAsking(false, new PrintWriter(new StringWriter())))
                .as("the test vault is open")
                .isPresent();
    }

    @Test
    void anAgentStartWhoseCredentialNobodyGrantedIsRefusedAndAskedOfAPerson(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir).asking(shown -> "test passphrase".toCharArray());
        installStub(context);
        vaultWithUngrantedAuthorization(context);
        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL + "credentials:\n  marker: preview\n"))
                                .agentName(FixtureAgent.name())
                                .mode(TaskMode.AGENT)
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: credential 'marker': nobody has granted it yet; a person authorizes it once with 'porelo vault authorize marker'
                porelo: nothing was created; a task that cannot buy its token would fail on its first request
                out:
                agent stub, named with --agent
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(org.fuin.porelo.app.vault.AuthorizationsNeeded.open(context))
                .as("the refusal is a question every interface sees")
                .anySatisfy(
                        asked ->
                                assertThat(asked)
                                        .containsEntry("credential", "marker")
                                        .containsEntry(
                                                "state",
                                                org.fuin.porelo.app.vault.AuthorizationsNeeded
                                                        .NEVER));
    }

    @Test
    void aShellStartWhoseCredentialNobodyGrantedWarnsAndGoesOn(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir).asking(shown -> "test passphrase".toCharArray());
        installStub(context);
        vaultWithUngrantedAuthorization(context);
        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL + "credentials:\n  marker: preview\n"))
                                .agentName(FixtureAgent.name())
                                .mode(TaskMode.SHELL)
                                .build());

        // The proxy's own lines are what a JVM says here of the machine it runs on.
        assertThat(
                        said(dir, code)
                                .replaceAll("(?m)^ {2}before it:\\n|^ {4}.*\\n", "")
                                .replaceAll("(last line of its log: ).*", "$1<said>")
                                .replaceAll("(ended with exit code )\\d+", "$1<code>"))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: credential 'marker': nobody has granted it yet; a person authorizes it once with 'porelo vault authorize marker' - the task starts, and requests that need it will fail until the authorization server sells a token
                porelo: no git gate for this task: name the reviewed commit in full
                porelo: neither 'stub' nor the provider 'preview' names the variable a task's token goes in, so nothing is brokered for it; it will not authenticate. Add 'token_env' to the provider's definition.
                porelo: the credential proxy did not come up: it ended with exit code <code>; the last line of its log: <said>
                out:
                agent stub, named with --agent
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                agent     stub\s
                """);
    }

    @Test
    void anUpstreamThisAccountCannotReadIsRefusedBeforeAnythingIsMade(@TempDir Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root reads every directory");
        final PoreloContext context = context(dir);
        final Path locked = Files.createDirectories(dir.resolve("locked.git"));
        Files.setPosixFilePermissions(locked, java.util.Set.of());
        try {
            final int code =
                    launch(
                            context,
                            request(projectFile(dir, MINIMAL)).upstream(locked.toString()).build());

            assertThat(said(dir, code))
                    .isEqualTo(
                            """
                exit 69
                err:
                porelo: <dir>/locked.git cannot be read by this account: give it read access, or add a copy it can read.
                porelo: nothing was created
                out:
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme), as it stands before the fetch)
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
            assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.UPSTREAM_UNREADABLE);
        } finally {
            Files.setPosixFilePermissions(
                    locked, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    // Harm: a start waits for one silent host twice, once to check it and once to refresh.
    @Test
    void aSilentHostOfAMirroredRepositoryIsAskedOnceInAStart(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        Files.createDirectories(dir.resolve("data/porelo/mirrors/acme.git/objects"));
        runner.timingOut("ls-remote");
        // No work of an earlier task of this name waits.
        runner.failing("rev-parse --verify --quiet refs/porelo/", 1, "");

        launch(
                context,
                request(projectFile(dir, MINIMAL))
                        .upstream("https://silent.invalid/acme/repo.git")
                        .build());

        assertThat(said(dir, 0))
                .contains("silent.invalid did not answer")
                .contains("the mirror could not be brought up to the upstream's branches");
        assertThat(runner.lines())
                .filteredOn(line -> line.contains("ls-remote"))
                .as("questions put to the silent host")
                .hasSize(1);
    }

    @Test
    void anUpstreamThisAccountCannotReadWithAMirrorOfItWarnsAndStartsFromTheMirror(
            @TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root reads every directory");
        final PoreloContext context = context(dir);
        Files.createDirectories(dir.resolve("data/porelo/mirrors/acme.git/objects"));
        final Path locked = Files.createDirectories(dir.resolve("locked.git"));
        Files.setPosixFilePermissions(locked, java.util.Set.of());
        try {
            final int code =
                    launch(
                            context,
                            request(projectFile(dir, MINIMAL)).upstream(locked.toString()).build());

            assertThat(said(dir, code))
                    .isEqualTo(
                            """
                exit 64
                err:
                porelo: <dir>/locked.git cannot be read by this account: give it read access, or add a copy it can read. This task starts from what the mirror holds, which may be behind, and approved work cannot go back until it is fixed.
                porelo: no git gate for this task: name the reviewed commit in full
                porelo: the mirror of acme at <dir>/data/porelo/mirrors/acme.git has a detached HEAD instead of a default branch, so its porelo.yml cannot be read; set the default branch of its upstream to one that exists - the next start takes it
                porelo: repository image read from the mirror as of its last fetch
                porelo: nothing was created
                out:
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme), as it stands before the fetch)
                task image     porelo/acme
                subagents      none
                branch         porelo/t1
                """);
        } finally {
            Files.setPosixFilePermissions(
                    locked, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void anAgentWhoseTreeIsMissingIsRefusedWhenItsLayersAreSettled(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);
        final Path definition = context.paths().xdg().data().resolve("adapters/stub.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        + "install:\n  packaged:\n    - {source: tree, target: /opt/stub}\n");

        final int code =
                launch(
                        context,
                        request(projectFile(dir, MINIMAL))
                                .agentName(FixtureAgent.name())
                                .noGate(true)
                                .build());

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: stub ships /opt/stub from <dir>/data/porelo/adapters/stub/tree, and nothing is there - reinstall the agent
                out:
                agent stub, named with --agent
                task           t1
                project        acme
                repository     acme (the project's own)
                security class guarded
                base image     ubuntu:24.04  (from the project's image (acme))
                task image     porelo/acme
                subagents      none
                agent     stub\s
                """);
        assertThat(refusedFor()).as("why").isEqualTo(StartRefusal.AGENT_UNAVAILABLE);
    }

    @Test
    void aStartOverARuntimeWithoutTheImageRoleStagesNoneOfItsAgentsTrees(@TempDir Path dir)
            throws Exception {
        final org.fuin.porelo.runtime.recording.LackingRuntime bare =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutImages();
        final PoreloContext context = context(dir).withRuntimes(settings -> bare);
        installStub(context);
        final Path definition = context.paths().xdg().data().resolve("adapters/stub.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        + "install:\n  packaged:\n    - {source: tree, target: /opt/stub}\n");
        final Path tree =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters/stub/tree"));
        Files.writeString(tree.resolve("shipped"), "echo marker\n");

        launcher(
                        context,
                        request(projectFile(dir, MINIMAL))
                                .agentName(FixtureAgent.name())
                                .noGate(true)
                                .build())
                .launch(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        running -> 0);

        assertThat(out.toString())
                .as("its layers were settled: %s", err)
                .contains("agent     stub");
        assertThat(out.toString()).as("nothing staged").doesNotContain("packaged");
        try (var files = Files.walk(dir)) {
            assertThat(files.filter(file -> file.getFileName().toString().equals("shipped")))
                    .as("the agent's tree is not copied for an image never built")
                    .containsExactly(tree.resolve("shipped"));
        }
    }

    @Test
    void aRunWithoutAnAgent(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launcher(context, request(projectFile(dir, MINIMAL)).prompt("echo marker").build())
                        .runAgent(
                                TaskRunner.of(context),
                                null,
                                CONTAINER,
                                Map.of(),
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)))
                        .exitCode();

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: a prompt needs an agent, and none is installed
                out:
                """);
    }

    @Test
    void aRunWithoutAPrompt(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code;
        try (InstalledAgents agents = context.agents()) {
            final InstalledAgent stub = agents.find(FixtureAgent.name()).orElseThrow();
            code =
                    launcher(context, request(projectFile(dir, MINIMAL)).build())
                            .runAgent(
                                    TaskRunner.of(context),
                                    stub,
                                    CONTAINER,
                                    Map.of(),
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)))
                            .exitCode();
        }

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 2
                err:
                porelo: this task was started without a prompt, so there is nothing to run
                out:
                """);
    }

    @Test
    void aRunWhoseBinaryIsRefused(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);

        final int code;
        try (InstalledAgents agents = context.agents()) {
            final InstalledAgent stub = agents.find(FixtureAgent.name()).orElseThrow();
            code =
                    launcher(
                                    context,
                                    request(projectFile(dir, MINIMAL))
                                            .prompt("echo marker")
                                            .build())
                            .runAgent(
                                    TaskRunner.of(context),
                                    stub,
                                    CONTAINER,
                                    Map.of(),
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)))
                            .exitCode();
        }

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 70
                err:
                porelo: the agent stub is not started: its binary could not be checked
                out:
                """);
    }

    @Test
    void aRunInATaskWithoutAProfile(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launcher(context, request(projectFile(dir, MINIMAL)).prompt("echo marker").build())
                        .runAgentInExisting(
                                CONTAINER,
                                null,
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)))
                        .exitCode();

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: a prompt needs an agent, and none is installed
                out:
                """);
    }

    @Test
    void aRunFromTheInboxOfATaskWithoutAProfile(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launcher(context, request(projectFile(dir, MINIMAL)).build())
                        .runAgentFromInbox(
                                CONTAINER,
                                null,
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)))
                        .exitCode();

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 69
                err:
                porelo: a prompt needs an agent, and none is installed
                out:
                """);
    }

    @Test
    void aRunWhoseAgentEndsWithItsOwnCodeStartsWithThatCode(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = projectFile(dir, MINIMAL);
        installStub(context);
        Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        runsAsPreview(context);

        final StartResult ran;
        try (InstalledAgents agents = context.agents()) {
            final InstalledAgent stub = agents.find(FixtureAgent.name()).orElseThrow();
            ran =
                    endingWith(
                            dir,
                            3,
                            () ->
                                    launcher(context, request(file).prompt("echo marker").build())
                                            .runAgent(
                                                    TaskRunner.of(context),
                                                    stub,
                                                    CONTAINER,
                                                    Map.of(),
                                                    new PrintedNotices(
                                                            new PrintWriter(out, true),
                                                            new PrintWriter(err, true))));
        }

        assertThat(ran).as("said: %s %s", out, err).isEqualTo(new StartResult.Started(3));
    }

    @Test
    void aRunInATaskThatExistsWhoseAgentEndsWithItsOwnCodeBringsItBackWithThatCode(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = projectFile(dir, MINIMAL);
        installStub(context);
        profile(context, FixtureAgent.name(), "low");
        runsAsPreview(context);

        final StartResult back =
                endingWith(
                        dir,
                        3,
                        () ->
                                launcher(context, request(file).prompt("echo marker").build())
                                        .runAgentInExisting(
                                                CONTAINER,
                                                null,
                                                new PrintedNotices(
                                                        new PrintWriter(out, true),
                                                        new PrintWriter(err, true))));

        assertThat(back).as("said: %s %s", out, err).isEqualTo(new StartResult.BroughtBack(3));
    }

    @Test
    void aRunWhoseEffortIsGone(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installStub(context);
        profile(context, FixtureAgent.name(), "high");

        final int code =
                launcher(context, request(projectFile(dir, MINIMAL)).prompt("echo marker").build())
                        .runAgentInExisting(
                                CONTAINER,
                                null,
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)))
                        .exitCode();

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 64
                err:
                porelo: porelo-acme_t1 was started with effort 'high', which stub no longer takes; it takes low now. A task keeps its effort: start a new task to use another
                out:
                """);
    }

    @Test
    void aPromptEndedInATaskThatReadsNothing(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);

        final int code =
                launcher(context, request(projectFile(dir, MINIMAL)).build())
                        .promptEnded(
                                CONTAINER,
                                3,
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)));

        assertThat(said(dir, code))
                .isEqualTo(
                        """
                exit 3
                err:
                out:
                """);
    }

    /**
     * Has the stub run a program of the name its test agent says in its commands, which the
     * container's root finds where it is meant to be.
     */
    private void runsAsPreview(final PoreloContext context) throws IOException {
        final Path definition = context.paths().xdg().data().resolve("adapters/stub.yaml");
        Files.writeString(
                definition,
                Files.readString(definition).replace("binary: stub", "binary: preview"));
        runner.answering(
                org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview",
                "run\t/usr/local/bin/preview\n");
    }

    /** Runs what starts an agent with a podman whose {@code exec} ends with the code given. */
    static StartResult endingWith(
            final Path dir, final int code, final java.util.function.Supplier<StartResult> run)
            throws IOException {
        final Path podman = dir.resolve("ending-podman");
        Files.writeString(podman, "#!/bin/sh\necho marker\nexit " + code + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String before = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return run.get();
        } finally {
            if (before == null) {
                System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            } else {
                System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, before);
            }
        }
    }

    /** The exit code, then what the error stream and the output said, the test's folder named. */
    private String said(final Path dir, final int code) {
        return ("exit " + code + "\nerr:\n" + err + "out:\n" + out)
                .replace(dir.toString(), "<dir>");
    }

    private int launch(final PoreloContext context, final LaunchRequest request) {
        ended =
                launcher(context, request)
                        .launch(
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)),
                                running -> {
                                    throw new AssertionError("a refused launch must never start");
                                });
        return ended.exitCode();
    }

    /** How the last launch ended. */
    private @org.jspecify.annotations.Nullable StartResult ended;

    /** The reason the last launch was refused with, never only its exit code. */
    private StartRefusal refusedFor() {
        return ((StartResult.Refused) java.util.Objects.requireNonNull(ended)).reason();
    }

    private TaskLaunch launcher(final PoreloContext context, final LaunchRequest request) {
        return new TaskLaunch(
                context,
                request,
                new StartSteps(step -> {}, new PrintWriter(new StringWriter())),
                new HostPerson(context),
                null);
    }

    static LaunchRequest.Builder request(final Path file) {
        return LaunchRequest.builder()
                .task("t1")
                .projectFile(file)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(false)
                .minutes(60)
                .repository("acme");
    }

    static Path projectFile(final Path dir, final String content) throws IOException {
        return Files.writeString(dir.resolve("project.yml"), content);
    }

    /**
     * Places the organization's judged file of {@code acme}, which names the credentials given, and
     * returns the file in the start's own directory, which names none: the two differ, as they do
     * when somebody edits the directory's after the organization's was judged.
     */
    private static Path judgedWithCredentials(
            final PoreloContext context, final Path dir, final String credentials)
            throws IOException {
        final Path clone =
                Files.createDirectories(context.paths().projects().organizationClone("acme"));
        Files.writeString(clone.resolve("project.yml"), MINIMAL + "credentials: " + credentials);
        org.fuin.porelo.app.account.OrganizationProjects.of(context)
                .write(
                        new org.fuin.porelo.app.account.OrganizationProjects.Placed(
                                "acme",
                                "0123456789abcdef0123456789abcdef01234567",
                                "https://central.example/acme.git",
                                null,
                                List.of(),
                                null,
                                List.of()));
        return projectFile(dir, MINIMAL);
    }

    static void profile(final PoreloContext context, final String agent, final String effort)
            throws IOException {
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        agent,
                        TaskMode.UNATTENDED,
                        "echo marker",
                        null,
                        "2026-01-01T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        effort,
                        false,
                        false)
                .writeTo(state);
    }

    private PoreloContext context(final Path dir) throws IOException {
        return context(runner, dir);
    }

    /** A context on a folder of its own, whose podman is the runner given. */
    static PoreloContext context(final FakeCommandRunner runner, final Path dir)
            throws IOException {
        runner.answering("podman version", "5.8.1");
        final XdgPaths paths =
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
        final XdgPaths xdg =
                new XdgPaths(
                        paths.config(),
                        paths.data(),
                        paths.state(),
                        org.fuin.porelo.app.testsupport.SocketPaths.shortest(paths.runtime()),
                        paths.home());
        final PoreloContext context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> {
                                    throw new AssertionError("a pinned start must never attach");
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        installHooks(context);
        return context;
    }

    static void installHooks(final PoreloContext context) throws IOException {
        final Path bin = Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = Files.writeString(bin.resolve(name), "#!/bin/sh\n");
            Files.setPosixFilePermissions(
                    binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
    }

    static void installStub(final PoreloContext context) throws IOException {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition =
                Files.writeString(
                        agents.resolve("stub.yaml"),
                        """
                        name: stub
                        binary: stub
                        git_identity: {name: Stub, email: stub@example.com}
                        headless: {prompt_flag: '-p'}
                        subagents: off
                        effort: {arguments: ['--effort', '{effort}'], values: [low]}
                        provider:
                          dialect: preview
                          default: preview
                          endpoint: url
                          base_url_env: PREVIEW_BASE_URL
                        """);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, FixtureAgent.name());
        Files.writeString(
                executable,
                "#!/bin/sh\nexec "
                        + shellArgument(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString())
                        + " -Xmx256m -cp "
                        + shellArgument(System.getProperty("java.class.path"))
                        + " "
                        + shellArgument(TaskRunCommandTest.PreviewAgent.class.getName())
                        + " "
                        + shellArgument(definition.toString())
                        + " \"$@\"\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("preview.yaml"),
                """
                name: preview
                upstream: https://provider.example.com
                dialects: {preview: ''}
                auth_header: {_default: Authorization}
                auth_prefix: {_default: 'Bearer '}
                """);
    }

    static String shellArgument(final String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}
