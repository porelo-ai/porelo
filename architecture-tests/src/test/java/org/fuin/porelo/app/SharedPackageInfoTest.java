package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Holds every package-info of a package several modules share to the same annotations. Harm: the
 * class path serves the copy of whichever jar comes first, so a package annotation in one copy, a
 * nullness default for instance, holds or not by the order of the jars.
 */
class SharedPackageInfoTest {

    private static final Pattern PACKAGE =
            Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    private static final Pattern ANNOTATION = Pattern.compile("^\\s*(@[\\w.]+(?:\\(.*\\))?)\\s*$");

    @Test
    void everyCopyOfASharedPackagesInfoDeclaresTheSameAnnotations() throws IOException {
        final Map<String, Map<Path, List<String>>> packages = new TreeMap<>();
        final Path root = RepositoryFiles.root();
        for (final Path file : RepositoryFiles.of(root)) {
            if (file.getFileName().toString().equals("package-info.java")
                    && file.toString().contains("/src/main/java/")) {
                final String text = Files.readString(file);
                packages.computeIfAbsent(name(text, file), any -> new TreeMap<>())
                        .put(root.relativize(file), annotations(text));
            }
        }
        assertThat(packages.get("org.fuin.porelo.wire"))
                .as("wire's package lies in several modules")
                .hasSizeGreaterThan(1);
        packages.forEach(
                (name, copies) ->
                        assertThat(copies.values().stream().distinct().toList())
                                .as("annotations of %s's package-info in %s", name, copies)
                                .hasSizeLessThanOrEqualTo(1));
    }

    @Test
    void aCopyWithAnotherAnnotationIsFound() {
        final List<String> plain = annotations("@NullMarked\npackage org.fuin.porelo.wire;\n");
        final List<String> other =
                annotations("@NullMarked\n@Deprecated\npackage org.fuin.porelo.wire;\n");
        assertThat(plain).as("annotations read").containsExactly("@NullMarked");
        assertThat(other).as("a second annotation is read").isNotEqualTo(plain);
        assertThatThrownBy(() -> name("/** no package line */", Path.of("planted")))
                .isInstanceOf(IllegalStateException.class);
    }

    private static String name(final String text, final Path file) {
        final Matcher matcher = PACKAGE.matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("No package line in " + file);
        }
        return matcher.group(1);
    }

    /** The annotation lines before the package line, in order. */
    private static List<String> annotations(final String text) {
        final Matcher matcher = PACKAGE.matcher(text);
        final String head = matcher.find() ? text.substring(0, matcher.start()) : text;
        return head.lines()
                .map(ANNOTATION::matcher)
                .filter(Matcher::matches)
                .map(found -> found.group(1))
                .toList();
    }
}
