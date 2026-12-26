package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.FirstStart.hash;
import static org.fuin.porelo.app.task.FirstStart.printable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.account.DefaultNames;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CheckoutProject;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.model.ProjectApprovals;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.task.FirstStart.Answer;
import org.fuin.porelo.app.task.FirstStart.Outcome;
import org.fuin.porelo.app.task.FirstStart.Reason;
import org.fuin.porelo.app.task.FirstStart.Refused;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * A new repository's {@code porelo.yml} at a first start: its draft text, the hash a yes names, the
 * person's own file beside it, and taking the yes. For {@link FirstStart}.
 */
final class FirstStartDraft {

    /** A new draft belongs to its repository while the project stays default. */
    static final String REPOSITORY_FILE = ImageChoice.FILE;

    /** A person's own file beside it, which a start reads first. */
    static final String OVERRIDE_FILE = "." + ImageChoice.FILE;

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context This machine.
     */
    FirstStartDraft(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Writes only a new file: a yes also allows exactly what the following start reads.
     *
     * <p>Precondition: {@link FirstStart#take(Answer)} has refused an answer that carries a refusal
     * and checked that it names its file; this is reached only from there.
     *
     * @param answer What the person read.
     * @param file The repository file it names.
     * @throws Refused When it cannot be taken.
     */
    void takeRepository(final Answer answer, final Path file) throws Refused {
        final Path top =
                Objects.requireNonNull(file.getParent(), "a repository file has a checkout");
        try {
            WorkOrigin.refuseWithoutCommit(context, top);
        } catch (ProjectException ex) {
            throw new Refused(Reason.NOT_WRITTEN, String.valueOf(ex.getMessage()));
        }
        boolean wrote = false;
        boolean moved = false;
        try {
            // The person's own file is read before the draft is written: a change since the
            // question writes nothing.
            if (!repositoryHash(answer.file(), override(top)).equals(answer.hash())) {
                throw new Refused(Reason.MOVED_ON, "the file is not what that hash named");
            }
            write(file, answer.file());
            wrote = true;
            final DefaultProject fallback = new DefaultProject(context);
            final DefaultProject.Entry entry =
                    fallback.add(
                            top.toString(),
                            answer.repository(),
                            top.toString(),
                            FirstStart.origin(context, top));
            final Path projectFile = fallback.file();
            final Repository repository =
                    Objects.requireNonNull(
                            context.projectReader().read(projectFile).repository(entry.name()),
                            "the default project holds the checkout just added");
            final RepositoryOwnSettings.Found found =
                    Objects.requireNonNull(
                            RepositoryOwnSettings.of(context, projectFile, repository),
                            "the draft just written is a repository's own settings");
            // Read after the settings: a file changed meanwhile names another hash.
            moved =
                    !repositoryHash(Files.readString(file, StandardCharsets.UTF_8), override(top))
                            .equals(answer.hash());
            if (!moved) {
                new RepositoryAllowance(context).allow(entry.name(), found.asked());
                return;
            }
        } catch (IOException | DefaultProject.Refused | RuntimeException ex) {
            if (wrote) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException cleanup) {
                    ex.addSuppressed(cleanup);
                }
            }
            throw new Refused(Reason.NOT_WRITTEN, "cannot keep it: " + printable(ex.toString()));
        }
        // A file changed meanwhile: the draft is taken back, so the next start asks again.
        try {
            Files.deleteIfExists(file);
        } catch (IOException cleanup) {
            final Refused refused =
                    new Refused(Reason.MOVED_ON, "the file is not what that hash named");
            refused.addSuppressed(cleanup);
            throw refused;
        }
        throw new Refused(Reason.MOVED_ON, "the file is not what that hash named");
    }

    /** Answers without detection; the launch still checks an existing file's allowance. */
    Answer knownRepository(final Path file, final Path top, final String origin) {
        String hash = "";
        try {
            if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && Files.size(file) <= 1024 * 1024) {
                hash = ProjectApprovals.hash(top, List.of(REPOSITORY_FILE));
            }
        } catch (IOException ex) {
            // The launch reports an unreadable repository file; a look approves nothing here.
        }
        return new Answer(
                Outcome.KNOWN,
                List.of(),
                List.of(),
                List.of(),
                "",
                DefaultProject.NAME,
                hash,
                repositoryName(top),
                file,
                null,
                List.of(),
                null,
                CheckoutProject.upstream(origin, top));
    }

    /** Keeps the draft and its allowance under the name a default start gives the checkout. */
    String repositoryName(final Path top) {
        return new DefaultNames(context.paths().xdg().state()).nameFor(top.toString());
    }

    /**
     * A person's own file in a checkout: its text, its image's lines, and whether they are read
     * from a run file, so not already in its text.
     */
    record OwnFile(String text, String snippet, boolean fromFile) {}

    /** Reads a checkout's {@code .porelo.yml} as a start would; {@code null} when there is none. */
    static @Nullable OwnFile override(final Path top) throws IOException {
        final Path file = top.resolve(OVERRIDE_FILE);
        if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) > 1024 * 1024) {
            throw new IOException("it is a link, not a file, or larger than 1 MiB");
        }
        final String text = Files.readString(file, StandardCharsets.UTF_8);
        final org.fuin.porelo.core.project.SnippetFiles beside =
                org.fuin.porelo.core.project.SnippetFiles.beside(file);
        final boolean[] fromFile = {false};
        final String snippet =
                org.fuin.porelo.core.project.file.RepositoryImageReader.readBesideSettings(
                                text,
                                OVERRIDE_FILE,
                                (named, origin) -> {
                                    fromFile[0] = true;
                                    return beside.read(named, origin);
                                })
                        .snippet();
        return new OwnFile(text, snippet == null ? "" : snippet, fromFile[0]);
    }

    /**
     * The hash a yes to a new repository file names: the file, and a person's own file beside it
     * with the lines its image reads, which the same yes allows. Without one, a single file's hash.
     */
    static String repositoryHash(final String text, final @Nullable OwnFile override) {
        if (override == null) {
            return hash(REPOSITORY_FILE, text);
        }
        return hash(
                REPOSITORY_FILE,
                text,
                OVERRIDE_FILE,
                override.text(),
                OVERRIDE_FILE + " lines",
                override.snippet());
    }

    /** Never over what is there, and never through a link. */
    private static void write(final Path file, final String text) throws IOException, Refused {
        try {
            Files.writeString(
                    file,
                    text,
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
        } catch (java.nio.file.FileAlreadyExistsException ex) {
            throw new Refused(
                    Reason.MOVED_ON, "a " + file.getFileName() + " appeared since it was read");
        }
    }

    /** Keeps the detected settings while leaving project identity and membership to the project. */
    static String repositoryDraft(final String text) {
        final var project =
                org.fuin.porelo.core.project.file.ProjectFileReader.read(
                        new java.io.StringReader(text), "the detected draft", null);
        final String written =
                org.fuin.porelo.core.project.file.ProjectFileWriter.entry(
                        new org.fuin.porelo.core.project.file.ProjectFile(
                                null,
                                project.image(),
                                project.build(),
                                project.egress(),
                                project.limits(),
                                project.mail(),
                                project.builds(),
                                project.parameters(),
                                project.branch(),
                                project.credentials(),
                                Map.of(),
                                project.baseBranch(),
                                null,
                                Map.of(),
                                // The repositories the build tools reach and each adapter's block
                                // go with the egress hosts: without them the start asks no
                                // adapter, and the task holds no settings file.
                                project.toolRepositories(),
                                project.extensions(),
                                null,
                                null,
                                null,
                                null,
                                Map.of(),
                                Map.of(),
                                project.containers()));
        org.fuin.porelo.core.project.file.RepositoryFileReader.readBesideSettings(
                new java.io.StringReader(written), REPOSITORY_FILE, null);
        return written;
    }
}
