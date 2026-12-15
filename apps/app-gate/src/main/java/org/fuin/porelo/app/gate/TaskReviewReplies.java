package org.fuin.porelo.app.gate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.messaging.ReviewReplies;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewError;
import org.fuin.porelo.gate.review.ReviewRefusal;
import org.fuin.porelo.gate.review.ReviewRefused;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.Task;
import org.jspecify.annotations.Nullable;

/**
 * Takes a task's reply in a review thread through the review's intake, bound to a push the task's
 * own container pushed.
 *
 * <p>The push is found from the gate's records alone: of the pushes waiting in the task's project,
 * only one whose recorded container id is the task's own is asked, and only one that holds the
 * thread takes the reply. A push that stopped waiting, such as a rejected one, is found in the
 * journal of the task's own recorded container, so its threads stay answerable. A task of the same
 * name in another project, or one started later under the same name, has another recorded
 * container, so it reaches no thread of this one.
 *
 * <p>A reply no certified key signed is found and kept the same way, marked unsigned, so an author
 * task needs no current run to answer on its own push.
 */
public final class TaskReviewReplies implements ReviewReplies {

    private final OwnPushes own;

    private final Repositories repositories;

    private final CommentIntake.Parts parts;

    /**
     * Finds the pushes waiting at the gate that a task's own container pushed.
     *
     * <p>A stand-in answers a fixed list.
     */
    @FunctionalInterface
    public interface OwnPushes {

        /**
         * Returns the pushes waiting in the task's project whose records name its container.
         *
         * @param task The task, as this machine recorded it.
         * @return Its waiting pushes, none when nothing of it waits.
         */
        List<Push> of(TaskIdentity task);
    }

    /**
     * Names the repositories of a task's project.
     *
     * <p>A stand-in answers a fixed list.
     */
    @FunctionalInterface
    public interface Repositories {

        /**
         * Returns the names of the repositories in the task's project.
         *
         * @param task The task, as this machine recorded it.
         * @return The names, none when the project cannot be found.
         */
        List<String> of(TaskIdentity task);
    }

    /**
     * Constructor.
     *
     * @param own Finds the task's own waiting pushes.
     * @param repositories Names the repositories of the task's project.
     * @param parts The review's parts: its check and store.
     */
    public TaskReviewReplies(
            final OwnPushes own, final Repositories repositories, final CommentIntake.Parts parts) {
        this.own = Objects.requireNonNull(own, "own");
        this.repositories = Objects.requireNonNull(repositories, "repositories");
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the reply path of a machine, over its own review parts.
     *
     * @param context The machine.
     * @return The reply path.
     */
    public static TaskReviewReplies of(final PoreloContext context) {
        final CommentIntake.Parts parts = CommentIntake.Parts.of(context);
        return new TaskReviewReplies(
                waitingAt(context, parts.pushes()), repositoriesAt(context), parts);
    }

    @Override
    public Optional<String> take(final TaskIdentity task, final String thread, final String text) {
        final Made made = made(task, thread, text);
        if (made == null) {
            return Optional.of(ReviewError.TEXT_REFUSED.wireName());
        }
        final Optional<Push> push = pushOf(task, thread);
        if (push.isEmpty()) {
            // Whether the thread exists elsewhere is not said: that would tell a task about others.
            return Optional.of(words(new ReviewRefusal(ReviewError.NO_SUCH_THREAD, null)));
        }
        final String why = keep(task, push.get(), made, false);
        return why.isEmpty() ? Optional.empty() : Optional.of(why);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Judged and kept as a signed reply is, by the task's recorded rights, stamped unsigned.
     */
    @Override
    public Optional<String> takeUnsigned(
            final TaskIdentity task, final String thread, final String text) {
        final Made made = made(task, thread, text);
        if (made == null) {
            return Optional.of(ReviewError.TEXT_REFUSED.wireName());
        }
        final Optional<Push> push = pushOf(task, thread);
        if (push.isEmpty()) {
            // Not on a push of its own: its run's place takes it, or refuses it.
            return Optional.empty();
        }
        return Optional.of(keep(task, push.get(), made, true));
    }

    /** A reply as the task's, ready to keep. */
    private record Made(Task producer, ReviewReply reply) {}

    /** The reply as the task's, or null for a thread id or text that is no reply at all. */
    private static @Nullable Made made(
            final TaskIdentity task, final String thread, final String text) {
        try {
            return new Made(new Task(task.task()), new ReviewReply(thread, new Body(text)));
        } catch (IllegalArgumentException ex) {
            // The message's words are not quoted.
            return null;
        }
    }

    /** Keeps the reply at the push; answers the refusal's words, or "" when kept. */
    private String keep(
            final TaskIdentity task, final Push push, final Made made, final boolean unsigned) {
        try {
            // Its rights and place are recorded by its container; the thread shows it as before.
            parts.intake()
                    .takeAsTask(
                            task.container(),
                            made.producer(),
                            push,
                            List.of(made.reply()),
                            unsigned);
            return "";
        } catch (TaskRightMissing ex) {
            // Said as the right its start lacks, in the one form a missing right is said in.
            return ex.rule();
        } catch (ReviewRefused ex) {
            return words(ex.refusal());
        }
    }

    /** The push of the task's own container that holds the thread; empty for none. */
    private Optional<Push> pushOf(final TaskIdentity task, final String thread) {
        for (final Push push : own.of(task)) {
            // Bound to the container its records name: a push of another container is never
            // answered in, whoever listed it.
            if (push.task().equals(task.recordedId())
                    && parts.store().threads(push).stream()
                            .anyMatch(each -> each.id().equals(thread))) {
                return Optional.of(push);
            }
        }
        // A push that stopped waiting keeps its threads in the journal of the container that
        // pushed it; only that container's journal is read.
        for (final String repository : repositories.of(task)) {
            final Optional<Push> recorded =
                    parts.store()
                            .recorded(task.project(), repository, task.task(), task.recordedId());
            if (recorded.isPresent()
                    && parts.store().threads(recorded.get()).stream()
                            .anyMatch(each -> each.id().equals(thread))) {
                return recorded;
            }
        }
        return Optional.empty();
    }

    /**
     * Returns a machine's own waiting pushes of a task: in every repository of its project, each
     * push whose recorded container id is the task's, as the review finds it. What does not wait is
     * passed over, so the reply is refused; a gate or record that cannot be read now throws, so the
     * reply waits for the next pass rather than being refused for good.
     *
     * @param context The machine.
     * @param pushes How a waiting push is found by its name.
     * @return The lookup.
     */
    static OwnPushes waitingAt(final PoreloContext context, final CommentIntake.Pushes pushes) {
        return task -> {
            final Project project;
            try {
                project = GateSupport.byName(context, task.project());
            } catch (RuntimeException ex) {
                return List.of();
            }
            final List<Push> found = new ArrayList<>();
            for (final Repository repository : project.allRepositories()) {
                final GitGate gate = GateSupport.gate(context, project, repository, null, null);
                if (!GateSupport.holds(gate)) {
                    // No mirror here: nothing of this repository waits.
                    continue;
                }
                for (final String name : gate.pending()) {
                    final TaskIdentity pushed = TaskHistory.forPush(context, project.name(), name);
                    if (pushed == null || !pushed.recordedId().equals(task.recordedId())) {
                        continue;
                    }
                    try {
                        found.add(pushes.waiting(project.name(), repository.name(), name));
                    } catch (ReviewRefused ex) {
                        // It stopped waiting meanwhile.
                    }
                }
            }
            return found;
        };
    }

    /** The names of a machine's project repositories of a task; none when it cannot be found. */
    static Repositories repositoriesAt(final PoreloContext context) {
        return task -> {
            try {
                return GateSupport.byName(context, task.project()).allRepositories().stream()
                        .map(Repository::name)
                        .toList();
            } catch (RuntimeException ex) {
                return List.of();
            }
        };
    }

    /** A refusal in words a task may read: its contract name and rule, never what was given. */
    static String words(final ReviewRefusal refusal) {
        final String detail = refusal.detail();
        return detail == null || detail.isEmpty()
                ? refusal.error().wireName()
                : refusal.error().wireName() + " (" + detail + ")";
    }
}
