package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** The help's option list decides support without starting a namespace. */
class PastaFloorTest {

    private static final Path PROGRAM = Path.of("/usr/bin/pasta");

    private static final String CURRENT_HELP =
            """
            Usage: pasta [OPTION]... [COMMAND] [ARG]...
              --config-net         Configure networking in namespace
              --map-host-loopback ADDR
                                   Translate host loopback address
              --map-guest-addr ADDR
                                   Map guest address
            """;

    private static final String OLD_USAGE =
            """
            pasta: unrecognized option '--map-host-loopback'
            Usage: pasta [OPTION]... [COMMAND] [ARG]...
              --config-net         Configure networking in namespace
              --no-map-gw           Don't map gateway address to host
            """;

    private static PastaFloor.Found answer(
            final int exit, final String output, final String error) {
        return PastaFloor.ask(
                command -> new CommandResult(command, exit, output, error), () -> PROGRAM);
    }

    @Test
    void currentHelpIsEnoughAndOnlyTheResolvedProgramsHelpIsAsked() {
        final List<Command> asked = new ArrayList<>();
        final CommandRunner runner =
                command -> {
                    asked.add(command);
                    return new CommandResult(command, 0, CURRENT_HELP, "");
                };

        assertThat(PastaFloor.ask(runner, () -> PROGRAM))
                .isEqualTo(new PastaFloor.Enough("pasta knows --map-host-loopback"));
        assertThat(asked)
                .singleElement()
                .satisfies(
                        command -> {
                            assertThat(command.arguments())
                                    .containsExactly(PROGRAM.toString(), "--help");
                            assertThat(command.inheritsEnvironment()).isFalse();
                        });
    }

    @Test
    void helpOnStandardErrorIsAlsoRead() {
        assertThat(answer(0, "", CURRENT_HELP)).isInstanceOf(PastaFloor.Enough.class);
    }

    @Test
    void oldUsageRefusesWithTheRequiredOptionAndTheDistributionPackage() {
        assertThat(answer(0, "", OLD_USAGE))
                .isInstanceOfSatisfying(
                        PastaFloor.TooOld.class,
                        old ->
                                assertThat(old.refusal())
                                        .isEqualTo(
                                                "pasta lacks --map-host-loopback; install the"
                                                        + " distribution's current passt package"));
    }

    @Test
    void aMentionOrALongerOptionDoesNotAdvertiseTheRequiredOption() {
        for (final String help :
                List.of(
                        "Usage: pasta\nSee --map-host-loopback ADDR\n",
                        "Usage: pasta\n  --map-host-loopback-extra ADDR\n")) {
            assertThat(answer(0, help, "")).isInstanceOf(PastaFloor.TooOld.class);
        }
    }

    @Test
    void emptyHelpIsUnreadAndSaysAStartIsNotRefused() {
        assertThat(answer(0, " \n", "\t\n"))
                .isInstanceOfSatisfying(
                        PastaFloor.Unread.class,
                        unread ->
                                assertThat(unread.sentence())
                                        .contains(
                                                "could not read",
                                                "--map-host-loopback",
                                                "not refused"));
    }

    @Test
    void aHelpPrintedWithAFailedExitIsJudgedByItsText() {
        assertThat(answer(1, CURRENT_HELP, "")).isInstanceOf(PastaFloor.Enough.class);
        assertThat(answer(1, "", OLD_USAGE)).isInstanceOf(PastaFloor.TooOld.class);
    }

    @Test
    void aFailedExitWithoutAUsageIsUnread() {
        assertThat(answer(1, "", "pasta: cannot open /dev/net/tun"))
                .isInstanceOfSatisfying(
                        PastaFloor.Unread.class,
                        unread -> assertThat(unread.reason()).contains("exited 1"));
    }

    @Test
    void theOptionIsKnownInEachWayAHelpLineListsIt() {
        for (final String line :
                List.of(
                        "  --map-host-loopback ADDR\tTranslate ADDR to refer to host",
                        "  --map-host-loopback=ADDR  Translate",
                        "  --map-host-loopback[=ADDR]",
                        "  -m, --map-host-loopback ADDR",
                        "  --map-host-loopback")) {
            assertThat(answer(0, "Usage: pasta [OPTION]...\n" + line + "\n", ""))
                    .as(line)
                    .isInstanceOf(PastaFloor.Enough.class);
        }
    }

    @Test
    void aMissingProgramIsSaidSoAndStartsNothing() {
        assertThat(
                        PastaFloor.ask(
                                command -> {
                                    throw new AssertionError("nothing to run");
                                },
                                () -> {
                                    throw new UncheckedIOException(new IOException("missing"));
                                }))
                .isInstanceOfSatisfying(
                        PastaFloor.Unread.class,
                        unread -> assertThat(unread.reason()).contains("not found"));
    }

    @Test
    void aProgramThatCannotBeResolvedIsUnreadAndStartsNothing() {
        final CommandRunner runner =
                command -> {
                    throw new AssertionError("no program was resolved");
                };

        assertThat(
                        PastaFloor.ask(
                                runner,
                                () -> {
                                    throw new UncheckedIOException(new IOException("missing"));
                                }))
                .isInstanceOf(PastaFloor.Unread.class);
    }

    @Test
    void helpThatCannotBeRunIsUnread() {
        assertThat(
                        PastaFloor.ask(
                                command -> {
                                    throw new CommandException(command, new IOException("failed"));
                                },
                                () -> PROGRAM))
                .isInstanceOf(PastaFloor.Unread.class);
    }
}
