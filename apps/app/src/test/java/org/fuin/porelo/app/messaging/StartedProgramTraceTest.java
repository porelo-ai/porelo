package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for what the filter and a transport are told of telemetry. Harm guarded: neither answers a
 * call, so without the trace in its environment what it does is lost from the trace that caused it.
 */
class StartedProgramTraceTest {

    private static final Path FILTER = Path.of("/adapters/probe/adapter");

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void everyRunOfTheFilterIsToldItsNameAndTheCurrentTrace() throws Exception {
        final Mailbox mailbox = new Mailbox(dir.resolve("mail"));
        try (RecordedHere recorded = new RecordedHere();
                Span span = recorded.span()) {
            runner.answering("--screen", "a.txt\tACCEPTED\n");
            FilterScreen.screen(runner, FILTER, LimitFactors.DEFAULT, Map.of("a.txt", "one"), dir);
            new MessageFiltering(runner, FILTER, LimitFactors.DEFAULT).run(mailbox, false);
            runner.run(InboundFilterRun.command(FILTER, LimitFactors.DEFAULT, mailbox.root()));

            assertThat(runner.invocations())
                    .as("a screened file, an outgoing pass and an incoming check")
                    .hasSize(3)
                    .allSatisfy(run -> told(run, "porelo-probe", span.trace()));
        }
    }

    @Test
    void aTransportIsToldItsNameAndTheCurrentTraceInsideTheFenceAndAtItsSetup() throws Exception {
        final TransportVerbs verbs =
                new TransportVerbs(runner, name -> Path.of("/usr/bin", name), LimitFactors.DEFAULT);
        try (RecordedHere recorded = new RecordedHere();
                Span span = recorded.span()) {
            for (final String verb : List.of("poll", "setup")) {
                verbs.run(Command.of("/adapters/room/adapter", verb));

                told(runner.invocations().getLast(), "porelo-transport-room", span.trace());
            }
        }
    }

    @Test
    void aFilterStartedWhileNothingIsRecordedIsToldNoTrace() {
        final Command run = InboundFilterRun.command(FILTER, LimitFactors.DEFAULT, dir);

        assertThat(run.environment()).doesNotContainKey("TRACEPARENT");
    }

    private static void told(final Command run, final String service, final String trace) {
        assertThat(trace).as("the work has a trace").isNotNull();
        assertThat(run.inheritsEnvironment()).isFalse();
        assertThat(run.environment())
                .containsEntry("OTEL_SERVICE_NAME", service)
                .containsEntry("TRACEPARENT", trace);
    }
}
