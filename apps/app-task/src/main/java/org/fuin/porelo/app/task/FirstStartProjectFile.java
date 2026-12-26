package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.FirstStart.hash;
import static org.fuin.porelo.app.task.FirstStart.printable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.ProjectProposal.ProposedContainers;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CheckoutProject;
import org.fuin.porelo.app.model.ProjectApprovals;
import org.fuin.porelo.app.task.FirstStart.Answer;
import org.fuin.porelo.app.task.FirstStart.Found;
import org.fuin.porelo.app.task.FirstStart.Outcome;
import org.fuin.porelo.app.task.FirstStart.Reason;
import org.fuin.porelo.app.task.FirstStart.Refused;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * A checkout's existing {@code project.yml} at a first start: what it asks, the name it may take,
 * the advice said once, and taking the yes into this machine's copy. For {@link FirstStart}.
 */
final class FirstStartProjectFile {

    /** An existing local project's file, whose approval remains a project approval. */
    static final String FILE_NAME = CheckoutProject.FILE_NAME;

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context This machine.
     */
    FirstStartProjectFile(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Takes a yes to an existing project file's question: its staged copy becomes the local
     * project, the name checked again under the lock.
     *
     * <p>Precondition: {@link FirstStart#take(Answer)} has refused an answer that carries a refusal
     * and checked that it names its file; this is reached only from there.
     *
     * @param answer What the person read.
     * @throws Refused When it cannot be taken.
     */
    void take(final Answer answer) throws Refused {
        final StagedProject staged =
                Objects.requireNonNull(
                        answer.staged(), "an existing project's question holds its copy");
        final Path place =
                Objects.requireNonNull(
                        context.paths().projects().defaultProjectFile(answer.project()).getParent(),
                        "a place has a parent");
        final Optional<Refused> refused;
        try {
            // Check, copy and record under one lock, for this process and any other: without it two
            // yeses both pass the check and the copy of one stands beside the record of the other.
            refused =
                    FileLocks.holding(
                            projects().resolve(".approving-" + answer.project() + ".lock"),
                            () -> install(answer, staged, place));
        } catch (IOException ex) {
            throw new Refused(Reason.NOT_WRITTEN, "cannot keep it: " + printable(ex.toString()));
        }
        if (refused.isPresent()) {
            throw refused.get();
        }
    }

    /** Keeps advice outside the checkout, so pulling or editing work cannot reset what was said. */
    List<String> localProjectNote(final Path top) {
        final Path marks = context.paths().tasks().localProjectNotes();
        final Path mark = marks.resolve(hash("checkout", top.toString()));
        try {
            org.fuin.porelo.wire.Directories.create(marks);
            Files.writeString(mark, "", java.nio.file.StandardOpenOption.CREATE_NEW);
            return List.of(
                    "porelo.yml keeps a repository like this in 'default'; this checkout keeps its"
                            + " approved project.yml.");
        } catch (java.nio.file.FileAlreadyExistsException ex) {
            return List.of();
        } catch (IOException ex) {
            return List.of("cannot record the local project note: " + printable(ex.toString()));
        }
    }

    private Optional<Refused> install(
            final Answer answer, final StagedProject staged, final Path place) throws IOException {
        final Refused now = nameRefusal(answer.project(), answer.upstream());
        if (now != null) {
            return Optional.of(now);
        }
        final ProjectApprovals.Prepared record =
                new ProjectApprovals(context).prepare(answer.project(), answer.upstream());
        try {
            staged.install(place, record::commit);
        } catch (IOException ex) {
            record.abandon();
            throw ex;
        }
        return Optional.empty();
    }

    private Path projects() {
        return context.paths().xdg().config().resolve("projects");
    }

    Answer ofFile(final Path file, final String origin, final Path top) {
        final StagedProject staged;
        try {
            staged = StagedProject.read(context.projectReader(), projects(), file);
        } catch (StagedProject.Unreadable ex) {
            return refused(
                    file, new Refused(Reason.FILE_UNREADABLE, String.valueOf(ex.getMessage())));
        } catch (IOException ex) {
            return refused(
                    file,
                    new Refused(
                            Reason.NOT_WRITTEN, "cannot stage it: " + printable(ex.toString())));
        }
        final String hash;
        final String text;
        try {
            hash = staged.hash();
            text = staged.text();
        } catch (IOException ex) {
            staged.discard();
            return refused(
                    file,
                    new Refused(
                            Reason.NOT_WRITTEN, "cannot stage it: " + printable(ex.toString())));
        }
        final String declared;
        try {
            declared = staged.declaredName();
        } catch (IOException ex) {
            staged.discard();
            return refused(
                    file,
                    new Refused(
                            Reason.NOT_WRITTEN, "cannot stage it: " + printable(ex.toString())));
        }
        if (declared == null) {
            staged.discard();
            return refused(
                    file,
                    new Refused(
                            Reason.NO_NAME,
                            "project.name in "
                                    + FILE_NAME
                                    + " is no text, so no start could find that project by it;"
                                    + " write it as a name, in quotes if it is only digits"));
        }
        final Project project = staged.project(context.projectReader());
        final String repository = CheckoutProject.repositoryOf(project, origin, top);
        final String upstream = CheckoutProject.upstream(origin, top);
        if (holdsTheCopy(project.name(), staged, upstream)) {
            staged.discard();
            return new Answer(
                    Outcome.KNOWN,
                    List.of(),
                    List.of(),
                    List.of(),
                    text,
                    project.name(),
                    hash,
                    repository,
                    file,
                    null,
                    localProjectNote(top),
                    null,
                    upstream);
        }
        final Set<String> hosts = new LinkedHashSet<>(project.egress().domains());
        final List<String> printed = hosts.stream().map(FirstStart::printable).toList();
        return new Answer(
                Outcome.ASK_UNKNOWN_FILE,
                foundIn(project),
                printed,
                // Nothing but the checkout names what a file in it opens.
                FirstStart.outsideCuratedSets(context, printed),
                text,
                project.name(),
                hash,
                repository,
                file,
                nameRefusal(project.name(), upstream),
                List.of(),
                staged,
                upstream);
    }

    /**
     * Same file, same project: the name finds this machine's copy, holding just what was hashed,
     * and approved for this upstream.
     */
    private boolean holdsTheCopy(
            final String name, final StagedProject staged, final String upstream) {
        final Path copy = context.paths().projects().defaultProjectFile(name);
        return copy.equals(ProjectSource.resolve(context, name).file())
                && new ProjectApprovals(context).approvedFor(name, upstream)
                && staged.sameAs(Objects.requireNonNull(copy.getParent(), "a place has a parent"));
    }

    private Answer refused(final Path file, final Refused refusal) {
        return new Answer(
                Outcome.ASK_UNKNOWN_FILE,
                List.of(),
                List.of(),
                List.of(),
                "",
                "",
                "",
                "",
                file,
                refusal,
                List.of(),
                null,
                "");
    }

    /**
     * What matters most in a stranger's file, ahead of its whole text, which the person also reads.
     */
    private static List<Found> foundIn(final Project project) {
        final List<Found> found = new ArrayList<>();
        found.add(found("security class", project.securityClass().name().toLowerCase(Locale.ROOT)));
        found.add(found("base image", project.baseImage()));
        project.imageSnippetLines().forEach(line -> found.add(found("image line", line)));
        project.containerImages().forEach(each -> found.add(found(ProposedContainers.WHAT, each)));
        if (project.packageSources() != null) {
            project.packageSources().forEach(each -> found.add(found("package source", each)));
        }
        project.egress().sets().forEach(each -> found.add(found("egress set", each)));
        project.egress().hostServices().forEach(each -> found.add(found("host service", each)));
        project.credentials()
                .forEach((id, where) -> found.add(found("credential", id + " for " + where)));
        project.mcpServers()
                .forEach((id, where) -> found.add(found("MCP server", id + " for " + where)));
        for (final Repository each : project.allRepositories()) {
            if (each.upstream() != null) {
                found.add(found("repository", each.name() + " at " + each.upstream()));
            }
        }
        return List.copyOf(found);
    }

    private static Found found(final String what, final String value) {
        return new Found(printable(what), printable(value), FILE_NAME, false, "");
    }

    /**
     * So a repository cannot take over a project this machine has: a name is free, or its copy was
     * approved for this upstream, whose yes may replace it.
     */
    private @Nullable Refused nameRefusal(final String name, final String upstream) {
        if (DefaultProject.is(name)) {
            return new Refused(Reason.NAME_TAKEN, "a project may not be called '" + name + "'");
        }
        if (!ProjectSource.names(context).contains(name)) {
            return null;
        }
        final Path copy = context.paths().projects().defaultProjectFile(name);
        if (copy.equals(ProjectSource.resolve(context, name).file())
                && new ProjectApprovals(context).approvedFor(name, upstream)) {
            return null;
        }
        return new Refused(
                Reason.NAME_TAKEN,
                "this machine already has a project '"
                        + name
                        + "' of another repository or other content; give this one another name in"
                        + " its "
                        + FILE_NAME);
    }
}
