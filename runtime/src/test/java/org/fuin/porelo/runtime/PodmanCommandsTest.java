package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.container.ExecWay;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskCommandsContract;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Runs the {@link TaskCommands} contract against podman: the commands it asks over a fake command
 * runner, the ones it starts as processes of their own over a stand-in for podman.
 */
class PodmanCommandsTest extends TaskCommandsContract {

    /** The id Porelo recorded for the task. */
    private static final String ID = "a1b2c3";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** Every command as podman was given it. */
    protected final List<List<String>> asFound = new ArrayList<>();

    private @Nullable StandInPodman standIn;

    private @Nullable Meanwhile happens;

    /** The way of the task's container. */
    protected ExecWay way() {
        return ExecWay.NAMES_USERS;
    }

    @Override
    protected TaskCommands given(final Map<String, Answer> answers) {
        final List<String> arms = new ArrayList<>();
        answers.forEach(
                (word, answer) -> {
                    // As it is, and through the shell an agent's run starts by.
                    for (final List<String> started :
                            List.of(List.of(word), Podman.firstToGo(List.of(), List.of(word)))) {
                        final String match = " " + ID + " " + String.join(" ", started);
                        if (answer.exit() == 0) {
                            runner.answering(match, answer.output());
                        } else {
                            runner.failing(match, answer.exit(), answer.output(), "");
                        }
                    }
                    arms.add(
                            StandInPodman.quoted(word)
                                    + ") "
                                    + (answer.duration().isZero()
                                            ? ""
                                            : "sleep "
                                                    + answer.duration().toMillis() / 1000.0
                                                    + "; ")
                                    + "printf '%s' "
                                    + StandInPodman.quoted(answer.output())
                                    + "; exit "
                                    + answer.exit()
                                    + ";;");
                });
        standIn = new StandInPodman(directory, ID, arms);
        standIn.named();
        happens = null;
        return new Podman(this::answered)
                .recognizing(Map.of(TASK, ID)::get)
                .running(new ExecWays(runtime -> way()))
                .startedBy(pid -> Optional.of(100L))
                .commands();
    }

    @Override
    protected void meanwhile(final Meanwhile happens) {
        this.happens = happens;
    }

    /** Answers which process the task has, as podman does before and after the command ran. */
    private CommandResult answered(final Command command) {
        if (command.arguments().contains("{{.OCIRuntime}}")) {
            return new CommandResult(command, 0, "crun\n", "");
        }
        if (!command.describe().contains("State.Pid")) {
            final List<String> words = command.arguments();
            final List<String> named = new ArrayList<>(List.of(words.getFirst()));
            named.addAll(StandInPodman.named(words.subList(1, words.size()), ID));
            asFound.add(words.subList(1, words.size()));
            return runner.run(command.withArguments(named));
        }
        final Meanwhile now = standIn == null || standIn.calls().isEmpty() ? null : happens;
        return switch (now) {
            case null -> new CommandResult(command, 0, "4711 " + ID + "\n", "");
            case STARTED_AGAIN -> new CommandResult(command, 0, "4812 " + ID + "\n", "");
            case REMOVED ->
                    new CommandResult(command, 125, "", "Error: no such container " + ID + "\n");
            case SILENT -> new CommandResult(command, 125, "", "Error: connection refused\n");
        };
    }

    @Test
    void aQuestionAsRootIsAskedWithItsLimit() {
        final TaskCommands commands = given(Map.of());

        commands.askAsRoot(TASK, List.of("echo", "marker"), java.time.Duration.ofSeconds(3));

        assertThat(runner.invocations())
                .singleElement()
                .extracting(Command::timeout)
                .isEqualTo(java.time.Duration.ofSeconds(3));
    }

    @AfterEach
    void clearTheStandIn() {
        StandInPodman.cleared();
    }

    @Override
    protected List<Ran> ran() {
        final List<Ran> ran = new ArrayList<>();
        for (final Command command : runner.invocations()) {
            ran.add(ran(command.arguments().subList(1, command.arguments().size()), null));
        }
        if (standIn != null) {
            for (final StandInPodman.Call call : standIn.calls()) {
                asFound.add(call.arguments());
                ran.add(ran(StandInPodman.named(call.arguments(), ID), call.input()));
            }
        }
        return ran;
    }

    /** Reads a podman exec's user, whether it was left to run, and its command after the id. */
    private static Ran ran(final List<String> arguments, final @Nullable String input) {
        if (!arguments.subList(0, 2).equals(List.of("exec", "--user"))) {
            throw new IllegalStateException("not an exec naming its user: " + arguments);
        }
        final int target = arguments.indexOf(ID);
        final List<String> started = arguments.subList(target + 1, arguments.size());
        final List<String> shell = Podman.firstToGo(List.of(), List.of());
        final boolean wrapped =
                started.size() > shell.size() && started.subList(0, shell.size()).equals(shell);
        return new Ran(
                arguments.get(2),
                List.copyOf(wrapped ? started.subList(shell.size(), started.size()) : started),
                input,
                arguments.subList(3, target).contains("--detach"));
    }
}
