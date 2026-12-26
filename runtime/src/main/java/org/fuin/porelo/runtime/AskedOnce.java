package org.fuin.porelo.runtime;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RuntimeFactory;
import org.fuin.porelo.runtime.container.RuntimeSettings;
import org.jspecify.annotations.Nullable;

/**
 * Builds runtimes that ask podman the same question once: which containers and images there are,
 * what an image holds, and podman's version.
 *
 * <p>For one report over a machine nobody changes meanwhile, never for longer: what it remembers
 * lives as long as it does. Only a success is remembered, so a failure is asked about again as
 * without it, and any command that may change something forgets everything.
 */
public final class AskedOnce implements RuntimeFactory {

    /** The questions remembered, each by the words it begins with. */
    private static final List<List<String>> REMEMBERED =
            List.of(
                    List.of("ps", "--all"),
                    List.of("images"),
                    List.of("image", "inspect"),
                    List.of("version"));

    /** Questions asked every time that change nothing either, so nothing is forgotten for them. */
    private static final List<List<String>> READING =
            List.of(
                    List.of("ps"),
                    List.of("info"),
                    List.of("container", "inspect"),
                    List.of("image", "exists"));

    private final RuntimeFactory runtimes;

    private final Map<Command, CommandResult> answers = new HashMap<>();

    /** How often everything was forgotten: an answer asked for before that is not kept after. */
    private long forgotten;

    /**
     * Constructor.
     *
     * @param runtimes Builds the runtime that is asked.
     */
    public AskedOnce(final RuntimeFactory runtimes) {
        this.runtimes = runtimes;
    }

    @Override
    public ContainerRuntime runtime(final RuntimeSettings settings) {
        return runtimes.runtime(
                new RuntimeSettings(
                        remembering(settings.runner()),
                        settings.networkConfiguration(),
                        settings.environment(),
                        settings.taskProfile(),
                        settings.limits(),
                        settings.recorded(),
                        settings.ways()));
    }

    /** The runner given, asked a remembered question only while its answer is not known. */
    CommandRunner remembering(final CommandRunner runner) {
        return new CommandRunner() {
            @Override
            public CommandResult run(final Command command) {
                if (begins(command, REMEMBERED)) {
                    return asked(runner, command);
                }
                if (begins(command, READING)) {
                    return runner.run(command);
                }
                forget();
                try {
                    return runner.run(command);
                } finally {
                    forget();
                }
            }

            @Override
            public CommandResult run(final Command command, final Consumer<String> lines) {
                forget();
                try {
                    return runner.run(command, lines);
                } finally {
                    forget();
                }
            }

            @Override
            public CommandResult followOutput(
                    final Command command,
                    final Predicate<String> wanted,
                    final Consumer<String> lines) {
                forget();
                try {
                    return runner.followOutput(command, wanted, lines);
                } finally {
                    forget();
                }
            }

            @Override
            public CommandResult streamOutput(final Command command, final Consumer<String> lines) {
                forget();
                try {
                    return runner.streamOutput(command, lines);
                } finally {
                    forget();
                }
            }
        };
    }

    private CommandResult asked(final CommandRunner runner, final Command command) {
        final long asking;
        synchronized (this) {
            final @Nullable CommandResult known = answers.get(command);
            if (known != null) {
                return known;
            }
            asking = forgotten;
        }
        final CommandResult answer = runner.run(command);
        synchronized (this) {
            if (answer.successful() && asking == forgotten) {
                answers.put(command, answer);
            }
        }
        return answer;
    }

    private synchronized void forget() {
        forgotten++;
        answers.clear();
    }

    /** Whether the command's words after the program begin as one of those given. */
    private static boolean begins(final Command command, final List<List<String>> questions) {
        final List<String> words = command.arguments().subList(1, command.arguments().size());
        return questions.stream()
                .anyMatch(
                        question ->
                                words.size() >= question.size()
                                        && words.subList(0, question.size()).equals(question));
    }
}
