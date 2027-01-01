package org.fuin.porelo.organization.access;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationQuestions.SigningKey;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.jspecify.annotations.Nullable;

/**
 * A project's {@code project.yml}, kept in its own repository: fetched, checked against the keys of
 * its admins, and changed by a signed commit, and a repository's {@code porelo.yml} beside it.
 */
public interface ProjectFiles {

    /** It was read. */
    String READ = "read";

    /** The repository could not be reached or could not say. */
    String CANNOT_SAY = "cannot-say";

    /** It is there and is not to be believed. */
    String REFUSED = "refused";

    /**
     * What a read found.
     *
     * @param state {@link #READ}, {@link #CANNOT_SAY} or {@link #REFUSED}.
     * @param revision The project repository's tip, or {@code null} unless read.
     * @param project The file, or {@code null} unless read.
     * @param why Why it is refused, or {@code null}.
     * @param signer The key the newest change is signed by, or {@code null} when it has none that
     *     verifies.
     * @param renames The file's keys still under an old name, read alike; none unless read.
     * @param cause Why the repository could not say, or {@code null} for any other state and where
     *     no forge was asked.
     */
    record Read(
            String state,
            @Nullable String revision,
            @Nullable Project project,
            @Nullable String why,
            @Nullable String signer,
            List<String> renames,
            OrganizationUnreachable.@Nullable Cause cause) {

        /**
         * Constructor.
         *
         * @param state What the read found.
         * @param revision The tip read.
         * @param project The file.
         * @param why Why it is refused.
         * @param signer The key of the newest change.
         * @param renames The keys under an old name.
         * @param cause Why the repository could not say.
         */
        public Read {
            renames = renames == null ? List.of() : List.copyOf(renames);
        }

        /** What a read found, no forge having kept it from being read. */
        public Read(
                final String state,
                final @Nullable String revision,
                final @Nullable Project project,
                final @Nullable String why,
                final @Nullable String signer,
                final List<String> renames) {
            this(state, revision, project, why, signer, renames, null);
        }

        /**
         * A read that did not come about.
         *
         * @param cause Why.
         * @return It.
         */
        public static Read cannotSay(final OrganizationUnreachable.Cause cause) {
            return new Read(CANNOT_SAY, null, null, null, null, List.of(), cause);
        }

        /** What a read found, with nothing to rename. */
        public Read(
                final String state,
                final @Nullable String revision,
                final @Nullable Project project,
                final @Nullable String why,
                final @Nullable String signer) {
            this(state, revision, project, why, signer, List.of());
        }

        /** What a read found, with no signer to name. */
        public Read(
                final String state,
                final @Nullable String revision,
                final @Nullable Project project,
                final @Nullable String why) {
            this(state, revision, project, why, null);
        }
    }

    /**
     * What an admin reads before signing the file anew.
     *
     * @param read What a read of it found.
     * @param revision The project repository's tip, which a signing names, or {@code null} when it
     *     could not be reached.
     * @param text The file as it stands, or {@code null} when there is none that can be shown.
     * @param blocked What a signature would not change, or {@code null} when one would do.
     * @param comparison How the text differs from the last version under a valid signature, or
     *     {@code null} when there is no text.
     */
    record Look(
            Read read,
            @Nullable String revision,
            @Nullable String text,
            @Nullable String blocked,
            @Nullable Comparison comparison) {

        /**
         * A look that did not come about: the repository could not be reached.
         *
         * @return It.
         */
        public static Look cannotSay() {
            return new Look(new Read(CANNOT_SAY, null, null, null), null, null, null, null);
        }
    }

    /**
     * How a file differs from its last version that carries a valid signature of someone who may
     * sign it. Everything since that version is in it, whoever committed it.
     */
    sealed interface Comparison {

        /**
         * The text differs.
         *
         * @param revision The commit whose signature took on the earlier version.
         * @param blocks The changed lines with a few unchanged ones around them, in their order.
         */
        record Changed(String revision, List<Block> blocks) implements Comparison {
            /** Constructor. */
            public Changed {
                blocks = List.copyOf(blocks);
            }
        }

        /**
         * The text is the one signed.
         *
         * @param revision The commit whose signature took it on.
         */
        record Unchanged(String revision) implements Comparison {}

        /** No earlier version carries a valid signature of someone who may sign the file now. */
        record NotFound() implements Comparison {}

        /**
         * The earlier version or the history that holds it could not be read.
         *
         * @param revision The signed commit, or {@code null} when it was not found out.
         * @param why Why.
         */
        record Unreadable(@Nullable String revision, String why) implements Comparison {}
    }

    /**
     * Lines of a comparison that stand together.
     *
     * @param line The number of the first of them in the file as it stands.
     * @param lines The lines, as the file holds them: whoever prints one makes it harmless.
     */
    record Block(int line, List<Line> lines) {
        /** Constructor. */
        public Block {
            lines = List.copyOf(lines);
        }
    }

    /**
     * One line of a comparison.
     *
     * @param kind What became of it.
     * @param text The line without its end.
     */
    record Line(Kind kind, String text) {}

    /** What became of a line. */
    enum Kind {
        /** It stands in both versions. */
        KEPT,
        /** Only the signed version holds it. */
        REMOVED,
        /** Only the file as it stands holds it. */
        ADDED,
        /** Git's word on the line before it: that it has no line end. */
        NOTE
    }

    /** A repository file and the newest change whose signature takes responsibility for it. */
    record RepositoryLook(Look look, @Nullable String change) {}

    /**
     * Reads the file.
     *
     * @param address The project repository.
     * @param keys The project's signing keys, as its organization answers them.
     * @return What was found; a failure to reach the repository is never read as an empty project.
     * @throws IOException When something unexpected happened.
     */
    Read read(String address, List<SigningKey> keys) throws IOException;

    /** A fetched repository whose project file has not been read or judged. */
    interface Fetched extends AutoCloseable {
        /**
         * Judges and remembers the file only with the keys of a completed organization check.
         *
         * @param keys The keys that check found.
         * @return The same verdict as an ordinary read.
         * @throws IOException When the file or its accepted state cannot be read or kept.
         */
        Read judge(List<SigningKey> keys) throws IOException;

        /** Removes the fetched copy, including when it was never judged. */
        @Override
        void close() throws IOException;
    }

    /**
     * Fetches without parsing, judging, remembering, or displaying the project's file. The caller
     * owns the returned copy and closes it even when the organization check refuses it.
     *
     * @param address An address named by an already checked organization state.
     * @return The fetched copy, still unread.
     * @throws IOException When the copy cannot be made.
     */
    Fetched fetch(String address) throws IOException;

    /** Transfers the fetched objects and main ref into an initialized checkout. */
    @FunctionalInterface
    interface Copy {
        /**
         * Fills the checkout without contacting the upstream or borrowing objects.
         *
         * @param checkout The initialized checkout's top directory.
         * @throws IOException When the objects cannot be placed.
         */
        void fill(Path checkout) throws IOException;
    }

    /** Places an accepted read while its fetched repository is still open. */
    @FunctionalInterface
    interface Placement {
        /**
         * Uses the accepted read and its repository before the scratch copy is removed.
         *
         * @param read The accepted file.
         * @param copy How to fill a checkout from exactly that repository; valid only here.
         * @throws IOException When the checkout or its record cannot be placed.
         */
        void place(Read read, Copy copy) throws IOException;
    }

    /**
     * Reads the file and lets the caller place an accepted read from the same fetched copy. Refused
     * and unreachable reads never call the placement. Closing the fetched copy also happens when
     * placement fails.
     *
     * @param address The project repository.
     * @param keys The project's signing keys.
     * @param placement What to do with an accepted file and its fetched objects.
     * @return What was found.
     * @throws IOException When reading or placement fails.
     */
    Read read(String address, List<SigningKey> keys, Placement placement) throws IOException;

    /**
     * Reads the file for an admin who may sign it anew. It changes nothing in the repository, and
     * on this machine what every read does: a file that reads is remembered as accepted.
     *
     * @param address The project repository.
     * @param keys The project's signing keys.
     * @param project The project the file must name.
     * @return What was found, with the file's text.
     * @throws IOException When something unexpected happened.
     */
    Look look(String address, List<SigningKey> keys, String project) throws IOException;

    /**
     * Signs the file anew as it stands, so that it is read again: whoever does it takes on the
     * whole of it, which is why the person reads it first and names what they read.
     *
     * @param change Who acts, against the project repository's revision, under which id.
     * @param address The project repository.
     * @param keys The project's signing keys.
     * @param project The project the file must name.
     * @return What it made, or made before under this id.
     * @throws Refused {@code not-allowed} when the key that acts is no admin's, {@code moved-on}
     *     when the repository is not what was read, {@code refused-state} when a signature would
     *     not make the file read.
     * @throws IOException When something unexpected happened; the change may have been made.
     */
    OrganizationWrites.Written sign(
            OrganizationWrites.Change change, String address, List<SigningKey> keys, String project)
            throws IOException;

    /**
     * Signs a repository's {@code porelo.yml} anew on its default branch, with the key of a project
     * admin or developer valid today. The file's bytes stay as they were.
     *
     * @param change Who acts, against the revision read, under which id.
     * @param address The repository's upstream address.
     * @param keys The project's signing keys taken from the organization.
     * @return What it made, or made before under this id.
     * @throws IOException When the repository cannot be read or the change cannot be made.
     * @throws Refused When the key may not sign, the tip moved, or no file is there that can be
     *     shown.
     */
    OrganizationWrites.Written signRepositoryFile(
            OrganizationWrites.Change change, String address, List<SigningKey> keys)
            throws IOException;

    /**
     * Reads the project's file in the checkout a person keeps of the project's repository, at its
     * {@code main}, as a start reads it fetched: against the keys of the project's admins and what
     * this machine accepted of that repository before.
     *
     * @param checkout The checkout's top directory.
     * @param address The project repository's address in the organization, which names what this
     *     machine remembers of it.
     * @param keys The project's signing keys.
     * @param project The project the file must name, whose keys these are.
     * @return What was found.
     * @throws Refused {@code usage} when it is no checkout of this account.
     * @throws IOException When something unexpected happened.
     */
    Read readCheckout(Path checkout, String address, List<SigningKey> keys, String project)
            throws IOException;

    /**
     * Shows a repository's file at the {@code main} of the checkout a person keeps, and its newest
     * change, before they sign it.
     *
     * @param checkout The checkout's top directory.
     * @param keys The project's signing keys.
     * @return The text and signature at that main.
     * @throws Refused {@code usage} when it is no checkout of this account, {@code refused-state}
     *     when it has no main.
     * @throws IOException When a signature cannot be checked.
     */
    RepositoryLook lookCheckout(Path checkout, List<SigningKey> keys) throws IOException;

    /**
     * Signs a repository's file anew from the checkout a person keeps: an empty signed commit on
     * the {@code main} they read, pushed to the repository's upstream as a plain step forward, and
     * only then put into the checkout. Nothing else of the checkout is read by its own settings or
     * changed.
     *
     * @param change Who acts, against the checkout's main they read, under which id.
     * @param checkout The checkout's top directory.
     * @param upstream The repository's address, as the judged project file names it.
     * @param keys The project's signing keys.
     * @return What it made, or made before under this id.
     * @throws Refused {@code usage} when it is no checkout of this account or its origin names
     *     another address, {@code not-allowed} when the key may not sign, {@code moved-on} when the
     *     checkout's or the forge's main is not what was read, {@code refused-state} when the
     *     checkout holds commits the forge does not, or no file that can be shown.
     * @throws IOException When something unexpected happened; the change may have been made.
     */
    OrganizationWrites.Written signCheckout(
            OrganizationWrites.Change change, Path checkout, String upstream, List<SigningKey> keys)
            throws IOException;

    /**
     * Shows the repository's file and its newest change without needing a signing agent.
     *
     * @param address The repository's upstream address.
     * @param keys The project's signing keys.
     * @return The text and signature at the default branch, or {@code cannot-say} if unreachable.
     * @throws IOException When a signature cannot be checked.
     */
    RepositoryLook lookRepositoryFile(String address, List<SigningKey> keys) throws IOException;

    /**
     * Fills an empty project repository with its first signed commit.
     *
     * @param change Who acts, under which id.
     * @param address The project repository.
     * @param text The file's first text.
     * @return What it made, or made before under this id.
     * @throws Refused {@code no-repository} when it is not there, {@code exists} when it holds
     *     anything else.
     * @throws IOException When something unexpected happened; the change may have been made.
     */
    OrganizationWrites.Written found(OrganizationWrites.Change change, String address, String text)
            throws IOException;
}
