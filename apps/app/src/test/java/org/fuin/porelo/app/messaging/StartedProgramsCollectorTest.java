package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.SoftAssertions;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.ecosystem.api.InstalledEcosystem;
import org.fuin.porelo.testing.Adapters;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What each kind of program Porelo starts is told of the collector, by a Porelo that was itself
 * started with the settings: its own environment is where a key would come from.
 */
class StartedProgramsCollectorTest {

    private static final String KEY = "marker-value";

    private static final String ADDRESS = "OTEL_EXPORTER_OTLP_ENDPOINT";

    private static final List<String> KINDS =
            List.of(
                    "agent",
                    "ecosystem",
                    "ecosystem-resolve",
                    "forge.describe",
                    "forge",
                    "filter",
                    "transport",
                    "tools");

    @TempDir Path dir;

    @Test
    void anAddressWithAKeyReachesNoStartedProgramAndSwitchesItsTelemetryOff() throws Exception {
        // Harm: a key a person put into the collector's address is handed to every adapter.
        for (final String address :
                List.of(
                        "https://user:" + KEY + "@collector.example.org",
                        "https://collector.example.org/?key=" + KEY)) {
            started(Map.of(ADDRESS, address));

            final SoftAssertions softly = new SoftAssertions();
            for (final String kind : KINDS) {
                softly.assertThat(told(kind))
                        .as("%s: off, or it would send to the default address", kind)
                        .contains("OTEL_SDK_DISABLED=true")
                        .noneMatch(line -> line.contains(KEY) || line.startsWith(ADDRESS));
            }
            softly.assertAll();
        }
    }

    @Test
    void anotherAddressAndTheSwitchReachEveryStartedProgramAndNoOtherSettingDoes()
            throws Exception {
        // Harm: a program sends to the default address though its person named another, or gets a
        // header with a key.
        started(
                Map.of(
                        ADDRESS,
                        "http://127.0.0.1:9",
                        "OTEL_EXPORTER_OTLP_HEADERS",
                        KEY,
                        "OTEL_EXPORTER_OTLP_TRACES_HEADERS",
                        KEY,
                        "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT",
                        "https://" + KEY + "@collector.example.org"));
        final SoftAssertions softly = new SoftAssertions();
        for (final String kind : KINDS) {
            softly.assertThat(told(kind))
                    .as(kind)
                    .contains(ADDRESS + "=http://127.0.0.1:9")
                    .noneMatch(line -> line.contains(KEY));
        }
        softly.assertAll();

        started(Map.of("OTEL_SDK_DISABLED", "true"));
        for (final String kind : KINDS) {
            assertThat(told(kind)).as(kind).contains("OTEL_SDK_DISABLED=true");
        }
    }

    /** The collector's settings and what holds the key: a failure never prints the rest. */
    private List<String> told(final String kind) throws IOException {
        return Files.readAllLines(dir.resolve(kind + ".told")).stream()
                .filter(line -> line.startsWith("OTEL_") || line.contains(KEY))
                .toList();
    }

    private void started(final Map<String, String> settings) throws Exception {
        final Path adapters = Files.createDirectories(dir.resolve("adapters"));
        final Path answers = Files.writeString(dir.resolve("answers.json"), "{}");
        for (final String kind : KINDS) {
            Files.deleteIfExists(dir.resolve(kind + ".told"));
            if (kind.equals("forge.describe")) {
                // The forge adapter notes that one too, when it is asked to describe itself.
                continue;
            }
            Adapters.install(
                    // A catalog of its own: the others describe themselves by its name too.
                    kind.equals("forge") ? dir.resolve("forges") : adapters,
                    kind.equals("forge") ? StubReader.FORGE : kind,
                    "#!/bin/sh\nif [ \"$1\" = describe ]; then env > '"
                            + dir.resolve(kind)
                            + ".describe.told'; cat <<'EOF'\n"
                            + Json.write(new StubReader(answers).describe().asMap())
                            + "\nEOF\nexit 0; fi\nenv > '"
                            + dir.resolve(kind)
                            + ".told'\nexit 1\n");
        }
        final Path said = dir.resolve("said");
        final ProcessBuilder porelo =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                Starts.class.getName(),
                                dir.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(said.toFile());
        porelo.environment().keySet().removeIf(name -> name.startsWith("OTEL_"));
        porelo.environment().putAll(settings);
        final Process process = porelo.start();
        try {
            assertThat(process.waitFor(1, TimeUnit.MINUTES)).as("it ends").isTrue();
            assertThat(process.exitValue()).as(Files.readString(said)).isZero();
        } finally {
            process.destroyForcibly();
        }
        for (final String kind : KINDS) {
            assertThat(dir.resolve(kind + ".told")).as(Files.readString(said)).exists();
        }
    }

    /** Starts one program of each kind, as Porelo does; each notes its environment and ends. */
    public static final class Starts {

        private Starts() {}

        /**
         * Starts them.
         *
         * @param arguments The test's directory.
         * @throws Exception If one cannot be started at all.
         */
        public static void main(final String[] arguments) throws Exception {
            final Path dir = Path.of(arguments[0]);
            final Path adapters = dir.resolve("adapters");
            try (var agent = new InstalledAgent(program(adapters, "agent"), dir)) {
                throw new AssertionError(agent);
            } catch (final AgentException expected) {
                System.out.println(expected.getMessage());
                // It noted what it was told and ended, as each of them does.
            }
            try (var ecosystem = new InstalledEcosystem(program(adapters, "ecosystem"), dir)) {
                throw new AssertionError(ecosystem);
            } catch (final EcosystemException expected) {
                System.out.println(expected.getMessage());
                // As above.
            }
            try (var ecosystem =
                    InstalledEcosystem.forResolve(
                            program(adapters, "ecosystem-resolve"), dir, Map.of())) {
                throw new AssertionError(ecosystem);
            } catch (final EcosystemException expected) {
                System.out.println(expected.getMessage());
                // As above.
            }
            try (var forge =
                    new InstalledBuildReader(
                            StubReader.FORGE,
                            new AdapterDirectory(List.of(dir.resolve("forges"))),
                            dir.resolve("f.sock"),
                            LimitFactors.DEFAULT)) {
                throw new AssertionError(forge);
            } catch (final BuildReaderException expected) {
                System.out.println(expected.getMessage());
                // As above.
            }
            final ProcessCommandRunner runner = new ProcessCommandRunner();
            final Path filter = program(adapters, "filter");
            runner.run(
                    InboundFilterRun.traced(
                            filter, List.of(filter.toString()), InboundFilterRun.PASS));
            runner.run(
                    HelperEnvironment.traced(
                            Command.of(program(adapters, "transport").toString()),
                            "porelo-transport-probe"));
            // As the task's tools server is started: with the whole environment.
            final ProcessBuilder tools = new ProcessBuilder(program(adapters, "tools").toString());
            HelperEnvironment.trace(tools.environment(), "porelo-mcp");
            tools.start().waitFor();
        }

        private static Path program(final Path adapters, final String kind) {
            return adapters.resolve(kind).resolve("adapter");
        }
    }
}
