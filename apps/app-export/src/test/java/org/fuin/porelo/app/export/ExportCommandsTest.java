package org.fuin.porelo.app.export;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * The commands that choose where task records go, with a collector on loopback that gets them. Harm
 * guarded: records sent that nobody chose, older lines sent unasked, and an address whose secret is
 * kept or printed.
 */
@Isolated
class ExportCommandsTest {

    private static final String RUN = "0af7651916cd43dd8448eb211c80319c";

    @TempDir Path dir;

    private final List<String> bodies = new CopyOnWriteArrayList<>();

    /** Made once a trace has reached the collector. */
    private Path arrived;

    private volatile int status = 200;

    /** The path it answers 404 to, empty for none. */
    private volatile String refused = "";

    private PoreloContext context;

    private HttpServer collector;

    private String address;

    private record Ran(int code, String out, String err) {}

    @BeforeEach
    void listen() throws IOException {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .readingAccount();
        arrived = dir.resolve("arrived");
        collector =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        collector.createContext(
                "/",
                exchange -> {
                    final byte[] sent =
                            "gzip".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"))
                                    ? new GZIPInputStream(exchange.getRequestBody()).readAllBytes()
                                    : exchange.getRequestBody().readAllBytes();
                    bodies.add(
                            exchange.getRequestURI()
                                    + "\n"
                                    + new String(sent, StandardCharsets.ISO_8859_1));
                    if (exchange.getRequestURI().getPath().equals("/v1/traces")) {
                        Files.writeString(arrived, "");
                    }
                    final int status =
                            refused.equals(exchange.getRequestURI().getPath()) ? 404 : this.status;
                    final byte[] words =
                            status == 200
                                    ? new byte[0]
                                    : "no key was given".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, words.length == 0 ? -1 : words.length);
                    exchange.getResponseBody().write(words);
                    exchange.close();
                });
        collector.start();
        address = "http://127.0.0.1:" + collector.getAddress().getPort();
    }

    @AfterEach
    void end() {
        collector.stop(0);
    }

    private Ran porelo(final String... arguments) {
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final CommandLine line =
                new CommandLine(new TelemetryCommand(), new PoreloFactory(context))
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true));
        final int code = line.execute(arguments);
        return new Ran(code, out.toString(), err.toString());
    }

    private Ran add(final String... more) {
        final List<String> arguments =
                new java.util.ArrayList<>(List.of("export", "add", address, "--project", "alpha"));
        arguments.addAll(List.of(more));
        return porelo(arguments.toArray(String[]::new));
    }

    private void line(final String task) throws IOException {
        EventLog.of(context)
                .append(EventLog.RUN_STARTED, "alpha", task, "marker-text", RUN, Map.of());
    }

    private void pass() {
        final ExportSender sender = new ExportSender(context, line -> {});
        while (sender.pass()) {
            // Goes on until nothing is left.
        }
    }

    @Test
    void nothingIsSentWithoutADestination() throws IOException {
        line("porelo-alpha_one");

        pass();

        assertThat(bodies).isEmpty();
        assertThat(porelo("export", "status").out()).contains("No task records are sent.");
    }

    @Test
    void linesWrittenBeforeAddStayAndLaterOnesArriveWithoutTheirText() throws IOException {
        line("porelo-alpha_old");
        assertThat(add("--kind", "lifecycle").code()).isZero();
        line("porelo-alpha_new");

        pass();

        assertThat(bodies).singleElement().asString().startsWith("/v1/logs\n");
        assertThat(bodies.getFirst())
                .contains("porelo-alpha_new", "porelo.task.id", "porelo.record.sequence", RUN)
                .doesNotContain("porelo-alpha_old", "marker-text");
        assertThat(porelo("export", "status").out())
                .contains(address, "lifecycle", "alpha", "sent up to line 2, nothing waits");
    }

    @Test
    void fromTakesOlderLinesFromThatNumberOn() throws IOException {
        line("porelo-alpha_1");
        line("porelo-alpha_2");
        line("porelo-alpha_3");
        assertThat(add("--kind", "lifecycle", "--from", "2").code()).isZero();

        pass();

        assertThat(bodies)
                .singleElement()
                .asString()
                .contains("porelo-alpha_2", "porelo-alpha_3")
                .doesNotContain("porelo-alpha_1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "2", "3", "9"})
    void aNumberTheLogDoesNotReachIsRefused(final String from) throws IOException {
        line("porelo-alpha_1");

        assertThat(add("--kind", "lifecycle", "--from", from).code()).isEqualTo(64);
        assertThat(porelo("export", "status").out()).contains("No task records are sent.");
    }

    @Test
    void theFirstNumberOfAnEmptyLogIsRefused() {
        assertThat(add("--kind", "lifecycle", "--from", "1").code()).isEqualTo(64);
        assertThat(settings()).doesNotExist();
    }

    @Test
    void theLastLineIsTakenAsTheStart() throws IOException {
        line("porelo-alpha_1");
        line("porelo-alpha_2");
        assertThat(add("--kind", "lifecycle", "--from", "2").code()).isZero();

        pass();

        assertThat(bodies)
                .singleElement()
                .asString()
                .contains("porelo-alpha_2")
                .doesNotContain("porelo-alpha_1");
    }

    @Test
    void aLineThatDoesNotReadIsNamedAndTheExportGoesOnBehindIt() throws IOException {
        add("--kind", "lifecycle");
        Files.createDirectories(context.paths().eventLog().getParent());
        Files.writeString(context.paths().eventLog(), "no line of Porelo's\n");
        line("porelo-alpha_one");
        pass();
        assertThat(bodies).isEmpty();
        assertThat(porelo("export", "status").out()).contains("stopped: line 1 ", "--from 2");

        porelo("export", "remove", address);
        assertThat(add("--kind", "lifecycle", "--from", "2").code()).isZero();
        pass();

        assertThat(bodies).singleElement().asString().contains("porelo-alpha_one");
    }

    @Test
    void whatStatusShowsIsSafeToPrint() {
        porelo("export", "add", address, "--kind", "lifecycle", "--project", "al\u001b[2Jpha");

        assertThat(porelo("export", "status").out()).contains("al\\x1b[2Jpha");
    }

    @Test
    void whatWaitsAndTheCollectorsRefusalAreShown() throws IOException {
        status = 401;
        add("--kind", "lifecycle", "--kind", "numbers");
        line("porelo-alpha_one");
        line("porelo-alpha_two");
        line("porelo-alpha_two");

        pass();

        final String since = (String) EventLog.of(context).entries(null).getFirst().get("at");
        assertThat(porelo("export", "status").out())
                .contains("nothing sent yet, 3 wait from line 1 on since " + since)
                .contains("401 no key was given");
        assertThat(ExportStatus.ofTask(context, "alpha", "porelo-alpha_two"))
                .startsWith("2 lines wait");
        assertThat(ExportStatus.ofTask(context, "alpha", "porelo-alpha_three")).isNull();
    }

    @Test
    void eachSignalIsShownWithItsOwnRefusal() throws IOException {
        add("--kind", "lifecycle", "--kind", "numbers");
        refused = "/v1/traces";
        EventLog.of(context)
                .append(
                        EventLog.RUN_ENDED,
                        "alpha",
                        "porelo-alpha_one",
                        "marker-text",
                        RUN,
                        Map.of("began", "2001-02-03T04:05:06Z", "outcome", "done"));
        EventLog.of(context)
                .append(
                        EventLog.RUN_NUMBERS,
                        "alpha",
                        "porelo-alpha_one",
                        "marker-text",
                        RUN,
                        Map.of("outcome", "done"));

        pass();

        final String shown = porelo("export", "status").out();
        assertThat(shown)
                .containsPattern("logs +sent up to line 2, nothing waits")
                .containsPattern("spans +nothing sent yet, 1 waits from line 1 on")
                .containsPattern("metrics +sent up to line 2, nothing waits");
        assertThat(shown.substring(shown.indexOf("spans"), shown.indexOf("metrics")))
                .contains("404 no key was given");
        assertThat(shown.substring(0, shown.indexOf("spans"))).doesNotContain("404 no key");
        assertThat(shown.substring(shown.indexOf("metrics"))).doesNotContain("404 no key");
        assertThat(bodies)
                .extracting(body -> body.substring(0, body.indexOf('\n')))
                .contains("/v1/logs", "/v1/metrics", "/v1/traces");
        assertThat(bodies.toString()).doesNotContain("marker-text");
        assertThat(ExportStatus.ofTask(context, "alpha", "porelo-alpha_one"))
                .startsWith("1 line waits");
    }

    @Test
    void aStoppedExportIsShownWithItsReasonAndToTheTasksOfItsProjectsOnly() throws IOException {
        add("--kind", "lifecycle");
        line("porelo-alpha_one");
        pass();
        Files.delete(context.paths().eventLog());

        assertThat(porelo("export", "status").out())
                .contains("stopped: the event log no longer holds line 1");
        assertThat(ExportStatus.ofTask(context, "alpha", "porelo-alpha_one"))
                .startsWith("stopped;");
        assertThat(ExportStatus.ofTask(context, "beta", "porelo-beta_one")).isNull();
        assertThat(ExportStatus.ofTask(context, null, "porelo-old")).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://marker@collector.example.org:4318",
                "http://collector.example.org:4318/?key=marker",
                "http://collector.example.org:4318/#marker",
                "ftp://marker.example.org"
            })
    void anAddressThatMayHoldASecretIsRefusedAndNotRepeated(final String refused) {
        final Ran ran =
                porelo("export", "add", refused, "--kind", "lifecycle", "--project", "alpha");

        assertThat(ran.code()).isEqualTo(64);
        assertThat(ran.out() + ran.err()).doesNotContain("marker");
        assertThat(settings()).doesNotExist();
    }

    @Test
    void addNeedsAProjectAndAKindItKnows() {
        assertThat(porelo("export", "add", address, "--kind", "lifecycle").code()).isEqualTo(64);
        assertThat(porelo("export", "add", address, "--project", "alpha").code()).isEqualTo(64);
        assertThat(add("--kind", "prompts").code()).isEqualTo(64);
        assertThat(settings()).doesNotExist();
    }

    @Test
    void theSameAddressIsThereOnceAndARemovedOneGetsNothing() throws IOException {
        add("--kind", "lifecycle");
        assertThat(add("--kind", "numbers").code()).as("the same address again").isEqualTo(64);
        line("porelo-alpha_one");
        pass();

        assertThat(porelo("export", "remove", address).code()).isZero();
        line("porelo-alpha_two");
        pass();

        assertThat(bodies).hasSize(1);
        assertThat(porelo("export", "remove", address).code()).isEqualTo(69);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 0002, 0022})
    void theFilesAreTheAccountsAloneWhateverTheUmask(final int umask) throws Exception {
        Umask.under(
                umask,
                () -> {
                    add("--kind", "lifecycle");
                    line("porelo-alpha_one");
                    pass();
                });

        for (final Path file :
                List.of(
                        settings(),
                        context.paths().xdg().state().resolve("telemetry-export-positions.json"))) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                    .as("%s", file)
                    .isEqualTo("rw-------");
        }
    }

    /** Runs the child with this environment beside the test's own, without its OTEL settings. */
    private void child(final Map<String, String> environment, final String... destination)
            throws Exception {
        final List<String> command =
                new java.util.ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                ExportSettingsApartChild.class.getName(),
                                dir.toString()));
        command.addAll(List.of(destination));
        final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment()
                .keySet()
                .removeIf(name -> name.startsWith("OTEL_") || name.startsWith("TRACE"));
        builder.environment().putAll(environment);
        final Path said = dir.resolve("child.log");
        final Process started = builder.redirectOutput(said.toFile()).start();
        try {
            assertThat(started.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(started.exitValue()).as("%s", Files.readString(said)).isZero();
        } finally {
            started.destroyForcibly();
        }
    }

    @Test
    void theSettingsOfPorelosOwnTelemetrySendNoTaskRecord() throws Exception {
        child(
                Map.of(
                        "OTEL_EXPORTER_OTLP_ENDPOINT",
                        address,
                        ExportSettingsApartChild.UNTIL,
                        arrived.toString()));

        assertThat(bodies.toString())
                .as("the settings are in force")
                .contains("/v1/traces", "own-work")
                .doesNotContain("porelo-alpha_one", "porelo.record");
    }

    @Test
    void aDestinationSwitchesNothingOnInPorelosOwnTelemetry() throws Exception {
        child(Map.of("OTEL_SDK_DISABLED", "true"), address);

        assertThat(bodies)
                .singleElement()
                .asString()
                .contains("/v1/logs", "porelo-alpha_one")
                .doesNotContain("own-work");
    }

    private Path settings() {
        return context.paths().xdg().config().resolve("telemetry-export.json");
    }
}
