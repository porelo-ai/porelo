package org.fuin.porelo.core.project.file;

import java.io.Reader;
import java.nio.file.Path;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SnippetFiles;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.nodes.Node;

/**
 * Reads a repository's {@code porelo.yml} or {@code .porelo.yml} into a {@link RepositoryFile},
 * refusing it whole when anything in it is wrong: every fault at once, each with its line and key.
 */
public final class RepositoryFileReader {

    private RepositoryFileReader() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads a repository's file, its {@code run_file} from beside it.
     *
     * @param file The file.
     * @return The model, checked.
     * @throws ProjectFileException If anything in it is wrong.
     * @throws ProjectException If it cannot be read or is not YAML.
     */
    public static RepositoryFile read(final Path file) {
        return ProjectFileReader.read(
                file,
                (reader, origin) -> read(reader, origin, SnippetFiles.beside(Path.of(origin))));
    }

    /**
     * Reads a repository's file.
     *
     * @param reader The file's content.
     * @param origin The file, for messages.
     * @param snippets Where a {@code run_file} is read from to be checked, or {@code null} to check
     *     only how it is named.
     * @return The model, checked.
     * @throws ProjectFileException If anything in it is wrong.
     * @throws ProjectException If it is not YAML.
     */
    public static RepositoryFile read(
            final Reader reader, final String origin, final @Nullable SnippetFiles snippets) {
        return read(reader, origin, snippets, Sections.REPOSITORY);
    }

    /**
     * Reads a repository's file that may ask for a view beside its image and set nothing else, as
     * one in a project written on this machine does.
     *
     * @param reader The file's content.
     * @param origin The file, for messages.
     * @param snippets Where a {@code run_file} is read from to be checked, or {@code null} to check
     *     only how it is named.
     * @return The model, checked; it holds an image, a view or both.
     * @throws ProjectFileException If anything in it is wrong.
     * @throws ProjectException If it is not YAML.
     */
    public static RepositoryFile readBesideView(
            final Reader reader, final String origin, final @Nullable SnippetFiles snippets) {
        return read(reader, origin, snippets, Sections.REPOSITORY_VIEW);
    }

    /**
     * Reads a repository's file that may add settings beside its image, as one in the default
     * project does: only its image is read here, the rest is judged where it is merged.
     *
     * @param reader The file's content.
     * @param origin The file, for messages.
     * @param snippets Where a {@code run_file} is read from to be checked, or {@code null} to check
     *     only how it is named.
     * @return The model, its image checked.
     * @throws ProjectFileException If a key is no project file's or the image is wrong.
     * @throws ProjectException If it is not YAML.
     */
    public static RepositoryFile readBesideSettings(
            final Reader reader, final String origin, final @Nullable SnippetFiles snippets) {
        return read(reader, origin, snippets, Sections.REPOSITORY_SETTINGS);
    }

    private static RepositoryFile read(
            final Reader reader,
            final String origin,
            final @Nullable SnippetFiles snippets,
            final Sections sections) {
        final Binding binding = new Binding(origin, sections);
        final Node root = ProjectFileReader.root(reader, origin);
        final RepositoryFile file = FileBinder.repository(binding, root);
        ProjectFileReader.refuse(binding);
        // A file may do no more than take the project's view away, which binds to no view.
        final boolean imageRequired =
                sections == Sections.REPOSITORY
                        || sections == Sections.REPOSITORY_VIEW
                                && !RepositorySettings.namesView(root);
        ProjectFileCheck.check(file, snippets, imageRequired).forEach(binding::fault);
        ProjectFileReader.refuse(binding);
        return file;
    }
}
