package org.fuin.porelo.app.task;

import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.gate.GateException;
import org.jspecify.annotations.Nullable;

/**
 * Holds the gate's reading methods on a task's socket to the gate push that is the caller's
 * recorded place: no other push's name, no commit but the one waiting there (and, for a pinned
 * task, the one it is pinned to), and a base only of that push's own history, never one of Porelo's
 * own refs.
 */
public final class TaskPushPlace {

    /** The method that pages a push's review, which names the commit it reads. */
    public static final String REVIEW_PAGE = "ReviewPage";

    /** What the rule asks of the caller's gate. */
    public interface Gate {

        /**
         * Returns the commit a push waits with.
         *
         * @param name The push's name.
         * @return Its commit, or {@code null} when it does not wait.
         */
        @Nullable String waiting(String name);

        /**
         * Resolves a base to its commit.
         *
         * @param against The base as named.
         * @return Its commit.
         * @throws GateException When it names none.
         */
        String namedBase(String against) throws GateException;

        /**
         * Tells whether a commit's history holds another.
         *
         * @param head The commit.
         * @param base The other.
         * @return Whether it does.
         */
        boolean contains(String head, String base);
    }

    /** What the rule answers a call at the caller's place. */
    public sealed interface Answer {}

    /**
     * The call reads the push that is its place.
     *
     * @param name The push.
     * @param head The commit it waits with, the one the answer must be of.
     * @param base The base's commit as checked, or {@code null} when the method is to read the base
     *     as named (none, or a page's, which names a commit already).
     */
    public record AtPush(String name, String head, @Nullable String base) implements Answer {}

    /**
     * The call is refused.
     *
     * @param refusal Why.
     */
    public record Refused(TaskCallRefusal refusal) implements Answer {}

    private TaskPushPlace() {}

    /**
     * Returns the caller's place as far as the call reaches it: its recorded gate push when the
     * call names that push's repository (its project's own when it names none), else none. A place
     * at a pull request is no gate push.
     *
     * @param caller The caller.
     * @param recorded The place its start recorded, or {@code null}.
     * @param repository The repository the call names, or {@code null}.
     * @return The place, or {@code null}.
     */
    public static @Nullable RunPlace place(
            final Caller.Task caller,
            final @Nullable RunPlace recorded,
            final @Nullable String repository) {
        final String project = caller.project();
        return recorded != null
                        && recorded.pullRequest() == null
                        && Objects.equals(
                                RunPlace.otherThanOwn(project, recorded.repository()),
                                RunPlace.otherThanOwn(project, repository))
                ? recorded
                : null;
    }

    /**
     * Whether a base names one of Porelo's own refs, in full or in git's short spelling.
     *
     * @param against The base as named.
     * @return Whether it does.
     */
    public static boolean namesPoreloRef(final String against) {
        // git reads porelo/... as refs/porelo/...; any other path through such a directory is
        // refused too, never told apart.
        final String ref = against.strip();
        return ref.startsWith("refs/porelo")
                || ref.startsWith("porelo/")
                || ref.contains("/porelo/");
    }

    /**
     * Admits a call of {@code Review} or {@code ReviewPage} at the caller's place. The gate is
     * asked only once the push named is the place's and its base none of Porelo's own refs.
     *
     * @param method The method, without the interface.
     * @param place The caller's place as the call reaches it, or {@code null}.
     * @param scope What the call names.
     * @param gate The caller's gate, opened when first asked.
     * @return The push read, or the refusal.
     */
    public static Answer admit(
            final String method,
            final @Nullable RunPlace place,
            final TaskCallScope scope,
            final Supplier<Gate> gate) {
        if (place == null || !place.name().equals(scope.name())) {
            return new Refused(new TaskCallRefusal.NoSuchPush());
        }
        final String against = scope.against();
        if (namesPoreloRef(against)) {
            return new Refused(new TaskCallRefusal.AgainstRefused());
        }
        final Gate opened = gate.get();
        final String head = opened.waiting(place.name());
        final RunPlace.Pin pin = place.pinned();
        if (head == null || (pin != null && !pin.head().equals(head))) {
            // Never the gate's own answer, which names the pushes that do wait.
            return new Refused(new TaskCallRefusal.NoSuchPush());
        }
        String base = null;
        if (REVIEW_PAGE.equals(method)) {
            // The commit checked, never one the push moved to before the gate reads it: the gate
            // pages whatever head it then finds, so long as the call names that one.
            if (!head.equals(scope.commit().strip())) {
                return new Refused(new TaskCallRefusal.NoSuchPush());
            }
            if (!against.isEmpty() && !opened.contains(head, against)) {
                return new Refused(new TaskCallRefusal.AgainstRefused());
            }
        } else if (!against.isBlank()) {
            try {
                base = opened.namedBase(against);
            } catch (GateException ex) {
                return new Refused(new TaskCallRefusal.AgainstRefused());
            }
            if (!opened.contains(head, base)) {
                return new Refused(new TaskCallRefusal.AgainstRefused());
            }
        }
        return new AtPush(place.name(), head, base);
    }
}
