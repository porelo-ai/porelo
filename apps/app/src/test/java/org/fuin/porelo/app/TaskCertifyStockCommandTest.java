package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.task.KeyStock;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for {@code porelo task certify --stock}: the person's own agent certifies keys ahead for
 * one purpose of a project, from the console, and {@code --end} drops what is left. And for a task
 * drawn from one, certified anew until an end the person names.
 */
class TaskCertifyStockCommandTest {

    private static final String PURPOSE = "nightly build";

    @TempDir Path dir;

    @RegisterExtension final TestSshAgent agents = new TestSshAgent();

    private PoreloContext context;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @BeforeEach
    void machine() throws Exception {
        keygen("person");
        final Path socket = dir.resolve("agent.sock");
        agents.start(socket);
        final ProcessBuilder add =
                new ProcessBuilder("ssh-add", "-q", dir.resolve("person").toString());
        add.environment().put("SSH_AUTH_SOCK", socket.toString());
        assertThat(
                        add.redirectErrorStream(true)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .start()
                                .waitFor())
                .isZero();
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir.resolve("home")),
                                        dir.resolve("bin")),
                                args -> 0,
                                name -> "SSH_AUTH_SOCK".equals(name) ? socket.toString() : null)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        PlacedFixture.place(
                context,
                "demo",
                "project:\n  name: demo\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  app:\n    upstream: \"https://forge.example.org/team/app.git\"\n",
                PlacedFixture.key("alice", personKey()));
        context.vault().write(Map.of(), "passphrase".toCharArray());
        context.requireOpener(() -> Optional.of("passphrase".toCharArray()));
    }

    @Test
    void aProjectOfNoOrganizationFillsItsStockWithThePersonsCard() throws Exception {
        final Path file = context.paths().projects().defaultProjectFile("own");
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(
                file,
                "project:\n  name: own\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n");
        final String[] stock = {
            "--stock",
            "own",
            "--for",
            PURPOSE,
            "--count",
            "1",
            "--until",
            Instant.now().plus(Duration.ofDays(2)).toString(),
            "--whole-project"
        };

        assertThat(run(stock)).as(err.toString()).isEqualTo(65);
        assertThat(err.toString()).contains("porelo identity create");
        assertThat(KeyStock.of(context).left("own", PURPOSE)).isEmpty();

        final java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        new org.fuin.porelo.app.account.IdentityStore(context)
                .keep(
                        org.fuin.porelo.vault.PersonCard.write(
                                "alice",
                                "Alice",
                                "",
                                new org.fuin.porelo.vault.SigningKey(
                                        java.util.Base64.getDecoder()
                                                .decode(
                                                        org.fuin.porelo.vault.OpenSshPrivateKey
                                                                .seedBase64(
                                                                        java.nio.file.Files
                                                                                .readString(
                                                                                        dir.resolve(
                                                                                                "person")))),
                                        "person"),
                                today,
                                today.plusDays(30),
                                null));
        assertThat(run(stock)).as(err.toString()).isZero();
        assertThat(KeyStock.of(context).left("own", PURPOSE)).hasSize(1);
    }

    @Test
    void theCommandFillsAStockForThisMachineAndEndsItWithEnd() {
        final String until = Instant.now().plus(Duration.ofDays(2)).toString();

        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "2",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .as(err.toString())
                .isZero();

        assertThat(out.toString()).contains("2 certified keys left").contains("ahead-");
        final List<KeyStock.Left> left = KeyStock.of(context).left("demo", PURPOSE);
        assertThat(left).hasSize(2);
        assertThat(out.toString()).contains(left.get(0).name() + " until " + left.get(0).until());

        out.getBuffer().setLength(0);
        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "2",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .as("the same count adds none")
                .isZero();
        assertThat(KeyStock.of(context).left("demo", PURPOSE)).isEqualTo(left);

        assertThat(run("--stock", "demo", "--for", PURPOSE, "--end")).as(err.toString()).isZero();
        assertThat(KeyStock.of(context).left("demo", PURPOSE)).isEmpty();
    }

    @Test
    void withTheVaultShutFillingRefusesAndEndingStillWorks() {
        final String until = Instant.now().plus(Duration.ofDays(2)).toString();
        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .isZero();
        context.vaultSession().forgetAll();

        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "2",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .isEqualTo(66);
        assertThat(err.toString()).contains("the vault is shut");
        assertThat(KeyStock.of(context).left("demo", PURPOSE)).hasSize(1);
        assertThat(run("--stock", "demo", "--for", PURPOSE, "--end")).isZero();
        assertThat(KeyStock.of(context).left("demo", PURPOSE)).isEmpty();
    }

    @Test
    void optionsThatDoNotFitAStockAreRefusedBeforeAnythingIsMade() {
        final String until = Instant.now().plus(Duration.ofDays(2)).toString();
        final List<List<String>> refused =
                List.of(
                        List.of("--stock", "demo", "fix", "--for", PURPOSE, "--end"),
                        List.of("--stock", "demo", "--count", "1", "--until", until),
                        List.of("--stock", "demo", "--for", "", "--count", "1", "--until", until),
                        List.of(
                                "--stock",
                                "demo",
                                "--for",
                                "a".repeat(201),
                                "--count",
                                "1",
                                "--until",
                                until),
                        List.of("--stock", "demo", "--for", PURPOSE, "--until", until),
                        List.of("--stock", "demo", "--for", PURPOSE, "--count", "1"),
                        List.of(
                                "--stock", "demo", "--for", PURPOSE, "--count", "0", "--until",
                                until),
                        List.of(
                                "--stock", "demo", "--for", PURPOSE, "--count", "1", "--until",
                                "soon"),
                        List.of("--stock", "a,root", "--for", PURPOSE, "--end"),
                        List.of("--stock", "demo", "--for", PURPOSE, "--end", "--count", "1"),
                        List.of("--stock", "demo", "--project", "demo", "--for", PURPOSE, "--end"),
                        List.of(
                                "--stock", "default", "--host", "a@h", "--for", PURPOSE, "--count",
                                "1", "--until", until),
                        List.of("--for", PURPOSE),
                        List.of(
                                "--stock", "demo", "--for", PURPOSE, "--count", "1", "--until",
                                until),
                        List.of(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "web"),
                        List.of(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "App"),
                        List.of(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "app",
                                "--repository",
                                "app"),
                        List.of(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--end",
                                "--repository",
                                "app"),
                        List.of("--stock", "demo", "--for", PURPOSE, "--end", "--whole-project"),
                        List.of("fix", "--repository", "app"),
                        List.of());
        for (final List<String> given : refused) {
            err.getBuffer().setLength(0);
            assertThat(run(given.toArray(String[]::new))).as(String.join(" ", given)).isEqualTo(64);
            assertThat(err.toString()).as(String.join(" ", given)).startsWith("porelo: ");
        }
        assertThat(KeyStock.of(context).left("demo", PURPOSE)).isEmpty();
    }

    // Harm: a task gets more time than the person gave it, or loses what its key was released for.
    @Test
    void aTaskIsCertifiedAnewUntilTheEndNamedAndKeepsItsReleaseAndThatItIsMeantToEnd()
            throws Exception {
        final org.fuin.porelo.app.certify.KeyRelease release =
                new org.fuin.porelo.app.certify.KeyRelease(
                        PURPOSE, "the rework", List.of("app"), false);
        final Path state = releasedTask(release);
        final Instant end =
                Instant.now()
                        .plus(Duration.ofHours(8))
                        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

        assertThat(run("fix", "--project", "demo", "--until", end.toString()))
                .as(err.toString())
                .isZero();

        assertThat(out.toString()).startsWith("certified fix until " + end + ", by ssh-ed25519 ");
        final org.fuin.porelo.vault.SshCertificate renewed = certificate();
        assertThat(renewed.validBefore()).isEqualTo(end);
        assertThat(org.fuin.porelo.app.certify.KeyRelease.of(renewed)).contains(release);
        assertThat(TaskState.certifiedUntil(state)).isEqualTo(end.toString());
        assertThat(TaskState.meantToEnd(state)).as("meant to end").isTrue();

        assertThat(run("fix", "--project", "demo")).as(err.toString()).isZero();
        assertThat(certificate().validBefore()).isAfter(Instant.now().plus(Duration.ofDays(6)));
        assertThat(org.fuin.porelo.app.certify.KeyRelease.of(certificate()))
                .as("an ordinary one")
                .isEmpty();
        assertThat(TaskState.meantToEnd(state)).as("an ordinary one").isFalse();
    }

    // Harm: a certificate longer than the account allows, or one signed on a host's word.
    @Test
    void anEndPastOrTooLateOrNoTimeCertifiesNoTask() throws Exception {
        releasedTask(
                new org.fuin.porelo.app.certify.KeyRelease(PURPOSE, "", List.of("app"), false));
        final String before = certificate().line();
        final String fine = Instant.now().plus(Duration.ofHours(8)).toString();
        for (final List<String> given :
                List.of(
                        List.of("--until", "soon"),
                        List.of("--until", Instant.now().minusSeconds(60).toString()),
                        List.of("--until", Instant.now().plus(Duration.ofDays(8)).toString()),
                        List.of("--until", fine, "--host", "a@h"),
                        List.of("--until", fine, "--certify-stdin"))) {
            err.getBuffer().setLength(0);
            final List<String> args = new java.util.ArrayList<>(List.of("fix", "-p", "demo"));
            args.addAll(given);
            assertThat(run(args.toArray(String[]::new))).as(String.join(" ", given)).isEqualTo(64);
            assertThat(err.toString())
                    .as(String.join(" ", given))
                    .startsWith("porelo: --until ")
                    .hasLineCount(1);
        }
        assertThat(certificate().line()).isEqualTo(before);
    }

    // Harm: the window offers a week more to a task that was meant to end.
    @Test
    void aCertificateThatCouldNotBeKeptLeavesTheTaskMeantToEnd() throws Exception {
        final Path state =
                releasedTask(
                        new org.fuin.porelo.app.certify.KeyRelease(
                                PURPOSE, "", List.of("app"), false));
        final String before = certificate().line();
        final Path vault = context.paths().vault().vaultFile().getParent();
        final var open = Files.getPosixFilePermissions(vault);
        Files.setPosixFilePermissions(
                vault, java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        try {
            assertThat(
                            run(
                                    "fix",
                                    "--project",
                                    "demo",
                                    "--until",
                                    Instant.now().plus(Duration.ofHours(8)).toString()))
                    .as(err.toString())
                    .isEqualTo(70);
        } finally {
            Files.setPosixFilePermissions(vault, open);
        }

        assertThat(certificate().line()).isEqualTo(before);
        assertThat(TaskState.meantToEnd(state)).isTrue();
    }

    private org.fuin.porelo.vault.SshCertificate certificate() {
        return org.fuin.porelo.vault.SshCertificate.read(
                new TaskSecrets(context).signing("porelo-demo_fix").orElseThrow().certificate());
    }

    /** A task whose key was certified for an hour with a release, meant to end with it. */
    private Path releasedTask(final org.fuin.porelo.app.certify.KeyRelease release)
            throws Exception {
        final String container = "porelo-demo_fix";
        final String id = "a".repeat(64);
        TaskIdentityFixture.running(context.paths(), container, "demo", "fix", id);
        final org.fuin.porelo.vault.SigningKey key =
                org.fuin.porelo.vault.SigningKey.generate("porelo task fix");
        final String[] fields = key.authorizedKeysLine().split(" ");
        final Instant end =
                Instant.now()
                        .plus(Duration.ofHours(1))
                        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        final String line =
                new org.fuin.porelo.app.certify.AgentCertifier(
                                personKey(), dir.resolve("agent.sock"), context.limits(), release)
                        .certify(
                                fields[0] + " " + fields[1],
                                "task:demo:fix",
                                "porelo task fix by alice",
                                end);
        assertThat(
                        new TaskSecrets(context)
                                .keepSigning(
                                        container, new TaskSecrets.Signing(key.seedBase64(), line)))
                .isEmpty();
        final Path state = context.paths().tasks().containerState(container);
        TaskState.certifiedUntil(state, end);
        TaskState.meantToEnd(state, end);
        return state;
    }

    // Harm: keys signed without the person reading what they may start would release work the
    // person never saw.
    @Test
    void itSaysWhatTheKeysMayStartBeforeItSignsAndSignsThatRelease() {
        final Instant end = Instant.now().plus(Duration.ofDays(2));
        final String until = end.toString();

        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "2",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .as(err.toString())
                .isZero();

        final String stamp =
                java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
                        .withZone(java.time.ZoneOffset.UTC)
                        .format(end);
        assertThat(out.toString())
                .startsWith(
                        "The keys signed now may start at most 2 tasks for \"nightly build\""
                                + " until "
                                + stamp
                                + " UTC, in app."
                                + System.lineSeparator());
        assertThat(KeyStock.of(context).left("demo", PURPOSE))
                .hasSize(2)
                .allSatisfy(
                        left ->
                                assertThat(left.cover())
                                        .isEqualTo(
                                                new KeyStock.Cover.Released(
                                                        new org.fuin.porelo.app.certify.KeyRelease(
                                                                PURPOSE,
                                                                "",
                                                                List.of("app"),
                                                                false))));

        out.getBuffer().setLength(0);
        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "2",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .isZero();
        assertThat(out.toString())
                .as("nothing is signed, so nothing is said")
                .doesNotContain("The keys");
    }

    @Test
    void withWholeProjectTheKeysMayReadEveryRepositoryAndTheSentenceSaysSo() {
        final String until = Instant.now().plus(Duration.ofDays(2)).toString();

        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--whole-project"))
                .as(err.toString())
                .isZero();

        assertThat(out.toString().lines().findFirst().orElseThrow())
                .startsWith("The keys signed now may start at most 1 task for \"nightly build\"")
                .endsWith(" UTC and may read the whole project.");
        assertThat(
                        KeyStock.of(context)
                                .left("demo", PURPOSE)
                                .get(0)
                                .cover()
                                .covers(KeyStock.Need.WHOLE_PROJECT))
                .isTrue();
        assertThat(
                        KeyStock.of(context)
                                .left("demo", PURPOSE)
                                .get(0)
                                .cover()
                                .covers(KeyStock.Need.of("app")))
                .as("reading the whole project lets no task work on a repository")
                .isFalse();
    }

    @Test
    void aRepositoryTheProjectDoesNotHaveIsNamedAndARepositoryNamedTwiceIsRefusedByTheRelease() {
        final String until = Instant.now().plus(Duration.ofDays(2)).toString();

        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "web"))
                .isEqualTo(64);
        assertThat(err.toString()).contains("project demo has no repository web; it has demo, app");
        err.getBuffer().setLength(0);
        assertThat(
                        run(
                                "--stock",
                                "demo",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "app",
                                "--repository",
                                "app"))
                .isEqualTo(64);
        assertThat(err.toString()).isEqualTo("porelo: release: a repository is named twice\n");
        err.getBuffer().setLength(0);
        assertThat(run("--stock", "demo", "--for", PURPOSE, "--count", "1", "--until", until))
                .isEqualTo(64);
        assertThat(err.toString()).contains("--repository").contains("--whole-project");
    }

    @Test
    void aProjectThisMachineDoesNotHaveIsNamedAndNothingIsMade() {
        final String until = Instant.now().plus(Duration.ofDays(2)).toString();

        assertThat(
                        run(
                                "--stock",
                                "nope",
                                "--for",
                                PURPOSE,
                                "--count",
                                "1",
                                "--until",
                                until,
                                "--repository",
                                "app"))
                .isEqualTo(66);
        assertThat(err.toString()).contains("there is no project nope here");
    }

    private int run(String... arguments) {
        final CommandLine cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(out, true));
        cli.setErr(new PrintWriter(err, true));
        final String[] all = new String[arguments.length + 2];
        all[0] = "task";
        all[1] = "certify";
        System.arraycopy(arguments, 0, all, 2, arguments.length);
        return cli.execute(all);
    }

    private String personKey() throws Exception {
        final String[] fields = Files.readString(dir.resolve("person.pub")).strip().split(" ");
        return fields[0] + " " + fields[1];
    }

    private void keygen(String name) throws Exception {
        assertThat(
                        new ProcessBuilder(
                                        "ssh-keygen",
                                        "-q",
                                        "-t",
                                        "ed25519",
                                        "-N",
                                        "",
                                        "-C",
                                        name,
                                        "-f",
                                        dir.resolve(name).toString())
                                .redirectErrorStream(true)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .start()
                                .waitFor())
                .isZero();
    }
}
