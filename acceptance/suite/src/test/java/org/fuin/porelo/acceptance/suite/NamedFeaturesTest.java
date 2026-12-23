package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.EngineFilter;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * A run that names its features finds each of their scenarios once, as failsafe asks for them: the
 * suite class selected, the engines the module's pom excludes filtered out.
 */
class NamedFeaturesTest {

    /** Three plain scenarios, no outline, so the count is the file's own. */
    private static final String FEATURE = "org/fuin/porelo/acceptance/gate/gate-review.feature";

    private static final Pattern EXCLUDED =
            Pattern.compile("<excludeJUnit5Engines>(.*?)</excludeJUnit5Engines>", Pattern.DOTALL);

    private static final Pattern ENGINE = Pattern.compile("<engine>\\s*([^<\\s]+)\\s*</engine>");

    // Harm: every run that named its features with cucumber.features ran the whole selection twice,
    // once through the suite and once through the cucumber engine found on its own, doubling every
    // VM run an agent makes before a hand-over.
    @Test
    void aRunThatNamesAFeatureFindsEachOfItsScenariosOnce() throws IOException {
        final LauncherDiscoveryRequestBuilder request =
                LauncherDiscoveryRequestBuilder.request()
                        .selectors(selectClass(AcceptanceIT.class))
                        .configurationParameter("cucumber.features", "classpath:" + FEATURE);
        final List<String> excluded = excludedEngines();
        assertThat(excluded)
                .as("both leave the cucumber engine to the suite alone")
                .containsExactly("cucumber");
        request.filters(EngineFilter.excludeEngines(excluded));
        final long scenarios = scenarios();
        assertThat(scenarios).as("the feature read holds scenarios to count").isPositive();

        final TestPlan plan = LauncherFactory.create().discover(request.build());

        assertThat(tests(plan))
                .as("each of the feature's scenarios is found once")
                .hasSize((int) scenarios)
                .allSatisfy(
                        test ->
                                assertThat(test.getUniqueIdObject().getEngineId())
                                        .as("found under the suite, not by an engine of its own")
                                        .hasValue("junit-platform-suite"));
    }

    /** Read of surefire's block and failsafe's, which must agree: a run takes one of them. */
    private static List<String> excludedEngines() throws IOException {
        final String pom = Files.readString(Path.of("pom.xml")).replaceAll("(?s)<!--.*?-->", "");
        final List<List<String>> blocks =
                EXCLUDED.matcher(pom)
                        .results()
                        .map(
                                block ->
                                        ENGINE.matcher(block.group(1))
                                                .results()
                                                .map(found -> found.group(1))
                                                .toList())
                        .toList();
        assertThat(blocks).as("what surefire and failsafe leave out").hasSize(2);
        assertThat(blocks.getLast()).as("failsafe's, as surefire's").isEqualTo(blocks.getFirst());
        return blocks.getLast();
    }

    private static long scenarios() throws IOException {
        final Path feature = Path.of("src", "test", "resources").resolve(FEATURE);
        return Files.readAllLines(feature).stream()
                .filter(line -> line.strip().startsWith("Scenario:"))
                .count();
    }

    private static List<TestIdentifier> tests(TestPlan plan) {
        return plan.getRoots().stream()
                .flatMap(root -> plan.getDescendants(root).stream())
                .filter(TestIdentifier::isTest)
                .toList();
    }
}
