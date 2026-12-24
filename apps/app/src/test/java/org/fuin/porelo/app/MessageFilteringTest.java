package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageFiltering;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link MessageFiltering}. */
class MessageFilteringTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Mailbox mailbox(final Path dir) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        return mailbox;
    }

    private Path filter(final Path dir) throws IOException {
        final Path file = dir.resolve(FilterFixture.NAME);
        Files.writeString(file, "#!/bin/sh\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    @Test
    void hands_the_mailbox_to_the_filter_and_has_it_refuse(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        runner.answering(FilterFixture.NAME, "");

        final MessageFiltering.Outcome outcome =
                new MessageFiltering(runner, filter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox, false);

        assertThat(outcome.ran()).isTrue();
        // Reporting only, a payload in plain text left unless a person happened to hold it, and the
        // person was not told the filter would have refused it.
        assertThat(runner.lines())
                .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .contains("--mail " + mailbox.root())
                .contains("--blocking")
                // Every message is put in place by rename: the filter's 200 ms settle only delayed
                // each one.
                .contains("--stabilityDelayMillis 0");
    }

    @Test
    void the_filter_is_handed_the_factors_before_any_other_argument(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final Path filter = filter(dir);
        runner.answering(FilterFixture.NAME, "");

        new MessageFiltering(runner, filter, org.fuin.porelo.wire.LimitFactors.parse("services=2"))
                .run(mailbox, false);

        assertThat(runner.invocations())
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(unbounded(command.arguments()).subList(0, 4))
                                        .containsExactly(
                                                filter.toString(),
                                                "--limits",
                                                "services=2.0,machines=1.0,polling=1.0,retries=1.0",
                                                "--mail"));
    }

    /** The words behind the filter's bound of memory. */
    private static java.util.List<String> unbounded(final java.util.List<String> command) {
        return command.subList(
                org.fuin.porelo.wire.BoundedCommand.programIn(command), command.size());
    }

    @Test
    void a_project_that_says_so_has_it_only_report(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = mailbox(dir);
        runner.answering(FilterFixture.NAME, "");

        new MessageFiltering(runner, filter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .run(mailbox, true);

        assertThat(runner.lines())
                .singleElement(org.assertj.core.api.InstanceOfAssertFactories.STRING)
                .doesNotContain("--blocking");
    }

    @Test
    void a_refusal_is_an_ordinary_outcome(@TempDir final Path dir) throws IOException {
        runner.failing(FilterFixture.NAME, MessageFiltering.SOMETHING_REFUSED, "");

        final MessageFiltering.Outcome outcome =
                new MessageFiltering(runner, filter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox(dir), false);

        assertThat(outcome.ran()).isTrue();
        assertThat(outcome.exitCode()).isEqualTo(1);
        assertThat(outcome.detail()).isEmpty();
    }

    @Test
    void a_filter_that_cannot_start_is_reported_rather_than_swallowed(@TempDir final Path dir)
            throws IOException {
        runner.failing(FilterFixture.NAME, 2, "unknown key 'entropyThreshhold'");

        final MessageFiltering.Outcome outcome =
                new MessageFiltering(runner, filter(dir), org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox(dir), false);

        assertThat(outcome.ran()).isTrue();
        assertThat(outcome.detail()).contains("stopped with 2").contains("entropyThreshhold");
    }

    /**
     * The property the whole step exists for: with no filter, nothing is checked, so nothing may
     * leave. A machine that sent messages because the filter was missing would be the one failure
     * this design cannot afford.
     */
    @Test
    void a_machine_without_a_filter_sends_nothing(@TempDir final Path dir) throws IOException {
        final MessageFiltering.Outcome outcome =
                new MessageFiltering(runner, null, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox(dir), false);

        assertThat(outcome.ran()).isFalse();
        assertThat(outcome.detail()).contains("nothing is sent");
        assertThat(runner.invocations()).isEmpty();
    }
}
