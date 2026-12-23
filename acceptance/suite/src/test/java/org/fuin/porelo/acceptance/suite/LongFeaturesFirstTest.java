package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClasspathResource;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.support.descriptor.ClasspathResourceSource;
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

    private static List<TestIdentifier> suite() {
        return scenarios(selectClass(AcceptanceIT.class), "junit-platform-suite");
    }

    private static List<TestIdentifier> scenarios(DiscoverySelector where, String... engines) {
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
}
