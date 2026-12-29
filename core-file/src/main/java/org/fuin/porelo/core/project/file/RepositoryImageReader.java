package org.fuin.porelo.core.project.file;

import java.io.StringReader;
import org.fuin.porelo.core.project.ImageSource;
import org.fuin.porelo.core.project.SnippetFiles;

/**
 * Reads a repository's {@code porelo.yml} or {@code .porelo.yml} as one source of a task's image.
 *
 * <p><strong>Only {@code image}</strong>, and {@code view} beside it where {@link #readBesideView}
 * says so. Egress, limits, the class and every other rule a task runs under stay the project's: a
 * repository that could name them would widen what its own tasks may do. {@link
 * RepositoryFileReader} refuses each such key by its name, never ignores it, so a file that tried
 * is not mistaken for one that was applied.
 */
public final class RepositoryImageReader {

    private RepositoryImageReader() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads one file.
     *
     * @param text The file's content.
     * @param origin Which file it is, as the start names it.
     * @param files Where its {@code run_file} is read from.
     * @return What it says.
     * @throws org.fuin.porelo.core.project.ProjectException If it is not YAML or anything in it is
     *     wrong.
     */
    public static ImageSource read(String text, String origin, SnippetFiles files) {
        return image(
                RepositoryFileReader.read(new StringReader(text), origin, files), origin, files);
    }

    /**
     * Reads the image of a file that may ask for a view beside it and set nothing else; {@link
     * RepositorySettings#view} says what it makes of the view.
     *
     * @param text The file's content.
     * @param origin Which file it is, as the start names it.
     * @param files Where its {@code run_file} is read from.
     * @return What it says of the image.
     * @throws org.fuin.porelo.core.project.ProjectException If it is not YAML or anything in it is
     *     wrong.
     */
    public static ImageSource readBesideView(String text, String origin, SnippetFiles files) {
        return image(
                RepositoryFileReader.readBesideView(new StringReader(text), origin, files),
                origin,
                files);
    }

    /**
     * Reads the image of a file that may add other settings beside it, as a repository's file in
     * the default project does; those are read where they are merged and allowed.
     *
     * @param text The file's content.
     * @param origin Which file it is, as the start names it.
     * @param files Where its {@code run_file} is read from.
     * @return What it says of the image.
     * @throws org.fuin.porelo.core.project.ProjectException If it is not YAML, holds a key no
     *     project file does, or its image is wrong.
     */
    public static ImageSource readBesideSettings(String text, String origin, SnippetFiles files) {
        return image(
                RepositoryFileReader.readBesideSettings(new StringReader(text), origin, files),
                origin,
                files);
    }

    private static ImageSource image(
            final RepositoryFile file, final String origin, final SnippetFiles files) {
        final Image image = file.image();
        if (image == null) {
            // Settings beside no image: the project's image stands as it is.
            return new ImageSource(null, null, java.util.Map.of(), origin);
        }
        final String runFile = image.runFile();
        final String run = runFile == null ? image.run() : files.read(runFile, origin);
        return new ImageSource(image.from(), run, image.env(), origin);
    }
}
