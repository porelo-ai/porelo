package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.app.vault.HostGatherRunner;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostGatherPreflightTest {
    @TempDir Path dir;
    private static final String TOKEN = "central-test-credential";
    private final List<Command> commands = new ArrayList<>();
    private int probes;
    private int refuseAt = 1;
    private String response = unauthorized();
    private int probeExit = 128;

    private HostGatherConfig config() {
        return new HostGatherConfig(
                "http://127.0.0.1:3001",
                "acme",
                Path.of("/etc/central.pem"),
                List.of(
                        new HostGatherConfig.Repository(
                                "first", "https://central.example/acme/first.git"),
                        new HostGatherConfig.Repository(
                                "second", "https://other.example/acme/second.git")));
    }

    private CommandResult run(Command command) {
        commands.add(command);
        if (command.arguments().contains("--dry-run")) {
            probes++;
            return probes == refuseAt
                    ? new CommandResult(command, probeExit, "", response)
                    : new CommandResult(command, 0, "", "");
        }
        return new CommandResult(command, 0, "approved\n", "");
    }

    private static String unauthorized() {
        return "fatal: unable to access 'https://central.example/acme/first.git/': The requested"
                + " URL returned error: 401";
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "fatal: unable to access 'https://central.example/acme/first.git/': The requested"
                        + " URL returned error: 401",
                "fatal: Authentication failed for 'https://central.example/acme/first.git/'",
                "fatal: could not read Username for 'https://central.example': terminal prompts"
                        + " disabled"
            })
    void everyWayGitReportsA401IsARefusedToken(String said) throws Exception {
        // Git says a 401 three ways, by what it holds; each is the refused token and its evidence.
        response = said;
        final var failure =
                assertThrows(
                        HostGatherRefusal.class,
                        () ->
                                new HostGatherFlow(this::run, Path.of("/usr/bin/git"), dir)
                                        .transfer(
                                                false,
                                                config(),
                                                List.of(),
                                                new ForgeToken("host-user", "local-fixture"),
                                                new ForgeToken("central-user", TOKEN),
                                                new PrintWriter(new StringWriter()),
                                                new PrintWriter(new StringWriter()),
                                                (r, s) -> {}));
        assertThat(failure.kind())
                .as("the status was observed even when the body failed")
                .isEqualTo(HostGatherRefusal.Kind.CENTRAL_TOKEN_REFUSED);
        assertThat(failure.details())
                .containsEntry("status", 401)
                .containsEntry("forge", "central.example");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void refusedCentralStopsEveryPushBeforeTransfer(int destination) {
        // A bad token on any destination must not leave an earlier repository released.
        refuseAt = destination;
        final var error =
                assertThrows(
                        HostGatherRefusal.class,
                        () ->
                                new HostGatherFlow(this::run, Path.of("/usr/bin/git"), dir)
                                        .transfer(
                                                false,
                                                config(),
                                                List.of(),
                                                new ForgeToken(
                                                        "host-user", "local-test-credential"),
                                                new ForgeToken("central-user", TOKEN),
                                                new PrintWriter(new StringWriter()),
                                                new PrintWriter(new StringWriter()),
                                                (r, s) -> {}));
        assertThat(error.kind())
                .as("HTTP authentication is a typed refusal")
                .isEqualTo(HostGatherRefusal.Kind.CENTRAL_TOKEN_REFUSED);
        assertThat(error.details())
                .as("the refusal carries evidence and honest completion counts")
                .containsEntry("forge", destination == 1 ? "central.example" : "other.example")
                .containsEntry("status", 401)
                .containsEntry("pushed", List.of());
        assertThat(commands)
                .as("preflight cannot clone, push, or invoke a prompt")
                .allMatch(
                        command ->
                                command.arguments().contains("--dry-run")
                                        || command.arguments().contains("init")
                                        || command.arguments().contains("commit"));
    }

    @Test
    void cliNamesTheRefusingForgeAndStatusWithoutLeakingCredentials() {
        // A refusal must not expose a token or trick a person into a credential prompt.
        response = TOKEN + " " + basic() + "\n" + unauthorized();
        final var out = new StringWriter();
        final var err = new StringWriter();
        final int code =
                new HostGatherFlow(this::run, Path.of("/usr/bin/git"), dir)
                        .run(
                                false,
                                config(),
                                List.of(),
                                new ForgeToken("host-user", "local-test-credential"),
                                new ForgeToken("central-user", TOKEN),
                                new PrintWriter(out),
                                new PrintWriter(err));
        assertThat(code).as("central authentication failure is nonzero").isNotZero();
        assertThat(err.toString())
                .as("the refusal names its HTTP evidence")
                .contains("central.example", "401");
        assertThat(err.toString() + out + commands)
                .as("no process diagnostic or secret is rendered")
                .doesNotContain(TOKEN, basic(), "Username", "vault put");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "fatal: unable to access 'https://central.example/': The requested URL returned"
                        + " error: 403",
                "fatal: unable to access 'https://central.example/': The requested URL returned"
                        + " error: 404",
                "fatal: unable to update url base from redirection: asked for: x",
                "fatal: repository 'https://central.example/acme/first.git/' not found",
                ""
            })
    void unusablePreflightCannotAuthorizeATransfer(String reply) {
        // Redirects, missing repositories and silent failures must not authorize a release.
        response = reply;
        final var error =
                assertThrows(
                        HostGatherRefusal.class,
                        () ->
                                new HostGatherFlow(this::run, Path.of("/usr/bin/git"), dir)
                                        .transfer(
                                                false,
                                                config(),
                                                List.of(),
                                                new ForgeToken(
                                                        "host-user", "local-test-credential"),
                                                new ForgeToken("central-user", TOKEN),
                                                new PrintWriter(new StringWriter()),
                                                new PrintWriter(new StringWriter()),
                                                (r, s) -> {}));
        assertThat(error.getMessage())
                .as("the refusal names what was reached, not what Git said")
                .contains("central authentication could not be checked")
                .doesNotContain("redirection", "not found");
        assertThat(commands)
                .as("unproven credentials cannot start a transfer")
                .noneMatch(
                        command ->
                                command.arguments().contains("push")
                                        && !command.arguments().contains("--dry-run"));
    }

    @Test
    void anAnswerWithAStatusNamesItWithoutGitsOwnWords() {
        // The status helps a person find the forge's refusal; nothing else of Git's answer does.
        response =
                "fatal: unable to access 'https://central.example/': The requested URL returned"
                        + " error: 403";
        final var error =
                assertThrows(
                        HostGatherRefusal.class,
                        () ->
                                new HostGatherFlow(this::run, Path.of("/usr/bin/git"), dir)
                                        .transfer(
                                                false,
                                                config(),
                                                List.of(),
                                                new ForgeToken(
                                                        "host-user", "local-test-credential"),
                                                new ForgeToken("central-user", TOKEN),
                                                new PrintWriter(new StringWriter()),
                                                new PrintWriter(new StringWriter()),
                                                (r, s) -> {}));
        assertThat(error.getMessage()).contains("central.example", "(HTTP 403)");
        assertThat(error.kind()).isEqualTo(HostGatherRefusal.Kind.HOST);
    }

    @Test
    void allAuthenticationProbesPrecedeTheFirstPushAndCarryOnlyCentralTrust() {
        // A probe must reach its own endpoint with the central credential and no other one.
        refuseAt = 0;
        final int code =
                new HostGatherFlow(this::run, Path.of("/usr/bin/git"), dir)
                        .run(
                                false,
                                config(),
                                List.of(),
                                new ForgeToken("host-user", "local-test-credential"),
                                new ForgeToken("central-user", TOKEN),
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));
        assertThat(code).as("both authenticated endpoints answered").isZero();
        final var probesSent =
                commands.stream().filter(c -> c.arguments().contains("--dry-run")).toList();
        assertThat(probesSent).hasSize(2);
        assertThat(commands.get(0).arguments()).contains("init");
        assertThat(commands.get(1).arguments()).contains("commit");
        assertThat(commands.indexOf(probesSent.get(1)))
                .as("all destinations are checked before any clone or push")
                .isLessThan(
                        commands.indexOf(
                                commands.stream()
                                        .filter(c -> c.arguments().contains("clone"))
                                        .findFirst()
                                        .orElseThrow()));
        assertThat(probesSent)
                .allSatisfy(
                        command -> {
                            assertThat(command.program()).isEqualTo("/usr/bin/git");
                            assertThat(command.arguments())
                                    .contains(
                                            "push",
                                            "--dry-run",
                                            "--porcelain",
                                            "--",
                                            "credential.helper=",
                                            "http.proxy=",
                                            "http.followRedirects=false",
                                            "http.sslVerify=true")
                                    .noneMatch(arg -> arg.contains(TOKEN) || arg.contains(basic()));
                            assertThat(command.arguments().getLast())
                                    .isEqualTo("HEAD:refs/heads/porelo-gather-check");
                            assertThat(command.inheritsEnvironment()).isFalse();
                            assertThat(command.binaryInput()).isNull();
                            assertThat(command.input()).isNull();
                            assertThat(command.timeout())
                                    .as("a silent endpoint cannot hold the transfer")
                                    .isNotNull();
                            assertThat(command.environment())
                                    .containsEntry("GIT_SSL_CAINFO", "/etc/central.pem")
                                    .containsEntry("GIT_TERMINAL_PROMPT", "0")
                                    .containsEntry("GIT_CONFIG_NOSYSTEM", "1");
                            assertThat(command.environment().toString())
                                    .contains("Authorization: Basic " + basic())
                                    .doesNotContain("local-test-credential");
                        });
        assertThat(
                        probesSent.stream()
                                .map(c -> c.arguments().get(c.arguments().size() - 2))
                                .toList())
                .containsExactly(
                        "https://central.example/acme/first.git",
                        "https://other.example/acme/second.git");
        assertThat(probesSent.get(0).environment().get("GIT_CONFIG_KEY_0"))
                .isEqualTo("http.https://central.example/.extraHeader");
        assertThat(probesSent.get(1).environment().get("GIT_CONFIG_KEY_0"))
                .as("the credential is offered to its own origin only")
                .isEqualTo("http.https://other.example/.extraHeader");
    }

    private HostGatherRefusal transferWith(org.fuin.porelo.core.process.CommandRunner runner) {
        return assertThrows(
                HostGatherRefusal.class,
                () ->
                        new HostGatherFlow(runner, Path.of("/usr/bin/git"), dir)
                                .transfer(
                                        false,
                                        config(),
                                        List.of(),
                                        new ForgeToken("host-user", "local-test-credential"),
                                        new ForgeToken("central-user", TOKEN),
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter()),
                                        (r, s) -> {}));
    }

    @Test
    void aGitThatCannotRunKeepsTheCheckAtExit69() {
        // A missing program is a host problem, not a refused token or a bad forge.
        final var error =
                transferWith(
                        command -> {
                            if (command.arguments().contains("--dry-run"))
                                throw new org.fuin.porelo.core.process.CommandException(
                                        command, new java.io.IOException("none"));
                            return run(command);
                        });
        assertThat(error.code()).isEqualTo(69);
        assertThat(error.getMessage()).contains("central authentication could not be checked");
    }

    @ParameterizedTest
    @ValueSource(strings = {"timeout", "output"})
    void aStoppedOrOversizedCheckSaysItCouldNotBeChecked(String reason) {
        // A time limit or a 16 MiB answer is no authentication verdict, and must read as before.
        final var error =
                transferWith(
                        command -> {
                            if (command.arguments().contains("--dry-run"))
                                throw HostGatherRefusal.host(reason, 1, "Git 16 MiB words");
                            return run(command);
                        });
        assertThat(error.getMessage())
                .contains(
                        "first: central authentication could not be checked at central.example",
                        "no repositories were pushed")
                .doesNotContain("16 MiB");
    }

    @Test
    void aRefusalRedactsATokenInItsOwnText() {
        // The refusal promises never to carry a credential, whatever text it is given.
        final var refusal =
                new HostGatherRefusal(
                        HostGatherRefusal.Kind.PUSH,
                        1,
                        "Git said " + TOKEN + " and Authorization: Basic " + basic() + "\u0007",
                        Map.of());
        final var safe = refusal.redacted(new ForgeToken("central-user", TOKEN), ForgeToken.NONE);
        assertThat(safe.getMessage())
                .doesNotContain(TOKEN, basic())
                .contains("<redacted>", "?")
                .doesNotContain("\u0007");
        assertThat(safe.kind()).isEqualTo(HostGatherRefusal.Kind.PUSH);
        assertThat(safe.code()).isEqualTo(1);
    }

    @Test
    void transferTimeRefusalKeepsEarlierCompletedPushes() {
        // A later token revocation must never pretend an earlier successful write rolled back.
        refuseAt = 0;
        final var error =
                assertThrows(
                        HostGatherRefusal.class,
                        () ->
                                new HostGatherFlow(
                                                command -> {
                                                    if (command.arguments().contains("push")
                                                            && !command.arguments()
                                                                    .contains("--dry-run")
                                                            && command.arguments()
                                                                    .contains(
                                                                            "https://other.example/acme/second.git"))
                                                        return new CommandResult(
                                                                command,
                                                                128,
                                                                "",
                                                                "fatal: unable to access 'https://other.example/acme/second.git/': The requested URL returned error: 401");
                                                    return run(command);
                                                },
                                                Path.of("/usr/bin/git"),
                                                dir)
                                        .transfer(
                                                false,
                                                config(),
                                                List.of(),
                                                new ForgeToken(
                                                        "host-user", "local-test-credential"),
                                                new ForgeToken("central-user", TOKEN),
                                                new PrintWriter(new StringWriter()),
                                                new PrintWriter(new StringWriter()),
                                                (r, s) -> {}));
        assertThat(error.details())
                .as("completed work and the later HTTP refusal survive")
                .containsEntry("pushed", List.of("first"))
                .containsEntry("status", 401)
                .containsEntry("forge", "other.example");
    }

    @Test
    void runnerDeliversPrivateInputWithoutPuttingItInArguments() {
        // Discarding private input would hand a child an empty secret.
        try (var runner =
                new HostGatherRunner(
                        java.time.Duration.ofSeconds(2),
                        () -> true,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)) {
            final var answer =
                    runner.run(
                            Command.of("/usr/bin/cat")
                                    .withChosenEnvironment(Map.of())
                                    .withBinaryInput(
                                            "fixture-input"
                                                    .getBytes(
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8)));
            assertThat(answer.standardOutput())
                    .as("the checked child receives private input")
                    .isEqualTo("fixture-input");
        }
    }

    private static String basic() {
        return Base64.getEncoder()
                .encodeToString(
                        ("central-user:" + TOKEN)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
