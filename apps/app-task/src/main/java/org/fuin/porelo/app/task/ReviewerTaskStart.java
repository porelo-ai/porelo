package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.daemon.common.Place;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.gate.review.Right;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;

/** Starts the task that reviews a pull request, as the person's own {@code task start} would. */
public final class ReviewerTaskStart {

    private static final String PROMPT = "review-prompt.md";

    private ReviewerTaskStart() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Runs the task and waits for its end.
     *
     * @param root The command line this was reached through, whose output the start writes to.
     * @param context The account.
     * @param arguments What {@link #arguments} made.
     * @return The start's exit code.
     */
    public static int run(
            final CommandLine root, final PoreloContext context, final List<String> arguments) {
        final CommandLine start = TaskRunCommand.startThrough(root, context, () -> {});
        start.setOut(root.getOut());
        start.setErr(root.getErr());
        return start.execute(arguments.toArray(String[]::new));
    }

    /**
     * Says what a review lacks before its pull request is looked for: the person's key for an
     * online one, then what reads the forge it is looked for at.
     *
     * @param context The account.
     * @param here Where the person stands.
     * @param online Whether the review is online.
     * @param looksUp Whether the pull request is found by the checkout's branch.
     * @return What is missing, or {@code null}.
     */
    public static StartNeeds.@Nullable Missing lacking(
            final PoreloContext context,
            final java.nio.file.Path here,
            final boolean online,
            final boolean looksUp) {
        final StartNeeds needs = StartNeeds.of(context);
        try {
            if (online) {
                needs.refuseUncertified();
            }
            if (looksUp) {
                needs.refuseLookUp(here, context.runner());
            }
            return null;
        } catch (final StartNeeds.Missing missing) {
            return missing;
        }
    }

    /**
     * Returns the start's arguments.
     *
     * @param task The task's name.
     * @param pullRequest The pull request's address.
     * @param rights The rights of a new task, or {@code null} for one that is run again and keeps
     *     its own.
     * @param online Whether a new task is online.
     * @param agent The agent, or {@code null} for the one a start takes.
     * @param added What the person adds to the prompt, or {@code null}.
     * @return The arguments, from {@code task start} on.
     */
    public static List<String> arguments(
            final String task,
            final String pullRequest,
            final @Nullable List<Right> rights,
            final boolean online,
            final @Nullable String agent,
            final @Nullable String added) {
        final List<String> arguments =
                new ArrayList<>(List.of("task", "start", task, "--place", pullRequest));
        if (rights != null) {
            rights.forEach(each -> arguments.addAll(List.of("--right", each.word())));
        }
        if (online) {
            arguments.add("--online");
        }
        if (agent != null) {
            arguments.addAll(List.of("--agent", agent));
        }
        arguments.addAll(List.of("--prompt", prompt(added)));
        return List.copyOf(arguments);
    }

    /**
     * Returns the start a client's call for a review makes, as {@link #arguments} says it at the
     * command line.
     *
     * @param project The task's project.
     * @param repository Its repository there.
     * @param task The task's name.
     * @param pullRequest The pull request's address.
     * @param rights The rights of a new task, or {@code null} for one that is run again and keeps
     *     its own.
     * @param online Whether a new task is online; one that is run again keeps its class, and a
     *     start refuses the choice beside its name.
     * @param agent The agent, or {@code null} for the one a start takes.
     * @param added What the person adds to the prompt, or {@code null}.
     * @param certify Whether the person's own computer is asked for the task's certificate, or
     *     {@code null}.
     * @return The start, its steps told.
     */
    public static StartRequest request(
            final String project,
            final String repository,
            final String task,
            final String pullRequest,
            final @Nullable List<Right> rights,
            final boolean online,
            final @Nullable String agent,
            final @Nullable String added,
            final @Nullable Boolean certify) {
        return StartRequest.builder()
                .project(project)
                .repository(repository)
                .task(task)
                .place(Place.builder().pullRequest(pullRequest).build())
                .rights(
                        rights == null
                                ? null
                                : rights.stream().map(ReviewerTaskStart::onTheWire).toList())
                .online(online ? true : null)
                .agent(agent)
                .prompt(prompt(added))
                .certify(certify)
                .steps(true)
                .build();
    }

    private static org.fuin.porelo.contracts.daemon.common.Right onTheWire(final Right right) {
        return java.util.Arrays.stream(org.fuin.porelo.contracts.daemon.common.Right.values())
                .filter(each -> each.text().equals(right.word()))
                .findFirst()
                .orElseThrow();
    }

    /** The prompt every review is given, and after it what the person adds. */
    static String prompt(final @Nullable String added) {
        final String given;
        try (InputStream in =
                Objects.requireNonNull(
                        ReviewerTaskStart.class.getResourceAsStream(PROMPT),
                        "the review's prompt is in the program")) {
            given = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return added == null || added.isBlank()
                ? given
                : given + "\n\nThe person who started you adds:\n\n" + added.strip();
    }
}
