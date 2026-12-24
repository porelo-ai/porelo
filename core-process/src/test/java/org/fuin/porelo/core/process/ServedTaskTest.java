package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.Map;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Observed;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.telemetry.TelemetryInMemory.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests for {@link ServedTask}. Harm guarded: a task's call in a trace that is not its own. */
class ServedTaskTest {

    private static final String STARTED = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    private static final Route ROUTE = new Route("credential", "GET", "/{path}");

    private final TelemetryInMemory recorded =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(OutputStream.nullOutputStream()));

    private Telemetry before = Telemetry.off();

    @BeforeEach
    void record() {
        before = RunningTelemetry.install(recorded);
        ServedTask.install(STARTED);
    }

    @AfterEach
    void putBack() {
        ServedTask.install(null);
        RunningTelemetry.install(before);
        recorded.close();
    }

    @Test
    void eachCallIsInATraceOfItsOwnThatLinksTheTasks() {
        final HttpObserver observer = ServedTask.observer();

        observer.begin(ROUTE, "host.example", 443).close();
        observer.begin(ROUTE, "host.example", 443).close();

        final var requests =
                recorded.spans().stream().filter(span -> span.kind() == Kind.SERVER).toList();
        assertThat(requests)
                .hasSize(2)
                .allSatisfy(span -> assertThat(span.links()).containsExactly(STARTED));
        assertThat(requests).extracting(FinishedSpan::traceId).doesNotHaveDuplicates();
        assertThat(RunningTelemetry.trace()).as("nothing left current").isNull();
    }

    @Test
    void aCallUnderASpanStandsUnderItAlone() {
        try (Span work = recorded.span("work").root().link(ServedTask.trace()).start()) {
            ServedTask.observer().begin(ROUTE, "host.example", 443).close();
        }

        assertThat(recorded.spans()).hasSize(2);
        final FinishedSpan call = recorded.spans().getFirst();
        final FinishedSpan work = recorded.spans().getLast();
        assertThat(call.parentId()).isEqualTo(work.spanId());
        assertThat(work.links()).containsExactly(STARTED);
    }

    @Test
    void aMalformedTraceLinksNothingAndTheCallIsStillRecorded() {
        ServedTask.install("marker-value");

        ServedTask.observer().begin(ROUTE, "host.example", 443).close();

        assertThat(recorded.spans()).hasSize(2).allSatisfy(s -> assertThat(s.links()).isEmpty());
        assertThat(recorded.spans().toString()).doesNotContain("marker");
    }

    @Test
    void aFailedCallFailsTheTasksRequest() {
        final Observed call = ServedTask.observer().begin(ROUTE, "host.example", 443);
        call.failed("ConnectException");
        call.close();

        assertThat(recorded.spans()).hasSize(2).allMatch(FinishedSpan::failed);
    }

    @Test
    void nothingIsWrappedWhereNothingIsRecorded() {
        RunningTelemetry.install(Telemetry.off());

        assertThat(ServedTask.observer()).isSameAs(HttpObserver.NONE);
    }
}
