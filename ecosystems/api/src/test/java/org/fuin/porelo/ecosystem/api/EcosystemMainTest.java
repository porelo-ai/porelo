package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

class EcosystemMainTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(final String... arguments) {
        return EcosystemMain.execute(
                new FakeEcosystem(),
                arguments,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    void takesTheLimitsLineBeforeItsModeAndRefusesABadOneWithSixtyFour() {
        assertThat(run("--limits", "services=2.0", "describe"))
                .as("the mode after the line runs as without it")
                .isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("\"services\"");

        assertThat(run("--limits", "services=0", "describe")).isEqualTo(64);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .startsWith("--limits: services 0 lies outside 0.1 to 100");
    }

    @Test
    void describeMakesThePluginOnceWithTheTelemetryThatIsOff() {
        final java.util.List<String> made = new java.util.ArrayList<>();

        final int code =
                EcosystemMain.execute(
                        new org.fuin.porelo.wire.adapter.AdapterTelemetry<>(
                                "off",
                                () -> {
                                    throw new AssertionError("describe asks no collector");
                                },
                                (opened, routes) -> routes,
                                opened -> {}),
                        opened -> {
                            made.add(opened);
                            return new FakeEcosystem();
                        },
                        new String[] {"describe"},
                        new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(code).isZero();
        assertThat(made).containsExactly("off");
    }

    @Test
    void describesItselfAsJson() {
        assertThat(run("describe")).isZero();

        final Object said = Json.parseExact(out.toString(StandardCharsets.UTF_8));
        assertThat(said)
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("adapter", "fake");
        assertThat(
                        org.fuin.porelo.wire.adapter.AdapterDescription.parse(
                                (Map<String, Object>) said, "fake"))
                .isEqualTo(new FakeEcosystem().describe());
    }

    @Test
    void leavesTheVersionOutWhenThePluginSaysNone() {
        final Ecosystem unversioned =
                new Ecosystem() {
                    @Override
                    public String ecosystem() {
                        return "plain";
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
                                        "configure"));
                    }

                    @Override
                    public Detection detect(
                            final java.nio.file.Path directory, final java.nio.file.Path home) {
                        return new Detection(
                                new ProjectKind("java", "Java"),
                                java.util.List.of(),
                                java.util.List.of(),
                                java.util.List.of());
                    }

                    @Override
                    public java.util.List<File> configure(
                            final java.util.List<Repository> repositories) {
                        return java.util.List.of();
                    }
                };

        assertThat(
                        EcosystemMain.execute(
                                unversioned,
                                new String[] {"describe"},
                                new PrintStream(out, true, StandardCharsets.UTF_8),
                                new PrintStream(err, true, StandardCharsets.UTF_8)))
                .isZero();
        assertThat(Json.parse(out.toString(StandardCharsets.UTF_8)))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .as("none is absent, never an empty version a reader would show")
                .doesNotContainKey("version");
    }

    @Test
    void refusesAWrongCommandLine() {
        assertThat(run("serve")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8))
                .contains("usage: fake [--limits <line>] serve <socket>");

        assertThat(run("build")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("unknown mode 'build'");
    }
}
