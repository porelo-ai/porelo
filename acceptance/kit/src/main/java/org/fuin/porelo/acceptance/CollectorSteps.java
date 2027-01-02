package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.fuin.porelo.acceptance.StubCollector.Received;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/** Steps for what Porelo sends to a telemetry collector: they start a stand-in and read it. */
public final class CollectorSteps {

    private static final Duration PAUSE = Duration.ofSeconds(1);

    private static final String SEQUENCE = "porelo.record.sequence";

    private static final Set<String> TOTAL_KEYS =
            Set.of("porelo.project", "porelo.run.outcome", "gen_ai.token.type");

    private final StubCollector collector;

    /**
     * Creates the steps over the scenario's world.
     *
     * @param world The scenario's world.
     */
    public CollectorSteps(World world) {
        this(
                new StubCollector(
                        new ForgeStub.Script() {
                            @Override
                            public Ssh.Output run(String command) throws IOException {
                                return world.run(command);
                            }

                            @Override
                            public Ssh.Output run(String command, String stdin) throws IOException {
                                return world.run(command, stdin);
                            }
                        },
                        StubCollector.PORT));
    }

    /** As the public one, with the collector to read. */
    CollectorSteps(StubCollector collector) {
        this.collector = collector;
    }

    /**
     * Starts a collector where Porelo looks when nothing is configured.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a stand-in telemetry collector")
    public void aCollector() throws IOException {
        collector.start();
    }

    /**
     * Starts a collector on a port of the account's own, for a scenario that names it as a
     * destination: where Porelo looks by itself, another account's collector may answer.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @Given("a stand-in telemetry collector on a port of this account's own")
    public void aCollectorOfItsOwn() throws IOException {
        collector.startOnItsOwnPort();
    }

    /**
     * Ends the collector and keeps what it received.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @When("the stand-in collector is stopped")
    public void stopped() throws IOException {
        collector.end();
    }

    /**
     * Starts the collector again, with what it received before.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @When("the stand-in collector is started again")
    public void startedAgain() throws IOException {
        collector.startAgain();
    }

    /**
     * Has the account send a project's task records to the collector until the scenario ends.
     *
     * @param project The project.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("the task records of the project {string} go to the stand-in collector")
    public void exports(String project) throws IOException {
        collector.export(project);
    }

    /**
     * Waits for a task's records and asserts that they are the kinds named, each once and in this
     * order, each with its task, its run, its number and its run's trace.
     *
     * @param seconds How long.
     * @param kinds The kinds, a space between two.
     * @param task The task's container.
     * @throws IOException If the machine cannot be reached.
     * @throws InterruptedException If the wait is interrupted.
     */
    @Then("within {int} seconds the collector has the records {string} of the task {string}")
    public void hasRecords(int seconds, String kinds, String task)
            throws IOException, InterruptedException {
        final List<String> wanted = List.of(kinds.split(" "));
        final long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        List<Received> records = records(task);
        while (records.size() < wanted.size() && System.nanoTime() < end) {
            Thread.sleep(PAUSE.toMillis());
            records = records(task);
        }
        assertThat(records)
                .extracting(Received::said)
                .as("the records of %s", task)
                .isEqualTo(wanted);
        assertThat(records)
                .allSatisfy(
                        each -> {
                            assertThat(each.attributes())
                                    .containsEntry("porelo.record.kind", each.said())
                                    .containsEntry("porelo.run.id", each.trace());
                            assertThat(each.trace()).matches("[0-9a-f]{32}");
                        });
        assertThat(records)
                .extracting(each -> Long.parseLong(each.attributes().get(SEQUENCE)))
                .as("their numbers")
                .isSorted()
                .doesNotHaveDuplicates();
    }

    /**
     * Waits for the spans of a task's runs and asserts that each run its records name has one, in
     * the run's trace.
     *
     * @param seconds How long.
     * @param runs How many runs.
     * @param task The task's container.
     * @throws IOException If the machine cannot be reached.
     * @throws InterruptedException If the wait is interrupted.
     */
    @Then(
            "within {int} seconds the collector has one span for each of the {int} runs of the task {string}")
    public void hasRunSpans(int seconds, int runs, String task)
            throws IOException, InterruptedException {
        final long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        List<Received> spans = about("span", task);
        while (spans.size() < runs && System.nanoTime() < end) {
            Thread.sleep(PAUSE.toMillis());
            spans = about("span", task);
        }
        assertThat(spans).as("the spans of %s", task).hasSize(runs);
        assertThat(spans)
                .allSatisfy(
                        each -> {
                            assertThat(each.said()).isEqualTo("task run");
                            assertThat(each.attributes())
                                    .containsEntry("porelo.run.id", each.trace());
                        });
        assertThat(spans)
                .extracting(Received::trace)
                .as("their runs")
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrderElementsOf(
                        records(task).stream().map(Received::trace).distinct().toList());
    }

    /**
     * Waits for the newest total of a metric for a project and asserts that no point of it names
     * anything but the project, the outcome and the kind of token.
     *
     * @param seconds How long.
     * @param metric The metric's name.
     * @param project The project.
     * @param total The sum of the newest point of each of its series.
     * @throws IOException If the machine cannot be reached.
     * @throws InterruptedException If the wait is interrupted.
     */
    @Then("within {int} seconds the metric {string} of the project {string} is {long}")
    public void hasTotal(int seconds, String metric, String project, long total)
            throws IOException, InterruptedException {
        final long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        Map<Map<String, String>, Long> newest = newest(metric, project);
        while (sum(newest) != total && System.nanoTime() < end) {
            Thread.sleep(PAUSE.toMillis());
            newest = newest(metric, project);
        }
        assertThat(sum(newest)).as("%s of %s in %s", metric, project, newest).isEqualTo(total);
        assertThat(newest.keySet())
                .allSatisfy(each -> assertThat(TOTAL_KEYS).containsAll(each.keySet()));
    }

    /** The last value of each series of a metric, by its attributes. */
    private Map<Map<String, String>, Long> newest(String metric, String project)
            throws IOException {
        final Map<Map<String, String>, Long> newest = new HashMap<>();
        collector.received().stream()
                .filter(each -> each.kind().equals("point") && each.said().equals(metric))
                .filter(each -> project.equals(each.attributes().get("porelo.project")))
                .forEach(each -> newest.put(each.attributes(), Long.valueOf(each.value())));
        return newest;
    }

    private static long sum(Map<Map<String, String>, Long> newest) {
        return newest.values().stream().mapToLong(Long::longValue).sum();
    }

    /**
     * Asserts that the collector received no record and no span of a task.
     *
     * @param task The task's container.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("the collector has no record of the task {string}")
    public void hasNoRecord(String task) throws IOException {
        assertThat(records(task)).as("the records of %s", task).isEmpty();
        assertThat(about("span", task)).as("the spans of %s", task).isEmpty();
    }

    private List<Received> records(String task) throws IOException {
        return about("line", task);
    }

    /** The log records or the spans of a task: what is sent of its lines alone has a number. */
    private List<Received> about(String kind, String task) throws IOException {
        return collector.received().stream()
                .filter(each -> each.kind().equals(kind))
                .filter(each -> each.attributes().containsKey(SEQUENCE))
                .filter(each -> task.equals(each.attributes().get("porelo.task.id")))
                .toList();
    }

    /**
     * Waits for a span of a trace.
     *
     * @param seconds How long.
     * @param span The span's name.
     * @param service The program it came from.
     * @param trace The trace's id.
     * @throws IOException If the machine cannot be reached.
     * @throws InterruptedException If the wait is interrupted.
     */
    @Then(
            "within {int} seconds the collector has the span {string} of {string} in the trace {string}")
    public void hasSpan(int seconds, String span, String service, String trace)
            throws IOException, InterruptedException {
        awaited(seconds, trace, is("span", span, service), null);
    }

    /**
     * Waits for a span or a log line that belongs, at any depth, to a span of the same trace.
     *
     * @param seconds How long.
     * @param kind {@code span} or {@code line}.
     * @param said The span's name or the line's text.
     * @param service The program it came from.
     * @param above The name of the span above it.
     * @param aboveService The program that one came from.
     * @param trace The trace's id.
     * @throws IOException If the machine cannot be reached.
     * @throws InterruptedException If the wait is interrupted.
     */
    @Then(
            "within {int} seconds the collector has the {word} {string} of {string} under {string} of {string} in the trace {string}")
    public void hasUnder(
            int seconds,
            String kind,
            String said,
            String service,
            String above,
            String aboveService,
            String trace)
            throws IOException, InterruptedException {
        if (!Set.of("span", "line").contains(kind)) {
            throw new AssertionError("a collector has a span or a line, no " + kind);
        }
        awaited(seconds, trace, is(kind, said, service), is("span", above, aboveService));
    }

    /**
     * Asserts that a text is in nothing the collector received, and that it received something.
     *
     * @param text The text.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("nothing the collector received holds {string}")
    public void holdsNot(String text) throws IOException {
        assertThat(collector.holding("")).as("requests at the collector").isPositive();
        assertThat(collector.holding(text)).as("requests that hold '%s'", text).isZero();
    }

    /**
     * Asserts that a secret is in nothing the collector received.
     *
     * @param variable The variable the secret came from.
     * @throws IOException If the machine cannot be reached.
     */
    @Then("nothing the collector received holds the value of {string}")
    public void holdsNotTheValueOf(String variable) throws IOException {
        final String secret = System.getenv(variable);
        assertThat(secret).as("the variable %s", variable).isNotBlank();
        assertThat(collector.holding("")).as("requests at the collector").isPositive();
        assertThat(collector.holding(secret))
                .as("requests that hold the value of %s", variable)
                .isZero();
    }

    /**
     * Removes the collector the scenario started, passed or failed.
     *
     * @throws IOException If the machine cannot be reached.
     */
    @After
    public void remove() throws IOException {
        collector.remove();
    }

    private void awaited(
            int seconds,
            String trace,
            Predicate<Received> wanted,
            @Nullable Predicate<Received> above)
            throws IOException, InterruptedException {
        final long end = System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
        while (true) {
            final List<Received> received =
                    collector.received().stream()
                            .filter(each -> each.trace().equals(trace))
                            .toList();
            if (received.stream()
                    .anyMatch(
                            each ->
                                    wanted.test(each)
                                            && (above == null || under(each, above, received)))) {
                return;
            }
            if (System.nanoTime() > end) {
                throw new AssertionError(
                        "not in the trace "
                                + trace
                                + " within "
                                + seconds
                                + " seconds; it holds "
                                + received);
            }
            Thread.sleep(PAUSE.toMillis());
        }
    }

    private static Predicate<Received> is(String kind, String said, String service) {
        return each ->
                each.kind().equals(kind)
                        && each.said().equals(said)
                        && each.service().equals(service);
    }

    private static boolean under(Received low, Predicate<Received> above, List<Received> received) {
        final Map<String, Received> spans = new HashMap<>();
        received.stream()
                .filter(each -> each.kind().equals("span"))
                .forEach(each -> spans.put(each.span(), each));
        // A line stands in its span, a span below its parent.
        String at = low.kind().equals("line") ? low.span() : low.parent();
        final Set<String> seen = new HashSet<>();
        while (seen.add(at)) {
            final Received span = spans.get(at);
            if (span == null) {
                return false;
            }
            if (above.test(span)) {
                return true;
            }
            at = span.parent();
        }
        return false;
    }
}
