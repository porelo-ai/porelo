package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstalledBuildReaderTest {

    private static final Target TARGET =
            new Target("git@forge.example:owner/name.git", "", "secret");

    @TempDir Path directory;

    @Test
    void theAdapterChildHasNoNewPrivileges() throws Exception {
        final PrivilegeProbe result = privilegeProbe("cat /proc/self/status");
        assertThat(result.output()).containsPattern("(?m)^NoNewPrivs:\\s+1$");
        assertThat(result.exit()).isZero();
    }

    @Test
    void theAdapterChildCannotUseSudo() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Files.isExecutable(Path.of("/usr/bin/sudo")), "sudo is not installed");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                !"root".equals(System.getProperty("user.name")),
                "sudo refusal requires an unprivileged user");
        final PrivilegeProbe result = privilegeProbe("/usr/bin/sudo -n true");
        assertThat(result.output()).contains("sudo:", "no new privileges");
        assertThat(result.exit()).isNotZero();
    }

    private record PrivilegeProbe(int exit, String output) {}

    private PrivilegeProbe privilegeProbe(String input) throws Exception {
        final Path payload = directory.resolve("privilege-probe");
        Files.writeString(payload, "#!/bin/sh\nexec " + input + "\n");
        Files.setPosixFilePermissions(payload, PosixFilePermissions.fromString("rwx------"));
        final ProcessBuilder builder =
                new ProcessBuilder(
                        InstalledBuildReader.command(
                                payload,
                                directory.resolve("unused.sock"),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT));
        assertThat(builder.command()).contains("--no-new-privs");
        builder.environment().put("LC_ALL", "C");
        final Process child = builder.redirectErrorStream(true).start();
        try {
            assertThat(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return new PrivilegeProbe(
                    child.exitValue(),
                    new String(
                            child.getInputStream().readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            assertThat(child.destroyForcibly().waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("child cleaned up")
                    .isTrue();
        }
    }

    @Test
    void everyForgeServiceStartsWithoutNewPrivileges() {
        assertThat(
                        InstalledBuildReader.command(
                                Path.of("/opt/adapter"),
                                Path.of("/run/a.sock"),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT))
                .startsWith(
                        org.fuin.porelo.wire.SystemProgram.find("setpriv").toString(),
                        "--no-new-privs",
                        "--",
                        "/opt/adapter");
    }

    @Test
    void asksAReaderOverItsSocketAndHearsEveryAnswerAsItWasGiven() throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(FakeReader.class), "fake"), socket())) {

            assertThat(reader.forge()).isEqualTo("fake");
            assertThat(reader.head(TARGET, "main")).isEqualTo("a".repeat(40));
            assertThat(reader.head(TARGET, "gone"))
                    .as("a branch the forge does not have")
                    .isEmpty();
            assertThat(reader.build(TARGET, "c".repeat(40), Build.Logs.FAILURE))
                    .isEqualTo(new Build(Build.SUCCESS, ""));
            assertThat(reader.build(TARGET, "c".repeat(40), Build.Logs.ALL).jobs())
                    .as("which logs are wanted crosses the socket")
                    .singleElement()
                    .satisfies(job -> assertThat(job.logText()).isEqualTo("all green\n"));
            final Build failed = reader.build(TARGET, "f".repeat(40), Build.Logs.FAILURE);
            assertThat(failed.verdict()).isEqualTo(Build.FAILURE);
            assertThat(failed.jobs())
                    .singleElement()
                    .satisfies(
                            job -> {
                                assertThat(job.name()).isEqualTo("Build / unit tests");
                                assertThat(job.result()).isEqualTo("failure");
                                assertThat(job.log())
                                        .as("the log as bytes, a NUL among them")
                                        .isEqualTo(FakeReader.LOG);
                            });
        }
    }

    @Test
    void hearsARefusalAsTheRefusalItIsWithWhenToAskAgain() throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(FakeReader.class), "fake"), socket())) {

            assertThatThrownBy(() -> reader.build(TARGET, "r".repeat(40), Build.Logs.FAILURE))
                    .isInstanceOfSatisfying(
                            BuildRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(BuildRefused.Reason.RATE_LIMITED);
                                assertThat(refused.retryAfterSeconds()).isEqualTo(30);
                                assertThat(refused.detail()).contains("rate limit");
                            });
            assertThatThrownBy(
                            () -> reader.head(new Target(TARGET.upstream(), "", "wrong"), "main"))
                    .isInstanceOfSatisfying(
                            BuildRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(BuildRefused.Reason.CREDENTIAL_REFUSED));
        }
    }

    @Test
    void aRefusalsRetryAfterIsWholeSecondsAndAFractionIsRefusedRatherThanCut() {
        assertThat(InstalledBuildReader.retryAfter(Map.of("retryAfter", 30L))).isEqualTo(30);
        assertThat(InstalledBuildReader.retryAfter(Map.of())).as("none said is no wait").isZero();
        assertThatThrownBy(() -> InstalledBuildReader.retryAfter(Map.of("retryAfter", 0.5)))
                .as("half a second is not read as asking again at once")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("retryAfter");
    }

    @Test
    void startsAReaderAgainWhoseProcessEndedSoTheNextQuestionIsAnswered() throws IOException {

        // A reader that did not answer within its limit is killed, and the watch tries again later:
        // with the same ended reader, every later round said "Porelo cannot read builds" until the
        // task was started again.
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(FakeReader.class), "fake"), socket())) {
            assertThatThrownBy(() -> reader.build(TARGET, "x".repeat(40), Build.Logs.FAILURE))
                    .isInstanceOf(BuildReaderException.class);

            assertThat(reader.head(TARGET, "main")).isEqualTo("a".repeat(40));
        }
    }

    @Test
    void handsOverTheMostJobsWithTheirLogsInOneAnswer() throws IOException {

        // Fifty full logs are 4.4 MB in base64, past the 4 MiB a varlink message may hold: the
        // answer was refused in every round, for as long as the commit was watched.
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(FakeReader.class), "fake"), socket())) {
            final Build build = reader.build(TARGET, "m".repeat(40), Build.Logs.ALL);

            assertThat(build.jobs())
                    .hasSize(Build.MOST_JOBS)
                    .allSatisfy(
                            job ->
                                    assertThat(job.logText())
                                            .as("each log's end, where it failed")
                                            .endsWith("END\n"));
        }
    }

    @Test
    void refusesAnAdapterThatDescribesNothingByName() throws IOException {
        // An old adapter must not silently answer a renamed method or hide behind a startup
        // failure: the catalog lists it refused, and no reader is made of it.
        final Path executable = script("echo 'no describe here'");
        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "fake", Catalogs.of(executable, "fake"), socket()))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter fake is refused")
                .hasMessageContaining("itself");
        assertThat(socket()).as("a refused adapter leaves no socket").doesNotExist();
    }

    @Test
    void refusesAReaderThatSpeaksAnotherVersionOfTheProtocol() throws IOException {
        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "fake",
                                        Catalogs.of(java(OtherVersion.class), "fake"),
                                        socket()))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter fake")
                .hasMessageContaining("Build version 99")
                .hasMessageContaining("does not speak");
    }

    @Test
    void refusesAReaderOfAnotherForge() throws IOException {
        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "forge",
                                        Catalogs.of(java(FakeReader.class), "forge"),
                                        socket()))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("The adapter forge is refused")
                .hasMessageContaining("is the adapter 'fake'");
    }

    @Test
    void saysWhatAReaderSaidThatEndedWithoutBecomingReady() throws IOException {
        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "fake",
                                        Catalogs.of(
                                                describing("echo 'no config here'; exit 3"),
                                                "fake"),
                                        socket()))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("exited without becoming ready")
                .hasMessageContaining("no config here");
    }

    @Test
    void aReaderIsStartedWithTheFactorsItsStarterHolds() throws IOException {
        final Path reader = describing("echo \"$@\"; exit 3");
        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "fake",
                                        Catalogs.of(reader, "fake"),
                                        socket(),
                                        org.fuin.porelo.wire.LimitFactors.parse("machines=2")))
                .as("the line comes before the mode, every factor written")
                .hasMessageContaining(
                        "--limits services=1.0,machines=2.0,polling=1.0,retries=1.0 serve "
                                + socket());
        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "fake", Catalogs.of(reader, "fake"), socket()))
                .as("at 1.0 the line is still written whole")
                .hasMessageContaining(
                        "--limits services=1.0,machines=1.0,polling=1.0,retries=1.0 serve ");
    }

    // A reader bounds a whole call by 300 s itself and answers why; Porelo must not give up first.
    @Test
    void aCallOutlastsTheReadersOwnBoundOfFiveMinutes() {
        assertThat(InstalledBuildReader.callLimit(org.fuin.porelo.wire.LimitFactors.DEFAULT))
                .as("above the 300 s a reader bounds its own call by, so its answer arrives")
                .isGreaterThan(Duration.ofSeconds(300));
    }

    @Test
    void itsTimeLimitsFollowTheServicesAndMachinesFactors() {
        final org.fuin.porelo.wire.LimitFactors doubled =
                org.fuin.porelo.wire.LimitFactors.parse("services=2,machines=2");
        final org.fuin.porelo.wire.LimitFactors plain = org.fuin.porelo.wire.LimitFactors.DEFAULT;

        assertThat(InstalledBuildReader.callLimit(doubled)).isEqualTo(Duration.ofSeconds(660));
        assertThat(InstalledBuildReader.endWait(doubled)).isEqualTo(Duration.ofSeconds(10));
        assertThat(InstalledBuildReader.readyLimit(plain)).isEqualTo(Duration.ofSeconds(10));
        assertThat(InstalledBuildReader.callLimit(plain)).isEqualTo(Duration.ofSeconds(330));
        assertThat(InstalledBuildReader.endWait(plain)).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void aReaderBecomingReadyFollowsTheMachinesFactorAndNotTheServicesOne() {
        assertThat(
                        InstalledBuildReader.readyLimit(
                                org.fuin.porelo.wire.LimitFactors.parse("services=2")))
                .isEqualTo(Duration.ofSeconds(10));
        assertThat(
                        InstalledBuildReader.readyLimit(
                                org.fuin.porelo.wire.LimitFactors.parse("machines=2")))
                .isEqualTo(Duration.ofSeconds(20));
    }

    @Test
    void aReaderThatNeverSaysItIsReadyIsGivenUpOnAtTheLimitUnderTheMachinesFactor()
            throws IOException {
        final Path silent = describing("sleep 600");
        final long started = System.nanoTime();

        assertThatThrownBy(
                        () ->
                                new InstalledBuildReader(
                                        "fake",
                                        Catalogs.of(silent, "fake"),
                                        socket(),
                                        org.fuin.porelo.wire.LimitFactors.parse("machines=0.1")))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("did not answer within 1 seconds");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(6));
    }

    @Test
    void findsAReaderInTheFirstDirectoryThatHoldsItAndNamesWhereItLookedWhenNoneDoes()
            throws IOException {
        final Path own = Files.createDirectories(directory.resolve("own"));
        final Path packaged = Files.createDirectories(directory.resolve("packaged"));
        executable(packaged.resolve("fake").resolve("adapter"), "exit 0");

        assertThat(InstalledBuildReader.find("fake", List.of(own, packaged)))
                .isEqualTo(packaged.resolve("fake").resolve("adapter"));
        executable(own.resolve("fake").resolve("adapter"), "exit 0");
        assertThat(InstalledBuildReader.find("fake", List.of(own, packaged)))
                .as("the account's own first")
                .isEqualTo(own.resolve("fake").resolve("adapter"));
        assertThatThrownBy(() -> InstalledBuildReader.find("forge", List.of(own, packaged)))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("No build reader for 'forge'")
                .hasMessageContaining(own.toString())
                .hasMessageContaining(packaged.toString());
        assertThatThrownBy(() -> InstalledBuildReader.find("../fake", List.of(own)))
                .as("a name is never a path")
                .isInstanceOf(BuildReaderException.class);
    }

    @Test
    void asksNoLogsOfAnAdapterThatDoesNotServeReadLog() throws IOException {
        // A call for a log the adapter does not serve would be answered NotSupported and no build
        // read at all: the build is asked for with no logs instead.
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(StatusOnly.class), "fake"), socket())) {

            assertThat(reader.description().serves("build", "read-log")).isFalse();
            final Build failed = reader.build(TARGET, "f".repeat(40), Build.Logs.ALL);
            assertThat(failed.verdict()).isEqualTo(Build.FAILURE);
            assertThat(failed.jobs())
                    .singleElement()
                    .satisfies(job -> assertThat(job.log()).as("no log asked, none sent").isNull());
            assertThat(failed.detail())
                    .as("the downgrade is said, naming the adapter and the function")
                    .contains("fake")
                    .contains("read-log");
            assertThat(reader.build(TARGET, "f".repeat(40), Build.Logs.NONE).detail())
                    .as("nothing is said of logs that were not asked for")
                    .isEmpty();
        }
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(FakeReader.class), "fake"), socket())) {

            final Build served = reader.build(TARGET, "f".repeat(40), Build.Logs.ALL);
            assertThat(served.jobs())
                    .singleElement()
                    .satisfies(job -> assertThat(job.log()).as("served: asked").isNotNull());
            assertThat(served.detail()).as("nothing to say").doesNotContain("read-log");
        }
    }

    @Test
    void refusesToLendATokenToAnAdapterWhoseBuildServiceTakesNoneBeforeAnythingIsSent()
            throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(SshKeyOnly.class), "fake"), socket())) {
            assertThatThrownBy(() -> reader.head(TARGET, "main"))
                    .isInstanceOfSatisfying(
                            AdapterRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.CREDENTIAL_KIND_REFUSED);
                                assertThat(refused.getMessage())
                                        .contains("build service of the adapter fake")
                                        .contains("takes no credential of kind token");
                            });
        }
        assertThat(directory.resolve("called"))
                .as("no Head or Build reached the adapter, so no token was sent")
                .doesNotExist();
    }

    /** An adapter whose build service takes an ssh key alone; any call it gets is recorded. */
    public static final class SshKeyOnly {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         */
        public static void main(final String[] arguments) {
            if (arguments[arguments.length - 1].equals("describe")) {
                System.out.println(
                        org.fuin.porelo.wire.Json.write(
                                AdapterDescription.of(
                                                "fake",
                                                List.of(),
                                                AdapterDescription.Service.of(
                                                        ForgeContracts.BUILD,
                                                        List.of("ssh-key"),
                                                        "read-status"))
                                        .asMap()));
                return;
            }
            final Path socket = Path.of(arguments[arguments.length - 1]);
            try (VarlinkServer server = new VarlinkServer(socket, AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) ->
                                replies.last(
                                        AdapterDescription.of(
                                                        "fake",
                                                        List.of(),
                                                        AdapterDescription.Service.of(
                                                                ForgeContracts.BUILD,
                                                                List.of("ssh-key"),
                                                                "read-status"))
                                                .asMap()));
                server.serving(BuildProtocol.INTERFACE, "interface " + BuildProtocol.INTERFACE);
                server.method(
                        BuildProtocol.INTERFACE,
                        "Head",
                        Allowed.OWNER,
                        (caller, parameters, replies) -> {
                            record(socket, "Head");
                            replies.last(Map.of("commit", ""));
                        });
                System.out.println("ready " + socket);
                System.out.flush();
                server.run();
            }
        }

        private static void record(final Path socket, final String call) {
            try {
                Files.writeString(socket.resolveSibling("called"), call);
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
    }

    @Test
    void hearsAFunctionTheDescribeNamedAndTheAdapterRefusesAsNotSupportedByName()
            throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(Leaky.class), "fake"), socket())) {

            assertThatThrownBy(() -> reader.head(TARGET, "unsupported"))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("read-log");
                                assertThat(refused.getMessage()).contains("fake").contains("build");
                            });
        }
    }

    @Test
    void anAdaptersErrorTextNeverCarriesTheLentToken() throws IOException {
        try (InstalledBuildReader reader =
                new InstalledBuildReader(
                        "fake", Catalogs.of(java(Leaky.class), "fake"), socket())) {

            assertThatThrownBy(() -> reader.head(TARGET, "refused"))
                    .as("a refusal's detail")
                    .isInstanceOfSatisfying(
                            BuildRefused.class,
                            refused ->
                                    assertThat(refused.detail())
                                            .contains("[token]")
                                            .doesNotContain(TARGET.token())
                                            .hasSizeLessThan(1024));
            assertThatThrownBy(() -> reader.head(TARGET, "other"))
                    .as("an error the contract does not name")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("[token]")
                    .hasMessageNotContaining(TARGET.token())
                    .satisfies(failed -> assertThat(failed.getMessage().length()).isLessThan(1024));
        }
    }

    /** An adapter that answers Head with errors that echo the token. */
    public static final class Leaky {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         */
        public static void main(final String[] arguments) {
            if (arguments[arguments.length - 1].equals("describe")) {
                System.out.println(
                        org.fuin.porelo.wire.Json.write(new FakeReader().describe().asMap()));
                return;
            }
            final Path socket = Path.of(arguments[arguments.length - 1]);
            try (VarlinkServer server = new VarlinkServer(socket, AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) ->
                                replies.last(new FakeReader().describe().asMap()));
                server.serving(BuildProtocol.INTERFACE, "interface " + BuildProtocol.INTERFACE);
                server.method(
                        BuildProtocol.INTERFACE,
                        "Head",
                        Allowed.OWNER,
                        (caller, parameters, replies) -> {
                            final String token = String.valueOf(parameters.get("token"));
                            switch (String.valueOf(parameters.get("branch"))) {
                                case "unsupported" ->
                                        throw new VarlinkException(
                                                BuildProtocol.NOT_SUPPORTED,
                                                Map.of("function", "read-log"));
                                case "refused" ->
                                        throw new VarlinkException(
                                                BuildProtocol.INTERFACE + ".CredentialRefused",
                                                Map.of(
                                                        "detail",
                                                        "Bearer " + token + " " + "z".repeat(5000),
                                                        "retryAfter",
                                                        0L));
                                default ->
                                        throw new VarlinkException(
                                                BuildProtocol.INTERFACE + ".Mystery",
                                                Map.of(
                                                        "message",
                                                        "Bearer "
                                                                + token
                                                                + " "
                                                                + "z".repeat(5000)));
                            }
                        });
                System.out.println("ready " + socket);
                System.out.flush();
                server.run();
            }
        }
    }

    /** A reader that serves the build status and no log. */
    public static final class StatusOnly implements BuildReader {

        private final FakeReader builds = new FakeReader();

        /**
         * Runs it.
         *
         * @param arguments As every reader takes them.
         */
        public static void main(final String[] arguments) {
            BuildMain.run(new StatusOnly(), arguments);
        }

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "fake",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"));
        }

        @Override
        public String head(final Target target, final String branch) {
            return builds.head(target, branch);
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            return builds.build(target, commit, logs);
        }
    }

    /** A reader that describes a build service of a version no Porelo speaks. */
    public static final class OtherVersion {

        /**
         * Serves.
         *
         * @param arguments {@code --limits <line> serve <socket>}: the socket comes last.
         */
        public static void main(final String[] arguments) {
            if (arguments[arguments.length - 1].equals("describe")) {
                System.out.println(
                        org.fuin.porelo.wire.Json.write(
                                new AdapterDescription(
                                                "fake",
                                                List.of(
                                                        new AdapterDescription.Service(
                                                                "build",
                                                                "Build",
                                                                99,
                                                                List.of("read-status"),
                                                                List.of("token"))),
                                                List.of())
                                        .asMap()));
                return;
            }
            try (VarlinkServer server =
                    new VarlinkServer(
                            Path.of(arguments[arguments.length - 1]), AdapterProtocol.INTERFACE)) {
                server.method(
                        "Describe",
                        Allowed.OWNER,
                        (caller, parameters, replies) ->
                                replies.last(
                                        new AdapterDescription(
                                                        "fake",
                                                        List.of(
                                                                new AdapterDescription.Service(
                                                                        "build",
                                                                        "Build",
                                                                        99,
                                                                        List.of("read-status"),
                                                                        List.of("token"))),
                                                        List.of())
                                                .asMap()));
                System.out.println("ready " + arguments[arguments.length - 1]);
                System.out.flush();
                server.run();
            }
        }
    }

    private Path socket() {
        return directory.resolve("r.sock");
    }

    private Path java(final Class<?> main) throws IOException {
        return script(
                "exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"");
    }

    /** A script that describes itself as the fake adapter and otherwise runs the body. */
    private Path describing(final String body) throws IOException {
        return script(
                "if [ \"$1\" = describe ]; then cat <<'EOF'\n"
                        + org.fuin.porelo.wire.Json.write(new FakeReader().describe().asMap())
                        + "\nEOF\nexit 0; fi\n"
                        + body);
    }

    private Path script(final String body) throws IOException {
        return executable(directory.resolve("reader-" + System.nanoTime()), body);
    }

    private static Path executable(final Path file, final String body) throws IOException {
        Files.createDirectories(file.getParent());
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwx------"));
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    @Test
    void aDirectoryThatExistsAndCannotBeListedIsSaidInTheReadersOwnException() throws IOException {
        final Path root = directory.resolve("adapters");
        Files.writeString(root, "a file where the directory belongs");

        assertThatThrownBy(() -> InstalledBuildReader.find("forge", List.of(root)))
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("Cannot list " + root);
    }
}
