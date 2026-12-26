package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.EcosystemFixture;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asking the plugins at a first start: one lookup per question, kept for the yes that one {@link
 * FirstStart} is given.
 */
class FirstStartDetectionTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    private static final String PROXY = "http://proxy.example:3128";

    @TempDir Path root;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    private Path checkout;

    /** How often a plugin was asked to look something up. */
    private final AtomicInteger lookups = new AtomicInteger();

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(XdgPaths.of(key -> null, root), root.resolve("bin")),
                        args -> 0,
                        key -> null);
        checkout = Files.createDirectories(root.resolve("work/shop")).toRealPath();
        runner.answering("--show-toplevel", checkout.toString());
        runner.answering("get-url origin", ORIGIN);
    }

    private void plugin() throws Exception {
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.writeString(
                plugin, "#!/bin/sh\nprintf '" + EcosystemFixture.describe("maven") + "'\n");
        Files.setPosixFilePermissions(plugin, PosixFilePermissions.fromString("rwx------"));
    }

    /** Recognizes one tool, and counts each lookup in {@code counted}, which finds nothing new. */
    private static EcosystemDetector counting(final AtomicInteger counted) {
        return finding(
                counted,
                List.of(
                        new Finding(
                                Finding.Part.TOOLS,
                                "package.maven",
                                "",
                                "pom.xml",
                                1,
                                Finding.Origin.CHECKOUT,
                                false,
                                "")));
    }

    private static EcosystemDetector finding(
            final AtomicInteger counted, final List<Finding> findings) {
        return new EcosystemDetector() {
            @Override
            public Detection detect(
                    final InstalledEcosystems.Description plugin,
                    final Path directory,
                    final Path home) {
                return new Detection(findings, List.of());
            }

            @Override
            public Optional<List<Finding>> resolve(
                    final InstalledEcosystems.Description plugin,
                    final Path directory,
                    final Path home,
                    final List<Finding> findings,
                    final Map<String, String> proxies) {
                counted.incrementAndGet();
                return Optional.empty();
            }
        };
    }

    private FirstStartDetection detection() {
        return new FirstStartDetection(context, counting(lookups), new FirstStartDraft(context));
    }

    @Test
    void aQuestionAskedAgainThroughTheSameProxyLooksNothingUpAgain() throws Exception {
        plugin();
        final FirstStartDetection detection = detection();

        final FirstStart.Answer first = detection.detected(checkout, checkout, ORIGIN, Map.of());
        detection.detected(checkout, checkout, ORIGIN, Map.of());

        assertThat(first.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(lookups).as("kept for the same question").hasValue(1);

        detection.detected(checkout, checkout, ORIGIN, Map.of("http_proxy", PROXY));
        assertThat(lookups).as("another proxy is another lookup").hasValue(2);

        detection.forgetLookup(checkout.resolve(FirstStartDraft.REPOSITORY_FILE));
        detection.detected(checkout, checkout, ORIGIN, Map.of());
        assertThat(lookups).as("an answered question's lookup is gone").hasValue(3);
    }

    private static Finding container(final String key, final String value, final int line) {
        return new Finding(
                Finding.Part.TOOLS,
                key,
                value,
                "DbTest.java",
                line,
                Finding.Origin.CHECKOUT,
                value.isEmpty(),
                "");
    }

    @Test
    void theQuestionShowsEachContainerImageAndOnceHowToWriteOneNotRead() throws Exception {
        plugin();
        final EcosystemDetector detector =
                finding(
                        lookups,
                        List.of(
                                container("container.strangers/tool:1", "strangers/tool:1", 4),
                                container("container", "", 7),
                                container("container", "", 9)));
        for (final boolean notes : new boolean[] {false, true}) {
            final java.io.StringWriter said = new java.io.StringWriter();

            new FirstStartAtTerminal(
                            new FirstStart(context, detector), new java.io.PrintWriter(said), false)
                    .withNotes(notes)
                    .choose(checkout, null, "");

            assertThat(said.toString())
                    .as("said before a yes allows it, with notes: " + notes)
                    .contains("container image", "strangers/tool:1")
                    .contains("DbTest.java:7, DbTest.java:9")
                    .containsOnlyOnce("containers:");
        }
    }

    @Test
    void noQuestionNobodyAnswersLooksAnythingUp() throws Exception {
        plugin();

        final FirstStart.Answer answer = detection().detected(checkout, checkout, ORIGIN, null);

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(lookups).hasValue(0);
    }

    @Test
    void withoutAPluginThereIsNothingToAsk() {
        final FirstStart.Answer answer = detection().detected(checkout, checkout, ORIGIN, Map.of());

        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.NO_PLUGIN);
        assertThat(lookups).hasValue(0);
    }

    @Test
    void takeOfARefusedAnswerThrowsItsRefusalWritesNothingAndKeepsTheLookup() throws Exception {
        plugin();
        final FirstStart asking = new FirstStart(context, counting(lookups));
        final FirstStart.Answer asked = asking.look(checkout, Map.of());
        asked.discard();
        final FirstStart.Refused refusal =
                new FirstStart.Refused(FirstStart.Reason.NAME_TAKEN, "marker");
        final FirstStart.Answer refused =
                new FirstStart.Answer(
                        asked.outcome(),
                        asked.found(),
                        asked.hosts(),
                        asked.marked(),
                        asked.file(),
                        asked.project(),
                        asked.hash(),
                        asked.repository(),
                        asked.target(),
                        refusal,
                        asked.notes(),
                        null,
                        asked.upstream());

        assertThatThrownBy(() -> asking.take(refused)).isSameAs(refusal);

        assertThat(checkout.resolve(FirstStartDraft.REPOSITORY_FILE))
                .as("no draft written")
                .doesNotExist();
        asking.look(checkout, Map.of()).discard();
        assertThat(lookups).as("the question's lookup is still kept").hasValue(1);
    }

    @Test
    void oneFirstStartLimitsItsDetectorOnceAndItsYesMeetsItsOwnLookup() throws Exception {
        plugin();
        final AtomicInteger limited = new AtomicInteger();
        final AtomicInteger unlimited = new AtomicInteger();
        final EcosystemDetector inner = counting(lookups);
        final EcosystemDetector outer =
                new EcosystemDetector() {
                    @Override
                    public Detection detect(
                            final InstalledEcosystems.Description plugin,
                            final Path directory,
                            final Path home) {
                        unlimited.incrementAndGet();
                        return new Detection(List.of(), List.of());
                    }

                    @Override
                    public Optional<List<Finding>> resolve(
                            final InstalledEcosystems.Description plugin,
                            final Path directory,
                            final Path home,
                            final List<Finding> findings,
                            final Map<String, String> proxies) {
                        unlimited.incrementAndGet();
                        return Optional.empty();
                    }

                    @Override
                    public EcosystemDetector limitedBy(
                            final org.fuin.porelo.wire.LimitFactors limits) {
                        limited.incrementAndGet();
                        return inner;
                    }
                };

        final FirstStart asking = new FirstStart(context, outer);
        final FirstStart.Answer asked = asking.look(checkout, Map.of());
        asked.discard();

        assertThat(asking.confirm(checkout, asked.hash(), Map.of())).isEqualTo(DefaultProject.NAME);
        assertThat(lookups).as("the yes took the question's own lookup").hasValue(1);
        assertThat(limited).as("limited once, as it is made").hasValue(1);
        assertThat(unlimited).as("the detector as given is never asked").hasValue(0);
        assertThat(FirstStart.class.getDeclaredFields())
                .as("no second, unlimited detector kept beside the detection")
                .noneMatch(field -> EcosystemDetector.class.isAssignableFrom(field.getType()));
    }
}
