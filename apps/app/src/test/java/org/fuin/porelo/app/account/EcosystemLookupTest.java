package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Resolution;
import org.fuin.porelo.ecosystem.api.Tool;
import org.fuin.porelo.ecosystem.api.ToolAsk;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.junit.jupiter.api.Test;

/** A lookup replaces only its own findings and tools, and never exposes proxy settings. */
class EcosystemLookupTest {

    private static final String PROXY = "http://proxy.example:3128";
    private static final Path CHECKOUT = Path.of("checkout");
    private static final Path HOME = Path.of("home");
    private static final InstalledEcosystems.Description PLUGIN =
            new InstalledEcosystems.Description("build", Path.of("adapter"), null);
    private static final Tool DETECTED =
            new Tool("java", "Java", "", "not looked up", List.of(), List.of());
    private static final Detection DETECTION =
            new Detection(
                    new ProjectKind("java", "Java"),
                    List.of(),
                    List.of(DETECTED),
                    List.of(new Unplaced("build.xml", 1, "a remark", false)));

    private static EcosystemDetector answering(final Resolution resolution) {
        return new EcosystemDetector() {
            @Override
            public Detection detect(
                    InstalledEcosystems.Description plugin, Path checkout, Path home) {
                return DETECTION;
            }

            @Override
            public Optional<Resolution> resolve(
                    InstalledEcosystems.Description plugin,
                    Path checkout,
                    Path home,
                    List<Finding> findings,
                    List<Tool> tools,
                    Map<String, String> proxies) {
                assertThat(findings).isEqualTo(DETECTION.findings());
                assertThat(tools).isEqualTo(DETECTION.tools());
                return Optional.of(resolution);
            }
        };
    }

    @Test
    void aProxyInAnyToolOrAskTextMakesTheWholeResolutionUnused() {
        // Harm: a proxy address carrying a credential escapes through tool metadata or asks.
        for (final Tool tool :
                List.of(
                        new Tool(PROXY, "Java", "25", "", List.of(), List.of()),
                        new Tool("java", PROXY, "25", "", List.of(), List.of()),
                        new Tool("java", "Java", PROXY, "", List.of(), List.of()),
                        new Tool("java", "Java", "25", PROXY, List.of(), List.of()),
                        new Tool(
                                "java",
                                "Java",
                                "25",
                                "",
                                List.of(
                                        new ToolAsk(
                                                PROXY, "build.xml", 1, Finding.Origin.CHECKOUT)),
                                List.of()),
                        new Tool(
                                "java",
                                "Java",
                                "25",
                                "",
                                List.of(new ToolAsk("25", PROXY, 1, Finding.Origin.MACHINE)),
                                List.of()))) {
            final EcosystemLookup.Looked looked =
                    EcosystemLookup.resolve(
                            answering(new Resolution(List.of(), List.of(tool))),
                            PLUGIN,
                            CHECKOUT,
                            HOME,
                            DETECTION,
                            Map.of("http_proxy", PROXY));

            assertThat(looked.detection()).isSameAs(DETECTION);
            assertThat(looked.note()).isNotNull().doesNotContain(PROXY);
        }
    }

    @Test
    void aProxysLoginInAShortenedFormMakesTheResolutionUnusedToo() {
        // Harm: a program's message names the proxy without its scheme or slash, password included.
        final Map<String, String> proxies =
                Map.of("https_proxy", " http://alice:s3cr%40t@proxy.example:3128/ ");
        for (final String said :
                List.of(
                        "refused by http://alice:s3cr%40t@proxy.example:3128",
                        "refused by alice:s3cr%40t@proxy.example",
                        "the password s3cr@t was refused")) {
            final EcosystemLookup.Looked looked =
                    EcosystemLookup.resolve(
                            answering(
                                    new Resolution(
                                            List.of(),
                                            List.of(
                                                    new Tool(
                                                            "java", "Java", "", said, List.of(),
                                                            List.of())))),
                            PLUGIN,
                            CHECKOUT,
                            HOME,
                            DETECTION,
                            proxies);

            assertThat(looked.detection()).as(said).isSameAs(DETECTION);
        }
    }

    @Test
    void aToolsOnlyDetectionIsLookedUpAndReplacedWhole() {
        // Harm: a tool without findings is never resolved, or Detect's stale tools remain.
        final Tool resolved = new Tool("java", "Java", "25", "", List.of(), List.of());
        final EcosystemLookup.Looked looked =
                EcosystemLookup.resolve(
                        answering(new Resolution(List.of(), List.of(resolved))),
                        PLUGIN,
                        CHECKOUT,
                        HOME,
                        DETECTION,
                        Map.of());

        assertThat(looked.detection().tools()).containsExactly(resolved);
        assertThat(looked.detection().kind()).isEqualTo(DETECTION.kind());
        assertThat(looked.detection().unplaced()).isEqualTo(DETECTION.unplaced());
        assertThat(looked.note()).isNull();
    }
}
