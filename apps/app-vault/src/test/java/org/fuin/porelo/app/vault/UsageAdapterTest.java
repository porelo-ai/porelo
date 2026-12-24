package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.fuin.porelo.agent.api.UsageDeclaration;
import org.fuin.porelo.testing.RecordedHere;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Prevents a task from running with no usage and no word about it: an adapter that cannot be used
 * is said once, and one that is not there leaves every usage unknown.
 */
class UsageAdapterTest {

    private static final UsageDeclaration DECLARED =
            new UsageDeclaration(List.of("/v1/example"), List.of(), List.of());

    /** An adapter as far as usage goes. */
    private static final class Fake implements UsageAdapter.Started {

        boolean closed;

        private final boolean reads;

        Fake(boolean reads) {
            this.reads = reads;
        }

        @Override
        public @Nullable UsageDeclaration declaration() {
            return DECLARED;
        }

        @Override
        public boolean readsUsage() {
            return reads;
        }

        @Override
        public @Nullable AnswerUsage read(
                String target,
                String request,
                boolean stream,
                List<String> events,
                int status,
                java.util.Map<String, String> headers) {
            return null;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private final StringWriter said = new StringWriter();

    private final PrintWriter err = new PrintWriter(said);

    @Test
    void anAdapterThatCannotStartIsSaidOnceAndDeclaresNothing() {
        try (UsageAdapter adapter =
                UsageAdapter.open(
                        name -> {
                            throw new AgentException("PRIVATE_EXCEPTION_TEXT");
                        },
                        "some-agent",
                        err)) {
            assertThat(adapter.declaration()).isNull();
            assertThat(adapter.reader()).isNull();
        }

        assertThat(said.toString().lines().toList()).hasSize(1);
        assertThat(said.toString())
                .contains("'some-agent'", "cannot be started")
                .doesNotContain("PRIVATE_EXCEPTION_TEXT");
    }

    @Test
    void anAgentNoUsableInstallationHasIsSaidTheSameWay() {
        try (UsageAdapter adapter = UsageAdapter.open(name -> null, "some-agent", err)) {
            assertThat(adapter.reader()).isNull();
        }

        assertThat(said.toString()).contains("'some-agent'", "cannot be started");
    }

    @Test
    void anAdapterThatOffersNoReadUsageIsSaidOnceNamedAndStopped() {
        final Fake fake = new Fake(false);
        try (UsageAdapter adapter = UsageAdapter.open(name -> fake, "some-agent", err)) {
            assertThat(adapter.declaration()).as("nothing observed, nothing asked").isNull();
            assertThat(adapter.reader()).isNull();
        }

        assertThat(said.toString().lines().toList()).hasSize(1);
        assertThat(said.toString()).contains("'some-agent'", "does not offer read-usage");
        assertThat(fake.closed).as("not left running").isTrue();
    }

    @Test
    void aTaskWithNoAgentHasNoAdapterAndNothingIsSaid() {
        try (UsageAdapter adapter =
                UsageAdapter.open(
                        name -> {
                            throw new AssertionError("nothing is started");
                        },
                        null,
                        err)) {
            assertThat(adapter.declaration()).isNull();
            assertThat(adapter.reader()).isNull();
        }

        assertThat(said.toString()).isEmpty();
    }

    @Test
    void anAdapterThatServesReadUsageDeclaresAndReadsAndIsClosedWithTheProxy() {
        final Fake fake = new Fake(true);
        try (UsageAdapter adapter = UsageAdapter.open(name -> fake, "some-agent", err)) {
            assertThat(adapter.declaration()).isEqualTo(DECLARED);
            assertThat(adapter.reader()).isNotNull();
        }

        assertThat(said.toString()).isEmpty();
        assertThat(fake.closed).isTrue();
    }

    @Test
    void aHelperEndedByASignalClosesItsAdapterOnceTheProxyIsClosed() {

        // A signal runs the teardown alone, never the try's own closing: an adapter it leaves open
        // leaves its socket behind, one per task.
        final Fake fake = new Fake(true);
        final List<String> proxy = new java.util.ArrayList<>();
        final UsageAdapter adapter = UsageAdapter.open(name -> fake, "some-agent", err);

        VaultServeCommand.ending(() -> proxy.add(fake.closed ? "late" : "first"), adapter).run();

        assertThat(proxy).as("the last answers are still read").containsExactly("first");
        assertThat(fake.closed).isTrue();
    }

    @Test
    void aHelperEndedByASignalSendsWhatItsProxyRecordedLast() {
        // A signal ends the process once the teardown ran: nothing sends the last spans after it.
        try (RecordedHere here = new RecordedHere()) {
            VaultServeCommand.ending(
                            () -> here.span().close(),
                            UsageAdapter.open(name -> new Fake(true), "some-agent", err))
                    .run();
            here.span().close();

            assertThat(here.spans())
                    .as("the proxy's own, and none once the telemetry is closed")
                    .hasSize(1);
        }
    }

    @Test
    void anAdapterIsClosedEvenWhenTheProxyFailsToClose() {
        final Fake fake = new Fake(true);
        final UsageAdapter adapter = UsageAdapter.open(name -> fake, "some-agent", err);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                VaultServeCommand.ending(
                                                () -> {
                                                    throw new IllegalStateException("proxy");
                                                },
                                                adapter)
                                        .run())
                .hasMessage("proxy");

        assertThat(fake.closed).isTrue();
    }
}
