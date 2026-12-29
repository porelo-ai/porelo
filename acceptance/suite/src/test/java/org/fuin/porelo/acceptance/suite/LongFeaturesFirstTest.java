package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClasspathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestTag;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.ClasspathResourceSource;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/** The suite begins with its long features and still runs every scenario Cucumber finds. */
class LongFeaturesFirstTest {

    // Harm: a scenario the order drops is run by nobody, and the leg stays green without it.
    @Test
    void everyScenarioCucumberFindsIsStillFoundOnce() {
        final List<String> byCucumber =
                scenarios(selectClasspathResource("org/fuin/porelo/acceptance"), "cucumber")
                        .stream()
                        .map(LongFeaturesFirstTest::place)
                        .toList();
        assertThat(byCucumber).as("what Cucumber finds alone").hasSizeGreaterThan(300);

        assertThat(suite())
                .extracting(LongFeaturesFirstTest::place)
                .containsExactlyInAnyOrderElementsOf(byCucumber);
    }

    // Harm: a long feature that begins last keeps one account busy while the others wait for it.
    @Test
    void theLongFeaturesAreHandedOutFirst() {
        final List<Boolean> longs = suite().stream().map(LongFeaturesFirstTest::isLong).toList();

        assertThat(longs).as("the suite holds both kinds").contains(true, false);
        assertThat(longs.subList(longs.indexOf(false), longs.size()))
                .as("what comes after the first feature that is not long")
                .doesNotContain(true);
    }

    // Harm: an IDE that runs a feature file finds it by every engine there is, and would run each
    // scenario twice on the machine.
    @Test
    void aFeatureRunOnItsOwnIsLeftToCucumber() {
        final DiscoverySelector feature =
                selectClasspathResource("org/fuin/porelo/acceptance/gate/gate-review.feature");

        assertThat(scenarios(feature, "cucumber", LongFeaturesFirst.ID))
                .hasSameSizeAs(scenarios(feature, "cucumber"));
    }

    @Test
    void noPartKeepsEveryFeatureInItsExistingLongFirstOrder() {
        final List<TestDescriptor> features = List.of(feature("b", false), feature("a", true));

        assertThat(LongFeaturesFirst.part(features, ""))
                .containsExactly(features.get(1), features.get(0));
    }

    @Test
    void partsDealLongFeaturesFirstAndContinueWithTheOthers() {
        final List<TestDescriptor> features =
                List.of(
                        feature("e", false),
                        feature("c", true),
                        feature("a", true),
                        feature("d", false),
                        feature("b", true));

        assertThat(LongFeaturesFirst.part(features, "1/2"))
                .extracting(TestDescriptor::getDisplayName)
                .containsExactly("a", "c", "e");
        assertThat(LongFeaturesFirst.part(features, "2/2"))
                .extracting(TestDescriptor::getDisplayName)
                .containsExactly("b", "d");
        final List<TestDescriptor> reversed = new ArrayList<>(features);
        Collections.reverse(reversed);
        assertThat(LongFeaturesFirst.part(reversed, "1/2"))
                .containsExactlyElementsOf(LongFeaturesFirst.part(features, "1/2"));
        assertThat(features)
                .extracting(TestDescriptor::getDisplayName)
                .containsExactly("e", "c", "a", "d", "b");
    }

    @Test
    void morePartsThanFeaturesLeaveEmptyParts() {
        assertThat(LongFeaturesFirst.part(List.of(feature("a", true)), "2/6")).isEmpty();
        assertThat(LongFeaturesFirst.part(List.of(feature("a", true)), "1/17"))
                .extracting(TestDescriptor::getDisplayName)
                .containsExactly("a");
        assertThat(LongFeaturesFirst.part(List.of(), "1/3")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0/3",
                "4/3",
                "1/0",
                "text",
                "1",
                "1 of 3",
                "-1/3",
                "1/2/3",
                "1/2147483648",
                " "
            })
    void anInvalidPartStopsDiscoveryLoudly(String part) {
        assertThatThrownBy(() -> LongFeaturesFirst.part(List.of(), part))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(LongFeaturesFirst.PART)
                .hasMessageContaining("i/n");
        assertThatThrownBy(() -> suite(part))
                .hasStackTraceContaining(LongFeaturesFirst.PART)
                .hasStackTraceContaining("i/n");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void thePartsTogetherRunEveryFeatureAndScenarioExactlyOnce(int count) throws IOException {
        final List<TestIdentifier> all = suite();
        final List<String> assignedScenarios = new ArrayList<>();
        final List<String> assignedFeatures = new ArrayList<>();
        final List<Integer> sizes = new ArrayList<>();
        final List<Integer> longSizes = new ArrayList<>();
        for (int part = 1; part <= count; part++) {
            final List<TestIdentifier> selected = suite(part + "/" + count);
            final List<String> files =
                    selected.stream().map(LongFeaturesFirstTest::file).distinct().toList();
            sizes.add(files.size());
            longSizes.add(
                    (int)
                            selected.stream()
                                    .filter(LongFeaturesFirstTest::isLong)
                                    .map(LongFeaturesFirstTest::file)
                                    .distinct()
                                    .count());
            assignedFeatures.addAll(files);
            assignedScenarios.addAll(selected.stream().map(LongFeaturesFirstTest::place).toList());
            for (final String feature : files) {
                assertThat(
                                selected.stream()
                                        .filter(each -> file(each).equals(feature))
                                        .map(LongFeaturesFirstTest::place)
                                        .toList())
                        .as("part %s/%s keeps the whole feature %s", part, count, feature)
                        .containsExactlyInAnyOrderElementsOf(
                                all.stream()
                                        .filter(each -> file(each).equals(feature))
                                        .map(LongFeaturesFirstTest::place)
                                        .toList());
            }
        }

        assertThat(assignedFeatures).containsExactlyInAnyOrderElementsOf(featureFiles());
        assertThat(assignedScenarios)
                .containsExactlyInAnyOrderElementsOf(
                        all.stream().map(LongFeaturesFirstTest::place).toList());
        assertThat(Collections.max(sizes) - Collections.min(sizes)).isLessThanOrEqualTo(1);
        assertThat(Collections.max(longSizes) - Collections.min(longSizes)).isLessThanOrEqualTo(1);
    }

    private static TestDescriptor feature(String name, boolean longer) {
        final EngineDescriptor feature =
                new EngineDescriptor(UniqueId.forEngine("test").append("feature", name), name);
        if (longer) {
            feature.addChild(
                    new EngineDescriptor(feature.getUniqueId().append("scenario", "one"), "one") {
                        @Override
                        public Set<TestTag> getTags() {
                            return Set.of(LongFeaturesFirst.LONG);
                        }
                    });
        }
        return feature;
    }

    private static List<TestIdentifier> suite() {
        return suite("");
    }

    private static List<TestIdentifier> suite(String part) {
        return scenarios(selectClass(AcceptanceIT.class), part, List.of("junit-platform-suite"));
    }

    private static List<TestIdentifier> scenarios(DiscoverySelector where, String... engines) {
        return scenarios(where, "", List.of(engines));
    }

    private static List<TestIdentifier> scenarios(
            DiscoverySelector where, String part, List<String> engines) {
        final TestPlan plan =
                LauncherFactory.create()
                        .discover(
                                // Not the features a run names with a system property: every one.
                                LauncherDiscoveryRequestBuilder.request()
                                        .enableImplicitConfigurationParameters(false)
                                        .selectors(where)
                                        .filters(EngineFilter.includeEngines(engines))
                                        .configurationParameter(
                                                "cucumber.glue", "org.fuin.porelo.acceptance")
                                        .configurationParameter(LongFeaturesFirst.PART, part)
                                        .build());
        final List<TestIdentifier> found = new ArrayList<>();
        plan.getRoots().forEach(root -> gather(plan, root, found));
        return found;
    }

    /** Depth first, each parent's children in their order, which is the order they are run in. */
    private static void gather(TestPlan plan, TestIdentifier from, List<TestIdentifier> into) {
        if (from.isTest()) {
            into.add(from);
        }
        plan.getChildren(from).forEach(child -> gather(plan, child, into));
    }

    private static boolean isLong(TestIdentifier scenario) {
        return scenario.getTags().contains(LongFeaturesFirst.LONG);
    }

    /** The feature file and the line, whichever engine found it. */
    private static String place(TestIdentifier scenario) {
        final ClasspathResourceSource source =
                (ClasspathResourceSource) scenario.getSource().orElseThrow();
        return source.getClasspathResourceName()
                + ":"
                + source.getPosition().map(at -> at.getLine()).orElseThrow();
    }

    private static String file(TestIdentifier scenario) {
        return ((ClasspathResourceSource) scenario.getSource().orElseThrow())
                .getClasspathResourceName();
    }

    private static List<String> featureFiles() throws IOException {
        final Path resources = Path.of("src", "test", "resources");
        try (Stream<Path> files = Files.walk(resources.resolve("org/fuin/porelo/acceptance"))) {
            return files.filter(file -> file.toString().endsWith(".feature"))
                    .map(file -> resources.relativize(file).toString().replace('\\', '/'))
                    .toList();
        }
    }
}
