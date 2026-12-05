package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * The steps of a task's start before its launch, as {@code porelo task run} and the daemon's {@code
 * Start} both take them: the project taken anew, then what refuses the start before anything is
 * made. What follows is {@link TaskLaunch}'s.
 *
 * <p>Every start of an organization's project reads it anew, before anything else asks for its
 * file. A start whose repository lies at a host this machine never met, or that names a destination
 * nobody declared, is refused as itself before anything is launched.
 */
public final class TaskStarting {

    /** What the steps before a launch reach outside themselves. */
    interface Parts {

        /**
         * Reads an organization's project anew.
         *
         * @param project The project's name.
         * @throws ProjectTaking.Refused When it cannot be taken.
         */
        void take(String project) throws ProjectTaking.Refused;

        /**
         * Returns the host a start would fetch from that this machine never met.
         *
         * @param projectFile The project's file.
         * @param repository The repository named, or {@code null}.
         * @param upstream The upstream given, or {@code null}.
         * @return The host, or {@code null} when it was met.
         */
        @Nullable String unknownHost(
                Path projectFile, @Nullable String repository, @Nullable String upstream);

        /**
         * Returns a destination the start names that nobody declared.
         *
         * @param projectFile The project's file.
         * @param credentials The credentials the start adds.
         * @return Its name and what to do, on two lines, or {@code null}.
         */
        @Nullable String undeclared(Path projectFile, Map<String, String> credentials);
    }

    /** What refuses a start before anything is made. */
    public sealed interface Refusal permits UnknownHost, Undeclared {}

    /**
     * The start fetches from a host this machine never met.
     *
     * @param host The host.
     */
    public record UnknownHost(String host) implements Refusal {}

    /**
     * The start names a destination nobody declared.
     *
     * @param name The destination.
     */
    public record Undeclared(String name) implements Refusal {}

    private final Parts parts;

    TaskStarting(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the steps over this machine.
     *
     * @param context This machine.
     * @return The service.
     */
    public static TaskStarting of(final PoreloContext context) {
        return new TaskStarting(
                new Parts() {
                    @Override
                    public void take(final String project) throws ProjectTaking.Refused {
                        ProjectTaking.take(context, project);
                    }

                    @Override
                    public @Nullable String unknownHost(
                            final Path projectFile,
                            final @Nullable String repository,
                            final @Nullable String upstream) {
                        return StartCheck.unknownHost(context, projectFile, repository, upstream);
                    }

                    @Override
                    public @Nullable String undeclared(
                            final Path projectFile, final Map<String, String> credentials) {
                        return StartCheck.undeclared(context, projectFile, credentials);
                    }
                });
    }

    /**
     * Takes the project anew, before anything else asks for its file.
     *
     * @param project The project's name.
     * @throws ProjectTaking.Refused When it cannot be taken; nothing was made.
     */
    public void take(final String project) throws ProjectTaking.Refused {
        parts.take(project);
    }

    /**
     * Returns what refuses a new task's start before anything is made: a host never met first, then
     * a destination nobody declared.
     *
     * @param projectFile The project's file.
     * @param repository The repository named, or {@code null}.
     * @param upstream The upstream given, or {@code null}.
     * @param credentials The credentials the start adds.
     * @param allRepositories Whether the task reads every repository: each one's gate names a host
     *     it never met, and only that repository is left out, so no host refuses it here.
     * @return The refusal, or {@code null} when nothing refuses it here.
     */
    public @Nullable Refusal refusal(
            final Path projectFile,
            final @Nullable String repository,
            final @Nullable String upstream,
            final Map<String, String> credentials,
            final boolean allRepositories) {
        final String unmet =
                allRepositories ? null : parts.unknownHost(projectFile, repository, upstream);
        if (unmet != null) {
            return new UnknownHost(unmet);
        }
        final String undeclared = parts.undeclared(projectFile, credentials);
        if (undeclared != null) {
            // Its name on the first line; what to do follows, as the launch says it at a terminal.
            final int line = undeclared.indexOf('\n');
            return new Undeclared(line < 0 ? undeclared : undeclared.substring(0, line));
        }
        return null;
    }
}
