package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InstallTest {

    private static final String VERSION = "0.1.0~snapshot.177";

    private static final String EVERYTHING =
            """
            STEP: selecting noninteractive apt
            STEP: configuring apt timeouts
            STEP: apt-get update
            STEP: installing porelo
            STEP: installing the agent
            AGENT-OK
            STEP: porelo --version
            PORELO-OK
            STEP: reporting the installed version
            REPORTED:porelo 0.1.0~snapshot.177
            DAEMON-VERSION
            CLIENT-VERSION
            HOOK-STARTS-nft
            HOOK-STARTS-supervisor
            HOOK-STARTS-reader
            STEP: porelo setup
            SETUP-OK
            STEP: checking the packaged hook descriptors
            HOOKS-PACKAGED
            STEP: porelo agents
            DISCOVERY-OK
            STEP: porelo agents --verbose
            ADAPTER-FOUND
            STEP: checking the installed agent filenames
            NO-OLD-DIRECTORY
            STEP: running the packaged setup script
            GVISOR-SCRIPT-PACKAGED
            SETUP-SCRIPT-RUNS
            HOST-VERSION
            HOST-NO-RUNTIME-OPTIONS
            HOST-ENV-REFUSED
            HOST-MAN
            """;

    private final Reports out = new Reports();

    private static final String AZURE = Lists.AZURE;
    private static final String ARCHIVE = Lists.ARCHIVE;
    private static final String KERNEL = Lists.KERNEL;

    // A missing privileged-binary check must fail Debian installs without failing Fedora,
    // where this repository ships no host package.
    @ParameterizedTest
    @ValueSource(
            strings = {"HOST-VERSION", "HOST-NO-RUNTIME-OPTIONS", "HOST-ENV-REFUSED", "HOST-MAN"})
    void eachHostCheckIsRequiredOnlyOnTheDebianSide(String marker) {
        final String missing = EVERYTHING.replace(marker + "\n", "");
        for (final String distribution :
                List.of("Debian 13", "Ubuntu 26.04", "Fedora", "Fedora 43")) {
            final Reports result = new Reports();

            Install.verdicts(distribution, missing, VERSION, result.report);

            if (distribution.startsWith("Fedora")) {
                assertThat(result.report.failures()).as(result.text()).isZero();
            } else {
                assertThat(result.report.failures()).as(result.text()).isOne();
                assertThat(result.text())
                        .as("the missing check is named")
                        .contains("FAIL  " + marker + " on " + distribution);
            }
        }
    }

    @Test
    void poreloResolvesItsProvidersFromPorelosSignedChannel() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        assertThat(Install.CHANNEL_KEY)
                .as("the channel's key is pinned beside the check")
                .startsWith("-----BEGIN PGP PUBLIC KEY BLOCK-----")
                .contains("-----END PGP PUBLIC KEY BLOCK-----");
        for (final String script :
                List.of(install.debian(Lists.DEBIAN, Lists.SECURITY), install.ubuntu(AZURE))) {
            assertThat(script)
                    .as("apt checks the channel's lists with the pinned key before porelo installs")
                    .containsSubsequence(
                            "PORELO_KEY",
                            Install.CHANNEL_KEY.strip(),
                            "deb [signed-by=/etc/apt/keyrings/porelo.asc] "
                                    + Install.CHANNEL_DEB
                                    + " snapshots main",
                            "apt-get update with porelo's channel",
                            "/deb/porelo_*.deb");
        }
        assertThat(install.fedora())
                .as("dnf checks the channel's metadata with the pinned key before porelo installs")
                .containsSubsequence(
                        Install.CHANNEL_KEY.strip(),
                        "baseurl=" + Install.CHANNEL_RPM + "/snapshots",
                        "repo_gpgcheck=1",
                        "gpgkey=file:///etc/pki/rpm-gpg/porelo.asc",
                        "/rpm/porelo-0*.rpm");
    }

    @Test
    void installsTheHostAfterPoreloOnlyOnTheDebianSide() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        for (final String script :
                List.of(install.debian(Lists.DEBIAN, Lists.SECURITY), install.ubuntu(AZURE))) {
            assertThat(script)
                    .as("the separate host package is installed from the same directory")
                    .containsSubsequence(
                            "/deb/porelo_*.deb", "/deb/porelo-host_*.deb", "porelo-host --version")
                    .contains("|| failed \"installing porelo-host\"");
        }
        assertThat(install.fedora())
                .as("no host rpm is shipped")
                .doesNotContain("porelo-host", "HOST-");
    }

    @Test
    void aTimedOutAzureInstallCanPassOnTheArchiveMirror() {
        final var attempts = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            return attempts.size() == 1
                                    ? new Commands.Result(
                                            Commands.TIMED_OUT,
                                            "STEP: installing porelo\nslow archive\n")
                                    : new Commands.Result(0, EVERYTHING);
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(out.report.failures())
                .as("a passing second mirror recovers the install")
                .isZero();
        assertThat(attempts).as("the retry runs a fresh podman container").hasSize(2);
        assertThat(attempts.get(0)).as("Azure is tried first").startsWith("podman", "run", "--rm");
        assertThat(attempts.get(0).getLast())
                .as("the first container uses Azure")
                .contains("URIs: " + AZURE);
        assertThat(attempts.get(1))
                .as("the retry starts a new container")
                .startsWith("podman", "run", "--rm");
        assertThat(attempts.get(1).getLast())
                .as("the new container uses the archive mirror")
                .contains("URIs: " + ARCHIVE)
                .doesNotContain(AZURE);
        assertThat(out.text())
                .as("recovery retains the first mirror and its stalled step")
                .contains(
                        "Ubuntu 26.04 ended at its limit on azure.test during installing porelo; tried again on archive.test");
    }

    @Test
    void threeTimedOutAttemptsFailAndNameEachStep() {
        final var commands = new java.util.ArrayList<List<String>>();
        final var attempts = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            commands.add(command);
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            return new Commands.Result(
                                    Commands.TIMED_OUT,
                                    attempts.size() == 2
                                            ? "STEP: installing porelo\narchive stalled\n"
                                            : "STEP: apt-get update\nAzure stalled\n");
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(out.text())
                .as("both exhausted mirrors retain their own step")
                .contains("on azure.test during apt-get update")
                .contains("on archive.test during installing porelo");
        assertThat(attempts).as("one bounded attempt per mirror of the list").hasSize(3);
        assertThat(attempts.get(2).getLast())
                .as("the third is the list's third, in a fresh container")
                .contains("URIs: " + KERNEL);
        assertThat(commands).as("each exhausted container is removed").hasSize(6);
        for (final int attempt : List.of(0, 2, 4)) {
            final List<String> command = commands.get(attempt);
            assertThat(command).as("each exhausted install has a name").contains("--name");
            assertThat(commands.get(attempt + 1))
                    .as("each exhausted install is followed by its own cleanup")
                    .containsExactly(
                            "podman", "rm", "-f", command.get(command.indexOf("--name") + 1));
        }
        assertThat(out.report.failures()).as("neither mirror completed the install").isPositive();
    }

    @Test
    void aThirdMirrorRecoversTheInstall() {
        final var attempts = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            return attempts.size() < 3
                                    ? new Commands.Result(
                                            Commands.TIMED_OUT,
                                            "STEP: installing porelo\nslow archive\n")
                                    : new Commands.Result(0, EVERYTHING);
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(out.report.failures()).isZero();
        assertThat(attempts).hasSize(3);
        assertThat(out.text())
                .contains(
                        "on archive.test during installing porelo; tried again on"
                                + " kernel.test");
    }

    @Test
    void aptRetriesAFailedFetchFiveTimes() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> new Commands.Result(0, ""));

        assertThat(install.ubuntu(AZURE)).contains("'Acquire::Retries \"5\";'");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "E: Failed to fetch http://azure.test/ubuntu/pool/main/p/perl/perl-base_5.40.1-7ubuntu0.4_amd64.deb  404  Not Found [IP: 52.147.219.192 80]",
                "E: Failed to fetch http://azure.test/ubuntu/pool/main/p/perl/perl_5.40.1-7ubuntu0.4_amd64.deb  Hash Sum mismatch",
                "E: Failed to fetch http://azure.test/ubuntu/pool/main/p/perl/perl_5.40.1-7ubuntu0.4_amd64.deb  503  Service Unavailable [IP: 52.147.219.192 80]",
                "E: Failed to fetch http://azure.test/ubuntu/pool/main/p/perl/perl_5.40.1-7ubuntu0.4_amd64.deb  Could not connect to azure.test:80 (52.147.219.192), connection timed out",
                "E: Failed to fetch http://azure.test/ubuntu/pool/main/p/perl/perl_5.40.1-7ubuntu0.4_amd64.deb  Temporary failure resolving 'azure.test'"
            })
    void aMirrorCaughtMidSyncIsTriedAgainOnTheOther(String fetch) {
        // A mirror whose index names a file its pool does not hold yet is down for a moment, not
        // a broken package (2026-11-10, a 404 for perl on Azure right after apt-get update).
        final var attempts = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            return attempts.size() == 1
                                    ? new Commands.Result(
                                            0,
                                            "STEP: installing porelo\nFAILED: installing porelo\nFAILED:   "
                                                    + "2026-11-10T15:48:10Z "
                                                    + fetch
                                                    + "\n")
                                    : new Commands.Result(0, EVERYTHING);
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(out.report.failures()).as("the other mirror recovers the install").isZero();
        assertThat(attempts).as("one more fresh container").hasSize(2);
        assertThat(attempts.get(1).getLast())
                .as("the retry uses the archive mirror")
                .contains("URIs: " + ARCHIVE);
        assertThat(out.text())
                .as("the report names the mirror that missed the file")
                .contains("on azure.test could not fetch")
                .contains("tried again on archive.test");
    }

    @Test
    void anUpdateNoMirrorAnsweredIsTriedOnEveryMirrorOfTheListOnce() {
        final var attempts = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            return command.getLast().contains("URIs: " + KERNEL)
                                    ? new Commands.Result(1, "FAILED: installing porelo\n")
                                    : new Commands.Result(
                                            1,
                                            "FAILED: apt-get update\nFAILED:   Temporary failure"
                                                    + " resolving 'azure.test'\n");
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(attempts).as("one attempt per mirror of the list").hasSize(3);
        assertThat(attempts.getLast().getLast())
                .as("the sources point at the last mirror; nothing turns signatures off")
                .contains("URIs: " + KERNEL)
                .doesNotContain("trusted=yes")
                .doesNotContain("allow-unauthenticated");
        assertThat(out.text()).contains("tried again on kernel.test");
        assertThat(out.report.failures()).as("its own failure stays red").isPositive();
    }

    @Test
    void aFailureOtherThanATimeoutIsNotRetried() {
        final var attempts = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            return new Commands.Result(
                                    1, "FAILED: installing porelo\nFAILED:   broken dependency\n");
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(attempts).as("a package failure must not be hidden by a retry").hasSize(1);
        assertThat(out.report.failures()).as("a package failure stays red").isPositive();
        assertThat(out.text())
                .as("the original failure remains visible")
                .contains("broken dependency")
                .doesNotContain("tried again");
    }

    @Test
    void aSuccessfulFirstAttemptRunsExactlyOneContainer() {
        final var commands = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            commands.add(command);
                            return new Commands.Result(0, EVERYTHING);
                        });

        install.checkUbuntu("Ubuntu", VERSION, out.report);

        assertThat(commands).as("a healthy first mirror runs exactly one container").hasSize(1);
        assertThat(commands.getFirst())
                .as("the one invocation installs the packages")
                .startsWith("podman", "run");
        assertThat(out.report.failures()).as(out.text()).isZero();
    }

    @Test
    void firstAttemptMarkersCannotPassTheSecondAttempt() {
        final var commands = new java.util.ArrayList<List<String>>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            commands.add(command);
                            return commands.size() == 1
                                    ? new Commands.Result(Commands.TIMED_OUT, EVERYTHING)
                                    : new Commands.Result(0, "second attempt has no markers\n");
                        });

        install.checkUbuntu("Ubuntu", VERSION, out.report);

        assertThat(commands).as("the timed-out mirror is retried exactly once").hasSize(2);
        assertThat(out.report.failures())
                .as("only the second attempt supplies verdicts")
                .isEqualTo(Install.MARKERS.size() + Install.HOST_MARKERS.size() + 1);
        for (final String marker : Install.MARKERS.keySet()) {
            assertThat(out.text())
                    .as("the first attempt cannot supply %s", marker)
                    .contains("FAIL  " + marker + " on Ubuntu");
        }
        assertThat(out.text())
                .as("the first attempt cannot supply the reported version")
                .contains("but the binary says 'nothing'");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, Commands.TIMED_OUT, -1})
    void aTimedOutContainerIsRemovedBeforeRetryingEvenIfRemovalFails(int cleanupExit) {
        final var commands = new java.util.ArrayList<List<String>>();
        final var limits = new java.util.ArrayList<Duration>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            commands.add(command);
                            limits.add(limit);
                            if (command.get(1).equals("rm")) {
                                if (cleanupExit == -1) {
                                    throw new java.io.UncheckedIOException(
                                            new java.io.IOException("cleanup diagnostic"));
                                }
                                return new Commands.Result(cleanupExit, "cleanup diagnostic\n");
                            }
                            return commands.size() == 1
                                    ? new Commands.Result(Commands.TIMED_OUT, "stalled\n")
                                    : new Commands.Result(0, EVERYTHING);
                        });

        install.checkUbuntu("Ubuntu", VERSION, out.report);

        assertThat(commands).as("removal runs between the two install attempts").hasSize(3);
        final List<String> first = commands.getFirst();
        assertThat(first)
                .as("the timed-out container can be addressed after its client dies")
                .contains("--name");
        final String firstName = first.get(first.indexOf("--name") + 1);
        assertThat(commands.get(1))
                .as("cleanup targets the first container before the next run")
                .containsExactly("podman", "rm", "-f", firstName);
        assertThat(limits.get(1))
                .as("cleanup has a short, positive limit")
                .isPositive()
                .isLessThanOrEqualTo(Duration.ofSeconds(30));
        final List<String> second = commands.getLast();
        assertThat(second)
                .as("the retry starts a named container")
                .startsWith("podman", "run")
                .contains("--name");
        assertThat(second.get(second.indexOf("--name") + 1))
                .as("each container gets a unique name")
                .isNotEqualTo(firstName);
        assertThat(out.report.failures())
                .as("cleanup failure does not fail a healthy fallback")
                .isZero();
        if (cleanupExit != 0) {
            assertThat(out.text())
                    .as("failed cleanup identifies the container and retains diagnostics")
                    .contains("could not remove " + firstName, "cleanup diagnostic");
        }
    }

    @Test
    void ubuntuWritesTheSelectedMirror() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        assertThat(install.ubuntu(ARCHIVE))
                .as("the retry must actually change apt's source")
                .contains("URIs: " + ARCHIVE)
                .doesNotContain(AZURE);
    }

    @Test
    void aTimeoutReportsTheLastSixLinesTheStepWrote() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) ->
                                new Commands.Result(
                                        Commands.TIMED_OUT,
                                        "STEP: installing porelo\nfirst retained line\nsecond\nthird\nfourth\nfifth\nlast retained line\n"));

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(out.text())
                .as("a timeout preserves the step's output without a FAILED marker")
                .contains("first retained line", "last retained line");
    }

    @Test
    void eachUbuntuAttemptHasThreeMinutesForTheWholeContainer() {
        final var limits = new java.util.ArrayList<Duration>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            limits.add(limit);
                            return new Commands.Result(
                                    Commands.TIMED_OUT, "STEP: apt-get update\n");
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);

        assertThat(limits)
                .as("update and install share a three minute budget per attempt")
                .hasSize(3)
                .containsOnly(Duration.ofMinutes(3));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 37})
    void aptOutputIsTimestampedWithoutHidingItsExitStatus(int exit) throws java.io.IOException {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);
        final String script = install.ubuntu(ARCHIVE);
        final Path logs =
                java.nio.file.Files.createTempDirectory(Path.of("target"), "apt-output-")
                        .toAbsolutePath();
        final String steps =
                script.substring(0, script.indexOf("echo \"STEP: selecting noninteractive apt\""))
                        + "apt_get() { printf 'archive output\\n'; printf 'archive error\\n' >&2; return "
                        + exit
                        + "; }\n"
                        // The cache's steps with no cache: nothing restored, nothing kept.
                        + "bounded=\"\"\ncache=/nonexistent\nkeep_lists() { :; }\n"
                        + script.substring(
                                script.indexOf("echo \"STEP: apt-get update\""),
                                script.indexOf("echo \"STEP: porelo --version\""));

        final Commands.Result result =
                Commands.runMerged(
                        List.of(
                                "sh",
                                "-c",
                                steps.replace("/tmp/step.", logs.resolve("step.").toString())
                                        .replace("\napt-get ", "\napt_get ")
                                        .replace("\nlogged apt-get ", "\nlogged apt_get ")
                                        .replace(
                                                "logged $bounded apt-get ",
                                                "logged $bounded apt_get ")));

        assertThat(result.output())
                .as("apt stdout reaches merged output with a per-line timestamp")
                .containsPattern("(?m)^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z archive output$");
        assertThat(result.output())
                .as("apt stderr is timestamped too")
                .containsPattern("(?m)^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z archive error$");
        if (exit == 0) {
            assertThat(result.output())
                    .as("a successful apt command still emits the passing marker")
                    .contains("AGENT-OK")
                    .doesNotContain("FAILED:");
        } else {
            assertThat(result.output())
                    .as("a successful logging pipeline cannot mask apt's failure")
                    .contains(
                            "FAILED: apt-get update",
                            "FAILED: installing porelo",
                            "FAILED: installing the agent")
                    .doesNotContain("AGENT-OK");
        }
    }

    private String loggingWrapper(Path logs) {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);
        final String script = install.ubuntu(ARCHIVE);
        return script.substring(0, script.indexOf("echo \"STEP: selecting noninteractive apt\""))
                .replace("/tmp/step.", logs.resolve("step.").toString());
    }

    @Test
    void aptLoggingStreamsWhileAptIsBlocked() throws Exception {
        final Path logs =
                java.nio.file.Files.createTempDirectory(Path.of("target"), "apt-live-")
                        .toAbsolutePath();
        final Process process =
                new ProcessBuilder(
                                "sh",
                                "-c",
                                loggingWrapper(logs)
                                        + "apt_get() { printf 'archive still downloading\\n'; read -r release; }\nlogged apt_get\n")
                        .redirectErrorStream(true)
                        .start();
        try (final var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
                final var output = process.inputReader()) {
            final var line = executor.submit(output::readLine);
            try {
                assertThat(line.get(5, java.util.concurrent.TimeUnit.SECONDS))
                        .as("apt output reaches the reader before apt is released")
                        .matches(
                                "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z archive still downloading");
                assertThat(process.isAlive()).as("apt is still waiting for its release").isTrue();
            } finally {
                process.getOutputStream()
                        .write("release\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                process.getOutputStream().close();
                assertThat(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
                        .as("the wrapper ends after apt is released")
                        .isTrue();
            }
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    @Test
    void aptLoggingReturnsTheExactExitCode() throws java.io.IOException {
        final Path logs =
                java.nio.file.Files.createTempDirectory(Path.of("target"), "apt-exit-")
                        .toAbsolutePath();

        final Commands.Result result =
                Commands.runMerged(
                        List.of(
                                "sh",
                                "-c",
                                loggingWrapper(logs)
                                        + "apt_get() { printf 'archive failed\\n'; return 37; }\nlogged apt_get\n"));

        assertThat(result.exit()).as("the wrapper returns apt's exact status").isEqualTo(37);
    }

    @Test
    void aTimeoutCapturesTheWrappersStreamedOutput() throws java.io.IOException {
        final Path logs =
                java.nio.file.Files.createTempDirectory(Path.of("target"), "apt-timeout-")
                        .toAbsolutePath();

        final Commands.Result result =
                Commands.runMerged(
                        List.of(
                                "sh",
                                "-c",
                                loggingWrapper(logs)
                                        + "apt_get() { printf 'archive waiting\\n'; sleep 2; }\nlogged apt_get\n"),
                        Duration.ofSeconds(1));

        assertThat(result.exit())
                .as("the wrapper was ended while apt was waiting")
                .isEqualTo(Commands.TIMED_OUT);
        assertThat(result.output())
                .as("apt diagnostics survive the wrapper's timeout")
                .containsPattern(
                        "(?m)^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z archive waiting$");
    }

    @Test
    void anInstallEndedAtItsLimitNamesTheLastStepItReached() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) ->
                                new Commands.Result(
                                        Commands.TIMED_OUT,
                                        "STEP: preparing apt\nSTEP: apt-get update\nwaiting for archive\n"));

        install.check(
                "Ubuntu",
                Main.UBUNTU,
                install.ubuntu("http://azure.test/ubuntu/"),
                VERSION,
                out.report);

        assertThat(out.text())
                .as("a timed out install identifies the last step, even without a FAILED line")
                .contains("FAIL  Ubuntu ended at its limit during apt-get update");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ubuntu", "debian", "fedora", "fedora-oldest"})
    void eachDistributionGetsItsOwnInstallLimit(String distribution) {
        final boolean apt = distribution.equals("ubuntu") || distribution.equals("debian");
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            assertThat(limit)
                                    .as("%s install passes its own limit to Commands", distribution)
                                    .isEqualTo(
                                            distribution.equals("ubuntu")
                                                    ? Duration.ofMinutes(3)
                                                    : apt ? Duration.ofMinutes(5) : Commands.LIMIT);
                            return new Commands.Result(0, EVERYTHING);
                        });
        final String image =
                switch (distribution) {
                    case "ubuntu" -> Main.UBUNTU;
                    case "debian" -> Main.DEBIAN;
                    case "fedora" -> Main.FEDORA;
                    default -> Main.FEDORA_OLDEST;
                };
        final String script =
                switch (distribution) {
                    case "ubuntu" -> install.ubuntu("http://azure.test/ubuntu/");
                    case "debian" -> install.debian(Lists.DEBIAN, Lists.SECURITY);
                    default -> install.fedora();
                };

        install.check(distribution, image, script, VERSION, out.report);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ubuntu", "debian"})
    void aptInstallsCannotHideMissingDependenciesBehindRecommendations(String distribution) {
        // Recommendations can mask a package that cannot start a task on a minimal machine.
        final Install install =
                new Install(
                        Path.of("p.deb"),
                        Path.of("p.rpm"),
                        Path.of("a.deb"),
                        Path.of("c.deb"),
                        Lists.SAMPLE);
        final String script =
                distribution.equals("ubuntu")
                        ? install.ubuntu("http://archive.test/ubuntu/")
                        : install.debian(Lists.DEBIAN, Lists.SECURITY);
        assertThat(script.lines().filter(line -> line.contains("logged apt-get install")))
                .as("every package install must resolve only hard dependencies")
                .isNotEmpty()
                .allSatisfy(line -> assertThat(line).contains("--no-install-recommends"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ubuntu", "debian"})
    void aptScriptsAnnounceEachStepBeforeRunningIt(String distribution) {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);
        final String script =
                distribution.equals("ubuntu")
                        ? install.ubuntu("http://azure.test/ubuntu/")
                        : install.debian(Lists.DEBIAN, Lists.SECURITY);

        for (final String step :
                List.of(
                        "export DEBIAN_FRONTEND",
                        "printf '%s",
                        "if logged $bounded apt-get update",
                        "logged apt-get install -y -qq --no-install-recommends /deb/",
                        "logged apt-get install -y -qq --no-install-recommends /agent/",
                        "porelo --version >/dev/null",
                        "echo \"REPORTED:",
                        "porelo setup",
                        "grep -qho",
                        "porelo agents 2>",
                        "porelo agents --verbose",
                        "ls /usr/libexec/",
                        "setup=/usr/share/porelo/setup/porelo-setup.sh")) {
            assertThat(script)
                    .as(
                            "%s announces the step before %s on unredirected output",
                            distribution, step)
                    .containsPattern(
                            "echo \"STEP: [^\"\\n]+\"\\n" + java.util.regex.Pattern.quote(step));
        }
        if (distribution.equals("ubuntu")) {
            assertThat(script)
                    .as("Ubuntu announces the mirror change before running sed")
                    .containsPattern("echo \"STEP: [^\"\\n]+\"\\nsed -i");
        }
    }

    @Test
    void passesAnInstallThatDidEveryStep() {
        Install.verdicts("Debian", EVERYTHING, VERSION, out.report);

        assertThat(out.report.failures()).as(out.text()).isZero();
        assertThat(out.text())
                .as("the passing report identifies the packaged build")
                .contains("the binary names the build it came from (0.1.0~snapshot.177)");
    }

    @Test
    void anAgentInstallErrorRemainsVisibleAfterTheCommonProgressLines() {
        // With porelo unavailable, the common checks print progress without success markers.
        final String output =
                EVERYTHING
                        .replace("AGENT-OK\n", "Depends: porelo but it is not installable\n")
                        .replace("REPORTED:porelo " + VERSION, "REPORTED:")
                        .lines()
                        .filter(
                                line ->
                                        (!Install.MARKERS.containsKey(line)
                                                        && !Install.HOST_MARKERS.containsKey(line))
                                                || line.equals("NO-OLD-DIRECTORY"))
                        .collect(java.util.stream.Collectors.joining("\n"));

        Install.verdicts("Debian", output, VERSION, out.report);

        assertThat(out.text())
                .as("later progress lines must not hide the error from the failed agent install")
                .contains("FAIL  AGENT-OK on Debian")
                .contains("Depends: porelo but it is not installable")
                .doesNotContain("STEP:");
    }

    @Test
    void saysWhichStepFailedAndWhyRatherThanOnlyThatNothingWasReported() {
        final String output =
                "FAILED: apt-get update\nFAILED:   E: Failed to fetch http://azure.test/ubuntu/"
                        + "dists/noble/InRelease  Could not connect\nREPORTED:\n";

        Install.verdicts("Debian", output, VERSION, out.report);

        assertThat(out.text())
                .as("the cause accompanies the failed step")
                .contains("FAILED: apt-get update")
                .contains("Could not connect");
    }

    @Test
    void everyInstallStepThatFailsSaysSo() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        final String debian = install.debian(Lists.DEBIAN, Lists.SECURITY);
        assertThat(debian.substring(0, debian.indexOf("echo \"STEP: porelo --version\"")))
                .as("apt failures retain the command output")
                .contains("else\n    failed \"apt-get update\"")
                .contains("|| failed \"installing porelo\"")
                .contains("|| failed \"installing porelo-host\"")
                .doesNotContain(">/dev/null 2>&1\n");
        assertThat(install.fedora())
                .as("dnf failures retain the command output")
                .contains("|| failed \"installing porelo\"");
    }

    @Test
    void failsABinaryThatDoesNotNameTheBuildItCameFrom() {
        // Every build once answered 0.1.0-SNAPSHOT while its package carried a build number.
        Install.verdicts(
                "Fedora",
                EVERYTHING.replace("porelo 0.1.0~snapshot.177", "porelo 0.1.0-SNAPSHOT"),
                VERSION,
                out.report);

        assertThat(out.text())
                .as("a mismatched binary fails the package check")
                .contains(
                        "FAIL  the package is 0.1.0~snapshot.177 but the binary says 'porelo 0.1.0-SNAPSHOT'");
    }

    @Test
    void failsABinaryThatSaysNothing() {
        Install.verdicts("Fedora", "", VERSION, out.report);

        assertThat(out.text())
                .as("an absent version is diagnosed")
                .contains("but the binary says 'nothing'");
        assertThat(out.report.failures())
                .as("every missing marker and version fails")
                .isEqualTo(Install.MARKERS.size() + 1);
    }

    @Test
    void installsTheAgentAfterPoreloOnBothSides() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        assertThat(install.debian(Lists.DEBIAN, Lists.SECURITY))
                .as("the agent dependency resolves only after porelo installs")
                .containsSubsequence(
                        "/deb/porelo_*.deb", "/agent/porelo-agent-stub_*.deb", "porelo setup");
        assertThat(install.fedora())
                .as("the agent dependency resolves only after porelo installs")
                .containsSubsequence(
                        "/rpm/porelo-0*.rpm", "/agent/porelo-agent-stub-*.rpm", "porelo setup");
    }

    @Test
    void installsDebianFromItsOwnMirrorsAndUbuntuFromTheSelectedOne() {
        // Ubuntu's mirror in Debian's sources would serve it another distribution's release.
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);
        assertThat(install.ubuntu(AZURE))
                .as("Ubuntu uses the requested mirror")
                .contains("azure.test");
        assertThat(install.debian(Lists.DEBIAN, Lists.SECURITY))
                .as("Debian retains its own distribution sources")
                .doesNotContain("ubuntu.com")
                .contains("apt-get update");
    }

    @Test
    void findsTheAgentByItsDescriptionAndByNoFileOfPorelosName() {
        // A vendor's package names its program freely and registers it with one file under
        // agents.d.
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        assertThat(Install.MARKERS)
                .as("agent discovery as an adapter and no old directory remain required")
                .containsKeys("ADAPTER-FOUND", "NO-OLD-DIRECTORY");
        for (final String script :
                java.util.List.of(
                        install.debian(Lists.DEBIAN, Lists.SECURITY),
                        install.ubuntu("http://azure.test/ubuntu/"),
                        install.fedora())) {
            assertThat(script)
                    .as(
                            "all distributions check agent discovery as an adapter and no old directory")
                    .contains("--verbose")
                    .contains("/usr/libexec/porelo/adapters/stub/adapter")
                    .contains("echo ADAPTER-FOUND")
                    .contains("/usr/libexec/porelo/agents/*")
                    .contains("echo NO-OLD-DIRECTORY");
        }
    }

    @Test
    void runsThePackagedSetupScriptAndAsksForTheInstalledVersion() {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);

        for (final String script :
                java.util.List.of(
                        install.debian(Lists.DEBIAN, Lists.SECURITY),
                        install.ubuntu("http://azure.test/ubuntu/"),
                        install.fedora())) {
            assertThat(script)
                    .as("the setup script must identify the installed channel")
                    .contains("setup=/usr/share/porelo/setup/porelo-setup.sh")
                    .contains("as the installed porelo $(porelo --version")
                    .contains("echo SETUP-SCRIPT-RUNS")
                    .contains("porelo-gvisor.sh)", "0:0:755", "echo GVISOR-SCRIPT-PACKAGED");
        }
    }

    @Test
    void anInstallWhosePackagedSetupScriptDidNotRunFails() {
        Install.verdicts(
                "Ubuntu", EVERYTHING.replace("SETUP-SCRIPT-RUNS\n", ""), VERSION, out.report);

        assertThat(out.text())
                .as("the setup script must have run")
                .contains("FAIL  SETUP-SCRIPT-RUNS on Ubuntu");
    }

    @Test
    void anInstallThatFoundTheAgentByItsOldNameFails() {
        Install.verdicts(
                "Fedora", EVERYTHING.replace("NO-OLD-DIRECTORY\n", ""), VERSION, out.report);

        assertThat(out.text())
                .as("a stray agent binary fails the package check")
                .contains("FAIL  NO-OLD-DIRECTORY on Fedora");
    }

    @Test
    void debianTakesItsTwoMirrorsInTheTwoStanzas() throws Exception {
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE);
        final Path dir = java.nio.file.Files.createTempDirectory("sources");
        final Path sources =
                java.nio.file.Files.writeString(
                        dir.resolve("debian.sources"),
                        "Types: deb\nURIs: http://old.test/debian\nSuites: trixie trixie-updates\n\n"
                                + "Types: deb\nURIs: http://old.test/debian-security\n"
                                + "Suites: trixie-security\n");
        final String script =
                install.debian("http://m.test/debian/", "http://s.test/debian-security/");
        final String select =
                script.substring(
                        script.indexOf("sed -i -e"), script.indexOf(" 2>/dev/null || true"));

        final Commands.Result result =
                Commands.runMerged(
                        List.of(
                                "sh",
                                "-c",
                                select.replace(
                                        "/etc/apt/sources.list.d/*.sources", sources.toString())));

        assertThat(result.exit()).as(result.output()).isZero();
        assertThat(java.nio.file.Files.readString(sources))
                .as("each stanza takes its own mirror")
                .isEqualTo(
                        "Types: deb\nURIs: http://m.test/debian/\nSuites: trixie trixie-updates\n\n"
                                + "Types: deb\nURIs: http://s.test/debian-security/\n"
                                + "Suites: trixie-security\n");
    }

    @Test
    void debianMovesToTheNextMirrorAndItsSecurityMirrorOnlyWhenTheMirrorFailed() {
        final List<List<String>> attempts = new ArrayList<>();
        final List<Duration> limits = new ArrayList<>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            if (command.get(1).equals("rm")) {
                                return new Commands.Result(0, "");
                            }
                            attempts.add(command);
                            limits.add(limit);
                            return attempts.size() == 1
                                    ? new Commands.Result(
                                            Commands.TIMED_OUT, "STEP: apt-get update\n")
                                    : new Commands.Result(0, EVERYTHING);
                        });

        install.checkDebian("Debian 13", VERSION, out.report);

        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(0).getLast())
                .contains("URIs: http://first.test/debian/")
                .contains("URIs: http://first.test/debian-security/");
        assertThat(attempts.get(1).getLast())
                .contains("URIs: http://second.test/debian/")
                .contains("URIs: http://second.test/debian-security/")
                .doesNotContain("first.test");
        assertThat(limits)
                .as("each Debian attempt keeps five minutes")
                .containsOnly(Duration.ofMinutes(5));
        assertThat(out.report.failures()).as(out.text()).isZero();
    }

    @Test
    void aPackageFailureOnDebianIsNotRetriedOnAnotherMirror() {
        final List<List<String>> attempts = new ArrayList<>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            attempts.add(command);
                            return new Commands.Result(
                                    0,
                                    "FAILED: installing porelo\nFAILED:   E: Unable to locate package\n");
                        });

        install.checkDebian("Debian 13", VERSION, out.report);

        assertThat(attempts).as("the package, not the mirror, failed").hasSize(1);
        assertThat(out.report.failures()).isPositive();
    }

    @Test
    void everyPodmanRunNeverPullsAndAMissingImageIsNamed() {
        final List<List<String>> attempts = new ArrayList<>();
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            attempts.add(command);
                            return new Commands.Result(
                                    125, "Error: " + Main.UBUNTU + ": image not known\n");
                        });

        install.checkUbuntu("Ubuntu 26.04", VERSION, out.report);
        install.checkDebian("Debian 13", VERSION, out.report);
        install.check("Fedora", Main.FEDORA, install.fedora(), VERSION, out.report);

        assertThat(attempts)
                .isNotEmpty()
                .allSatisfy(command -> assertThat(command).contains("--pull=never"));
        assertThat(out.text())
                .contains("the image " + Main.UBUNTU + " is not loaded")
                .contains("porelo-image.sh fetch and load");
    }
}
