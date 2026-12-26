package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.certify.OrganizationHostPin;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.vault.SshCertificate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link RemoteStart}: the host asks, the person's own agent certifies, and only the
 * certificate goes back over the start's connection. A request shown instead of answered leaves the
 * host waiting for ever, so each test has a limit.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RemoteStartTest {

    @TempDir Path dir;

    @RegisterExtension final TestSshAgent agents = new TestSshAgent();

    private Path socket;

    private String person;

    @BeforeEach
    void agentHoldingThePersonsKey() throws Exception {
        person = keygen("person");
        keygen("task");
        socket = dir.resolve("agent.sock");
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
    }

    @Test
    void theHostsRequestIsCertifiedByTheAgentAndTheRestOfItsOutputShown() throws Exception {
        final Path host = host(principalLine("task:uc:fix", Instant.now().plusSeconds(3600)));
        final StringWriter out = new StringWriter();

        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .run(
                                List.of("task", "run", "fix", "--project", "it's"),
                                "uc",
                                "fix",
                                new PrintWriter(out),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isZero();
        assertThat(out.toString()).contains("started fix").doesNotContain("certify");
        final SshCertificate certificate =
                SshCertificate.read(Files.readString(dir.resolve("answered")).strip());
        assertThat(certificate.signer()).isEqualTo(person);
        assertThat(certificate.principals()).containsExactly("task:uc:fix");
        assertThat(Files.readString(dir.resolve("command")))
                .as("each argument quoted for the host's shell")
                .isEqualTo("porelo 'task' 'run' 'fix' '--project' 'it'\\''s'\n");
    }

    @Test
    void aRequestForAnotherTaskOrLongerThanAWeekIsNotCertified() throws Exception {
        // A host asking for another project's task, or naming no certifier so that the agent's
        // first key signs, would get a certificate the person never meant to give.
        final Instant hour = Instant.now().plusSeconds(3600);
        for (final String line :
                List.of(
                        principalLine("task:uc:other", hour),
                        principalLine("task:prod:fix", hour),
                        principalLine("task:uc:fix", Instant.now().plusSeconds(30L * 24 * 3600)),
                        principalLine("task:uc:fix", hour).replace("[\"" + person + "\"]", "[]"),
                        principalLine("task:uc:fix", hour)
                                .replace(
                                        "[\"" + person + "\"]",
                                        "[\"" + person + "\",\"ssh-rsa AAAA\"]"))) {
            Files.deleteIfExists(dir.resolve("answered"));
            final StringWriter err = new StringWriter();
            final int code =
                    new RemoteStart(List.of(host(line).toString()), socket)
                            .run(
                                    List.of("task", "run", "fix"),
                                    "uc",
                                    "fix",
                                    new PrintWriter(new StringWriter()),
                                    new PrintWriter(err));

            assertThat(code).as(line).isEqualTo(65);
            assertThat(Files.readString(dir.resolve("answered")).strip())
                    .as("nothing certified")
                    .isEmpty();
            assertThat(err.toString()).contains("not certified");
        }
    }

    @Test
    void theHostsOutputReachesTheTerminalWithoutItsControlsAndCutToALine() throws Exception {
        // What the host prints is the host's: an escape sequence printed raw writes the person's
        // clipboard, and a line that never ends would take this machine's memory.
        final Path script = dir.resolve("ssh");
        Files.writeString(
                script,
                "#!/bin/sh\n"
                        + "printf 'a\\033]52;c;ZWNobyBwd25lZA==\\007b\\n'\n"
                        + "printf 'c\\033[2Jd\\n' >&2\n"
                        + "head -c 100000 /dev/zero | tr '\\0' x\n"
                        + "printf '\\nend\\n'\n");
        script.toFile().setExecutable(true);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        final int code =
                new RemoteStart(List.of(script.toString()), socket)
                        .run(
                                List.of("task", "run", "fix"),
                                "uc",
                                "fix",
                                new PrintWriter(out),
                                new PrintWriter(err));

        assertThat(code).isZero();
        assertThat(out.toString() + err.toString())
                .doesNotContain("\u001b")
                .doesNotContain("\u0007");
        assertThat(out.toString().lines().toList())
                .contains("a?]52;c;ZWNobyBwd25lZA==?b", "end")
                .anyMatch(line -> line.length() == 16 * 1024 && line.matches("x+"));
        assertThat(err.toString()).contains("c?[2Jd");
    }

    @Test
    void theClockSlackOnTheHostsAskedEndIsTheSameAtEveryMachinesFactor() throws Exception {
        // The host checks with its own five minutes, whatever this account's factors are.
        for (final String machines : List.of("0.1", "10")) {
            final org.fuin.porelo.wire.LimitFactors limits =
                    org.fuin.porelo.wire.LimitFactors.parse("machines=" + machines);
            final java.time.Duration week = TaskCertification.DEFAULT_VALIDITY;
            for (final long minutes : List.of(4L, 6L)) {
                Files.deleteIfExists(dir.resolve("answered"));
                final Instant end = Instant.now().plus(week).plusSeconds(minutes * 60);
                final int code =
                        new RemoteStart(
                                        List.of(host(principalLine("task:uc:fix", end)).toString()),
                                        socket,
                                        null,
                                        week,
                                        limits)
                                .run(
                                        List.of("task", "run", "fix"),
                                        "uc",
                                        "fix",
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter()));
                assertThat(code)
                        .as("%d minutes past the week at machines %s", minutes, machines)
                        .isEqualTo(minutes == 4 ? 0 : 65);
            }
        }
    }

    @Test
    void aProjectThatIsNoProjectsNameCertifiesNothing() throws Exception {
        // ssh-keygen takes a comma in a principal as a second principal: "a,root" asked for and
        // matched as given would certify the task's key as root.
        final Path host = host(principalLine("task:a,root:fix", Instant.now().plusSeconds(3600)));
        final StringWriter err = new StringWriter();

        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .run(
                                List.of("task", "run", "fix"),
                                "a,root",
                                "fix",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(code).isEqualTo(65);
        assertThat(Files.readString(dir.resolve("answered")).strip()).isEmpty();
    }

    @Test
    void anEndAlreadyPastIsRefusedBeforeTheAgentIsAsked() throws Exception {
        // An end before year one would be written for ssh-keygen as a year far ahead.
        for (final Instant end :
                List.of(Instant.parse("-9998-12-31T23:59:59Z"), Instant.now().minusSeconds(60))) {
            Files.deleteIfExists(dir.resolve("answered"));
            final StringWriter err = new StringWriter();

            final int code =
                    new RemoteStart(
                                    List.of(host(principalLine("task:uc:fix", end)).toString()),
                                    socket)
                            .run(
                                    List.of("task", "run", "fix"),
                                    "uc",
                                    "fix",
                                    new PrintWriter(new StringWriter()),
                                    new PrintWriter(err));

            assertThat(code).as(end.toString()).isEqualTo(65);
            assertThat(err.toString()).as(end.toString()).contains("an end already past");
        }
    }

    @Test
    void aTaskThatIsNoTasksNameCertifiesNothing() throws Exception {
        // As for the project: "fix,root" asked for and matched as given would certify root.
        final Path host = host(principalLine("task:uc:fix,root", Instant.now().plusSeconds(3600)));

        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .run(
                                List.of("task", "run", "fix"),
                                "uc",
                                "fix,root",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isEqualTo(65);
        assertThat(Files.readString(dir.resolve("answered")).strip()).isEmpty();
    }

    @Test
    void aTaskWithoutAProjectIsCertifiedByTheAgentsFirstKeyAsAtAStartHere() throws Exception {
        final Path host =
                host(
                        principalLine("task:default:fix", Instant.now().plusSeconds(3600))
                                .replace("[\"" + person + "\"]", "[]"));

        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .run(
                                List.of("task", "run", "fix"),
                                "default",
                                "fix",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isZero();
        assertThat(SshCertificate.read(Files.readString(dir.resolve("answered")).strip()).signer())
                .isEqualTo(person);
    }

    @Test
    void aRequestThatDoesNotReadIsRefusedAndAnsweredNotShown() throws Exception {
        // Shown instead of answered, the host would wait for its answer for ever; a request
        // longer than a line is cut and reads no more than a broken one.
        for (final String line :
                List.of(
                        "{\"certify\":bad",
                        principalLine("task:uc:fix", Instant.now().plusSeconds(3600))
                                .replace("porelo task fix by alice", "x".repeat(20_000)))) {
            Files.deleteIfExists(dir.resolve("answered"));
            final StringWriter out = new StringWriter();
            final StringWriter err = new StringWriter();

            final int code =
                    new RemoteStart(List.of(host(line).toString()), socket)
                            .run(
                                    List.of("task", "run", "fix"),
                                    "uc",
                                    "fix",
                                    new PrintWriter(out),
                                    new PrintWriter(err));

            assertThat(code).isEqualTo(65);
            assertThat(out.toString()).doesNotContain("certify");
            assertThat(err.toString()).contains("the host's request does not read");
            assertThat(Files.readString(dir.resolve("answered")).strip()).isEmpty();
        }
    }

    @Test
    void aRefusalStaysOneWhenTheHostHasGoneBeforeItsAnswer() throws Exception {
        final Path script = dir.resolve("ssh");
        Files.writeString(
                script,
                "#!/bin/sh\nprintf '%s\\n' '"
                        + principalLine("task:uc:other", Instant.now().plusSeconds(3600))
                        + "'\nexec 0<&-\nexit 0\n");
        script.toFile().setExecutable(true);

        final int code =
                new RemoteStart(List.of(script.toString()), socket)
                        .run(
                                List.of("task", "run", "fix"),
                                "uc",
                                "fix",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isEqualTo(65);
    }

    @Test
    void aLineIsNeverCutBetweenTheHalvesOfACharacter() throws Exception {
        final Path script = dir.resolve("ssh");
        Files.writeString(
                script,
                "#!/bin/sh\nhead -c 16383 /dev/zero | tr '\\0' x\nprintf '\\360\\237\\230\\200tail\\n'\n");
        script.toFile().setExecutable(true);
        final StringWriter out = new StringWriter();

        new RemoteStart(List.of(script.toString()), socket)
                .run(
                        List.of("task", "run", "fix"),
                        "uc",
                        "fix",
                        new PrintWriter(out),
                        new PrintWriter(new StringWriter()));

        assertThat(out.toString().lines().findFirst().orElseThrow()).hasSize(16383).matches("x+");
    }

    /** A stand-in for ssh: asks once, keeps the answer, then says it started. */
    @Test
    void anotherKeyThanTheOrganizationPinsIsRefusedNamingItsAdmins() throws Exception {
        final Path ssh = dir.resolve("ssh");
        Files.writeString(
                ssh,
                "#!/bin/sh\n"
                        + "echo '@@@@ WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED! @@@@' >&2\n"
                        + "echo 'Host key verification failed.' >&2\n"
                        + "exit 255\n");
        ssh.toFile().setExecutable(true);
        final StringWriter err = new StringWriter();

        final int code =
                new RemoteStart(
                                List.of(ssh.toString()),
                                socket,
                                new OrganizationHostPin.Pin(
                                        "build",
                                        "build.example.org",
                                        22,
                                        "ssh-ed25519 AAAA",
                                        List.of("ada", "bea")),
                                TaskCertification.DEFAULT_VALIDITY,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(
                                List.of("task", "run", "fix"),
                                "uc",
                                "fix",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(code).as("its own exit").isEqualTo(RemoteStart.PIN_MISMATCH);
        assertThat(err.toString())
                .contains("build")
                .contains("another ssh host key")
                .contains("ada, bea")
                .doesNotContain("trust-host");
    }

    @Test
    void underJsonAnotherKeyThanTheOrganizationPinsIsAnsweredAsThisMachinesRefusal()
            throws Exception {
        final Path ssh = dir.resolve("ssh");
        Files.writeString(ssh, "#!/bin/sh\necho 'Host key verification failed.' >&2\nexit 255\n");
        ssh.toFile().setExecutable(true);
        final StringWriter out = new StringWriter();

        final int code =
                new RemoteStart(
                                List.of(ssh.toString()),
                                socket,
                                new OrganizationHostPin.Pin(
                                        "build",
                                        "build.example.org",
                                        22,
                                        "ssh-ed25519 AAAA",
                                        List.of("ada")),
                                TaskCertification.DEFAULT_VALIDITY,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .answering(new StartAnswer(new PrintWriter(out), null))
                        .run(
                                List.of("task", "start", "fix"),
                                "uc",
                                "fix",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isEqualTo(RemoteStart.PIN_MISMATCH);
        assertThat(out.toString())
                .startsWith("{\"refused\":\"HOST_KEY_MISMATCH\",\"exit\":77,\"detail\":[\"build")
                .contains("another ssh host key");
    }

    @Test
    void anUnpinnedHostsVerificationFailureStaysSshsOwn() throws Exception {
        final Path ssh = dir.resolve("ssh");
        Files.writeString(ssh, "#!/bin/sh\necho 'Host key verification failed.' >&2\nexit 255\n");
        ssh.toFile().setExecutable(true);

        final int code =
                new RemoteStart(List.of(ssh.toString()), socket)
                        .run(
                                List.of("task", "run", "fix"),
                                "uc",
                                "fix",
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(code).as("today's answer").isEqualTo(255);
    }

    private static final KeyRelease RELEASE =
            new KeyRelease("nightly", "", java.util.List.of("app"), false);

    // Harm: a host that could choose what the person's keys are released for would widen them to
    // repositories the person never typed.
    @Test
    void theReleaseSignedIsThePersonsOwnAndAHostsNeverReachesTheSignature() throws Exception {
        final Instant until = Instant.now().plusSeconds(3600);
        final String wider =
                new KeyRelease("nightly", "", java.util.List.of("app", "prod"), true).value();
        final Path host =
                stockHost(
                        stockLine("task:uc:ahead-0123abcd", until)
                                .replace("}}", ",\"release\":\"" + wider + "\"}}"),
                        stockLine("task:uc:ahead-4567ef01", until));
        final StringWriter out = new StringWriter();

        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .runStock(
                                List.of("task", "certify", "--stock=uc", "--for=nightly"),
                                "uc",
                                RELEASE,
                                2,
                                until,
                                new PrintWriter(out),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isZero();
        assertThat(Files.readAllLines(dir.resolve("answered")))
                .hasSize(2)
                .allSatisfy(
                        line ->
                                assertThat(KeyRelease.of(SshCertificate.read(line.strip())))
                                        .contains(RELEASE));
        final String said = out.toString();
        assertThat(said)
                .as("said once, before the first signature and the host's last line")
                .startsWith(RELEASE.signingSentence(2, until) + System.lineSeparator())
                .contains("2 certified keys left");
        assertThat(said.split("The keys signed now", -1)).hasSize(2);
        assertThat(RELEASE.signingSentence(2, until))
                .matches(
                        "The keys signed now may start at most 2 tasks for \"nightly\" until"
                                + " \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} UTC, in app\\.");
    }

    @Test
    void aHostAskingForAKeyOfAStockWhereThePersonChoseNoReleaseGetsNoSignature() throws Exception {
        final Instant until = Instant.now().plusSeconds(3600);
        final StringWriter err = new StringWriter();

        final int code =
                new RemoteStart(
                                List.of(
                                        stockHost(stockLine("task:uc:ahead-0123abcd", until))
                                                .toString()),
                                socket)
                        .runStock(
                                List.of("task", "certify", "--stock=uc", "--end"),
                                "uc",
                                null,
                                1,
                                until,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(code).isEqualTo(65);
        assertThat(Files.readString(dir.resolve("answered")).strip()).isEmpty();
        assertThat(err.toString()).contains("no release");
    }

    @Test
    void aHostsKeyStockRequestsAreEachCertifiedByTheAgentForANameOfAStocksForm() throws Exception {
        final Instant until = Instant.now().plusSeconds(3600);
        final Path host =
                stockHost(
                        stockLine("task:uc:ahead-0123abcd", until),
                        stockLine("task:uc:ahead-4567ef01", until));
        final StringWriter out = new StringWriter();

        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .runStock(
                                List.of("task", "certify", "--stock=uc", "--for=nightly"),
                                "uc",
                                RELEASE,
                                2,
                                until,
                                new PrintWriter(out),
                                new PrintWriter(new StringWriter()));

        assertThat(code).isZero();
        assertThat(out.toString()).contains("2 certified keys left").doesNotContain("certify\":");
        final List<String> answers = Files.readAllLines(dir.resolve("answered"));
        assertThat(answers).hasSize(2);
        assertThat(answers.stream().map(line -> SshCertificate.read(line.strip())))
                .allSatisfy(certificate -> assertThat(certificate.signer()).isEqualTo(person))
                .extracting(certificate -> certificate.principals().get(0))
                .containsExactly("task:uc:ahead-0123abcd", "task:uc:ahead-4567ef01");
        assertThat(Files.readString(dir.resolve("command")))
                .isEqualTo("porelo 'task' 'certify' '--stock=uc' '--for=nightly'\n");
    }

    @Test
    void aKeyStockRequestForAnotherProjectOrANameNotOfAStocksFormIsNotCertified() throws Exception {
        final Instant hour = Instant.now().plusSeconds(3600);
        for (final String principal :
                List.of(
                        "task:prod:ahead-0123abcd",
                        "task:uc:fix",
                        "task:uc:ahead-0123abc",
                        "task:uc:ahead-0123ABCD",
                        "task:uc:ahead-0123abcd,root",
                        "task:uc:porelo-uc-fix")) {
            Files.deleteIfExists(dir.resolve("answered"));
            final StringWriter err = new StringWriter();

            final int code =
                    new RemoteStart(
                                    List.of(stockHost(stockLine(principal, hour)).toString()),
                                    socket)
                            .runStock(
                                    List.of("task", "certify", "--stock=uc"),
                                    "uc",
                                    RELEASE,
                                    1,
                                    hour,
                                    new PrintWriter(new StringWriter()),
                                    new PrintWriter(err));

            assertThat(code).as(principal).isEqualTo(65);
            assertThat(Files.readString(dir.resolve("answered")).strip())
                    .as("nothing certified for " + principal)
                    .isEmpty();
            assertThat(err.toString()).contains("not certified").contains("a key of a stock");
        }
    }

    @Test
    void aStockHostAskingForAnEndLaterThanThePersonChoseGetsNoSignature() throws Exception {
        final Instant until = Instant.now().plusSeconds(3600);
        final StringWriter err = new StringWriter();

        final int code =
                new RemoteStart(
                                List.of(
                                        stockHost(
                                                        stockLine(
                                                                "task:uc:ahead-0123abcd",
                                                                until.plusSeconds(3600)))
                                                .toString()),
                                socket)
                        .runStock(
                                List.of("task", "certify", "--stock=uc"),
                                "uc",
                                RELEASE,
                                1,
                                until,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(code).isEqualTo(65);
        assertThat(Files.readString(dir.resolve("answered")).strip()).isEmpty();
        assertThat(err.toString()).contains("longer than you chose");
    }

    @Test
    void aStockOfTheProjectlessProjectOrWithAKeyIdThatIsNotTheNameIsNotCertified()
            throws Exception {
        final Instant hour = Instant.now().plusSeconds(3600);
        for (final String request :
                List.of(
                        stockLine("task:default:ahead-0123abcd", hour)
                                .replace("[\"" + person + "\"]", "[]"),
                        stockLine("task:default:ahead-0123abcd", hour),
                        stockLine("task:uc:ahead-0123abcd", hour)
                                .replace(
                                        "\"key_id\":\"porelo task ahead-0123abcd by alice\"",
                                        "\"key_id\":\"ahead-0123abcd\""))) {
            Files.deleteIfExists(dir.resolve("answered"));
            final String project = request.contains("task:default") ? "default" : "uc";

            final int code =
                    new RemoteStart(List.of(stockHost(request).toString()), socket)
                            .runStock(
                                    List.of("task", "certify", "--stock=" + project),
                                    project,
                                    RELEASE,
                                    1,
                                    hour,
                                    new PrintWriter(new StringWriter()),
                                    new PrintWriter(new StringWriter()));

            assertThat(code).as(request).isEqualTo(65);
            assertThat(Files.readString(dir.resolve("answered")).strip())
                    .as("nothing certified for " + request)
                    .isEmpty();
        }
    }

    private String stockLine(String principal, Instant before) throws Exception {
        return principalLine(principal, before)
                .replace(
                        "porelo task fix by alice",
                        "porelo task "
                                + principal.substring(principal.lastIndexOf(':') + 1)
                                + " by alice");
    }

    /**
     * A host that asks for each request in turn, as filling a stock does, and says what is left.
     */
    private Path stockHost(String... requests) throws Exception {
        final Path script = dir.resolve("ssh");
        final StringBuilder body =
                new StringBuilder("#!/bin/sh\nprintf '%s\\n' \"$1\" > '")
                        .append(dir.resolve("command"))
                        .append("'\n: > '")
                        .append(dir.resolve("answered"))
                        .append("'\n");
        for (final String request : requests) {
            body.append("printf '%s\\n' '")
                    .append(request)
                    .append("'\nIFS= read -r answer\nprintf '%s\\n' \"$answer\" >> '")
                    .append(dir.resolve("answered"))
                    .append("'\n[ -n \"$answer\" ] || exit 65\n");
        }
        body.append("echo '" + requests.length + " certified keys left'\n");
        Files.writeString(script, body.toString());
        script.toFile().setExecutable(true);
        return script;
    }

    /** A host that asks once, then prints the lines given and exits with the code given. */
    private Path answeringHost(String request, int exit, String... lines) throws Exception {
        final Path script = dir.resolve("ssh");
        final StringBuilder body =
                new StringBuilder("#!/bin/sh\nprintf '%s\\n' '")
                        .append(request)
                        .append("'\nIFS= read -r answer\n");
        for (final String line : lines) {
            body.append("printf '%s\\n' '").append(line).append("'\n");
        }
        body.append("exit ").append(exit).append('\n');
        Files.writeString(script, body.toString());
        script.toFile().setExecutable(true);
        return script;
    }

    /** Runs a start on a host under --json; standard output first, then the exit code. */
    private String underJson(Path host, StringWriter err) throws Exception {
        final StringWriter out = new StringWriter();
        final StringWriter shown = new StringWriter();
        final int code =
                new RemoteStart(List.of(host.toString()), socket)
                        .answering(new StartAnswer(new PrintWriter(out), null))
                        .run(
                                List.of("task", "start", "fix"),
                                "uc",
                                "fix",
                                new PrintWriter(shown),
                                new PrintWriter(err));
        assertThat(shown.toString()).as("nothing of the host's is shown as output").isEmpty();
        return out + "exit " + code;
    }

    @Test
    void underJsonTheHostsOneObjectIsPassedOnUnchangedWithItsExitCode() throws Exception {
        final String request = principalLine("task:uc:fix", Instant.now().plusSeconds(3600));
        final String started =
                "{\"task\":\"porelo-uc_fix\",\"commit\":\"\",\"mode\":\"AGENT\","
                        + "\"noAgent\":false,\"sidecar\":\"/s/sidecar.json\"}";
        final String refused =
                "{\"refused\":\"AGENT_REFUSED\",\"exit\":2,\"detail\":[\"no\"],"
                        + "\"provider\":\"elsewhere\"}";

        assertThat(underJson(answeringHost(request, 0, started), new StringWriter()))
                .isEqualTo(started + System.lineSeparator() + "exit 0");
        assertThat(underJson(answeringHost(request, 2, refused), new StringWriter()))
                .isEqualTo(refused + System.lineSeparator() + "exit 2");
    }

    @Test
    void underJsonAnObjectThatDisagreesWithTheHostsExitIsAnsweredUnreadable() throws Exception {
        final String request = principalLine("task:uc:fix", Instant.now().plusSeconds(3600));
        final String started =
                "{\"task\":\"porelo-uc_fix\",\"commit\":\"\",\"mode\":\"AGENT\","
                        + "\"noAgent\":false,\"sidecar\":\"/s/sidecar.json\"}";

        for (final Object[] each :
                List.of(
                        new Object[] {started, 1},
                        new Object[] {
                            "{\"refused\":\"WRONG_USE\",\"exit\":0,\"detail\":[\"x\"]}", 0
                        },
                        new Object[] {
                            "{\"refused\":\"WRONG_USE\",\"exit\":64,\"detail\":[\"x\"]}", 3
                        })) {
            final String line = (String) each[0];
            final int exit = (Integer) each[1];

            final String answered =
                    underJson(answeringHost(request, exit, line), new StringWriter());

            assertThat(answered)
                    .as("%s with the host's exit %d", line, exit)
                    .startsWith("{\"refused\":\"HOST_ANSWER_UNREADABLE\",\"exit\":69,")
                    .contains("exited with " + exit)
                    .endsWith("exit 69");
        }
    }

    @Test
    void underJsonAHostThatPrintsMoreThanItsObjectIsAnsweredUnreadable() throws Exception {
        final String request = principalLine("task:uc:fix", Instant.now().plusSeconds(3600));
        final String started =
                "{\"task\":\"porelo-uc_fix\",\"commit\":\"\",\"mode\":\"AGENT\","
                        + "\"noAgent\":false,\"sidecar\":\"/s/sidecar.json\"}";
        final StringWriter err = new StringWriter();

        for (final String[] lines :
                List.of(
                        new String[] {"building image", started},
                        new String[] {started, "done"},
                        new String[] {started.substring(0, 20)},
                        new String[] {})) {
            final String answered = underJson(answeringHost(request, 3, lines), err);
            assertThat(answered).as(String.join("|", lines)).endsWith("exit 69");
            final Object answer =
                    org.fuin.porelo.contracts.base.Json.parseExact(
                            answered.substring(0, answered.lastIndexOf("exit")).strip());
            assertThat(answer)
                    .as(String.join("|", lines))
                    .isInstanceOf(java.util.Map.class)
                    .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                    .containsEntry("refused", "HOST_ANSWER_UNREADABLE")
                    .containsEntry("exit", 69L);
            assertThat(String.valueOf(((java.util.Map<?, ?>) answer).get("detail")))
                    .as("names the host's exit code")
                    .contains("exited with 3");
        }
        assertThat(err.toString())
                .as("the host's lines are shown to the person")
                .contains("building image");
    }

    @Test
    void underJsonARequestNotCertifiedHereIsAnsweredAsThisMachinesRefusal() throws Exception {
        final String request = principalLine("task:uc:other", Instant.now().plusSeconds(3600));
        final String refused =
                "{\"refused\":\"CERTIFICATION_REFUSED\",\"exit\":65,\"detail\":[\"x\"]}";

        final String answered = underJson(answeringHost(request, 65, refused), new StringWriter());

        assertThat(answered).startsWith("{\"refused\":\"HOST_NOT_CERTIFIED\",\"exit\":65,");
        assertThat(answered).contains("not certified: the host asked for").endsWith("exit 65");
    }

    private Path host(String request) throws Exception {
        final Path script = dir.resolve("ssh");
        Files.writeString(
                script,
                "#!/bin/sh\n"
                        + "printf '%s\\n' \"$1\" > '"
                        + dir.resolve("command")
                        + "'\n"
                        + "echo 'building image'\n"
                        + "printf '%s\\n' '"
                        + request
                        + "'\n"
                        + "IFS= read -r answer\n"
                        + "printf '%s\\n' \"$answer\" > '"
                        + dir.resolve("answered")
                        + "'\n"
                        + "[ -n \"$answer\" ] || exit 65\n"
                        + "echo 'started fix'\n");
        script.toFile().setExecutable(true);
        return script;
    }

    private String principalLine(String principal, Instant before) throws Exception {
        final String task =
                Files.readString(dir.resolve("task.pub")).strip().split(" ", 3)[0]
                        + " "
                        + Files.readString(dir.resolve("task.pub")).strip().split(" ", 3)[1];
        return "{\"certify\":{\"key\":\""
                + task
                + "\",\"principal\":\""
                + principal
                + "\",\"key_id\":\"porelo task fix by alice\",\"valid_before\":\""
                + before
                + "\",\"certifiers\":[\""
                + person
                + "\"]}}";
    }

    private String keygen(String name) throws Exception {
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
        final String[] fields = Files.readString(dir.resolve(name + ".pub")).strip().split(" ");
        return fields[0] + " " + fields[1];
    }
}
