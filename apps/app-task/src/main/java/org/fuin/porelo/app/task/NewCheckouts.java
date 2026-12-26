package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.account.UnclearAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.DefaultProjectUpkeep;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.gate.SubtreeCheckout;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Makes the checkout a start names its repositories for, or says why it cannot.
 *
 * <p>What can be refused is refused before anything is made, by the same rules for a start and for
 * the question whether one could.
 */
final class NewCheckouts {

    /** What a checkout may be called: a repository's name without a dot. */
    private static final Pattern NAME = Pattern.compile("(?=.{1,63}$)[a-z0-9]+(?:-+[a-z0-9]+)*");

    private final PoreloContext context;

    NewCheckouts(final PoreloContext context) {
        this.context = context;
    }

    /** Why a checkout cannot be made at a place; the contract's {@code CheckoutReason}. */
    public enum Reason {
        /** The folder is not there, or is none. */
        FOLDER_MISSING,
        /** The account cannot write there. */
        NOT_WRITABLE,
        /** Something has the name already. */
        NAME_TAKEN,
        /** The name is none a checkout takes. */
        NAME_REFUSED
    }

    /** A checkout cannot be made at a place; nothing was made. */
    static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final Reason reason;

        Refused(final Reason reason, final String detail) {
            super(detail);
            this.reason = reason;
        }

        /** Returns why. */
        Reason reason() {
            return reason;
        }

        /** Returns why, for a person. */
        String detail() {
            return String.valueOf(getMessage());
        }
    }

    /**
     * Settles where a checkout goes, and makes nothing.
     *
     * @param project The project it is for.
     * @param asked What the start names.
     * @return Its path.
     * @throws Refused When it cannot be made there.
     */
    Path place(final Project project, final NewCheckout asked) {
        final String name = asked.name();
        if (!NAME.matcher(name).matches() || DefaultProject.is(name)) {
            throw new Refused(
                    Reason.NAME_REFUSED,
                    "'"
                            + SourceInputs.shown(name)
                            + "' is no name for a checkout: lower-case letters, digits and hyphens"
                            + " between them, at most 63 characters, and not '"
                            + DefaultProject.NAME
                            + "'");
        }
        final Path folder = folder(asked.folder());
        final Path place = folder.resolve(name);
        if (Files.exists(place, LinkOption.NOFOLLOW_LINKS)) {
            throw taken(place);
        }
        if (project.ownRepository().name().equals(name)
                || project.repositories().stream().anyMatch(each -> each.name().equals(name))) {
            throw new Refused(
                    Reason.NAME_TAKEN,
                    "'" + project.name() + "' has a repository called '" + name + "' already");
        }
        if (DefaultProject.is(project.name())) {
            final DefaultProject.Entry entry;
            try {
                entry = new DefaultProject(context).withUpstream(place.toString());
            } catch (final UnclearAddress ex) {
                throw new Refused(Reason.NAME_TAKEN, String.valueOf(ex.getMessage()));
            }
            if (entry != null) {
                throw new Refused(
                        Reason.NAME_TAKEN,
                        "'"
                                + project.name()
                                + "' keeps "
                                + place
                                + " as its repository '"
                                + entry.name()
                                + "' still: remove that one first, or take another name");
            }
        }
        // Work of an earlier repository of the name may wait there, and would meet this one.
        if (Files.exists(
                GateSupport.mirror(context, project.name(), name), LinkOption.NOFOLLOW_LINKS)) {
            throw new Refused(
                    Reason.NAME_TAKEN,
                    "'"
                            + project.name()
                            + "' had a repository called '"
                            + name
                            + "' before, whose gate is kept: take another name");
        }
        return place;
    }

    private static Refused taken(final Path place) {
        return new Refused(Reason.NAME_TAKEN, place + " is there already");
    }

    private Path folder(final @Nullable String named) {
        if (named == null || named.isEmpty()) {
            final Path own = MadeCheckouts.folder(context);
            if (Files.exists(own, LinkOption.NOFOLLOW_LINKS)) {
                return usable(own);
            }
            // Made with the checkout; what it is made in has to take it.
            Path above = own;
            while (above.getParent() != null && !Files.exists(above, LinkOption.NOFOLLOW_LINKS)) {
                above = above.getParent();
            }
            usable(above);
            return own;
        }
        final Path folder;
        try {
            folder = Path.of(named);
        } catch (final InvalidPathException ex) {
            throw missing(named);
        }
        if (!folder.isAbsolute()) {
            throw new Refused(
                    Reason.FOLDER_MISSING,
                    "'" + SourceInputs.shown(named) + "' is no folder's absolute path");
        }
        return usable(folder);
    }

    private static Refused missing(final String folder) {
        return new Refused(
                Reason.FOLDER_MISSING, "there is no folder " + SourceInputs.shown(folder));
    }

    /** The one path of a folder that is there and takes a new entry. */
    private static Path usable(final Path folder) {
        final Path real;
        try {
            real = folder.toRealPath();
        } catch (final IOException ex) {
            throw missing(folder.toString());
        }
        if (!Files.isDirectory(real)) {
            throw missing(folder.toString());
        }
        if (!Files.isWritable(real) || !Files.isExecutable(real)) {
            throw new Refused(Reason.NOT_WRITABLE, "this account cannot write in " + real);
        }
        return real;
    }

    /**
     * Checks the chosen repositories, and makes nothing.
     *
     * @param project The project; its own repositories are named by their names there.
     * @param checkout What the checkout will be called.
     * @param sources Them.
     * @param branch The task's branch, or {@code null} while it has no name.
     * @param lines Whether each question is written to the step log.
     * @return One check for each, in their order.
     */
    List<SourceChecks.Check> checks(
            final Project project,
            final String checkout,
            final List<ChosenSource> sources,
            final @Nullable String branch,
            final CheckParts lines) {
        return checks(project, checkout, sources, branch, lines, KeptAnswers.Reading.NONE);
    }

    /**
     * As the other, for the question before a start, which may take over what a repository answered
     * a moment ago.
     */
    List<SourceChecks.Check> checks(
            final Project project,
            final String checkout,
            final List<ChosenSource> sources,
            final @Nullable String branch,
            final CheckParts lines,
            final KeptAnswers.Reading kept) {
        final boolean ofProject = !DefaultProject.is(project.name());
        final List<SourceChecks.Chosen> chosen = new ArrayList<>();
        final List<SourceChecks.Check> unasked = new ArrayList<>();
        for (final ChosenSource each : sources) {
            String address = each.address();
            String named = address;
            if (ofProject) {
                final Repository row = row(project, each.address());
                final String upstream = row == null || row.made() ? null : row.upstream();
                if (row == null || upstream == null) {
                    // An address may stand where a name belongs, with a password in it.
                    final boolean sayable = AddressCredential.mayBeSaid(each.address());
                    unasked.add(
                            new SourceChecks.Check(
                                    each.directory() != null
                                            ? each.directory()
                                            : sayable ? each.address() : "",
                                    null,
                                    each.branch(),
                                    SourceChecks.Outcome.NOT_ALLOWED,
                                    null,
                                    row == null
                                            ? "'"
                                                    + project.name()
                                                    + "' names no repository "
                                                    + (sayable
                                                            ? "'"
                                                                    + SourceInputs.shown(
                                                                            each.address())
                                                                    + "'"
                                                            : "as it was given")
                                            : "'"
                                                    + row.name()
                                                    + "' has no address its work could go to",
                                    null,
                                    null,
                                    "",
                                    ""));
                    continue;
                }
                address = upstream;
                named = row.name();
            }
            final String plain = AddressCredential.without(named);
            if (plain == null) {
                // No name is made from it, and none of it is said.
                unasked.add(
                        new SourceChecks.Check(
                                each.directory() == null ? "" : each.directory(),
                                null,
                                each.branch(),
                                SourceChecks.Outcome.NOT_ALLOWED,
                                null,
                                String.valueOf(UnclearAddress.given().getMessage()),
                                null,
                                null,
                                "",
                                ""));
                continue;
            }
            final String directory = each.directory();
            final SourceChecks.Chosen taken =
                    new SourceChecks.Chosen(
                            directory == null || directory.isEmpty()
                                    ? RepositoryAddress.nameOf(plain)
                                    : directory,
                            address,
                            each.branch() == null || each.branch().isEmpty()
                                    ? null
                                    : each.branch());
            chosen.add(taken);
            unasked.add(SourceChecks.unasked(taken));
        }
        if (chosen.size() < sources.size()) {
            return List.copyOf(unasked);
        }
        return new SourceChecks(
                        SourceChecks.Parts.of(context, project.name(), checkout, directory -> null),
                        lines,
                        kept)
                .chosen(chosen, branch);
    }

    private static @Nullable Repository row(final Project project, final String name) {
        try {
            return GateSupport.repository(project, name);
        } catch (final ProjectException ex) {
            return null;
        }
    }

    /**
     * Makes the checkout of sources that are ready and keeps it as one of the project's on this
     * machine, with where each comes from.
     *
     * @param project The project.
     * @param place Where, from {@link #place}.
     * @param sources The checks, each ready.
     * @param progress Told of each source.
     * @return It.
     * @throws Refused When something has the name by now; that is untouched.
     * @throws SubtreeCheckout.NotAdded When a source could not be added; nothing is left.
     */
    MadeCheckouts.Made make(
            final Project project,
            final Path place,
            final List<SourceChecks.Check> sources,
            final SubtreeCheckout.Progress progress) {
        final String name = place.getFileName().toString();
        final MadeCheckouts.Made made =
                new MadeCheckouts.Made(place.toString(), project.name(), name);
        final List<SubtreeCheckout.Source> adding =
                sources.stream()
                        .map(
                                each ->
                                        new SubtreeCheckout.Source(
                                                each.directory(),
                                                java.util.Objects.requireNonNull(
                                                        each.address(), "a ready source"),
                                                java.util.Objects.requireNonNull(
                                                        each.branch(), "a ready source")))
                        .toList();
        try {
            Directories.create(
                    java.util.Objects.requireNonNull(place.getParent(), "a checkout's folder"));
            MadeCheckouts.making(context, project.name(), name).make(place, adding, progress);
        } catch (final FileAlreadyExistsException ex) {
            throw taken(place);
        } catch (final IOException ex) {
            throw new Refused(
                    Reason.NOT_WRITABLE,
                    "the checkout could not be made at "
                            + place
                            + " ("
                            + ex.getClass().getSimpleName()
                            + ")");
        }
        boolean kept = false;
        try {
            keep(made, adding);
            kept = true;
        } finally {
            if (!kept) {
                // Its gate is none of this one's yet, and no task can know of it.
                remove(made);
            }
        }
        return made;
    }

    private void keep(final MadeCheckouts.Made made, final List<SubtreeCheckout.Source> sources) {
        final Path place = Path.of(made.path());
        final SubtreeSources kept = new SubtreeSources(context);
        // A checkout that stood here before and was removed by hand left its own.
        kept.forgetAll(place);
        for (final SubtreeCheckout.Source each : sources) {
            kept.keep(
                    place,
                    new SubtreeSources.Kept(
                            each.directory(), each.address(), each.branch(), true, null));
        }
        new MadeCheckouts(context).keep(made);
        if (DefaultProject.is(made.project())) {
            try {
                final DefaultProject project = new DefaultProject(context);
                final DefaultProject.Entry entry =
                        project.add(made.path(), made.repository(), made.path(), "");
                if (!entry.name().equals(made.repository())) {
                    throw new Refused(
                            Reason.NAME_TAKEN,
                            made.path() + " is in '" + made.project() + "' under another name");
                }
                // The start reads the project's file again, which is written when it is asked for.
                project.file();
            } catch (final DefaultProject.Refused ex) {
                throw new Refused(Reason.NAME_TAKEN, String.valueOf(ex.getMessage()));
            }
        }
    }

    /**
     * Takes a checkout back that no task was made on: its files, everything kept of it, and the
     * gate repository its start made. All of it stays, and its name with it, when a task may work
     * on it, a push waits at its gate, somebody worked in it, or any of that cannot be read.
     *
     * <p>Decided and done under the lock a start claims its task's name with. A start that read the
     * project before and claims its name after is not seen and not refused by its claim: it fails
     * where it clones the checkout for its gate, before it holds any work.
     *
     * @param made It.
     * @param says Told in one line why it stays, when it does.
     * @return Whether it was taken back.
     */
    boolean takeBack(final MadeCheckouts.Made made, final Consumer<String> says) {
        final Path mirror = GateSupport.mirror(context, made.project(), made.repository());
        String stays;
        try {
            stays =
                    new TaskReservations(context)
                            .locked(
                                    () -> {
                                        final String held = heldOrUnread(made, mirror);
                                        if (held == null) {
                                            remove(made);
                                            SubtreeCheckout.remove(mirror);
                                        }
                                        return held == null ? "" : held;
                                    });
        } catch (final IOException ex) {
            // The lock could not be taken, so nothing was decided or removed.
            stays = unread(ex);
        }
        if (!stays.isEmpty()) {
            says.accept("checkout       " + made.path() + " stays, and its name with it: " + stays);
        }
        return stays.isEmpty();
    }

    private @Nullable String heldOrUnread(final MadeCheckouts.Made made, final Path mirror) {
        try {
            return held(made, mirror);
        } catch (final IOException | RuntimeException ex) {
            return unread(ex);
        }
    }

    private static String unread(final Exception ex) {
        return "it could not be read: "
                + String.valueOf(ex.getMessage()).lines().findFirst().orElse("");
    }

    /** Returns what holds a checkout or its gate, or {@code null} when nothing does. */
    private @Nullable String held(final MadeCheckouts.Made made, final Path mirror)
            throws IOException {
        final MadeCheckouts.Made named =
                new MadeCheckouts(context).of(made.project(), made.repository());
        if (named != null && !named.path().equals(made.path())) {
            return "its gate is that of " + named.path();
        }
        final List<String> tasks =
                new TaskReservations(context).worksOn(made.project(), made.repository());
        if (!tasks.isEmpty()) {
            return "a task may work on it: " + String.join(", ", tasks);
        }
        if (Files.exists(mirror, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(mirror, LinkOption.NOFOLLOW_LINKS)) {
                return "its gate is no folder, and so none a start made";
            }
            // Read as a project's removal reads it: each push, whatever the class would pass on.
            final List<String> waiting =
                    new GitGate(context.runner(), mirror, GateMode.GATEKEEPING, null).pending();
            if (!waiting.isEmpty()) {
                return "work nobody reviewed waits at its gate: " + String.join(", ", waiting);
            }
        }
        final Path place = Path.of(made.path());
        final String added =
                Files.exists(place, LinkOption.NOFOLLOW_LINKS)
                        ? MadeCheckouts.making(context, made.project(), made.repository())
                                .addedTo(place)
                        : null;
        return added == null ? null : "it holds " + added;
    }

    /** Removes a checkout and everything kept of it, whatever of that fails. */
    private void remove(final MadeCheckouts.Made made) {
        final Path place = Path.of(made.path());
        RuntimeException first = null;
        for (final Runnable each :
                List.<Runnable>of(
                        () -> leaveDefault(made),
                        () -> new MadeCheckouts(context).forget(made.path()),
                        () -> new SubtreeSources(context).forgetAll(place),
                        () -> SubtreeCheckout.remove(place))) {
            try {
                each.run();
            } catch (final RuntimeException ex) {
                if (first == null) {
                    first = ex;
                } else {
                    first.addSuppressed(ex);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private void leaveDefault(final MadeCheckouts.Made made) {
        if (!DefaultProject.is(made.project())) {
            return;
        }
        final DefaultProject project = new DefaultProject(context);
        final DefaultProject.Entry entry = project.withUpstream(made.path());
        // An entry under another name is the person's own.
        if (entry != null && entry.name().equals(made.repository())) {
            new DefaultProjectUpkeep(context).remove(entry.name());
        }
    }
}
