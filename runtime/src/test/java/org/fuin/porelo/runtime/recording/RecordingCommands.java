package org.fuin.porelo.runtime.recording;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.ForwarderSockets;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.RunTimedOut;
import org.fuin.porelo.runtime.container.CommandOutcome;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunClient;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.jspecify.annotations.Nullable;

/**
 * TaskCommands in memory: what a test asks is recorded in the runtime's state, and nothing runs. A
 * command answers as its task's {@link RecordingRuntime.Task#answers} say for its first word, and
 * reaches the task as one {@link RecordingRuntime.Run}; a name the state holds no record of is
 * refused, as Podman refuses it.
 */
public final class RecordingCommands implements TaskCommands {

    /** The user an agent's command runs as. */
    private static final String AGENT = "agent";

    /** The container's root. */
    private static final String ROOT = "root";

    /** What a command answers that the task was told nothing about. */
    private static final RecordingRuntime.Reply NOTHING = new RecordingRuntime.Reply(0, "");

    private final RecordingRuntime.State state;

    RecordingCommands(final RecordingRuntime.State state) {
        this.state = state;
    }

    @Override
    public CommandResult ask(
            final String container,
            final Map<String, String> environment,
            final List<String> command) {
        state.ask("ask " + container);
        return result(command, run(container, AGENT, command, environment, null, false));
    }

    /** Reports a timeout when the answer's recorded duration exceeds the limit, without waiting. */
    @Override
    public CommandResult askAsRun(
            final String container, final List<String> command, final Duration limit) {
        state.ask("askAsRun " + container);
        final String refused = state.refusing.get("askAsRun");
        if (refused != null) {
            throw new ContainerException(refused);
        }
        final RecordingRuntime.Reply reply = run(container, AGENT, command, Map.of(), null, false);
        final CommandResult answer = result(command, reply);
        if (reply.duration().compareTo(limit) > 0) {
            throw CommandException.timedOut(answer.command(), limit, "");
        }
        return answer;
    }

    @Override
    public int asRoot(
            final String container, final List<String> command, final @Nullable Path input) {
        state.ask("asRoot " + container);
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        return run(task, ROOT, command, Map.of(), input == null ? null : read(input), false).exit();
    }

    @Override
    public CommandResult askAsRoot(final String container, final List<String> command) {
        state.ask("askAsRoot " + container);
        final RecordingRuntime.Reply reply = run(container, ROOT, command, Map.of(), null, false);
        // A task's forwarder listens unless the test says otherwise.
        return result(
                command,
                ForwarderSockets.asked(command) && reply == NOTHING
                        ? new RecordingRuntime.Reply(0, ForwarderSockets.LISTENING)
                        : reply);
    }

    /** Reports a timeout when the answer's recorded duration exceeds the limit, without waiting. */
    @Override
    public CommandResult askAsRoot(
            final String container, final List<String> command, final Duration limit) {
        final CommandResult answer = askAsRoot(container, command);
        if (answered(container, command).duration().compareTo(limit) > 0) {
            throw CommandException.timedOut(answer.command(), limit, "");
        }
        return answer;
    }

    @Override
    public int asRootDetached(
            final String container, final List<String> command, final Duration limit) {
        final int exit = asRootDetached(container, command);
        if (answered(container, command).duration().compareTo(limit) > 0) {
            throw new RunTimedOut(limit);
        }
        return exit;
    }

    /** Starts the program the task's screen answers with. */
    @Override
    public Process relay(
            final String container,
            final List<String> command,
            final ProcessBuilder.Redirect errors)
            throws IOException {
        state.ask("relay " + container);
        run(container, AGENT, command, Map.of(), null, false);
        return new ProcessBuilder(HeldTasks.of(state, container).relayed).start();
    }

    private RecordingRuntime.Reply answered(final String container, final List<String> command) {
        return HeldTasks.of(state, container)
                .answers
                .getOrDefault(ForwarderSockets.program(command).getFirst(), NOTHING);
    }

    @Override
    public int asRootDetached(final String container, final List<String> command) {
        state.ask("asRootDetached " + container);
        run(container, ROOT, command, Map.of(), null, true);
        return 0;
    }

    /**
     * Writes what the command answers into the log and reports a timeout when its recorded duration
     * exceeds the limit, without waiting. No process starts, so a run's client is told none; what
     * became of the command is read by the rule every runtime shares.
     */
    @Override
    public CommandOutcome execute(
            final String container,
            final Map<String, String> environment,
            final List<String> command,
            final Path output,
            final Duration timeout,
            final @Nullable RunClient client) {
        state.ask("execute " + container);
        final RecordingContainers containers = new RecordingContainers(state);
        final RecordingRuntime.Task task = HeldTasks.of(state, container);
        final Optional<RunMark> mark =
                client == null ? Optional.empty() : containers.markOf(container);
        final RecordingRuntime.Reply reply =
                run(container, AGENT, command, environment, null, false);
        if (reply.duration().compareTo(timeout) > 0) {
            throw new RunTimedOut(timeout);
        }
        try {
            Files.writeString(output, reply.output());
        } catch (final IOException ex) {
            throw new ContainerException("Cannot write the log " + output, ex);
        }
        if (task.meanwhile != null) {
            task.meanwhile.run();
        }
        return client == null
                ? CommandOutcome.of(reply.exit(), () -> containers.runs(container))
                : CommandOutcome.ofRun(
                        reply.exit(),
                        () -> mark.map(containers::ask).orElse(RunAnswer.ENDED),
                        client.mayRun());
    }

    /**
     * Answers what the task's {@link RecordingRuntime.Task#pinned} holds for the name; the check
     * reaches the task as root, its command the check's name and the program's. A name that cannot
     * be pinned is refused without asking, and a container that cannot be asked, one the state
     * holds no record of among them, is unchecked, as Podman answers both.
     */
    @Override
    public PinnedBinary.Answer pinnedBinary(final String container, final String name) {
        state.ask("pinnedBinary " + container);
        if (!PinnedBinary.pinnable(name)) {
            return new PinnedBinary.Unpinned(PinnedBinary.Reason.UNRECORDED, name);
        }
        final RecordingRuntime.Task task = HeldTasks.find(state, container).orElse(null);
        if (task == null) {
            return new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, "");
        }
        run(task, ROOT, List.of(PinnedBinary.CHECKED_BY, name), Map.of(), null, false);
        final PinnedBinary.Answer answer = task.pinned.get(name);
        return answer == null
                ? new PinnedBinary.Unpinned(PinnedBinary.Reason.UNCHECKED, "")
                : answer;
    }

    private RecordingRuntime.Reply run(
            final String container,
            final String user,
            final List<String> command,
            final Map<String, String> environment,
            final @Nullable String input,
            final boolean detached) {
        return run(HeldTasks.of(state, container), user, command, environment, input, detached);
    }

    private static RecordingRuntime.Reply run(
            final RecordingRuntime.Task task,
            final String user,
            final List<String> command,
            final Map<String, String> environment,
            final @Nullable String input,
            final boolean detached) {
        task.runs.add(
                new RecordingRuntime.Run(
                        user, List.copyOf(command), Map.copyOf(environment), input, detached));
        return command.isEmpty()
                ? NOTHING
                : task.answers.getOrDefault(ForwarderSockets.program(command).getFirst(), NOTHING);
    }

    private static CommandResult result(
            final List<String> command, final RecordingRuntime.Reply reply) {
        return new CommandResult(Command.of(command), reply.exit(), reply.output(), "");
    }

    private static String read(final Path input) {
        try {
            return Files.readString(input);
        } catch (final IOException ex) {
            throw new ContainerException("Cannot read the input " + input, ex);
        }
    }
}
