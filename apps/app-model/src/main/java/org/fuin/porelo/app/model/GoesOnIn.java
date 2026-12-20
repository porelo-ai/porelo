package org.fuin.porelo.app.model;

import java.util.Objects;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;

/**
 * The open pull request a new task goes on in, as its forge answered it.
 *
 * @param branch The branch it comes from, which the task's work goes to, without {@code
 *     refs/heads/}.
 * @param head The full commit the forge says that branch is at, which the task starts from.
 */
public record GoesOnIn(String branch, String head) {

    /** Refuses a missing part. */
    public GoesOnIn {
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(head, "head");
    }

    /** Reads such a pull request at its forge, before anything of the task is made. */
    @FunctionalInterface
    public interface Reader {

        /**
         * Reads it with the project's read credential, lent for this call.
         *
         * @param project The project.
         * @param repository The repository the task works on.
         * @param address The pull request's address, checked to be one.
         * @return Its branch and head.
         * @throws Refused When no task of the repository can go on in it.
         */
        GoesOnIn read(Project project, Repository repository, String address) throws Refused;
    }

    /** A pull request no task can go on in. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        /** Whether it is merged or closed, rather than one no task could ever go on in. */
        private final boolean ended;

        /** Whether its branch is not at the head its forge answered. */
        private final boolean moved;

        /**
         * Constructor.
         *
         * @param detail Why, for a person.
         * @param ended Whether it is merged or closed.
         */
        public Refused(final String detail, final boolean ended) {
            this(detail, ended, false);
        }

        private Refused(final String detail, final boolean ended, final boolean moved) {
            super(detail, null, false, false);
            this.ended = ended;
            this.moved = moved;
        }

        /**
         * Returns the refusal of one whose branch is not at the head its forge answered.
         *
         * @param detail Why, for a person.
         * @return The refusal.
         */
        public static Refused moved(final String detail) {
            return new Refused(detail, false, true);
        }

        /**
         * Tells whether the branch is not at the head the forge answered.
         *
         * @return Whether it is not.
         */
        public boolean moved() {
            return moved;
        }

        /**
         * Tells whether the pull request is merged or closed.
         *
         * @return Whether it is.
         */
        public boolean ended() {
            return ended;
        }
    }
}
