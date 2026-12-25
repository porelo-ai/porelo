package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** Harm: a report says what was true before a change, or calls a failure of one moment lasting. */
class AskedOnceTest {

    private final List<String> asked = new ArrayList<>();

    private int exit;

    private final CommandRunner podman =
            command -> {
                asked.add(command.describe());
                return new CommandResult(command, exit, "answer " + asked.size(), "");
            };

    private final AskedOnce once =
            new AskedOnce(
                    settings -> {
                        throw new AssertionError("no runtime is built here");
                    });

    private final CommandRunner runner = once.remembering(podman);

    private String ask(final String... words) {
        final List<String> all = new ArrayList<>(List.of("podman"));
        all.addAll(List.of(words));
        return runner.run(Command.of(all)).standardOutput();
    }

    @Test
    void asksTheSameQuestionOnceAndAnotherOneOfItsOwn() {
        for (int time = 0; time < 2; time++) {
            assertThat(ask("ps", "--all", "--format", "a")).isEqualTo("answer 1");
            assertThat(ask("ps", "--all", "--format", "b")).isEqualTo("answer 2");
            assertThat(ask("images")).isEqualTo("answer 3");
            assertThat(ask("image", "inspect", "x")).isEqualTo("answer 4");
            assertThat(ask("version")).isEqualTo("answer 5");
        }
        assertThat(asked).hasSize(5);
    }

    @Test
    void asksEveryOtherQuestionEachTimeWithoutForgetting() {
        ask("version");
        ask("info");
        ask("info");
        ask("container", "inspect", "x");
        ask("version");

        assertThat(asked)
                .containsExactly(
                        "podman version",
                        "podman info",
                        "podman info",
                        "podman container inspect x");
    }

    @Test
    void asksAnewAfterWhatMayHaveChangedSomething() {
        ask("ps", "--all");
        ask("rm", "x");

        assertThat(ask("ps", "--all")).as("the listing after the removal").isEqualTo("answer 3");
    }

    @Test
    void handsOnTheLinesOfAProgramThatRunsAndAsksAnewAfterIt() {
        final List<String> lines = new ArrayList<>();
        final CommandRunner following =
                new CommandRunner() {
                    @Override
                    public CommandResult run(final Command command) {
                        return podman.run(command);
                    }

                    @Override
                    public CommandResult followOutput(
                            final Command command,
                            final java.util.function.Predicate<String> wanted,
                            final java.util.function.Consumer<String> to) {
                        to.accept("as it came");
                        return podman.run(command);
                    }
                };
        final CommandRunner remembering = once.remembering(following);
        remembering.run(Command.of("podman", "images"));

        remembering.followOutput(Command.of("podman", "build"), line -> true, lines::add);

        assertThat(lines).containsExactly("as it came");
        assertThat(remembering.run(Command.of("podman", "images")).standardOutput())
                .as("the listing after the build")
                .isEqualTo("answer 3");
    }

    @Test
    void doesNotKeepAnAnswerAskedForBeforeAChangeAndGivenAfterIt() {
        final CommandRunner[] changing = new CommandRunner[1];
        final List<String> listings = new ArrayList<>();
        changing[0] =
                once.remembering(
                        command -> {
                            if (command.arguments().contains("ps")) {
                                listings.add("listing");
                                if (listings.size() == 1) {
                                    changing[0].run(Command.of("podman", "rm", "x"));
                                }
                            }
                            return new CommandResult(command, 0, "", "");
                        });

        changing[0].run(Command.of("podman", "ps", "--all"));
        changing[0].run(Command.of("podman", "ps", "--all"));

        assertThat(listings).as("the listing a change ran into is asked again").hasSize(2);
    }

    @Test
    void remembersNoFailureAndNoTimeout() {
        exit = 125;
        ask("version");
        exit = 0;
        assertThat(ask("version")).as("asked again after a failure").isEqualTo("answer 2");

        final List<Command> timed = new ArrayList<>();
        final CommandRunner late =
                once.remembering(
                        command -> {
                            timed.add(command);
                            if (timed.size() == 1) {
                                throw CommandException.timedOut(
                                        command, java.time.Duration.ofSeconds(1), "");
                            }
                            return new CommandResult(command, 0, "in time", "");
                        });
        final Command images = Command.of("podman", "images");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> late.run(images))
                .isInstanceOf(CommandException.class);
        assertThat(late.run(images).standardOutput()).isEqualTo("in time");
    }

    @Test
    void anotherMemoryKnowsNothingOfThisOne() {
        ask("images");
        new AskedOnce(settings -> null).remembering(podman).run(Command.of("podman", "images"));

        assertThat(asked).hasSize(2);
    }
}
