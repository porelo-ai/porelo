package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.PortStandIn;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.project.ToolRepository;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests when a start serves a task its package repositories through a broker of their own. */
class RepositoryWiringTest {

    private final List<String> recorded = new ArrayList<>();

    private final List<String> services = new ArrayList<>();

    private final List<String> traces = new ArrayList<>();

    /** Every command line started or recorded. */
    private final List<List<String>> commands = new ArrayList<>();

    private static final String TOKEN = "porelo_pt_" + "a".repeat(32);

    private static XdgPaths xdg(final Path dir) {
        return XdgPaths.of(
                name ->
                        switch (name) {
                            case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                            case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                            case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                            case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                            default -> null;
                        },
                dir);
    }

    private CredentialWiring wiring(final Path dir) {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg(dir), dir.resolve("bin")),
                        arguments -> 0);
        return new CredentialWiring(
                context,
                new CredentialChoice(context, null, null, null),
                (name, command, environment, phase) -> recorded.add(name),
                "porelo-uc-work",
                8,
                null);
    }

    @Test
    void aProjectThatDeclaresNoRepositoryWithACredentialGetsNoBrokerAndNoPort(
            @TempDir final Path dir) {
        final StringWriter out = new StringWriter();

        final List<PackagesNeed.Resolved> served =
                wiring(dir)
                        .servedRepositories(
                                List.of(
                                        new PackagesNeed.Resolved(
                                                new ToolRepository(
                                                        "maven",
                                                        "public",
                                                        "https://repo.example.org/m/"),
                                                null,
                                                null)),
                                new PrintWriter(out, true));

        assertThat(served).as("no port is held for it").isEmpty();
        assertThat(recorded).as("no helper started").isEmpty();
        assertThat(out.toString()).isEmpty();
    }

    private static final ToolRepository CORP =
            new ToolRepository(
                    "maven", "corp", "https://nexus.corp.example/repository/maven/", null);

    private static Credential nexus() {
        return new Credential(
                "corp-nexus",
                Credential.Instance.at("packages", "https://nexus.corp.example/"),
                null,
                NeedCredentials.PERSON,
                new Credential.Account(null, "builder"),
                "basic",
                java.util.Map.of(),
                java.util.Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    @Test
    void aRepositoryWhoseCredentialTheVaultLacksIsSaidAndNotServed(@TempDir final Path dir) {
        final StringWriter out = new StringWriter();

        final List<PackagesNeed.Resolved> served =
                wiring(dir)
                        .servedRepositories(
                                List.of(new PackagesNeed.Resolved(CORP, nexus(), null)),
                                new PrintWriter(out, true));

        assertThat(served).isEmpty();
        assertThat(recorded).isEmpty();
        assertThat(out.toString())
                .contains(
                        "repository corp none - the credential 'corp-nexus' holds no secret the"
                                + " vault, a variable or a file can give");
    }

    @Test
    void aPasswordTooShortToKeepOutOfAnswersLeavesOnlyItsOwnRepositoryOut(@TempDir final Path dir)
            throws java.io.IOException {
        final Path secret = Files.writeString(dir.resolve("short"), "short-0123");
        final Credential shortOne =
                new Credential(
                        "corp-nexus",
                        Credential.Instance.at("packages", "https://nexus.corp.example/"),
                        null,
                        NeedCredentials.PERSON,
                        new Credential.Account(null, "builder"),
                        "basic",
                        java.util.Map.of(),
                        java.util.Map.of(),
                        Credential.Source.FILE,
                        secret.toString(),
                        null,
                        false);
        final StringWriter out = new StringWriter();

        final List<PackagesNeed.Resolved> served =
                wiring(dir)
                        .servedRepositories(
                                List.of(new PackagesNeed.Resolved(CORP, shortOne, null)),
                                new PrintWriter(out, true));

        assertThat(served)
                .as("said and left out, not handed to a broker that would stop")
                .isEmpty();
        assertThat(recorded).isEmpty();
        assertThat(out.toString())
                .contains("repository corp none - the credential 'corp-nexus' is of kind basic")
                .contains("shorter than 12 characters")
                .doesNotContain("short-0123");
    }

    @Test
    void aRepositoryWhoseCredentialNothingAnswersIsSaidAndNotServed(@TempDir final Path dir) {
        final StringWriter out = new StringWriter();

        final List<PackagesNeed.Resolved> served =
                wiring(dir)
                        .servedRepositories(
                                List.of(
                                        new PackagesNeed.Resolved(
                                                CORP, null, "no credential 'ghost' is declared")),
                                new PrintWriter(out, true));

        assertThat(served).as("the repository is the broker's and cannot be served").isEmpty();
        assertThat(recorded).isEmpty();
        assertThat(out.toString())
                .contains("repository corp none - no credential 'ghost' is declared");
    }

    @Test
    void aRepositoryBrokerThatNeverRecordsItsPidIsNotUpAndIsNotLeftRunning(@TempDir final Path dir)
            throws Exception {

        // Taken as up once its token was there, a repository broker that never recorded its pid
        // was one nothing that cleans up by the pid files found; one that did not come up at all
        // was said, and the start went on without it.
        brokerStarts(dir.resolve("silent"), false);
        brokerStarts(dir.resolve("up"), true);
    }

    @Test
    void theRepositoryBrokerIsToldItsNameAndTheTraceOfTheTasksStart(@TempDir final Path dir)
            throws Exception {
        try (RecordedHere here = new RecordedHere();
                Span start = here.span()) {
            brokerStarts(dir, true);

            assertThat(services).containsExactly("porelo-repositories");
            assertThat(traces).containsExactly(start.trace());
        }
    }

    private void brokerStarts(final Path dir, final boolean recordsItsPid) throws Exception {
        recorded.clear();
        commands.clear();
        final PoreloContext context =
                vaulted(dir).withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.2"));
        final List<ProcessHandle> owned = new ArrayList<>();
        final CredentialWiring held =
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> {
                            recorded.add(name);
                            commands.add(command);
                        },
                        "porelo-uc-work",
                        8,
                        null,
                        builder -> {
                            services.add(
                                    String.valueOf(builder.environment().get("OTEL_SERVICE_NAME")));
                            traces.add(String.valueOf(builder.environment().get("TRACEPARENT")));
                            commands.add(List.copyOf(builder.command()));
                            final Process started = builder.start();
                            owned.add(started.toHandle());
                            return started;
                        });
        final String container = "porelo-uc-work";
        Files.createDirectories(context.paths().tasks().containerState(container));
        final Path helpers = dir.resolve("helpers");
        final Path program = helpers.resolve("porelo");
        Files.createDirectories(helpers);
        Files.writeString(
                program,
                """
                #!/bin/sh
                previous=
                for argument; do
                  [ "$previous" = --token-file ] && printf %s > "$argument"
                  previous=$argument
                done
                """
                                .formatted(TOKEN)
                        + PortStandIn.lines()
                        + HelperStandIn.lines(HelperStandIn.registry(helpers), recordsItsPid),
                StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"));
        final String before = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, program.toString());
        final StringWriter err = new StringWriter();
        try {
            final List<PackagesNeed.Resolved> declared =
                    List.of(new PackagesNeed.Resolved(CORP, nexus(), null));
            final StringWriter out = new StringWriter();
            final int port = freePort();
            Files.writeString(
                    context.paths().tasks().containerState(container).resolve("repository.token"),
                    "of an earlier start");
            if (recordsItsPid) {
                final CredentialWiring.RepositoryPlumbing plumbing =
                        held.startRepositories(
                                declared,
                                container,
                                port,
                                new PrintWriter(out, true),
                                new PrintWriter(err, true));
                final String address =
                        "http://host.containers.internal:" + port + "/" + TOKEN + "/corp/";
                assertThat(plumbing.addresses()).containsExactly(Map.entry("corp", address));
                assertThat(plumbing.environment())
                        .containsExactly(Map.entry("PORELO_REPOSITORY_CORP_URL", address));
                assertThat(out.toString().strip())
                        .as("said by its name, never by its address")
                        .isEqualTo("repository corp as PORELO_REPOSITORY_CORP_URL");
                assertThat(err.toString() + commands + plumbing)
                        .as("the token stands in no line, no command and no text of a record")
                        .doesNotContain(TOKEN);
                assertThat(commands)
                        .allSatisfy(
                                command ->
                                        assertThat(command)
                                                .containsSequence("--port", String.valueOf(port))
                                                .contains("--token-file"));
                assertThat(HelperStandIn.anyRunning(helpers)).as("and runs").isTrue();
            } else {
                assertThatThrownBy(
                                () ->
                                        held.startRepositories(
                                                declared,
                                                container,
                                                port,
                                                new PrintWriter(out, true),
                                                new PrintWriter(err, true)))
                        .as("a broker that does not come up fails the start")
                        .isInstanceOf(CredentialWiring.BrokerDown.class);
                assertThat(err.toString())
                        .contains("the repository broker did not come up")
                        .doesNotContain(TOKEN);
                assertThat(HelperStandIn.anyRunning(helpers))
                        .as("and is ended by its own handle, though it ignores SIGTERM")
                        .isFalse();
            }
            assertThat(HelperStandIn.started(helpers)).as("it was started").isEqualTo(1);
            assertThat(owned).as("told to the start's owned handles").hasSize(1);
            assertThat(recorded).as("recorded for a resume").containsExactly("repository");
        } finally {
            if (before == null) {
                System.clearProperty(PoreloBinary.NAMED);
            } else {
                System.setProperty(PoreloBinary.NAMED, before);
            }
            HelperStandIn.stop(helpers);
            if (org.fuin.porelo.vault.KernelKeyring.available()) {
                new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                        .forget();
            }
        }
    }

    private static int freePort() throws java.io.IOException {
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            return free.getLocalPort();
        }
    }

    /** A context whose vault holds the repository's credential, opened by its passphrase. */
    private static PoreloContext vaulted(final Path dir) throws Exception {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg(dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(shown -> "test-passphrase".toCharArray());
        context.vault()
                .write(
                        java.util.Map.of(
                                nexus().vaultName(),
                                CredentialSecrets.bind(nexus(), "a-test-password-0123")),
                        "test-passphrase".toCharArray());
        // Opened for this command only, as a start's own asking opens it.
        assertThat(context.openerAsking(false, new PrintWriter(new StringWriter(), true)))
                .as("the vault opens")
                .isPresent();
        return context;
    }
}
