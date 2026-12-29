package org.fuin.porelo.acceptance.suite;

import io.cucumber.junit.platform.engine.CucumberTestEngine;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestEngine;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestTag;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;

/**
 * Cucumber's engine, with the features tagged {@code @long} handed out first.
 *
 * <p>Features run beside each other, one account each, and are handed out in the order they were
 * found. Cucumber finds them by path, so a long one far down the alphabet began when the others
 * were nearly done, and ran on alone. Cucumber offers no order of one's own; it finds and runs the
 * scenarios here as ever. A run can also select one part of the feature files with {@value #PART}.
 *
 * <p>It finds nothing outside the suite: a launcher that asks every engine there is, as an IDE's
 * does, would otherwise run each scenario by Cucumber's engine and by this one.
 */
public final class LongFeaturesFirst implements TestEngine {

    /** What {@link AcceptanceIT} includes. */
    static final String ID = "porelo-cucumber";

    /** The tag of a feature that takes four minutes or more on a leg. */
    static final TestTag LONG = TestTag.create("long");

    /** The one-based part and total, {@code i/n}; empty selects every feature. */
    static final String PART = "porelo.acceptance.part";

    private final TestEngine cucumber = new CucumberTestEngine();

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public TestDescriptor discover(EngineDiscoveryRequest request, UniqueId uniqueId) {
        if (isRoot(uniqueId)) {
            return new EngineDescriptor(uniqueId, ID);
        }
        final String selection = request.getConfigurationParameters().get(PART).orElse("");
        final TestDescriptor found = cucumber.discover(request, uniqueId);
        final List<TestDescriptor> selected = part(List.copyOf(found.getChildren()), selection);
        for (final TestDescriptor feature : List.copyOf(found.getChildren())) {
            if (!selected.contains(feature)) {
                found.removeChild(feature);
            }
        }
        found.orderChildren(children -> selected);
        return found;
    }

    @Override
    public void execute(ExecutionRequest request) {
        final TestDescriptor root = request.getRootTestDescriptor();
        if (isRoot(root.getUniqueId())) {
            request.getEngineExecutionListener().executionStarted(root);
            request.getEngineExecutionListener()
                    .executionFinished(root, TestExecutionResult.successful());
            return;
        }
        cucumber.execute(request);
    }

    /** Whether this engine was asked by itself rather than by the suite. */
    private static boolean isRoot(UniqueId id) {
        return id.getSegments().size() == 1;
    }

    static List<TestDescriptor> longFirst(List<TestDescriptor> features) {
        return Stream.concat(
                        features.stream().filter(LongFeaturesFirst::isLong),
                        features.stream().filter(feature -> !isLong(feature)))
                .toList();
    }

    /**
     * Deals whole features in path order, long ones first, continuously across both groups. The
     * result depends only on the files and the selection, never on discovery's iteration order.
     * Without a selection the existing discovery order within each group is kept.
     */
    static List<TestDescriptor> part(List<TestDescriptor> features, String selection) {
        if (selection.isEmpty()) {
            return longFirst(features);
        }
        final Part part = Part.parse(selection);
        final List<TestDescriptor> ordered =
                longFirst(
                        features.stream()
                                .sorted(
                                        Comparator.comparing(
                                                feature -> feature.getUniqueId().toString()))
                                .toList());
        final List<TestDescriptor> selected = new ArrayList<>();
        for (int at = 0; at < ordered.size(); at++) {
            if (at % part.total() == part.index() - 1) {
                selected.add(ordered.get(at));
            }
        }
        return List.copyOf(selected);
    }

    private record Part(int index, int total) {

        private static Part parse(String selection) {
            if (selection.matches("[1-9][0-9]*/[1-9][0-9]*")) {
                final String[] numbers = selection.split("/");
                try {
                    final int index = Integer.parseInt(numbers[0]);
                    final int total = Integer.parseInt(numbers[1]);
                    if (index <= total) {
                        return new Part(index, total);
                    }
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException(invalid(selection), ex);
                }
            }
            throw new IllegalArgumentException(invalid(selection));
        }

        private static String invalid(String selection) {
            return PART + " must be i/n with 1 <= i <= n, not '" + selection + "'";
        }
    }

    /** Cucumber gives a feature's tags to its scenarios, never to the feature itself. */
    private static boolean isLong(TestDescriptor feature) {
        return feature.getDescendants().stream().anyMatch(each -> each.getTags().contains(LONG));
    }
}
