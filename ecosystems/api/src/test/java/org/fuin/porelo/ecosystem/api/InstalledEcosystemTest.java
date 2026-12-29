package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.adapter.ecosystem.Operation;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.TraceContext;
import org.fuin.porelo.contracts.http.standin.Script;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstalledEcosystemTest {

    private static final Path HOME = Path.of("/people/one");

    private static final Tool JAVA =
            new Tool(
                    "java",
                    "Java",
                    "25",
                    "",
                    List.of(new ToolAsk("[25,26)", "pom.xml", 14, Finding.Origin.CHECKOUT)),
                    List.of("java.version"));

    @TempDir Path directory;

    private static final Contract LATER_ECOSYSTEM =
            new Contract(
                    "build-tool",
                    "Ecosystem",
                    EcosystemContracts.BUILD_TOOL.major(),
                    2,
                    List.of(
                            new Function("detect", true, 0, List.of("Detect")),
                            new Function("configure", true, 0, List.of("Configure")),
                            new Function("resolve", false, 2, List.of("Resolve"))));

    @Test
    void anOlderMinorStartsAndItsMissingFunctionIsNeverCalled() throws IOException {
        final Path log = directory.resolve("calls.log");
        final Path executable = named("fake", MinorEcosystem.class, "1", log.toString());

        try (var plugin =
                new InstalledEcosystem(
                        executable, run(), LimitFactors.DEFAULT, List.of(LATER_ECOSYSTEM))) {
            assertThat(plugin.description().service("build-tool").orElseThrow().minor())
                    .isEqualTo(1);
            assertThat(plugin.description().serves("build-tool", "resolve")).isFalse();
            assertThat(plugin.detect(directory, HOME))
                    .isEqualTo(
                            new Detection(
                                    new ProjectKind("java", "Java"),
                                    List.of(),
                                    List.of(),
                                    List.of()));
            assertThatThrownBy(() -> plugin.resolve(directory, HOME, List.of(), List.of()))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("resolve");
                                assertThat(refused.getMessage())
                                        .contains("fake", "build-tool", "resolve");
                            });
            assertThat(plugin.configure(List.of())).isEmpty();
        }

        assertThat(Files.readAllLines(log)).containsExactly("Describe", "Detect", "Configure");
    }

    @Test
    void aHigherMinorIsRefusedBeforeAnyEcosystemCall() throws IOException {
        final Path log = directory.resolve("calls.log");
        final Path executable = named("fake", MinorEcosystem.class, "3", log.toString());

        assertThatThrownBy(
                        () ->
                                new InstalledEcosystem(
                                        executable,
                                        run(),
                                        LimitFactors.DEFAULT,
                                        List.of(LATER_ECOSYSTEM)))
                .isInstanceOf(EcosystemException.class)
                .hasMessageContaining(
                        "The adapter fake describes Ecosystem 7.3; this Porelo serves Ecosystem 7.0"
                                + " to 7.2")
                .hasMessageContaining(executable.toString());
        assertThat(Files.readAllLines(log)).containsExactly("Describe");
        assertThat(run()).isEmptyDirectory();
    }

    /** A minor-versioned plugin that records every method, including the one it leaves out. */
    public static final class MinorEcosystem {

        /**
         * Serves the fixed answers.
         *
         * @param given The normal serve arguments, then the minor and call log.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            final Path log = Path.of(arguments[3]);
            final AdapterDescription description =
                    AdapterDescription.of(
                            "fake",
                            List.of(),
                            new AdapterDescription.Service(
                                    "build-tool",
                                    "Ecosystem",
                                    EcosystemContracts.BUILD_TOOL.major(),
                                    Integer.parseInt(arguments[2]),
                                    List.of("detect", "configure"),
                                    List.of()));
            final Map<String, Object> empty =
                    Map.of(
                            "kind", Map.of("key", "java", "name", "Java"),
                            "findings", List.of(),
                            "tools", List.of(),
                            "unplaced", List.of(),
                            "files", List.of());
            ScriptedPlugin.serve(
                    arguments[1],
                    server -> {
                        server.on(
                                org.fuin.porelo.contracts.adapter.adapter.Operation.DESCRIBE,
                                logged(log, "Describe", description.asMap()));
                        server.on(Operation.DETECT, logged(log, "Detect", empty));
                        server.on(Operation.CONFIGURE, logged(log, "Configure", empty));
                        server.on(Operation.RESOLVE, logged(log, "Resolve", empty));
                    },
                    () -> {});
        }

        private static Script logged(
                final Path log, final String call, final Map<String, Object> answer) {
            return (received, answering) -> {
                Files.writeString(
                        log,
                        call + "\n",
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
                answering.document(answer);
            };
        }
    }

    @Test
    void asksAPluginOverItsSocketAndHearsEveryAnswerAsItWasGiven() throws IOException {
        try (InstalledEcosystem plugin = new InstalledEcosystem(fake(), run())) {

            assertThat(plugin.ecosystem()).isEqualTo("fake");

            final Detection detection = plugin.detect(Path.of("/work/project"), HOME);
            assertThat(detection.findings())
                    .as("every field crosses the socket, the directory and home it was given too")
                    .containsExactly(
                            new Finding(
                                    Finding.Part.TOOLS,
                                    "java.version",
                                    "25",
                                    "pom.xml",
                                    14,
                                    Finding.Origin.CHECKOUT,
                                    false,
                                    "/work/project"),
                            new Finding(
                                    Finding.Part.RULES,
                                    "credential",
                                    "repository/corp",
                                    ".m2/settings.xml",
                                    3,
                                    Finding.Origin.YOURS,
                                    false,
                                    HOME.toString()));
            assertThat(detection.unplaced())
                    .containsExactly(
                            new Unplaced("pom.xml", 40, "a profile activated by a property", true));
            assertThat(detection.kind()).isEqualTo(new ProjectKind("java", "Java"));
            assertThat(detection.tools()).containsExactly(JAVA);

            assertThat(
                            plugin.configure(
                                    List.of(
                                            new Repository("corp", "http://127.0.0.1:1/corp/"),
                                            new Repository("private", "http://127.0.0.1:1/p/"))))
                    .containsExactly(
                            new File(".fake/corp", "http://127.0.0.1:1/corp/", false),
                            new File(".fake/private", "http://127.0.0.1:1/p/", true));
        }
    }

    @Test
    void aTracedPluginOpensItsTelemetryOnceContinuesEachCallsTraceAndEndsItWhenStopped()
            throws IOException {
        final String trace = "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01";
        final Path journal = directory.resolve("journal");
        final Path executable = named("fake", TracedEcosystem.class, journal.toString());
        final List<String> ended = new java.util.ArrayList<>();
        final ClientTracer tracer =
                operation ->
                        new ClientCall() {
                            @Override
                            public TraceContext trace() {
                                return new TraceContext(trace, null);
                            }

                            @Override
                            public void ended(final @Nullable String error) {
                                ended.add(operation.call() + " " + error);
                            }
                        };

        try (InstalledEcosystem plugin =
                new InstalledEcosystem(
                        executable,
                        run(),
                        LimitFactors.DEFAULT,
                        Map.of(
                                "OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:9",
                                "OTEL_EXPORTER_OTLP_HEADERS", "authorization=marker"),
                        tracer)) {
            plugin.detect(directory, HOME);
        }

        assertThat(Files.readAllLines(journal))
                .containsExactly(
                        "opened for http://127.0.0.1:9, 0 header settings",
                        "made with on",
                        "Detect " + trace,
                        "ended on");
        assertThat(ended).containsExactly("Describe null", "Detect null");
    }

    @Test
    void sendsTheExtensionToThePluginProcessAndNothingWhenThereIsNone() throws IOException {
        try (InstalledEcosystem plugin = new InstalledEcosystem(fake(), run())) {
            final List<Repository> corp =
                    List.of(new Repository("corp", "http://127.0.0.1:1/corp/"));

            assertThat(
                            plugin.configure(
                                    corp, new Extension(Map.of("mirrorOf", Map.of("corp", "*")))))
                    .as("the block crossed the process boundary unchanged")
                    .contains(
                            new File(".fake/extension", "{\"mirrorOf\":{\"corp\":\"*\"}}", false));
            assertThat(plugin.configure(corp, Extension.NONE))
                    .as("no block, no parameter")
                    .extracting(File::path)
                    .containsExactly(".fake/corp");
        }
    }

    @Test
    void hearsARefusalAsTheRefusalItIs() throws IOException {
        try (InstalledEcosystem plugin = new InstalledEcosystem(fake(), run())) {

            assertThatThrownBy(() -> plugin.detect(Path.of("/work/other"), HOME))
                    .isInstanceOfSatisfying(
                            EcosystemRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(EcosystemRefused.Reason.NOT_RECOGNIZED));
            assertThatThrownBy(() -> plugin.detect(Path.of("/work/locked"), HOME))
                    .isInstanceOfSatisfying(
                            EcosystemRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(EcosystemRefused.Reason.UNREADABLE);
                                assertThat(refused.detail()).isEqualTo("pom.xml: permission");
                            });
        }
    }

    @Test
    void startsAPluginAgainWhoseProcessEndedSoTheNextQuestionIsAnswered() throws IOException {
        try (InstalledEcosystem plugin = new InstalledEcosystem(fake(), run())) {
            assertThatThrownBy(() -> plugin.detect(Path.of("/work/gone"), HOME))
                    .isInstanceOf(EcosystemException.class);

            assertThat(plugin.detect(Path.of("/work/project"), HOME).findings()).hasSize(2);
        }
    }

    @Test
    void refusesAPluginOfAnotherContractVersionNamingTheProgram() throws IOException {
        for (final String version : List.of("6.0", "8.0", "7.1", "7", "4294967303.0")) {
            final Path executable = named("fake", Version.class, version);
            assertThatThrownBy(() -> new InstalledEcosystem(executable, run()))
                    .as("version %s, older or newer, is refused alike", version)
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining(executable.toString());
            assertThat(run()).as("a refused plugin leaves nothing behind").isEmptyDirectory();
        }
    }

    @Test
    void acceptsAPluginOfTheContractVersionAndIgnoresTheFieldsItAdded() throws IOException {
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(
                        named("fake", Version.class, EcosystemContracts.BUILD_TOOL.version()),
                        run())) {

            assertThat(plugin.detect(Path.of("/work/project"), HOME).findings())
                    .extracting(Finding::key)
                    .as("a field this Porelo does not know is left aside")
                    .containsExactly("java.version");
        }
    }

    @Test
    void refusesAPluginThatNamesAnotherEcosystemThanItsFile() throws IOException {
        final Path executable = named("gradle-like", FakeEcosystem.class);
        assertThatThrownBy(() -> new InstalledEcosystem(executable, run()))
                .isInstanceOf(EcosystemException.class)
                .hasMessageContaining(executable.toString())
                .hasMessageContaining("'fake'")
                .hasMessageContaining("'gradle-like'");
    }

    @Test
    void keepsAMissingDescribeAsAStartupFailureNamingTheError() throws IOException {
        final Path executable = named("fake", NoDescribe.class);
        assertThatThrownBy(() -> new InstalledEcosystem(executable, run()))
                .isInstanceOf(EcosystemException.class)
                .hasMessageContaining(executable.toString())
                .hasMessageContaining("MethodNotFound");
    }

    @Test
    void itsTimeLimitsFollowTheServicesAndMachinesFactors() {
        final org.fuin.porelo.wire.LimitFactors doubled =
                org.fuin.porelo.wire.LimitFactors.parse("services=2,machines=2");
        final org.fuin.porelo.wire.LimitFactors plain = org.fuin.porelo.wire.LimitFactors.DEFAULT;

        assertThat(InstalledEcosystem.callLimit(doubled)).isEqualTo(Duration.ofSeconds(240));
        assertThat(InstalledEcosystem.resolveLimit(doubled)).isEqualTo(Duration.ofSeconds(40));
        assertThat(InstalledEcosystem.endWait(doubled)).isEqualTo(Duration.ofSeconds(10));
        assertThat(InstalledEcosystem.readyLimit(plain)).isEqualTo(Duration.ofSeconds(10));
        assertThat(InstalledEcosystem.callLimit(plain)).isEqualTo(Duration.ofSeconds(120));
        assertThat(InstalledEcosystem.resolveLimit(plain)).isEqualTo(Duration.ofSeconds(20));
        assertThat(InstalledEcosystem.endWait(plain)).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void aPluginBecomingReadyFollowsTheMachinesFactorAndNotTheServicesOne() {
        assertThat(
                        InstalledEcosystem.readyLimit(
                                org.fuin.porelo.wire.LimitFactors.parse("services=2")))
                .isEqualTo(Duration.ofSeconds(10));
        assertThat(
                        InstalledEcosystem.readyLimit(
                                org.fuin.porelo.wire.LimitFactors.parse("machines=2")))
                .isEqualTo(Duration.ofSeconds(20));
    }

    @Test
    void aPluginThatNeverSaysItIsReadyIsGivenUpOnAtTheLimitUnderTheMachinesFactor()
            throws IOException {
        final Path executable = executable(directory.resolve("fake/adapter"), "sleep 600");
        final long started = System.nanoTime();

        assertThatThrownBy(
                        () ->
                                new InstalledEcosystem(
                                        executable,
                                        run(),
                                        org.fuin.porelo.wire.LimitFactors.parse("machines=0.1")))
                .isInstanceOf(EcosystemException.class)
                .hasMessageContaining("did not answer within 1 seconds");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(6));
    }

    @Test
    void saysWhatAPluginSaidThatEndedWithoutBecomingReady() throws IOException {
        final Path executable =
                executable(directory.resolve("fake/adapter"), "echo 'no idea'; exit 3");
        assertThatThrownBy(() -> new InstalledEcosystem(executable, run()))
                .isInstanceOf(EcosystemException.class)
                .hasMessageContaining("exited without becoming ready")
                .hasMessageContaining("no idea");
    }

    @Test
    void anErrorThatIsNoRefusalIsAFailureNamingIt() throws IOException {
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", DescribeOnly.class), run())) {
            assertThatThrownBy(() -> plugin.configure(List.of()))
                    .as("a real failure is not read as an old plugin")
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining("InvalidParameter");
        }
    }

    @Test
    void aFailureWhileAskedSaysWhyAndNothingThePluginSaidButItsErrorsName() throws IOException {
        // Harm: a plugin reads a person's settings files, and its error may quote a password.
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(
                        named("fake", Fails.class),
                        run(),
                        org.fuin.porelo.wire.LimitFactors.parse("services=0.1"))) {
            for (final Map.Entry<String, String> each :
                    Map.of(
                                    "prints",
                                            "it ended with exit code 3 (java.lang.IllegalStateException)",
                                    "quiet", "it ended with exit code 4",
                                    "silent", "it did not answer within 12 seconds",
                                    "message", "it answered the error Failed",
                                    "error",
                                            "it answered the error Failed (java.lang.StackOverflowError)",
                                    "unnamed", "it answered an error")
                            .entrySet()) {
                final Throwable thrown =
                        catchThrowable(() -> plugin.detect(Path.of("/w/" + each.getKey()), HOME));
                assertThat(thrown)
                        .as(each.getKey())
                        .isInstanceOf(EcosystemException.class)
                        .hasMessageEndingWith(each.getValue())
                        .hasMessageNotContaining(Fails.SECRET)
                        .hasNoCause();
            }
        }
    }

    @Test
    void anAnswerThatIsNoSecretIsNeverQuoted() throws IOException {
        // Harm: a secret in a member of the wrong kind reaches a message, and from there a log.
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", BadAnswers.class), run())) {
            for (final String id : List.of("blank", "listed")) {
                final Throwable thrown =
                        catchThrowable(
                                () -> plugin.offeredSecret(Path.of("/work/project"), HOME, id));
                assertThat(thrown)
                        .as(id)
                        .isInstanceOf(EcosystemException.class)
                        .hasMessageContaining("answered no secret")
                        .hasMessageNotContaining(BadAnswers.SECRET)
                        .hasNoCause();
            }
        }
    }

    @Test
    void aPluginLackingARequiredMethodFailsAndIsNeverReadAsNothingFound() throws IOException {
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", DescribeOnly.class), run())) {

            assertThatThrownBy(() -> plugin.detect(Path.of("/work/project"), HOME))
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining("MethodNotFound");
        }
    }

    @Test
    void refusesAnAnswerThatIsNotAFindingOrAFileInsideTheHome() throws IOException {
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", BadAnswers.class), run())) {

            assertThatThrownBy(() -> plugin.detect(Path.of("/work/project"), HOME))
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining("not a detection");
            assertThatThrownBy(() -> plugin.configure(List.of()))
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining("../outside");
        }
    }

    @Test
    void aResolveIsGivenThePluginsOwnFindingsAndToolsAndAnswersBoth() throws IOException {
        final Finding asked =
                new Finding(
                        Finding.Part.TOOLS,
                        "java.version",
                        "25",
                        "pom.xml",
                        14,
                        Finding.Origin.CHECKOUT,
                        false,
                        "");
        try (InstalledEcosystem plugin = InstalledEcosystem.forResolve(fake(), run(), Map.of())) {

            final Resolution resolution =
                    plugin.resolve(Path.of("/work/project"), HOME, List.of(asked), List.of(JAVA));

            assertThat(resolution.tools())
                    .as("the tools it was given, with the version it chose")
                    .containsExactly(
                            new Tool(
                                    "java",
                                    "Java",
                                    "25.0.1",
                                    "",
                                    JAVA.asks(),
                                    List.of("run.java.version")));
            assertThat(resolution.findings())
                    .as("what it was given and where crossed the socket, and its answer came back")
                    .containsExactlyElementsOf(
                            List.of(
                                    new Finding(
                                            Finding.Part.TOOLS,
                                            "run.java.version",
                                            "RUN echo java.version 25",
                                            "pom.xml",
                                            14,
                                            Finding.Origin.CHECKOUT,
                                            false,
                                            ""),
                                    new Finding(
                                            Finding.Part.TOOLS,
                                            "env.FAKE_DIRECTORY",
                                            "/work/project",
                                            "",
                                            0,
                                            Finding.Origin.MACHINE,
                                            false,
                                            "")));
        }
    }

    @Test
    void aPluginWithoutResolveCannotSayWhichIsNeverNothingFound() throws IOException {
        try (InstalledEcosystem plugin =
                InstalledEcosystem.forResolve(named("fake", DescribeOnly.class), run(), Map.of())) {
            assertThatThrownBy(
                            () ->
                                    plugin.resolve(
                                            Path.of("/work/project"), HOME, List.of(), List.of()))
                    .as(
                            "a describe that leaves resolve out is never asked, and the function is named")
                    .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                    .hasMessageContaining("resolve");
        }
        try (InstalledEcosystem plugin =
                InstalledEcosystem.forResolve(
                        withoutAShell("fake", ReportsEnvironment.class), run(), Map.of())) {
            assertThatThrownBy(
                            () ->
                                    plugin.resolve(
                                            Path.of("/work/project"), HOME, List.of(), List.of()))
                    .as("a plugin that keeps the interface's default answers NotSupported")
                    .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                    .hasMessageContaining("resolve");
        }
    }

    @Test
    void aPluginWithoutOfferedCredentialsCannotSayAndIsNeverAsked() throws IOException {
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", DescribeOnly.class), run())) {
            assertThatThrownBy(() -> plugin.offeredCredentials(Path.of("/work/project"), HOME))
                    .as("a describe that leaves it out is never asked, and the function is named")
                    .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                    .hasMessageContaining("offered-credentials");
            assertThatThrownBy(() -> plugin.offeredSecret(Path.of("/work/project"), HOME, "corp"))
                    .isInstanceOf(org.fuin.porelo.wire.adapter.FunctionNotSupported.class)
                    .hasMessageContaining("offered-secret");
        }
    }

    @Test
    void aResolveLongerThanItsBoundIsAFailureNotAnAnswer() throws IOException {
        try (InstalledEcosystem plugin = InstalledEcosystem.forResolve(fake(), run(), Map.of())) {
            final long started = System.nanoTime();

            assertThatThrownBy(
                            () ->
                                    plugin.resolve(
                                            Path.of("/work/slow"),
                                            HOME,
                                            List.of(),
                                            List.of(),
                                            java.time.Duration.ofSeconds(1)))
                    .isInstanceOf(EcosystemException.class)
                    .hasMessageContaining("did not answer within 1 seconds");
            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .as("the bound holds, not the plugin's half minute")
                    .isLessThan(Duration.ofSeconds(15));
        }
    }

    @Test
    void aPluginStartedForResolveHasTheProxySettingsAndNothingElse() throws Exception {
        final Map<String, String> given = new java.util.HashMap<>();
        given.put("HTTPS_PROXY", ReportsProxy.VALUE);
        given.put("no_proxy", ReportsProxy.VALUE);
        given.put("NO_PROXY", " ");
        given.put("MADE_UP_SECRET", ReportsProxy.VALUE);
        try (InstalledEcosystem plugin =
                InstalledEcosystem.forResolve(
                        withoutAShell("fake", ReportsProxy.class), run(), given)) {

            // Names and a comparison only: a red run must not print a value.
            assertThat(plugin.resolve(Path.of("/work"), HOME, List.of(), List.of()).findings())
                    .extracting(Finding::key, Finding::value)
                    .as("each proxy setting given, as given, and no other variable, a blank none")
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple("env.HTTPS_PROXY", "as given"),
                            org.assertj.core.groups.Tuple.tuple("env.no_proxy", "as given"));
        }
    }

    /** A plugin whose Resolve says which variables it has, and whether each is the one given. */
    public static final class ReportsProxy implements Ecosystem {

        /** What each test's proxy setting holds. */
        static final String VALUE = "http://someone:not-a-real-one@proxy.example:3128";

        /**
         * Runs it.
         *
         * @param arguments The script it was started through, then as every plugin takes them.
         */
        public static void main(final String[] arguments) {
            EcosystemMain.run(
                    new ReportsProxy(), Arrays.copyOfRange(arguments, 1, arguments.length));
        }

        @Override
        public String ecosystem() {
            return "fake";
        }

        @Override
        public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
            return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                    ecosystem(),
                    java.util.List.of(),
                    org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                            EcosystemContracts.BUILD_TOOL,
                            java.util.List.of("basic", "header"),
                            "detect",
                            "configure",
                            "resolve"));
        }

        @Override
        public Detection detect(final Path directory, final Path home) {
            return new Detection(new ProjectKind("java", "Java"), List.of(), List.of(), List.of());
        }

        @Override
        public Resolution resolve(
                final Path directory,
                final Path home,
                final List<Finding> findings,
                final List<Tool> tools) {
            final List<Finding> own =
                    System.getenv().entrySet().stream()
                            .map(
                                    each ->
                                            new Finding(
                                                    Finding.Part.TOOLS,
                                                    "env." + each.getKey(),
                                                    VALUE.equals(each.getValue())
                                                            ? "as given"
                                                            : "another value",
                                                    "",
                                                    0,
                                                    Finding.Origin.MACHINE,
                                                    false,
                                                    ""))
                            .toList();
            return new Resolution(own, List.of());
        }

        @Override
        public List<File> configure(final List<Repository> repositories) {
            return List.of();
        }
    }

    @Test
    void theCommandItStartsIsThePluginServingItsSocketUnderItsFactors() {
        assertThat(
                        InstalledEcosystem.command(
                                Path.of("/opt/fake"),
                                Path.of("/run/p.sock"),
                                org.fuin.porelo.wire.LimitFactors.parse("polling=2")))
                .containsExactly(
                        "/opt/fake",
                        "--limits",
                        "services=1.0,machines=1.0,polling=2.0,retries=1.0",
                        "serve",
                        "/run/p.sock");
    }

    @Test
    void aPluginIsStartedWithTheFactorsItsStarterHolds() throws IOException {
        final Path executable =
                executable(directory.resolve("fake/adapter"), "echo \"$@\"; exit 3");
        assertThatThrownBy(
                        () ->
                                new InstalledEcosystem(
                                        executable,
                                        run(),
                                        org.fuin.porelo.wire.LimitFactors.parse("retries=2")))
                .hasMessageContaining(
                        "--limits services=1.0,machines=1.0,polling=1.0,retries=2.0 serve ");
        assertThatThrownBy(() -> new InstalledEcosystem(executable, run()))
                .as("at 1.0 the line is still written whole")
                .hasMessageContaining(
                        "--limits services=1.0,machines=1.0,polling=1.0,retries=1.0 serve ");
    }

    @Test
    void aPluginInheritsNothingOfThePoreloThatStartsIt() throws Exception {
        final Path plugin = withoutAShell("fake", ReportsEnvironment.class);

        // Names only: a red run must not print the environment of whoever ran it.
        assertThat(asCaller("64m", plugin).stream().map(line -> line.split("=", 2)[0]))
                .as("the names of the variables the plugin got")
                .isEmpty();
    }

    @Test
    void aPluginWithoutAShellStartsFromAFolderWhoseNameItsLinesMustQuote() throws Exception {
        final Path folder = Files.createDirectories(directory.resolve("it's \"a\" \\ $HOME"));
        final Path plugin =
                withoutAShell(
                        folder,
                        "fake",
                        classes(folder.resolve("classes"), PrintsArguments.class).toString(),
                        PrintsArguments.class.getName());

        final Process process =
                new ProcessBuilder(plugin.toString(), "first").redirectErrorStream(true).start();
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the plugin ends").isTrue();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.exitValue()).as(output).isZero();
        assertThat(output.lines().toList())
                .as("the script it was started through, then the caller's argument")
                .containsExactly(plugin.toString(), "first");
    }

    /**
     * A class path holding only the given class, which uses nothing but the JDK, in a folder of the
     * given name.
     */
    private static Path classes(final Path root, final Class<?> main) throws IOException {
        final String name = main.getName().replace('.', '/') + ".class";
        final Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        try (InputStream in =
                Objects.requireNonNull(ClassLoader.getSystemResourceAsStream(name), name)) {
            Files.copy(in, file);
        }
        return root;
    }

    /** Prints each argument it is started with, one per line. */
    public static final class PrintsArguments {
        /**
         * Prints the arguments.
         *
         * @param arguments The arguments.
         */
        public static void main(final String[] arguments) {
            List.of(arguments).forEach(System.out::println);
        }
    }

    /**
     * Runs a Porelo of its own, whose environment holds a made-up secret.
     *
     * @return The lines it printed.
     */
    private List<String> asCaller(final String heap, final Path plugin) throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-Xmx" + heap,
                                "-cp",
                                System.getProperty("java.class.path"),
                                Caller.class.getName(),
                                plugin.toString(),
                                run().toString())
                        .redirectErrorStream(true);
        builder.environment().put("MADE_UP_SECRET", "not-a-real-one");
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return output.lines().toList();
    }

    /** What stands for Porelo in {@link #asCaller}: starts a plugin and prints what it hears. */
    public static final class Caller {

        /**
         * Asks.
         *
         * @param arguments The plugin and the caller's directory.
         */
        public static void main(final String[] arguments) {
            try (InstalledEcosystem plugin =
                    new InstalledEcosystem(Path.of(arguments[0]), Path.of(arguments[1]))) {
                plugin.detect(Path.of("/work"), HOME)
                        .unplaced()
                        .forEach(each -> System.out.println(each.note()));
            } catch (EcosystemException ex) {
                System.out.println("refused " + ex.getMessage());
            }
        }
    }

    /** A plugin that answers its own environment, one {@code NAME=value} to a note. */
    public static final class ReportsEnvironment implements Ecosystem {

        /**
         * Runs it.
         *
         * @param arguments The script it was started through, then as every plugin takes them.
         */
        public static void main(final String[] arguments) {
            EcosystemMain.run(
                    new ReportsEnvironment(), Arrays.copyOfRange(arguments, 1, arguments.length));
        }

        @Override
        public String ecosystem() {
            return "fake";
        }

        @Override
        public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
            return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                    ecosystem(),
                    java.util.List.of(),
                    org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                            EcosystemContracts.BUILD_TOOL,
                            java.util.List.of("basic", "header"),
                            "detect",
                            "configure",
                            "resolve"));
        }

        @Override
        public Detection detect(final Path directory, final Path home) {
            return new Detection(
                    new ProjectKind("java", "Java"),
                    List.of(),
                    List.of(),
                    System.getenv().entrySet().stream()
                            .map(
                                    each ->
                                            new Unplaced(
                                                    "environment",
                                                    0,
                                                    each.getKey() + "=" + each.getValue(),
                                                    false))
                            .toList());
        }

        @Override
        public List<File> configure(final List<Repository> repositories) {
            return List.of();
        }
    }

    @Test
    void startupOutputWithoutEndIsBoundedAndNamedAsAFailureToStart() throws Exception {
        final List<String> said = asCaller("32m", named("fake", Spews.class, "before"));

        assertThat(said).as("%d lines", said.size()).hasSize(1);
        assertThat(said.get(0))
                .startsWith("refused ")
                // Which limit comes first depends on how fast the machine reads: both refuse it.
                .containsAnyOf("exited without becoming ready", "did not answer within")
                .doesNotContain("OutOfMemoryError");
        assertThat(said.get(0).length()).isLessThanOrEqualTo(InstalledEcosystem.MESSAGE + 16);
    }

    @Test
    void outputWithoutEndAfterReadyMeetsNoFullPipeAndNoFullMemory() throws Exception {
        final Path plugin = named("fake", Spews.class, "after");

        final List<String> said =
                assertTimeoutPreemptively(Duration.ofSeconds(60), () -> asCaller("32m", plugin));

        assertThat(said).noneMatch(line -> line.contains("OutOfMemoryError"));
        assertThat(said).contains("all of it was read");
    }

    @Test
    void aPluginThatSaysReadyAndNeverAcceptsIsRefusedWithinTheLimit() throws IOException {
        final Path plugin = named("fake", NeverAccepts.class);

        assertTimeoutPreemptively(
                Duration.ofSeconds(InstalledEcosystem.READY_SECONDS + 20),
                () ->
                        assertThatThrownBy(() -> new InstalledEcosystem(plugin, run()))
                                .isInstanceOf(EcosystemException.class)
                                .hasMessageContaining("did not answer within"));
    }

    @Test
    void aPluginsWordsReachADiagnosticBoundedAndWithoutControlCharacters() throws IOException {
        assertPlain(
                catchThrowable(
                        () ->
                                new InstalledEcosystem(
                                        executable(
                                                directory.resolve("fake/adapter"),
                                                "printf 'said \\033[31mred\\007\\n'; exit 3"),
                                        run())),
                "said");
        assertPlain(
                catchThrowable(
                        () -> new InstalledEcosystem(named("fake", Hostile.class, "name"), run())),
                // A name that is no name is refused by the description's own check, which says so
                // without repeating it.
                "no name");

        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", Hostile.class, "answers"), run())) {
            assertPlain(
                    catchThrowable(() -> plugin.detect(Path.of("/w/error"), HOME)),
                    "it answered an error");
            assertPlain(catchThrowable(() -> plugin.detect(Path.of("/w/unreadable"), HOME)), "bad");
            assertPlain(
                    catchThrowable(() -> plugin.detect(Path.of("/w/finding"), HOME)), "detection");
            assertPlain(catchThrowable(() -> plugin.configure(List.of())), "placed");
        }
    }

    @Test
    void anAnswerLargerThanAMessageMayBeIsAFailureNotAnAnswer() throws IOException {
        try (InstalledEcosystem plugin =
                new InstalledEcosystem(named("fake", Hostile.class, "answers"), run())) {
            assertThatThrownBy(() -> plugin.detect(Path.of("/w/big"), HOME))
                    .isInstanceOf(EcosystemException.class);
        }
    }

    @Test
    void keepsItsSocketInADirectoryOfItsOwnAndLeavesEverythingElseAlone() throws IOException {
        final Path caller = run();
        final Path foreign = Files.writeString(caller.resolve("p.sock"), "not the client's");
        final Path plugin = fake();

        final Path first;
        try (InstalledEcosystem one = new InstalledEcosystem(plugin, caller)) {
            first = one.socket();
            assertThat(foreign).as("what was there is still there").hasContent("not the client's");
            assertThat(first.getParent()).isNotEqualTo(caller);
            assertThat(Files.getPosixFilePermissions(first.getParent()))
                    .isEqualTo(PosixFilePermissions.fromString("rwx------"));

            try (InstalledEcosystem two = new InstalledEcosystem(plugin, caller)) {
                assertThat(two.socket()).isNotEqualTo(first);
                assertThat(first).as("a second client takes nothing of the first").exists();
                assertThat(two.detect(Path.of("/work/project"), HOME).findings()).hasSize(2);
                assertThat(one.detect(Path.of("/work/project"), HOME).findings()).hasSize(2);
            }
            assertThat(first).as("nor when it goes").exists();
        }
        assertThat(first.getParent()).as("its own directory goes with it").doesNotExist();
        assertThat(foreign).hasContent("not the client's");
    }

    private static void assertPlain(final Throwable thrown, final String said) {
        assertThat(thrown).isNotNull();
        for (Throwable each = thrown; each != null; each = each.getCause()) {
            final String message = String.valueOf(each.getMessage());
            assertThat(message.chars().filter(Character::isISOControl).count())
                    .as("control characters in a %s", each.getClass().getSimpleName())
                    .isZero();
            assertThat(message.length())
                    .as("the length of a %s's message", each.getClass().getSimpleName())
                    .isLessThanOrEqualTo(InstalledEcosystem.MESSAGE);
        }
        assertThat(thrown.getMessage()).contains(said);
    }

    /** A plugin that writes without end and without a line's end, before or after it is ready. */
    public static final class Spews {

        private static final long OUTPUT = 256L * 1024 * 1024;

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}, then {@code before} or {@code
         *     after}.
         * @throws Exception When it cannot write.
         */
        public static void main(final String[] given) throws Exception {
            final String[] arguments = ScriptedPlugin.served(given);
            final PrintStream out = System.out;
            if ("before".equals(arguments[2])) {
                spew(out);
                out.flush();
                System.exit(3);
            }
            final Thread spewing = Thread.ofPlatform().daemon().unstarted(() -> spew(out));
            final Map<String, Object> read =
                    Map.of(
                            "kind",
                            Map.of("key", "java", "name", "Java"),
                            "tools",
                            List.of(),
                            "findings",
                            List.of(),
                            "unplaced",
                            List.of(
                                    Map.of(
                                            "file",
                                            "f",
                                            "line",
                                            0,
                                            "note",
                                            "all of it was read",
                                            "failure",
                                            false)));
            ScriptedPlugin.serve(
                    arguments[1],
                    server -> {
                        server.on(
                                org.fuin.porelo.contracts.adapter.adapter.Operation.DESCRIBE,
                                (received, answering) ->
                                        answering.document(new FakeEcosystem().describe().asMap()));
                        server.on(
                                Operation.DETECT,
                                (received, answering) -> {
                                    try {
                                        spewing.join();
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    }
                                    answering.document(read);
                                });
                    },
                    spewing::start);
        }

        private static void spew(final PrintStream out) {
            final byte[] chunk = new byte[64 * 1024];
            Arrays.fill(chunk, (byte) 'x');
            for (long written = 0; written < OUTPUT; written += chunk.length) {
                out.write(chunk, 0, chunk.length);
            }
        }
    }

    /** A plugin that fills its socket's backlog, says it is ready, and accepts nobody. */
    public static final class NeverAccepts {

        /**
         * Waits.
         *
         * @param given {@code --limits <line> serve <socket>}.
         * @throws Exception When it cannot bind.
         */
        public static void main(final String[] given) throws Exception {
            final String[] arguments = ScriptedPlugin.served(given);
            final UnixDomainSocketAddress address = UnixDomainSocketAddress.of(arguments[1]);
            try (ServerSocketChannel listening =
                    ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
                listening.bind(address, 1);
                final List<SocketChannel> held = new ArrayList<>();
                try {
                    while (held.size() < 64) {
                        final SocketChannel each =
                                SocketChannel.open(java.net.StandardProtocolFamily.UNIX);
                        each.configureBlocking(false);
                        held.add(each);
                        each.connect(address);
                    }
                } catch (IOException full) {
                    System.out.println("ready " + arguments[1]);
                    System.out.flush();
                }
                // A red run must not leave it behind for long.
                Thread.sleep(60_000);
            }
        }
    }

    /** A plugin whose every word holds an escape sequence, a bell and a megabyte of more. */
    public static final class Hostile {

        private static final String WORDS =
                "bad \u001b[31m\u0007\u009b\u202e" + "x".repeat(1024 * 1024);

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}, then {@code name} or {@code
         *     answers}.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            final boolean name = "name".equals(arguments[2]);
            ScriptedPlugin.serve(
                    arguments[1],
                    ScriptedPlugin.described(
                            name ? WORDS : "fake",
                            EcosystemContracts.BUILD_TOOL.version(),
                            "detect",
                            "configure"),
                    server -> {
                        server.on(
                                Operation.DETECT,
                                (received, answering) -> {
                                    final String asked =
                                            String.valueOf(received.document().get("directory"));
                                    if (asked.endsWith("error")) {
                                        answering.error(
                                                "org.example.Bad\u001b",
                                                500,
                                                Map.of("detail", WORDS));
                                    } else if (asked.endsWith("unreadable")) {
                                        answering.error("Unreadable", 500, Map.of("detail", WORDS));
                                    } else {
                                        answering.document(
                                                Map.of(
                                                        "kind",
                                                        Map.of("key", "java", "name", "Java"),
                                                        "tools",
                                                        List.of(),
                                                        "findings",
                                                        List.of(
                                                                Map.of(
                                                                        "part",
                                                                        asked.endsWith("big")
                                                                                ? "x"
                                                                                        .repeat(
                                                                                                5
                                                                                                        * 1024
                                                                                                        * 1024)
                                                                                : WORDS)),
                                                        "unplaced",
                                                        List.of()));
                                    }
                                });
                        server.on(
                                Operation.CONFIGURE,
                                (received, answering) -> answering.document(files(WORDS, "")));
                    });
        }
    }

    /** A plugin that fails at every question, each way named by the directory it is asked about. */
    public static final class Fails {

        /** What stands for a password a settings file holds. */
        static final String SECRET = "not-a-real-one";

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            ScriptedPlugin.serve(
                    arguments[1],
                    ScriptedPlugin.described(
                            "fake", EcosystemContracts.BUILD_TOOL.version(), "detect", "configure"),
                    server ->
                            server.on(
                                    Operation.DETECT,
                                    (received, answering) -> {
                                        final String asked =
                                                String.valueOf(
                                                        received.document().get("directory"));
                                        switch (asked.substring(asked.lastIndexOf('/') + 1)) {
                                            case "prints" -> {
                                                System.err.println(
                                                        "Exception in thread \"main\""
                                                                + " java.lang.IllegalStateException:"
                                                                + " <password>"
                                                                + SECRET
                                                                + "</password>");
                                                System.err.println("\tat org.example.Reads.main");
                                                System.err.println(
                                                        "read " + SECRET + " java.lang.Exception");
                                                System.err.println("password " + SECRET);
                                                Runtime.getRuntime().halt(3);
                                            }
                                            case "quiet" -> Runtime.getRuntime().halt(4);
                                            case "silent" -> {
                                                try {
                                                    Thread.sleep(60_000);
                                                } catch (InterruptedException ex) {
                                                    Thread.currentThread().interrupt();
                                                }
                                            }
                                            case "message" -> failed(answering, "bad " + SECRET);
                                            case "error" ->
                                                    failed(
                                                            answering,
                                                            "java.lang.StackOverflowError: "
                                                                    + SECRET);
                                            default -> answering.error(SECRET, 500, Map.of());
                                        }
                                    }));
        }

        private static void failed(
                final org.fuin.porelo.contracts.http.standin.Answering answering,
                final String message)
                throws IOException {
            answering.error("Failed", 500, Map.of("message", message));
        }
    }

    private static Map<String, Object> files(final String path, final String content) {
        return Map.of(
                "files", List.of(Map.of("path", path, "content", content, "ownerOnly", false)));
    }

    /** A plugin of the version its second argument names, answering one finding with extras. */
    public static final class Version {

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}, then the version from the script.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            final Map<String, Object> finding =
                    Map.of(
                            "part", "TOOLS",
                            "key", "java.version",
                            "value", "25",
                            "file", "pom.xml",
                            "line", 14,
                            "origin", "CHECKOUT",
                            "unknown", false,
                            "note", "",
                            "since", "a field added later");
            ScriptedPlugin.serve(
                    arguments[1],
                    ScriptedPlugin.described("fake", arguments[2], "detect", "configure"),
                    server ->
                            server.on(
                                    Operation.DETECT,
                                    (received, answering) ->
                                            answering.document(
                                                    Map.of(
                                                            "kind",
                                                            Map.of("key", "java", "name", "Java"),
                                                            "tools",
                                                            List.of(),
                                                            "findings",
                                                            List.of(finding),
                                                            "unplaced",
                                                            List.of()))));
        }
    }

    /** A plugin that serves no Describe at all. */
    public static final class NoDescribe {

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            ScriptedPlugin.serve(arguments[1], server -> {}, () -> {});
        }
    }

    /** A plugin of an earlier contract: Describe, and a Configure that fails. */
    public static final class DescribeOnly {

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            ScriptedPlugin.serve(
                    arguments[1],
                    ScriptedPlugin.described(
                            "fake", EcosystemContracts.BUILD_TOOL.version(), "detect", "configure"),
                    server ->
                            server.on(
                                    Operation.CONFIGURE,
                                    (received, answering) ->
                                            answering.error(
                                                    "InvalidParameter",
                                                    400,
                                                    Map.of("parameter", "repositories"))));
        }
    }

    /** A plugin that answers things that are neither findings nor files inside the home. */
    public static final class BadAnswers {

        /** What stands for a secret in an answer that is none. */
        static final String SECRET = "not-a-real-one";

        /**
         * Serves.
         *
         * @param given {@code --limits <line> serve <socket>}.
         */
        public static void main(final String[] given) {
            final String[] arguments = ScriptedPlugin.served(given);
            ScriptedPlugin.serve(
                    arguments[1],
                    ScriptedPlugin.described(
                            "fake",
                            EcosystemContracts.BUILD_TOOL.version(),
                            "detect",
                            "configure",
                            "offered-secret"),
                    server -> {
                        server.on(
                                Operation.DETECT,
                                (received, answering) ->
                                        answering.document(
                                                Map.of(
                                                        "kind",
                                                        Map.of("key", "java", "name", "Java"),
                                                        "tools",
                                                        List.of(),
                                                        "findings",
                                                        List.of(
                                                                Map.of(
                                                                        "part", "NEITHER",
                                                                        "key", "k",
                                                                        "file", "f",
                                                                        "origin", "CHECKOUT")),
                                                        "unplaced",
                                                        List.of())));
                        server.on(
                                Operation.CONFIGURE,
                                (received, answering) ->
                                        answering.document(files("../outside", "x")));
                        server.on(
                                Operation.OFFERED_SECRET,
                                (received, answering) ->
                                        answering.document(
                                                "blank".equals(received.document().get("id"))
                                                        ? Map.of("value", " ", "other", SECRET)
                                                        : Map.of("value", List.of(SECRET))));
                    });
        }
    }

    private Path run() throws IOException {
        final Path caller = directory.resolve("run");
        return Files.isDirectory(caller)
                ? caller
                : Files.createDirectory(
                        caller,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
    }

    /**
     * A plugin on this test's class path whose start involves no shell, which would add variables
     * of its own.
     */
    private Path withoutAShell(final String name, final Class<?> main) throws IOException {
        return withoutAShell(
                directory, name, System.getProperty("java.class.path"), main.getName());
    }

    /**
     * A plugin whose start involves no shell, which would add variables of its own: {@code env -S}
     * reads the line, and the arguments are in a file since the line's length is limited. The file
     * is written by java's rules for an argument file and the line by those of {@code env -S}, so
     * any folder works whose name holds no line break, which a script's first line cannot carry.
     */
    private static Path withoutAShell(
            final Path root, final String name, final String classPath, final String main)
            throws IOException {
        final Path bin =
                Files.createDirectories(root.resolve("bin-" + System.nanoTime()).resolve(name));
        Files.setPosixFilePermissions(bin, PosixFilePermissions.fromString("rwx------"));
        final Path arguments =
                Files.writeString(
                        bin.resolve("arguments"),
                        "-Xmx256m\n-cp\n"
                                + inArgumentFile(classPath)
                                + "\n"
                                + inArgumentFile(main)
                                + "\n");
        final Path file = bin.resolve("adapter");
        Files.writeString(
                file,
                "#!/usr/bin/env -S "
                        + inFirstLine(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString())
                        + " "
                        + inFirstLine("@" + arguments)
                        + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    /**
     * A value as one argument of a java argument file: quoted, its backslashes and quotes escaped.
     */
    private static String inArgumentFile(final String value) {
        return "\""
                + value.replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("\n", "\\n")
                        .replace("\r", "\\r")
                + "\"";
    }

    /**
     * A value as one word of the line {@code env -S} splits: quoted, its backslashes and quotes
     * escaped.
     */
    private static String inFirstLine(final String value) {
        if (value.contains("\n") || value.contains("\r")) {
            throw new IllegalArgumentException(
                    "a script's first line cannot carry a line break: " + value);
        }
        return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private Path fake() throws IOException {
        return named("fake", FakeEcosystem.class);
    }

    /** The plugin's directory name is what it must call itself, as it is once installed. */
    private Path named(final String name, final Class<?> main, final String... more)
            throws IOException {
        return executable(
                Files.createDirectories(directory.resolve("bin-" + System.nanoTime()).resolve(name))
                        .resolve("adapter"),
                Launcher.exec(Map.of(), main, more));
    }

    private static Path executable(final Path file, final String body) throws IOException {
        Files.createDirectories(file.getParent());
        Files.setPosixFilePermissions(
                file.getParent(), PosixFilePermissions.fromString("rwx------"));
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    // Harm: an ecosystem's program takes the machine's memory.
    @Test
    void aPluginRunsUnderABoundOfMemory() throws IOException {
        final Path held =
                executable(
                        directory.resolve("held").resolve("adapter"),
                        "grep 'Max data size' /proc/self/limits; exit 1");

        assertThatThrownBy(() -> new InstalledEcosystem(held, directory))
                .hasMessageContaining("1073741824");
    }
}
