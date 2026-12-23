package org.fuin.porelo.acceptance.suite;

import io.cucumber.junit.platform.engine.CucumberTestEngine;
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
 * scenarios here as ever, and only the order of the features it found is changed.
 *
 * <p>It finds nothing outside the suite: a launcher that asks every engine there is, as an IDE's
 * does, would otherwise run each scenario by Cucumber's engine and by this one.
 */
public final class LongFeaturesFirst implements TestEngine {

    /** What {@link AcceptanceIT} includes. */
    static final String ID = "porelo-cucumber";

    /** The tag of a feature that takes four minutes or more on a leg. */
    static final TestTag LONG = TestTag.create("long");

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
        final TestDescriptor found = cucumber.discover(request, uniqueId);
        found.orderChildren(children -> longFirst(List.copyOf(children)));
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

    /** Cucumber gives a feature's tags to its scenarios, never to the feature itself. */
    private static boolean isLong(TestDescriptor feature) {
        return feature.getDescendants().stream().anyMatch(each -> each.getTags().contains(LONG));
    }
}
