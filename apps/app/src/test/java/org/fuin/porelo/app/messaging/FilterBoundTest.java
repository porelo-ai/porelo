package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds every start of the message filter to its bound of memory. Harm: a message made for it takes
 * the memory of everything the person runs, or one the filter never judged passes as judged.
 */
class FilterBoundTest {

    private static final String REACHED = "reached its memory bound of ";

    /** What a native program says as it ends for memory, and with the code of a refusal. */
    private static final String EXHAUSTED =
            "Exception in thread \"main\" java.lang.OutOfMemoryError: Garbage-collected heap size"
                    + " exceeded.";

    @TempDir Path dir;

    private final List<Command> started = new ArrayList<>();

    private final CommandRunner runner =
            command -> {
                started.add(command);
                return new CommandResult(command, 1, "", EXHAUSTED);
            };

    private Path filter;

    private Mailbox mailbox;

    @BeforeEach
    void anInstalledFilterAndAMessage() throws IOException {
        filter = Files.writeString(dir.resolve("adapter"), "#!/bin/sh\n");
        Files.setPosixFilePermissions(filter, PosixFilePermissions.fromString("rwx------"));
        mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
    }

    private void heldToItsBound() {
        heldTo(1L << 30);
    }

    private void heldTo(final long bytes) {
        assertThat(started)
                .singleElement()
                .satisfies(
                        command -> {
                            assertThat(BoundedCommand.boundIn(command.arguments()))
                                    .as("the bound of %s", command.arguments())
                                    .isEqualTo(bytes);
                            assertThat(command.arguments()).contains(filter.toString());
                        });
    }

    // Harm: a filter that aborts leaves the message it was checking in a crash report. A limit of
    // zero does not keep the kernel from handing a dump to a crash reporter; one byte does.
    @Test
    void theFilterRunsWithTheOneLimitUnderWhichTheKernelMakesNoDump() throws IOException {
        Files.writeString(filter, "#!/bin/sh\ngrep '^Max core file size' /proc/$$/limits\n");

        final CommandResult result =
                new org.fuin.porelo.core.process.ProcessCommandRunner()
                        .run(InboundFilterRun.command(filter, LimitFactors.DEFAULT, dir));

        assertThat(result.standardOutput())
                .as("soft and hard limit of the filter's own process")
                .matches("Max core file size +1 +1 +bytes\\s*");
    }

    // Harm: on a machine whose administrator set the limit to zero no filter starts, and every
    // message is held.
    @Test
    void aProcessThatMayHaveNoDumpAtAllKeepsItsOwnLimit() {
        final List<String> bounded = List.of("/usr/bin/prlimit", "--data=1", "--", "/x/filter");

        assertThat(
                        InboundFilterRun.withoutDump(
                                bounded,
                                "Max core file size          0          0          bytes\n"))
                .isEqualTo(bounded);
        assertThat(InboundFilterRun.withoutDump(bounded, ""))
                .containsExactly("/usr/bin/prlimit", "--data=1", "--core=1:1", "--", "/x/filter");
    }

    @Test
    void whatATaskSendsStaysWithTheReason() {
        final MessageFiltering.Outcome outcome =
                new MessageFiltering(runner, filter, LimitFactors.DEFAULT).run(mailbox, false);

        heldTo(2L << 30);
        assertThat(outcome.detail())
                .as("without the program's own dump")
                .isEqualTo("the message filter " + REACHED + "2 GiB");
    }

    @Test
    void whatAPeerSendsIsHeldWithTheReason() throws IOException {
        final Path message =
                Files.writeString(mailbox.inbound().resolve("m-1.json"), "{\"messageId\":\"m-1\"}");

        final String refused =
                new InboundCheck(runner, filter, new Mail(List.of()), LimitFactors.DEFAULT)
                        .refuse(mailbox, message, "ops");

        heldToItsBound();
        assertThat(refused).contains(REACHED + "1 GiB");
    }

    @Test
    void whatAFilterEndedByASignalDidNotJudgeIsHeld() throws IOException {
        final Path message =
                Files.writeString(mailbox.inbound().resolve("m-1.json"), "{\"messageId\":\"m-1\"}");

        final String refused =
                new InboundCheck(
                                command -> new CommandResult(command, 134, "", ""),
                                filter,
                                new Mail(List.of()),
                                LimitFactors.DEFAULT)
                        .refuse(mailbox, message, "ops");

        assertThat(refused).contains("the filter stopped with 134");
    }

    @Test
    void aForgesCommentIsNotTakenWithTheReason() {
        final InboundCommentFilter comments =
                new InboundCommentFilter(
                        runner, filter, LimitFactors.DEFAULT, dir.resolve("comments"));

        assertThatThrownBy(
                        () ->
                                comments.refuse(
                                        "forge.example", "{}".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining(REACHED + "1 GiB");
        heldToItsBound();
    }

    @Test
    void aGivenFileIsNotTakenWithTheReason() {
        assertThatThrownBy(
                        () ->
                                FilterScreen.screen(
                                        runner,
                                        filter,
                                        LimitFactors.DEFAULT,
                                        Map.of("a.txt", "one"),
                                        dir))
                .isInstanceOf(FilterScreen.Failed.class)
                .hasMessageContaining(REACHED + "1 GiB");
        heldToItsBound();
    }
}
