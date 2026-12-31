package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A start that gives a task whose container is up more work. Harm: its agent is started once more
 * only to fail at its first request, and what its last run left is gone.
 */
class RunAgainCredentialTest extends TaskRunCommandSupport {

    private static final String CONTAINER = "porelo-uc-shell";

    private static final char[] PASSPHRASE = "test passphrase".toCharArray();

    @ParameterizedTest
    @CsvSource({"ended, go on", "ended,", "missing, go on"})
    void itsAgentRunsAgainOnlyOnceThereIsANewSignIn(
            final String how, final String prompt, @TempDir final Path dir) throws IOException {
        final PoreloContext context = upWithItsRunEnded(dir);
        if ("ended".equals(how)) {
            ProviderRecords.ended(context, "preview", ProviderCredentials.OAUTH, false, PASSPHRASE);
        }
        unsettled(context);
        Files.writeString(RunLimit.exitFile(shellState(context), "aaaa"), "0\n");
        final Map<String, String> before = files(context);
        final PrintWriter said = new PrintWriter(err);
        final TaskLaunch launch = rerunLaunch(context, dir, prompt);

        final LaunchExisting refused = launch.startExisting(new PrintedNotices(said, said), false);

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).as("said: %s", err).isEqualTo(StartRefusal.SIGN_IN_NEEDED);
        assertThat(refused.code()).isEqualTo(69);
        assertThat(launch.credentialRefusal())
                .as("what the daemon answers as SignInNeeded")
                .isEqualTo(new TaskLaunch.CredentialRefusal("preview", false, null));
        assertThat(err.toString()).contains("'preview'");
        assertThat(files(context)).as("the task's own files").isEqualTo(before);
        if ("ended".equals(how)) {
            assertThat(err.toString())
                    .as("the command whose sign-in the running broker takes")
                    .contains("'porelo vault put preview --type oauth'")
                    .doesNotContain("vault login");
        }

        signInAnew(context, false);
        final LaunchExisting again =
                rerunLaunch(context, dir, prompt)
                        .startExisting(new PrintedNotices(said, said), false);

        assertThat(again).isNotNull();
        assertThat(again.action()).as("said: %s", err).isEqualTo(TaskLaunch.RERUN);
        assertThat(runner.lines())
                .as("its container is the one that was up all the time")
                .noneMatch(line -> line.startsWith("podman stop") || line.contains(" start "));
    }

    /** Harm: the window signs the person in, and the start it held back is refused all the same. */
    @Test
    void aStartThatWaitsForTheRunningSignInGoesOnOnceItStoredOne(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = upWithItsRunEnded(dir);
        ProviderRecords.ended(context, "preview", ProviderCredentials.OAUTH, false, PASSPHRASE);
        final LaunchRequest request = rerunRequest(dir, "go on");
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(request)
                                .waitingForSignIn(storingWhileAwaited(context, false), true)
                                .build());
        final PrintWriter said = new PrintWriter(err);

        final LaunchExisting started = launch.startExisting(new PrintedNotices(said, said), false);

        assertThat(started).isNotNull();
        assertThat(started.action()).as("said: %s", err).isEqualTo(TaskLaunch.RERUN);
        assertThat(launch.credentialRefusal()).isNull();
        assertThat(
                        new ProviderCredentials(context)
                                .held(
                                        context.providers().get("preview"),
                                        ProviderCredentials.OAUTH,
                                        List.of())
                                .orElseThrow()
                                .view()
                                .value())
                .as("the start waited until the sign-in was stored")
                .isEqualTo("marker");
    }

    /** Harm: the agent starts and fails at its first request, whose broker refuses the sign-in. */
    @Test
    void aSignInTheRunningBrokerDoesNotTakeRefusesTheStartThatWaitedForIt(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = upWithItsRunEnded(dir);
        ProviderRecords.ended(context, "preview", ProviderCredentials.OAUTH, false, PASSPHRASE);
        unsettled(context);
        Files.writeString(RunLimit.exitFile(shellState(context), "aaaa"), "0\n");
        final Map<String, String> before = files(context);
        final LaunchRequest request = rerunRequest(dir, "go on");
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(request)
                                .waitingForSignIn(storingWhileAwaited(context, true), true)
                                .build());
        final PrintWriter said = new PrintWriter(err);

        final LaunchExisting refused = launch.startExisting(new PrintedNotices(said, said), false);

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).as("said: %s", err).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(launch.credentialRefusal())
                .as("the daemon would ask for the sign-in that was just made")
                .isNull();
        assertThat(err.toString())
                .contains("porelo task stop", "porelo task start")
                .doesNotContain("marker");
        assertThat(files(context)).as("the task's own files").isEqualTo(before);
    }

    /** Harm: an agent that takes no credential is told to sign in and never runs again. */
    @Test
    void anAgentWhoseProviderNamesNoTokenVariableRunsAgain(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = upWithItsRunEnded(dir);
        withoutBroker(context);
        final PrintWriter said = new PrintWriter(err);

        final LaunchExisting again =
                rerunLaunch(context, dir, "go on")
                        .startExisting(new PrintedNotices(said, said), false);

        assertThat(again).isNotNull();
        assertThat(again.action()).as("said: %s", err).isEqualTo(TaskLaunch.RERUN);
    }

    /** Harm: a sign-in made as told, and the agent runs without a token all the same. */
    @Test
    void aTaskStartedWithoutACredentialIsSentToANewTaskEvenOnceOneIsStored(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = upWithItsRunEnded(dir);
        withoutBroker(context);
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                "token_env: { _default: PREVIEW_TOKEN }\n",
                StandardOpenOption.APPEND);
        signInAnew(context, false);
        final PrintWriter said = new PrintWriter(err);
        final TaskLaunch launch = rerunLaunch(context, dir, "go on");

        final LaunchExisting refused = launch.startExisting(new PrintedNotices(said, said), false);

        assertThat(refused).isNotNull();
        assertThat(refused.reason()).as("said: %s", err).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(launch.credentialRefusal()).as("no sign-in helps").isNull();
        assertThat(err.toString()).contains("new task").doesNotContain("vault login", "vault put");
    }

    private void withoutBroker(final PoreloContext context) throws IOException {
        final Path state = shellState(context);
        new TaskHelpers(
                        TaskHelpers.readFrom(state).helpers().stream()
                                .filter(helper -> !"vault".equals(helper.name()))
                                .toList())
                .writeTo(state);
    }

    /** A sign-in of the agent that is under way for a few looks and then stored its token. */
    private static AgentSignInRuns storingWhileAwaited(
            final PoreloContext context, final boolean renewed) {
        final AtomicInteger looks = new AtomicInteger();
        return new AgentSignInRuns(
                new AgentSignInRuns.Machine() {
                    @Override
                    public AgentLogin.Result signIn(
                            final String agent,
                            final boolean force,
                            final boolean remote,
                            final Consumer<String> started) {
                        throw new AssertionError("no sign-in is started here");
                    }

                    @Override
                    public Optional<String> running(final String agent) {
                        final int look = looks.incrementAndGet();
                        if (look == 3) {
                            try {
                                signInAnew(context, renewed);
                            } catch (final IOException ex) {
                                throw new UncheckedIOException(ex);
                            }
                        }
                        return look < 3 ? Optional.of("porelo-login-1") : Optional.empty();
                    }

                    @Override
                    public AgentSignInRuns.State state(final String agent, final String provider) {
                        return AgentSignInRuns.State.NOT_SIGNED_IN;
                    }
                },
                Duration.ofMinutes(1),
                Duration.ofMillis(10));
    }

    private static void signInAnew(final PoreloContext context, final boolean renewed)
            throws IOException {
        new ProviderCredentials(context)
                .store(
                        context.providers().get("preview"),
                        ProviderCredentials.Signed.of(
                                ProviderCredentials.OAUTH,
                                "marker",
                                renewed ? "marker-refresh" : null,
                                null,
                                renewed
                                        ? Map.of(
                                                ProviderCredentials.TOKEN_URL,
                                                "https://provider.example.org/token",
                                                ProviderCredentials.CLIENT_ID,
                                                "client")
                                        : Map.of(),
                                null),
                        VaultFile.Opener.passphrase(PASSPHRASE.clone()));
    }

    /** The preview agent's task, up, its last run ended, its broker started with a sign-in. */
    private PoreloContext upWithItsRunEnded(final Path dir) throws IOException {
        final PoreloContext context =
                endedRunContext(dir, true, "login:\n  arguments: [login]\n")
                        .asking(prompt -> PASSPHRASE.clone());
        existing(RUNNING_SHELL);
        projectFile(dir, MINIMAL);
        recordedTasks(context);
        final Path state = shellState(context);
        new TaskProfile(
                        TaskProfile.VERSION,
                        "preview",
                        TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        "preview",
                        null,
                        null,
                        0)
                .writeTo(state);
        final List<TaskHelpers.Helper> helpers =
                new ArrayList<>(TaskHelpers.readFrom(state).helpers());
        helpers.add(
                new TaskHelpers.Helper(
                        "vault",
                        List.of(
                                "porelo",
                                "vault",
                                "serve",
                                "--credential",
                                "credential/preview-oauth"),
                        Map.of(),
                        TaskHelpers.BEFORE));
        new TaskHelpers(helpers).writeTo(state);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), PASSPHRASE.clone());
        // Open for this process alone: a start that asks would leave a key in the kernel.
        assertThat(context.openerAsking(false, new PrintWriter(err))).isPresent();
        return context;
    }

    /** What stands in the task's own folders and its work record, by file. */
    private static Map<String, String> files(final PoreloContext context) throws IOException {
        final Map<String, String> all = new TreeMap<>();
        for (final Path root :
                List.of(
                        shellState(context),
                        context.paths().tasks().taskRecord(CONTAINER),
                        context.paths().tasks().workRecord(CONTAINER))) {
            try (var found = Files.walk(root)) {
                for (final Path file : found.filter(Files::isRegularFile).toList()) {
                    all.put(file.toString(), Files.readString(file));
                }
            }
        }
        return all;
    }
}
