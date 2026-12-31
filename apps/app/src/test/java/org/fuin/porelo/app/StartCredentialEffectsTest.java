package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.LaunchExisting;
import org.fuin.porelo.app.task.LaunchOptions;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.PrintingNotices;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.app.task.TaskRunCommandTest;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.app.vault.AuthorizationsNeeded;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.StepLines;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards the ordering of the credential gate on both start paths using the stub's definition. */
class StartCredentialEffectsTest {

    private static final String AGENT = FixtureAgent.name();
    @TempDir Path dir;
    private final FakeCommandRunner machine =
            new FakeCommandRunner().answering("podman version", "5.8.1");
    private final StringWriter text = new StringWriter();
    private final PrintWriter sink = new PrintWriter(text, true);

    private PoreloContext context() throws Exception {
        final Path sockets = SocketPaths.shortest(dir.resolve("r"));
        final PoreloContext context =
                new PoreloContext(
                                machine,
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("c"),
                                                dir.resolve("d"),
                                                dir.resolve("s"),
                                                sockets,
                                                dir),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition = agents.resolve(AGENT + ".yaml");
        Files.copy(FixtureAgent.definition(), definition);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, AGENT);
        Files.writeString(
                executable,
                "#!/bin/sh\n: > '"
                        + dir.resolve("adapter-called")
                        + "'\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + TaskRunCommandTest.PreviewAgent.class.getName()
                        + "' '"
                        + definition
                        + "' \"$@\"\n");
        executable.toFile().setExecutable(true);
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("provider-a.yaml"),
                """
                name: provider-a
                upstream: https://provider.example.org
                dialects: {anthropic-messages: ""}
                token_env: {_default: PROVIDER_A_API_KEY}
                """);
        Files.createDirectories(context.paths().binaryDirectory());
        for (String hook :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = context.paths().binaryDirectory().resolve(hook);
            Files.writeString(binary, "#!/bin/sh\nexit 0\n");
            binary.toFile().setExecutable(true);
        }
        return context;
    }

    private void stoppedTask(PoreloContext context) throws java.io.IOException {
        LegacyTaskFixture.record(context, "porelo-p-work", "p", "c0ffeec0ffee");
        // As its first start recorded it: own work, the parts a start naming none gets.
        RunPlace.recordParts(
                context.paths().tasks().taskRecord("porelo-p-work"), TaskParts.ownWork());
        machine.answering("ps", "porelo-p-work\tExited (0)\t\t\tp\tguarded\tp\t\tc0ffeec0ffee\n");
    }

    private TaskLaunch launch(PoreloContext context) throws Exception {
        return new TaskLaunch(context, request());
    }

    private LaunchRequest request() throws Exception {
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                """);
        return LaunchRequest.builder()
                .task("work")
                .projectFile(project)
                .agentName(AGENT)
                .providerName("provider-a")
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(TaskMode.AGENT)
                .minutes(1)
                .repository("p")
                .build();
    }

    private void requireStub(PoreloContext context) {
        try (var installed = context.agents()) {
            if (installed.find(AGENT).isEmpty()) {
                throw new org.fuin.porelo.agent.api.AgentException(
                        "the stub fixture could not start: " + installed.failures());
            }
        }
    }

    private void nothingMade(PoreloContext context, TaskLaunch launch) {
        assertThat(launch.credentialRefusal())
                .as("the refusal must be a credential value: %s", text)
                .isNotNull();
        assertThat(context.paths().hooksDirectory())
                .as("a refused start must not install hooks")
                .doesNotExist();
        assertThat(context.paths().messaging().mailbox("porelo-p-work"))
                .as("a refused start must not enroll its conversation")
                .doesNotExist();
        assertThat(machine.lines())
                .as("no container, hook execution or upstream probe may precede a refusal")
                .noneMatch(
                        line ->
                                line.contains(" create ")
                                        || line.contains(" build ")
                                        || line.contains(" start ")
                                        || line.contains("ls-remote")
                                        || line.contains("porelo-hook"));
    }

    @Test
    void aMissingModelCredentialRefusesBeforeHooksAProbeOrAContainer() throws Exception {
        // A refused start must not change hooks, reach an upstream or leave a task behind.
        final PoreloContext context = context();
        requireStub(context);
        final TaskLaunch launch = launch(context);
        assertThat(launch.launch(new PrintingNotices(sink, sink), running -> 0).exitCode())
                .as("missing credential: %s", text)
                .isEqualTo(69);
        nothingMade(context, launch);
        assertThat(launch.credentialRefusal().locked())
                .as("missing is distinct from locked")
                .isFalse();
    }

    @Test
    void aStoppedTaskChecksItsRecordedAgentBeforeRepairingHooks() throws Exception {
        // Resume must not bypass the credential gate or change hooks and conversations on refusal.
        final PoreloContext context = context();
        requireStub(context);
        final TaskLaunch launch = launch(context);
        stoppedTask(context);
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-p-work")));
        final LaunchExisting existing =
                launch.startExisting(new PrintingNotices(sink, sink), false);
        assertThat(existing).as("the stopped task is refused: %s", text).isNotNull();
        assertThat(existing.code()).as("no model credential means no resume").isEqualTo(69);
        nothingMade(context, launch);
    }

    @Test
    void aLockedVaultRefusesASavedTaskBeforeRepairingHooks() throws Exception {
        // A resume must not repair hooks or enroll conversations before learning its saved tokens
        // are locked.
        final PoreloContext context = context();
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final TaskLaunch launch = launch(context);
        stoppedTask(context);
        final Path saved =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-p-work"));
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.SHELL,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(saved);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(saved);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());

        final LaunchExisting existing =
                launch.startExisting(new PrintingNotices(sink, sink), false);

        assertThat(existing).as("the saved task is refused").isNotNull();
        assertThat(launch.credentialRefusal())
                .as("locked saved tokens must answer VaultLocked before resume")
                .isNotNull();
        assertThat(launch.credentialRefusal().locked())
                .as("this is a locked vault, not a missing model credential")
                .isTrue();
        nothingMade(context, launch);
    }

    @Test
    void aTaskWhoseTokensARestartLostSaysItCannotComeBackBeforeAnyCredential() throws Exception {
        // Refused for a missing credential instead, a person stores a key and still cannot get
        // the task back.
        final PoreloContext context = context();
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final TaskLaunch launch = launch(context);
        stoppedTask(context);
        final Path saved =
                Files.createDirectories(context.paths().tasks().taskRecord("porelo-p-work"));
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(saved);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(saved);

        final LaunchExisting existing =
                launch.startExisting(new PrintingNotices(sink, sink), false);

        assertThat(existing).as("the saved task is refused: %s", text).isNotNull();
        assertThat(existing.action()).as("what Start did").isEqualTo("PREDATES_RESTART");
        assertThat(text.toString())
                .as("what it said")
                .contains("cannot come back")
                .doesNotContain("holds no credential");
        assertThat(launch.credentialRefusal()).as("no credential was asked for").isNull();
        assertThat(context.paths().hooksDirectory())
                .as("a refused start must not install hooks")
                .doesNotExist();
        assertThat(machine.lines())
                .as("nothing is started")
                .noneMatch(line -> line.contains(" start ") || line.contains("porelo-hook"));
    }

    @Test
    void anAuthorizedOtherGrantDoesNotRefuseTheStart() throws Exception {
        // An already-authorized grant must not block work or cause another authorization.
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                credentials: {forge: elsewhere}
                """);
        // Declared, so that only the grant is in question: an undeclared one is refused first.
        final Path destinations =
                Files.createDirectories(context.paths().xdg().data().resolve("destinations"));
        Files.writeString(
                destinations.resolve("elsewhere.yaml"),
                """
                name: elsewhere
                label: Elsewhere
                upstream: https://elsewhere.example
                auth_header: Authorization
                """);
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of(
                                "forge",
                                new org.fuin.porelo.vault.VaultEntry("fixture", "oauth-device"),
                                TaskSecrets.GRANT_PREFIX + "forge",
                                org.fuin.porelo.vault.VaultEntry.of("fixture")),
                        "test passphrase".toCharArray());
        assertThat(context.openerAsking(false, sink)).as("the test vault is open").isPresent();
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("work")
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .mode(TaskMode.UNATTENDED)
                                .prompt("work")
                                .minutes(1)
                                .repository("p")
                                .build());
        assertThat(launch.credentialsReady(new PrintingNotices(sink, sink)).isEmpty())
                .as("an authorized non-model grant must remain usable: %s", text)
                .isTrue();
        assertThat(context.paths().hooksDirectory())
                .as("the credential preflight changes no hooks")
                .doesNotExist();
    }

    // Harm: every credential a project names costs the start several key derivations.
    @Test
    void oneCheckOpensTheVaultOnceHoweverManyCredentialsAreNamed() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger opened =
                new java.util.concurrent.atomic.AtomicInteger();
        final byte[] share = new byte[32];
        final PoreloContext context =
                context()
                        .withHostVault(
                                new org.fuin.porelo.app.account.HostVaultAccess() {
                                    @Override
                                    public void keep(final byte[] kept) {
                                        throw new AssertionError("nothing is kept here");
                                    }

                                    @Override
                                    public boolean isOpen() {
                                        return true;
                                    }

                                    @Override
                                    public byte[] share() {
                                        // Asked for at each question, to tell that the vault is
                                        // still open; an opening is one that decrypts it.
                                        if (StackWalker.getInstance()
                                                .walk(
                                                        frames ->
                                                                frames.anyMatch(
                                                                        frame ->
                                                                                "opened"
                                                                                        .equals(
                                                                                                frame
                                                                                                        .getMethodName())))) {
                                            opened.incrementAndGet();
                                        }
                                        return share.clone();
                                    }

                                    @Override
                                    public boolean forget() {
                                        return false;
                                    }
                                });
        final Path destinations =
                Files.createDirectories(context.paths().xdg().data().resolve("destinations"));
        Files.writeString(
                destinations.resolve("elsewhere.yaml"),
                """
                name: elsewhere
                label: Elsewhere
                upstream: https://elsewhere.example
                auth_header: Authorization
                """);
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of(
                                "one", org.fuin.porelo.vault.VaultEntry.of("fixture"),
                                "two", org.fuin.porelo.vault.VaultEntry.of("fixture"),
                                "three", org.fuin.porelo.vault.VaultEntry.of("fixture")),
                        share);
        final LaunchRequest asked =
                request().toBuilder().mode(TaskMode.UNATTENDED).prompt("work").build();
        Files.writeString(
                dir.resolve("project.yml"),
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                credentials: {one: elsewhere, two: elsewhere, three: elsewhere}
                """);
        final TaskLaunch launch = new TaskLaunch(context, asked);

        assertThat(launch.credentialsReady(new PrintingNotices(sink, sink)))
                .as("the agent's own credential is the one missing: %s", text)
                .isPresent();

        assertThat(text.toString()).contains("holds no credential");
        assertThat(opened).hasValue(1);
    }

    @Test
    void anUndeclaredDestinationIsRefusedInTheLaunchsWordsBeforeTheVaultIsAsked() throws Exception {
        // Found on main's legs on 2026-11-10: the earlier check said the vault lacked it, where
        // the launch and CanStart name the undeclared destination.
        final PoreloContext context = context();
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                credentials: {forge: nowhere}
                """);
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("work")
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .mode(TaskMode.UNATTENDED)
                                .prompt("work")
                                .minutes(1)
                                .repository("p")
                                .build());
        assertThat(launch.credentialsReady(new PrintingNotices(sink, sink)).isEmpty())
                .as("%s", text)
                .isFalse();
        assertThat(launch.credentialCheckCode()).isEqualTo(69);
        assertThat(text.toString())
                .contains("the project names credential 'forge' for 'nowhere'")
                .doesNotContain("the vault holds no credential");
    }

    @Test
    void anUngrantedGrantIsRefusedInTheLaunchsWordsAndAskedOfAPerson() throws Exception {
        // Found on main's legs on 2026-11-10: the earlier check refused without raising the
        // question every interface sees.
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                credentials: {forge: elsewhere}
                """);
        final Path destinations =
                Files.createDirectories(context.paths().xdg().data().resolve("destinations"));
        Files.writeString(
                destinations.resolve("elsewhere.yaml"),
                """
                name: elsewhere
                label: Elsewhere
                upstream: https://elsewhere.example
                auth_header: Authorization
                """);
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of(
                                "forge",
                                new org.fuin.porelo.vault.VaultEntry("fixture", "oauth-device")),
                        "test passphrase".toCharArray());
        assertThat(context.openerAsking(false, sink)).as("the test vault is open").isPresent();
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("work")
                                .projectFile(project)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .mode(TaskMode.UNATTENDED)
                                .prompt("work")
                                .minutes(1)
                                .repository("p")
                                .build());
        assertThat(launch.credentialsReady(new PrintingNotices(sink, sink)).isEmpty())
                .as("%s", text)
                .isFalse();
        assertThat(text.toString())
                .contains("credential 'forge': nobody has granted it yet")
                .contains("porelo vault authorize forge");
        assertThat(AuthorizationsNeeded.open(context))
                .as("the refusal is a question every interface sees")
                .anySatisfy(
                        asked ->
                                assertThat(asked)
                                        .containsEntry("credential", "forge")
                                        .containsEntry("state", AuthorizationsNeeded.NEVER));
    }

    @Test
    void repositoryCredentialsAreCheckedBeforeAnyHooks() throws Exception {
        // A repository-added credential must not bypass the early refusal or wait on an unrelated
        // login.
        final PoreloContext context = context();
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final Path checkout = Files.createDirectories(dir.resolve("checkout"));
        Files.writeString(checkout.resolve("porelo.yml"), "credentials: {builds: elsewhere}\n");
        final DefaultProject defaults = new DefaultProject(context);
        defaults.add("https://repo.example.org/shop.git", "shop", checkout.toString());
        final var project = ProjectReader.plain().read(defaults.file());
        final var own =
                RepositoryOwnSettings.of(context, defaults.file(), project.repository("shop"));
        assertThat(own).as("the repository contributes its declared credential").isNotNull();
        new RepositoryAllowance(context).allow("shop", own.asked());
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("work")
                                .projectFile(defaults.file())
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(true)
                                .mode(TaskMode.UNATTENDED)
                                .prompt("work")
                                .minutes(1)
                                .repository("shop")
                                .build());
        assertThat(launch.credentialsReady(new PrintingNotices(sink, sink)).isEmpty())
                .as("a repository-added missing credential refuses in preflight")
                .isFalse();
        assertThat(launch.launch(new PrintingNotices(sink, sink), running -> 0).exitCode())
                .as("the actual launch applies the same credential check")
                .isEqualTo(69);
        assertThat(context.paths().hooksDirectory())
                .as("no hooks precede a repository credential refusal")
                .doesNotExist();
    }

    @Test
    void anUnknownAgentIsAnOrdinaryRefusal() throws Exception {
        // A caller error must not turn into an unexpected failure and exit 70.
        final PoreloContext context = context();
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final TaskLaunch launch = launch(context);
        org.assertj.core.api.Assertions.assertThatCode(
                        () ->
                                assertThat(
                                                launch.launch(
                                                                new PrintingNotices(sink, sink),
                                                                running -> 0)
                                                        .exitCode())
                                        .as("unknown agent is refused with exit 69")
                                        .isEqualTo(69))
                .as("expected agent selection failures must be rendered, not thrown")
                .doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThatCode(
                        () ->
                                assertThat(
                                                launch.credentialsReady(
                                                                new PrintingNotices(sink, sink))
                                                        .isEmpty())
                                        .as("daemon preflight refuses the unknown agent")
                                        .isFalse())
                .as("preflight keeps the same ordinary refusal")
                .doesNotThrowAnyException();
        assertThat(context.paths().hooksDirectory())
                .as("an unknown agent must not change hooks")
                .doesNotExist();
    }

    @Test
    void aMissingRecordedProviderCredentialRefusesWithoutAnInstalledAgent() throws Exception {
        // An absent adapter must not hide a recorded provider credential the resumed task still
        // needs.
        final PoreloContext context = context();
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final TaskLaunch launch = launch(context);
        stoppedTask(context);
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-p-work")));
        final LaunchExisting refused = launch.startExisting(new PrintingNotices(sink, sink), false);
        assertThat(refused).as("the recorded provider credential is missing").isNotNull();
        assertThat(refused.code())
                .as("a missing recorded credential refuses the start")
                .isEqualTo(69);
        assertThat(launch.credentialRefusal())
                .as("the refusal is SignInNeeded, not an adapter installation requirement")
                .isEqualTo(new TaskLaunch.CredentialRefusal(AGENT, false, null));
        assertThat(context.paths().hooksDirectory())
                .as("a missing recorded credential must refuse before hook repair")
                .doesNotExist();
    }

    @Test
    void aStoredRecordedProviderCredentialAllowsResumeWithoutAnInstalledAgent() throws Exception {
        // Removing a host adapter must not strand an existing container whose credential is ready.
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        Files.delete(context.paths().xdg().data().resolve("adapters/" + AGENT + "/adapter"));
        final TaskLaunch launch = launch(context);
        stoppedTask(context);
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-p-work")));
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
        final var opener = context.openerAsking(false, sink);
        assertThat(opener).as("the test vault is open").isPresent();
        new ProviderCredentials(context)
                .store(
                        context.providers().get("provider-a"),
                        ProviderCredentials.Signed.of(
                                ProviderCredentials.API_KEY, "fixture", null, null, Map.of(), null),
                        opener.get());
        assertThat(launch.startExisting(new PrintingNotices(sink, sink), false))
                .as("the stopped task is handled")
                .isNotNull();
        assertThat(machine.lines())
                .as(
                        "a ready recorded credential lets resume reach the existing container: %s",
                        text)
                .anyMatch(line -> line.contains("container inspect"));
        assertThat(launch.credentialRefusal()).as("the model credential is ready").isNull();
    }

    @Test
    void aMissingOtherCredentialNeverWaitsForTheAgentsSignIn() throws Exception {
        // An agent sign-in cannot repair a missing forge or builds credential and must not delay
        // its refusal.
        final PoreloContext context = context();
        final Path project = dir.resolve("project.yml");
        Files.writeString(
                project,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                credentials: {builds: elsewhere}
                """);
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(project)
                        .agentName(AGENT)
                        .providerName("provider-a")
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(TaskMode.UNATTENDED)
                        .prompt("work")
                        .minutes(1)
                        .repository("p")
                        .build();
        final AgentSignInRuns runs =
                new AgentSignInRuns(
                        new AgentSignInRuns.Machine() {
                            @Override
                            public AgentLogin.Result signIn(
                                    String agent,
                                    boolean force,
                                    boolean remote,
                                    java.util.function.Consumer<String> started) {
                                throw new AssertionError("a start must never initiate a sign-in");
                            }

                            @Override
                            public java.util.Optional<String> running(String agent) {
                                return java.util.Optional.of("running");
                            }

                            @Override
                            public AgentSignInRuns.State state(String agent, String provider) {
                                return AgentSignInRuns.State.NOT_SIGNED_IN;
                            }
                        },
                        Duration.ofSeconds(5),
                        Duration.ofMillis(10));
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request,
                        new org.fuin.porelo.app.model.StartSteps(step -> {}),
                        LaunchOptions.builder(request).waitingForSignIn(runs, true).build());
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(2),
                () ->
                        assertThat(
                                        launch.launch(new PrintingNotices(sink, sink), running -> 0)
                                                .exitCode())
                                .as("the other credential refuses without waiting")
                                .isEqualTo(69));
        assertThat(launch.credentialRefusal())
                .as("the other credential is not SignInNeeded")
                .isNull();
        assertThat(dir.resolve("adapter-called"))
                .as("a missing non-model credential must refuse before starting an agent adapter")
                .doesNotExist();
        assertThat(context.paths().hooksDirectory())
                .as("nothing is changed for another missing credential")
                .doesNotExist();
    }

    /** A sign-in at a terminal that is under way for its first looks and stores nothing. */
    private static AgentSignInRuns signingIn() {
        final java.util.concurrent.atomic.AtomicInteger looks =
                new java.util.concurrent.atomic.AtomicInteger();
        return new AgentSignInRuns(
                new AgentSignInRuns.Machine() {
                    @Override
                    public org.fuin.porelo.app.vault.AgentLogin.Result signIn(
                            final String agent,
                            final boolean force,
                            final boolean remote,
                            final java.util.function.Consumer<String> started) {
                        throw new AssertionError("no sign-in is started here");
                    }

                    @Override
                    public java.util.Optional<String> running(final String agent) {
                        return looks.incrementAndGet() > 4
                                ? java.util.Optional.empty()
                                : java.util.Optional.of("porelo-login-1000000000009");
                    }

                    @Override
                    public AgentSignInRuns.State state(final String agent, final String provider) {
                        return AgentSignInRuns.State.NOT_SIGNED_IN;
                    }
                },
                java.time.Duration.ofMinutes(1),
                java.time.Duration.ofMillis(10));
    }

    private TaskLaunch waitingLaunch(final PoreloContext context) throws Exception {
        final LaunchRequest request = request();
        return new TaskLaunch(
                context,
                request,
                new org.fuin.porelo.app.model.StartSteps(step -> {}),
                LaunchOptions.builder(request).waitingForSignIn(signingIn(), true).build());
    }

    @Test
    void aSignInAStoppedTasksReturnWaitsForNamesThatTask() throws Exception {
        // Said of no task, nobody can tell whose return a person keeps waiting.
        final PoreloContext context = context();
        requireStub(context);
        final TaskLaunch launch = waitingLaunch(context);
        stoppedTask(context);
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-p-work")));
        try (StepLines steps = new StepLines()) {
            launch.startExisting(new PrintingNotices(sink, sink), false);

            assertThat(steps.lines())
                    .as("%s", text)
                    .containsSubsequence(StepLines.pair("porelo-p-work", "wait-sign-in", "ok"));
        }
    }

    @Test
    void aSignInANewStartWaitsForNamesItsTaskOnceThatIsKnown() throws Exception {
        final PoreloContext context = context();
        requireStub(context);
        machine.answering("ps", "");
        try (StepLines steps = new StepLines()) {
            waitingLaunch(context).credentialsReady(new PrintingNotices(sink, sink));
            assertThat(steps.lines())
                    .as("nothing is worked out for the name alone")
                    .containsSubsequence(StepLines.pair("-", "wait-sign-in", "ok"));
        }
        final TaskLaunch looked = waitingLaunch(context);
        try (StepLines steps = new StepLines()) {
            assertThat(looked.startExisting(new PrintingNotices(sink, sink), false))
                    .as("no such task yet")
                    .isNull();
            looked.credentialsReady(new PrintingNotices(sink, sink));

            assertThat(steps.lines())
                    .as("%s", text)
                    .containsSubsequence(StepLines.pair("porelo-p_work", "wait-sign-in", "ok"));
        }
    }

    private org.fuin.porelo.vault.VaultFile.Opener opened(final PoreloContext context)
            throws Exception {
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
        return context.openerAsking(false, sink).orElseThrow();
    }

    private static void ended(final PoreloContext context, final boolean renewed) throws Exception {
        ProviderRecords.ended(
                context,
                "provider-a",
                ProviderCredentials.OAUTH,
                renewed,
                "test passphrase".toCharArray());
    }

    /** Harm: a task is built and the agent in it fails on its first request. */
    @Test
    void anEndedSignInRefusesANewStartUntilANewOneIsStored() throws Exception {
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        requireStub(context);
        final var opener = opened(context);
        ended(context, false);
        final TaskLaunch launch = launch(context);

        assertThat(launch.launch(new PrintingNotices(sink, sink), running -> 0).exitCode())
                .as("an ended sign-in: %s", text)
                .isEqualTo(69);

        nothingMade(context, launch);
        assertThat(launch.credentialRefusal())
                .isEqualTo(new TaskLaunch.CredentialRefusal(AGENT, false, null));
        assertThat(text.toString())
                .contains("sign-in for 'provider-a' ended at 2020-01-01T00:00:00Z")
                .contains("'porelo vault login " + AGENT + "'")
                .doesNotContain("vault import");

        new ProviderCredentials(context)
                .store(
                        context.providers().get("provider-a"),
                        ProviderCredentials.Signed.of(
                                ProviderCredentials.OAUTH, "fixture", null, null, Map.of(), null),
                        opener);
        assertThat(launch(context).credentialsReady(new PrintingNotices(sink, sink)))
                .as("the new sign-in lets the same start through: %s", text)
                .isEmpty();
    }

    /** Harm: a person signs in again for a sign-in the broker renews by itself. */
    @Test
    void anEndedSignInThatCanBeRenewedRefusesNothing() throws Exception {
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        requireStub(context);
        opened(context);
        ended(context, true);

        assertThat(launch(context).credentialsReady(new PrintingNotices(sink, sink)))
                .as("%s", text)
                .isEmpty();
    }

    /** Harm: the window asks for a sign-in although a start goes through with the other one. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "oauth,api-key,true",
        "oauth,api-key,false",
        "api-key,oauth,true",
        "api-key,oauth,false"
    })
    void anAgentIsSignedInWhileOneOfItsCredentialsHasNotEnded(
            final String over, final String good, final boolean endedFirst) throws Exception {
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        requireStub(context);
        final var opener = opened(context);
        final char[] passphrase = "test passphrase".toCharArray();
        if (endedFirst) {
            ProviderRecords.ended(context, "provider-a", over, false, passphrase);
            assertThat(signedIn(context)).as("all it holds has ended").isFalse();
        }
        new ProviderCredentials(context)
                .store(
                        context.providers().get("provider-a"),
                        ProviderCredentials.Signed.of(good, "fixture", null, null, Map.of(), null),
                        opener);
        if (!endedFirst) {
            ProviderRecords.ended(context, "provider-a", over, false, passphrase);
        }

        assertThat(signedIn(context)).as("%s ended, %s good", over, good).isTrue();
    }

    private static boolean signedIn(final PoreloContext context) {
        try (var agents = context.agents()) {
            return org.fuin.porelo.app.kernel.HeldSignIn.holds(
                    org.fuin.porelo.app.base.ProviderViews.readable(context).orElseThrow(),
                    AGENT,
                    org.fuin.porelo.app.kernel.SelectedProvider.consider(
                            context.providers(),
                            agents.find(AGENT).orElseThrow().definition(),
                            "provider-a"));
        }
    }

    @Test
    void anEndedSignInRefusesAStoppedTaskBeforeRepairingHooks() throws Exception {
        final PoreloContext context = context().asking(shown -> "test passphrase".toCharArray());
        requireStub(context);
        opened(context);
        ended(context, false);
        final TaskLaunch launch = launch(context);
        stoppedTask(context);
        new TaskProfile(
                        TaskProfile.VERSION,
                        AGENT,
                        TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "provider-a",
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-p-work")));

        final LaunchExisting existing =
                launch.startExisting(new PrintingNotices(sink, sink), false);

        assertThat(existing).as("the stopped task is refused: %s", text).isNotNull();
        assertThat(existing.code()).isEqualTo(69);
        nothingMade(context, launch);
    }
}
