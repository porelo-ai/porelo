package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Tests that the tests a run of the touched modules leaves out still run in the whole suite, and
 * that every test CI does not run is a probe the profile {@code probes} selects.
 *
 * <p>The root pom's surefire configuration excludes the tests tagged {@code slow}, and the profile
 * {@code whole} runs them again. Should the profile stop clearing the exclusion, those tests would
 * run nowhere and every build would stay green. A test switched on by a property of its own instead
 * would run nowhere either, without anything saying so.
 */
class WholeSuiteProfileTest {

    private static final Path ROOT = Path.of("..");

    private static final String SLOW = "slow";

    /**
     * The tag of the tests that need what neither a hand-over's machine nor CI has: left out by the
     * profile too, and taken in only by the profile {@link #PROBES}.
     */
    private static final String PROBE = "probe";

    private static final String PROBES = "probes";

    /**
     * A test's own switch: a boolean property read as one, or a JUnit condition on a property or a
     * variable. A property read as data, such as a probe's listener address, is not one.
     */
    private static final Pattern SWITCH =
            Pattern.compile(
                    "Boolean\\.getBoolean\\("
                            + "|\\b(?:Enabled|Disabled)If(?:SystemProperty|EnvironmentVariable)\\b");

    /** A {@code -P} list of profiles, as a command line names it. */
    private static final Pattern PROFILES =
            Pattern.compile("(?:-P|--activate-profiles(?:=|\\s+))\\s*['\"]?([\\w,.!-]+)");

    /** Where one command ends and the next begins on a line. */
    private static final Pattern COMMANDS = Pattern.compile("\\R|;|&&|\\|\\|?");

    /**
     * The tag of the tests that drive a process into its memory limit: left out by the profile too,
     * and taken in only where a run sets the property to none.
     */
    private static final String MEMORY_LIMIT = "memory-limit";

    private static final String PROFILE = "whole";

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^}]+)}");

    /**
     * The tag on the class itself, not on one method, nor in a comment: only annotations between.
     */
    private static final Pattern SLOW_TAG = classTag(SLOW);

    private static final Pattern PROBE_TAG = classTag(PROBE);

    private static Pattern classTag(final String tag) {
        return Pattern.compile(
                "(?m)^@Tag\\(\""
                        + tag
                        + "\"\\)\\s*\\n(?:@[^\\n]*\\n)*(?:public\\s+|final\\s+)*class\\s");
    }

    private static Element pom() throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder()
                .parse(ROOT.resolve("pom.xml").toFile())
                .getDocumentElement();
    }

    private static List<Element> children(final Element parent, final String name) {
        final List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(name)) {
                found.add(element);
            }
        }
        return found;
    }

    private static Optional<Element> child(final Element parent, final String... path) {
        Optional<Element> at = Optional.of(parent);
        for (final String name : path) {
            at = at.flatMap(element -> children(element, name).stream().findFirst());
        }
        return at;
    }

    private static Map<String, String> properties(final Element owner) {
        final Map<String, String> found = new HashMap<>();
        child(owner, "properties")
                .ifPresent(
                        properties -> {
                            for (Node node = properties.getFirstChild();
                                    node != null;
                                    node = node.getNextSibling()) {
                                if (node instanceof Element element) {
                                    found.put(
                                            element.getTagName(), element.getTextContent().strip());
                                }
                            }
                        });
        return found;
    }

    /** The surefire configuration every module inherits, from the root's plugin management. */
    private static Element surefire(final Element pom) {
        return child(pom, "build", "pluginManagement", "plugins").stream()
                .flatMap(plugins -> children(plugins, "plugin").stream())
                .filter(
                        plugin ->
                                child(plugin, "artifactId")
                                        .map(id -> id.getTextContent().strip())
                                        .filter("maven-surefire-plugin"::equals)
                                        .isPresent())
                .findFirst()
                .flatMap(plugin -> child(plugin, "configuration"))
                .orElseThrow(
                        () -> new AssertionError("the root pom manages no surefire configuration"));
    }

    private static Optional<Element> profile(final Element pom, final String id) {
        return child(pom, "profiles").stream()
                .flatMap(profiles -> children(profiles, "profile").stream())
                .filter(
                        profile ->
                                child(profile, "id")
                                        .map(element -> element.getTextContent().strip())
                                        .filter(id::equals)
                                        .isPresent())
                .findFirst();
    }

    /**
     * The tags surefire leaves out with these properties, its expression resolved as Maven does.
     */
    private static Set<String> excluded(
            final Element surefire, final Map<String, String> properties) {
        final String expression =
                child(surefire, "excludedGroups").map(e -> e.getTextContent().strip()).orElse("");
        final Matcher matcher = PROPERTY.matcher(expression);
        final String resolved =
                matcher.replaceAll(
                        match ->
                                Matcher.quoteReplacement(
                                        properties.getOrDefault(match.group(1), match.group())));
        return Arrays.stream(resolved.split("[,|&!()\\s]+"))
                .filter(tag -> !tag.isEmpty())
                .collect(Collectors.toSet());
    }

    private static List<Path> testSources() throws IOException {
        final List<Path> sources = new ArrayList<>();
        Files.walkFileTree(
                ROOT,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            final Path directory, final BasicFileAttributes attributes) {
                        final String name = String.valueOf(directory.getFileName());
                        return !directory.equals(ROOT)
                                        && ("target".equals(name) || name.startsWith("."))
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(
                            final Path file, final BasicFileAttributes attributes) {
                        if (file.toString().contains("/src/test/java/")
                                && file.getFileName().toString().endsWith(".java")) {
                            sources.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        return sources;
    }

    private static String read(final Path path) {
        try {
            return Files.readString(path);
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Test
    void theWholeProfileRunsTheTestsARunOfTheTouchedModulesLeavesOut() throws Exception {
        final Element pom = pom();
        final Element surefire = surefire(pom);
        final Map<String, String> plain = properties(pom);

        // A guard on an empty set passes forever: first that the tag is there and left out at all.
        assertThat(
                        testSources().stream()
                                .filter(path -> SLOW_TAG.matcher(read(path)).find())
                                .map(path -> path.getFileName().toString()))
                .as("test classes tagged %s", SLOW)
                // Elsewhere a slow test would be skipped by every run without the profile, the FFM
                // check's among them.
                .containsExactlyInAnyOrder(
                        "ClientChangesTest.java",
                        "ClientChangesRefusalsTest.java",
                        "ClientChangesCredentialsTest.java",
                        "GitTreeWritesContractTest.java",
                        "GitTreeWritesTest.java",
                        "GitTreeStoreTest.java",
                        "ReviewTimingTest.java");
        assertThat(excluded(surefire, plain))
                .as("the tags a build without -P%s leaves out", PROFILE)
                .containsExactlyInAnyOrder(SLOW, PROBE, MEMORY_LIMIT);

        final Element whole =
                profile(pom, PROFILE)
                        .orElseThrow(
                                () -> new AssertionError("the root pom has no profile " + PROFILE));
        final Map<String, String> withWhole = new HashMap<>(plain);
        withWhole.putAll(properties(whole));
        assertThat(excluded(surefire, withWhole))
                .as("the tags a build with -P%s leaves out", PROFILE)
                .containsExactlyInAnyOrder(PROBE, MEMORY_LIMIT);
        assertThat(child(whole, "build"))
                .as("a surefire configuration of the profile's own, which this test does not read")
                .isEmpty();
    }

    @Test
    void everyTestCiDoesNotRunIsAProbeTheProbesProfileSelects() throws Exception {
        final Element pom = pom();
        final Element surefire = surefire(pom);

        // A guard on an empty set passes forever: first that the tag is where the probes are.
        assertThat(
                        testSources().stream()
                                .filter(path -> PROBE_TAG.matcher(read(path)).find())
                                .map(path -> path.getFileName().toString()))
                .as("test classes tagged %s", PROBE)
                .containsExactlyInAnyOrder(
                        "SocketPeerOtherAccountTest.java",
                        "PinnedBinaryInContainerTest.java",
                        "TaskImageMirrorBuildTest.java",
                        "ExecWaysInContainerTest.java",
                        "TaskSessionPrivilegeTest.java",
                        "TransportFenceMachineTest.java");
        final Element probes =
                profile(pom, PROBES)
                        .orElseThrow(
                                () -> new AssertionError("the root pom has no profile " + PROBES));
        final Map<String, String> withProbes = new HashMap<>(properties(pom));
        withProbes.putAll(properties(probes));
        assertThat(excluded(surefire, withProbes))
                .as("the tags a build with -P%s leaves out", PROBES)
                .doesNotContain(PROBE);
        assertThat(description(probes))
                .as("the profile's description, which says it runs alone")
                .contains("alone");
        assertThat(child(probes, "build"))
                .as("a surefire configuration of the profile's own, which this test does not read")
                .isEmpty();

        // Only the machine suite's own test has a switch, and the kit's profile acceptance-on sets
        // it whenever a machine is named.
        assertThat(
                        testSources().stream()
                                .filter(path -> SWITCH.matcher(read(path)).find())
                                .map(path -> path.getFileName().toString()))
                .as("test classes switched on by a property or variable of their own")
                .containsExactly("MachineIT.java");
    }

    @Test
    void nothingRunsTheProbesBesideTheWholeSuite() throws IOException {
        // The same property in both: whichever comes later in the pom would decide alone.
        assertThat(both("./mvnw -Pwhole,probes test"))
                .as("the pattern finds a known combination")
                .isTrue();
        assertThat(both("./mvnw -P'tools,probes,whole' test")).isTrue();
        assertThat(both("./mvnw -Pwhole -Pprobes test")).as("two -P arguments").isTrue();
        assertThat(both("./mvnw --activate-profiles whole,probes test"))
                .as("the long option")
                .isTrue();
        assertThat(both("./mvnw --activate-profiles=probes -Pwhole test"))
                .as("the long option beside the short one")
                .isTrue();
        assertThat(both("./mvnw -Pprobes,!local-package,whole test"))
                .as("a list holding a ! entry")
                .isTrue();
        assertThat(both("./mvnw -Pprobes,!whole test")).as("whole turned off, not on").isFalse();
        assertThat(both("./mvnw -Pwhole,tools test; ./mvnw -Pprobes test"))
                .as("two runs, each with one of them")
                .isFalse();

        final List<String> combining = new ArrayList<>();
        Files.walkFileTree(
                ROOT,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(
                            final Path directory, final BasicFileAttributes attributes) {
                        final String name = String.valueOf(directory.getFileName());
                        return !directory.equals(ROOT)
                                        && ("target".equals(name)
                                                || ".git".equals(name)
                                                || ".claude".equals(name))
                                ? FileVisitResult.SKIP_SUBTREE
                                : FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(
                            final Path file, final BasicFileAttributes attributes) {
                        final String name = file.getFileName().toString();
                        if ((name.endsWith(".yml")
                                        || name.endsWith(".md")
                                        || name.endsWith(".sh")
                                        || name.endsWith(".xml")
                                        || name.equals("maven.config"))
                                && both(read(file))) {
                            combining.add(ROOT.relativize(file).toString());
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });

        assertThat(combining).as("files that run -Pwhole and -Pprobes together").isEmpty();
    }

    /**
     * Whether a text runs {@code whole} and {@code probes} together in one command, named by {@code
     * -P} or {@code --activate-profiles}, in one list or several; an entry with {@code !} turns its
     * profile off. Both set the same property, so the profile later in the pom would win and the
     * other's choice be lost.
     */
    private static boolean both(final String text) {
        for (final String command : COMMANDS.split(text)) {
            final Set<String> on = new HashSet<>();
            final Matcher lists = PROFILES.matcher(command);
            while (lists.find()) {
                for (final String named : lists.group(1).split(",")) {
                    if (!named.startsWith("!")) {
                        on.add(named);
                    }
                }
            }
            if (on.contains(PROFILE) && on.contains(PROBES)) {
                return true;
            }
        }
        return false;
    }

    /** The comments a profile carries, its description. */
    private static String description(final Element profile) {
        final StringBuilder text = new StringBuilder();
        for (Node node = profile.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeType() == Node.COMMENT_NODE) {
                text.append(node.getNodeValue());
            }
        }
        return text.toString();
    }

    @Test
    void noModuleChoosesTestsByTagOfItsOwn() throws IOException {
        // A module's own groups or excludedGroups would take the place of the root's, and the
        // profile would no longer reach it.
        final List<String> choosing;
        try (Stream<Path> paths = Files.walk(ROOT)) {
            choosing =
                    paths.filter(path -> path.getFileName().toString().equals("pom.xml"))
                            .filter(
                                    path ->
                                            !path.normalize()
                                                    .equals(ROOT.resolve("pom.xml").normalize()))
                            .filter(path -> !path.toString().contains("/target/"))
                            .filter(path -> !path.toString().contains("/.claude/"))
                            .filter(
                                    path -> {
                                        final String text = read(path);
                                        return text.contains("<groups>")
                                                || text.contains("<excludedGroups>");
                                    })
                            .map(path -> ROOT.relativize(path).toString())
                            .toList();
        }

        assertThat(choosing).as("modules that choose tests by tag themselves").isEmpty();
    }
}
