package org.fuin.porelo.runtime.container;

import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * What a container runtime is built with: the same for every role it hands out, so that every class
 * acting for it runs with the context's runner, waits as the account's factors say and acts on the
 * container id Porelo recorded.
 *
 * @param runner Runs the runtime's commands.
 * @param networkConfiguration The file the machine's network configuration is written to, or {@code
 *     null} where it has none.
 * @param environment Reads a variable of Porelo's own environment.
 * @param taskProfile The AppArmor profile an agent's starts go into, or {@code null} where none
 *     holds.
 * @param limits The account's factors, asked for when a time limit is needed.
 * @param recorded The container id Porelo recorded for a task's name, or {@code null} to act on
 *     names, where a context does not recognize tasks.
 * @param ways How a command is run in a container, kept for each one by the program's context.
 */
public record RuntimeSettings(
        CommandRunner runner,
        @Nullable Path networkConfiguration,
        UnaryOperator<String> environment,
        @Nullable String taskProfile,
        Supplier<LimitFactors> limits,
        @Nullable Function<String, @Nullable String> recorded,
        ExecWays ways) {}
