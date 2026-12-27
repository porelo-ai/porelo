package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Finds every class of a shared module that fewer than two areas use: such a class belongs in the
 * one area that uses it, or in the command line when no area does.
 *
 * <p>A source scan of the main code, not of class files: a compile-time constant is inlined into
 * the bytecode of its user and would look unused there. A file uses a class when its code, without
 * comments, names it by import, by static import or by its fully qualified name, or names it by its
 * simple name below a wildcard import of its package. The areas are the area modules; for a class
 * of a lower shared module, each shared module above it counts as an area too. A class of the same
 * module counts as no area, and neither do the command line nor the daemon, which reach every area.
 *
 * <p>Every class found today is a frozen exception, named by module and class; the list is bounded
 * at today's size, so it only shrinks, and an entry two areas now use fails as stale. The scan
 * writes the usage table of every class to {@code target/shared-class-usage.tsv}.
 */
class SharedClassUsersTest {

    private static final String MAIN = "/src/main/java/";

    private static final String APPS = "org.fuin.porelo.app.";

    private static final Pattern IMPORT_OR_PACKAGE =
            Pattern.compile("(?m)^\\s*(import|package)\\s.*$");

    /** The shared modules, lowest first: every module above a class's own counts as its area. */
    private static final List<Module> SHARED =
            List.of(
                    Module.app("app-account", "account"),
                    Module.app("app-kernel", "kernel"),
                    Module.app("app-cli", "cli"),
                    Module.app("app-signing", "signing"),
                    Module.app("app-mailbox", "mailbox"),
                    Module.app("app-base", "base"),
                    Module.app("app-task-state", "taskstate"),
                    Module.app("app-model", "model"));

    /** The area modules. */
    private static final List<Module> AREAS =
            List.of(
                    Module.app("app-agents", "agents"),
                    Module.app("app-certify", "certify"),
                    Module.app("app-egress", "egress"),
                    Module.app("app-export", "export"),
                    Module.app("app-gate", "gate"),
                    Module.app("app-identity", "identity"),
                    Module.app("app-messaging", "messaging"),
                    Module.app("app-organization", "organization"),
                    Module.app("app-project", "project"),
                    Module.app("app-task", "task"),
                    Module.app("app-vault", "vault"),
                    Module.app("app-test-support", "testsupport"));

    /** Today's size of the frozen list, which it may only fall below. */
    private static final int FROZEN_BOUND = 77;

    /** The classes fewer than two areas use today, by module: they only go. */
    private static final Set<String> FROZEN =
            Stream.of(
                            frozen(
                                    "app-account",
                                    "AdapterDone",
                                    "CredentialAccounts",
                                    "CredentialRecords",
                                    "CredentialRenewal",
                                    // The client uses it and app-model extends it; neither is an
                                    // area.
                                    "CredentialStoring",
                                    "EcosystemLookup",
                                    "ForgeIdentity",
                                    "HostVaultAccess",
                                    // Asked by one area; apart from GivenToken, so that
                                    // a test names programs of its own.
                                    "KeePassXcPrograms",
                                    // Two classes of app-account itself use it too.
                                    "OfferedCredentials",
                                    "ProjectPaths",
                                    "TerminalPrograms",
                                    "UnattendedGit",
                                    "VaultCache",
                                    "VaultMemory",
                                    "VaultOpening",
                                    "VaultPaths",
                                    "VaultPrompt",
                                    // app-account itself and the daemon use it; neither is an area.
                                    "VaultReading"),
                            frozen(
                                    "app-kernel",
                                    "AgentPaths",
                                    "EgressPaths",
                                    "GatePaths",
                                    "LentEntry",
                                    "MessagingPaths"),
                            frozen(
                                    "app-cli",
                                    "PoreloVersion",
                                    "SettingsCommand",
                                    // The client answers it too, and is no area.
                                    "VaultCredentialCommand"),
                            frozen(
                                    "app-mailbox",
                                    "FilterContracts",
                                    "Mailboxes",
                                    "MessageFile",
                                    "TransportContracts"),
                            frozen("app-signing", "AllowedSigner", "HostKey"),
                            frozen("app-base", "HostVaultOwner", "RefusedContext", "VaultSession"),
                            frozen(
                                    "app-task-state",
                                    "ClaimFile",
                                    "ReservationQueries",
                                    "StartSpec",
                                    "StateScan"),
                            frozen(
                                    "app-model",
                                    "AgentEnding",
                                    "AgentWaiting",
                                    "CheckoutProject",
                                    "CredentialIds",
                                    "CredentialLifetime",
                                    "HostCentralStateCommand",
                                    "HostForgeAddress",
                                    "HostPullRequestReader",
                                    "HostPullRequests",
                                    "HostReviewHeads",
                                    "HostReview",
                                    "HostReviews",
                                    "ImageChoice",
                                    "LoginCredentials",
                                    "MirrorFile",
                                    "MirrorTree",
                                    "NeedMaps",
                                    "NoAgent",
                                    "OldForgeEntries",
                                    "ProjectApprovals",
                                    "ProjectGrant",
                                    "ProjectRepositorySummary",
                                    "ProjectRows",
                                    "ProjectUsage",
                                    "PushCredentialHelp",
                                    "PushRefused",
                                    "Readiness",
                                    "RepositorySettingsSignature",
                                    "RepositorySettingsText",
                                    "ResolvedLimits",
                                    "Rest",
                                    "RunLimit",
                                    "Shown",
                                    "StartStepFile",
                                    "ToolsDraft",
                                    "UpstreamRecords",
                                    "VaultGitCredentials"))
                    .flatMap(Set::stream)
                    .collect(Collectors.toUnmodifiableSet());

    /** A class that many areas use, which the scan must find with its users. */
    private static final String KNOWN_SHARED = "app-base PoreloContext";

    @Test
    void everySharedClassButTheFrozenOnesIsUsedByTwoAreas() throws IOException {
        final Map<String, Usage> usage = RepositoryUsage.USAGE;
        write(usage);

        assertThat(FrozenList.differences(lone(usage), FROZEN, unlisted(), stale()))
                .as(
                        "the shared classes fewer than two areas use that the frozen list does not"
                                + " name, and the frozen ones two areas now use")
                .isEmpty();
    }

    @Test
    void theFrozenListOnlyShrinks() {
        holdsAtMost(FROZEN, FROZEN_BOUND);
    }

    @Test
    void aFrozenListAboveItsBoundFails() {
        final Set<String> more = new TreeSet<>(FROZEN);
        more.add("app-base Planted");

        assertThatThrownBy(() -> holdsAtMost(more, FROZEN_BOUND))
                .as("the frozen list with one entry more")
                .hasMessageContaining("the frozen list only shrinks");
    }

    @Test
    void theScanFindsAClassManyAreasUse() {
        final Usage known = RepositoryUsage.USAGE.get(KNOWN_SHARED);

        assertThat(known).as("the usage of %s", KNOWN_SHARED).isNotNull();
        assertThat(known.areas())
                .as("the areas that use %s", KNOWN_SHARED)
                .contains("app-model", "app-task", "app-vault", "app-gate");
    }

    @Test
    void aFrozenEntryTwoAreasUseFailsAsStale() {
        final Map<String, Usage> usage = RepositoryUsage.USAGE;
        final Set<String> frozen = new TreeSet<>(FROZEN);
        frozen.add(KNOWN_SHARED);

        assertThat(FrozenList.differences(lone(usage), frozen, unlisted(), stale()))
                .as("the differences with a class many areas use on the frozen list")
                .containsExactly(KNOWN_SHARED + " " + stale());
    }

    @Test
    void aSharedClassOneAreaAloneUsesIsFound() {
        final Path planted = RepositoryFiles.root().resolve("architecture-tests/src/test/java/");
        final Module base = new Module("planted-base", planted, APPS + "base");
        final Module task = new Module("planted-task", planted, APPS + "task");

        final Map<String, Usage> usage = scan(planted, List.of(base), List.of(task));

        assertThat(usage)
                .as("the usage of the planted shared class")
                .extractingByKey("planted-base PlantedLoneShared")
                .extracting(Usage::areas)
                .isEqualTo(Set.of("planted-task"));
        assertThat(FrozenList.differences(lone(usage), FROZEN, unlisted(), stale()))
                .as("the planted class one area alone uses, against the frozen list")
                .contains("planted-base PlantedLoneShared " + unlisted());
    }

    @Test
    void aWildcardImportUsesAClassByItsSimpleName() {
        final Module shared = Module.app("app-base", "base");

        assertThat(
                        uses(
                                "package x;\nimport org.fuin.porelo.app.base.*;\n"
                                        + "class A { Lone age; }\n",
                                shared,
                                "Lone"))
                .as("a simple name below a wildcard import")
                .isTrue();
        assertThat(
                        uses(
                                JavaSource.withoutComments(
                                        "package x;\nimport org.fuin.porelo.app.base.*;\n"
                                                + "class A { // Lone\n Lones lones; }\n"),
                                shared,
                                "Lone"))
                .as("a longer name and a comment below a wildcard import")
                .isFalse();
        assertThat(
                        uses(
                                "package x;\nclass A { int f = org.fuin.porelo.app.base.Lone.MAX; }\n",
                                shared,
                                "Lone"))
                .as("a fully qualified name")
                .isTrue();
        assertThat(uses("package x;\nimport org.fuin.porelo.app.base.LonePaths;\n", shared, "Lone"))
                .as("an import of a class whose name starts with the name")
                .isFalse();
        assertThat(
                        uses(
                                "package x;\nclass A { org.fuin.porelo.app.base.@Nullable Lone a; }\n",
                                shared,
                                "Lone"))
                .as("a fully qualified name with a type annotation")
                .isTrue();
        assertThat(
                        uses(
                                "package x;\nclass A { org.fuin.porelo.app.base."
                                        + "@org.jspecify.annotations.Nullable Lone a; }\n",
                                shared,
                                "Lone"))
                .as("a fully qualified name with a qualified type annotation")
                .isTrue();
    }

    @Test
    void aSubpackageOfAScannedPackageIsRefused(@TempDir final Path root) throws IOException {
        final Module module = new Module("planted", root, APPS + "base");
        final Path folder = module.folder(root);
        Files.createDirectories(folder.resolve("inner"));
        Files.writeString(folder.resolve("Kept.java"), "package org.fuin.porelo.app.base;\n");
        Files.writeString(
                folder.resolve("inner/Skipped.java"), "package org.fuin.porelo.app.base.inner;\n");

        assertThatThrownBy(() -> sources(root, module))
                .as("the sources of a package with a subpackage")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inner");
    }

    @Test
    void aFullyQualifiedNameWithSeveralTypeAnnotationsUsesTheClass() {
        final Module shared = Module.app("app-base", "base");

        assertThat(
                        uses(
                                "package x;\nclass A { org.fuin.porelo.app.base."
                                        + "@Nullable@a.b.Ann Lone a; }\n",
                                shared,
                                "Lone"))
                .as("a fully qualified name with adjacent type annotations")
                .isTrue();
    }

    @Test
    void aFullyQualifiedNameWithAUnicodeTypeAnnotationUsesTheClass() {
        final Module shared = Module.app("app-base", "base");

        assertThat(
                        uses(
                                "package x;\nclass A { org.fuin.porelo.app.base.@Prüfung Lone a; }\n",
                                shared,
                                "Lone"))
                .as("a fully qualified name with a Unicode type annotation")
                .isTrue();
    }

    private static Set<String> frozen(final String module, final String... classes) {
        return Stream.of(classes)
                .map(name -> module + " " + name)
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String unlisted() {
        return "is used by fewer than two areas: move it into the one that uses it, or into the"
                + " command line when none does";
    }

    private static String stale() {
        return "is frozen, but two areas use it now: take it off the frozen list";
    }

    private static void holdsAtMost(final Collection<String> list, final int bound) {
        if (list.size() > bound) {
            throw new AssertionError(
                    "the frozen list only shrinks: it holds "
                            + list.size()
                            + " entries, more than its bound of "
                            + bound);
        }
    }

    /** The classes fewer than two areas use. */
    private static Set<String> lone(final Map<String, Usage> usage) {
        return usage.values().stream()
                .filter(entry -> entry.areas().size() < 2)
                .map(Usage::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /**
     * Reads every class of the shared modules and the areas whose main code uses it.
     *
     * @param root Where each module's path is resolved.
     * @param shared The shared modules, lowest first.
     * @param areas The area modules.
     * @return Each class's usage, by its module and simple name.
     */
    private static Map<String, Usage> scan(
            final Path root, final List<Module> shared, final List<Module> areas) {
        final Map<Module, Map<String, String>> code = new TreeMap<>();
        for (final Module module : shared) {
            code.put(module, sources(root, module));
        }
        for (final Module module : areas) {
            code.put(module, sources(root, module));
        }
        final Map<String, Usage> usage = new TreeMap<>();
        for (int at = 0; at < shared.size(); at++) {
            final Module module = shared.get(at);
            final Pattern wildcard = wildcard(module);
            final List<Module> users = new ArrayList<>(areas);
            users.addAll(shared.subList(at + 1, shared.size()));
            for (final Map.Entry<String, String> file : code.get(module).entrySet()) {
                final String name = file.getKey();
                final Pattern simple = Pattern.compile("\\b" + name + "\\b");
                final Predicate<String> uses = uses(module, name, wildcard, simple);
                final Set<String> using = new TreeSet<>();
                for (final Module user : users) {
                    if (code.get(user).values().stream().anyMatch(uses)) {
                        using.add(user.name());
                    }
                }
                final Set<String> siblings = new TreeSet<>();
                for (final Map.Entry<String, String> other : code.get(module).entrySet()) {
                    if (!other.getKey().equals(name) && simple.matcher(other.getValue()).find()) {
                        siblings.add(other.getKey());
                    }
                }
                final String key = module.name() + " " + name;
                usage.put(key, new Usage(key, lines(file.getValue()), using, siblings));
            }
        }
        return usage;
    }

    /** Whether a source file's code names the class of the shared module. */
    private static boolean uses(final String code, final Module shared, final String name) {
        return uses(shared, name, wildcard(shared), Pattern.compile("\\b" + name + "\\b"))
                .test(code);
    }

    private static Pattern wildcard(final Module shared) {
        return Pattern.compile(
                "(?m)^\\s*import\\s+" + Pattern.quote(shared.pkg() + ".") + "\\*\\s*;");
    }

    /** Keeps pattern compilation out of the per-source checks. */
    private static Predicate<String> uses(
            final Module shared, final String name, final Pattern wildcard, final Pattern simple) {
        final Pattern qualified =
                Pattern.compile(
                        "\\b"
                                + Pattern.quote(shared.pkg() + ".")
                                + "(?:@[\\p{javaJavaIdentifierPart}.]+(?=\\s|@)\\s*)*"
                                + name
                                + "\\b");
        return code ->
                qualified.matcher(code).find()
                        || wildcard.matcher(code).find()
                                && simple.matcher(IMPORT_OR_PACKAGE.matcher(code).replaceAll(""))
                                        .find();
    }

    /** A module's main sources directly in its package, by simple name, without comments. */
    private static Map<String, String> sources(final Path root, final Module module) {
        final Path folder = module.folder(root);
        final Map<String, String> sources = new TreeMap<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (final Path file : files.toList()) {
                if (Files.isDirectory(file)) {
                    throw new IllegalStateException("subpackage found in " + file);
                }
                if (!file.toString().endsWith(".java")) {
                    continue;
                }
                final String name = file.getFileName().toString().replace(".java", "");
                if (!name.equals("package-info")) {
                    sources.put(
                            name,
                            JavaSource.withoutComments(
                                    Files.readString(file, StandardCharsets.UTF_8)));
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException("cannot read " + folder, e);
        }
        if (sources.isEmpty()) {
            throw new IllegalStateException("no class found in " + folder);
        }
        return sources;
    }

    /** The code lines: neither blank nor a comment, an import or the package line. */
    private static int lines(final String code) {
        return (int)
                code.lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .filter(line -> !line.startsWith("import ") && !line.startsWith("package "))
                        .count();
    }

    private static void write(final Map<String, Usage> usage) throws IOException {
        final Path table = Path.of("target", "shared-class-usage.tsv");
        Files.createDirectories(table.getParent());
        final List<String> rows = new ArrayList<>();
        rows.add("class\tlines\tareas\tusing classes of its own module");
        for (final Usage entry : usage.values()) {
            rows.add(
                    entry.name()
                            + "\t"
                            + entry.lines()
                            + "\t"
                            + String.join(",", entry.areas())
                            + "\t"
                            + String.join(",", entry.siblings()));
        }
        Files.write(table, rows, StandardCharsets.UTF_8);
    }

    /**
     * A module whose classes the scan reads.
     *
     * @param name The module's name, as the frozen list and the table say it.
     * @param root The source root its package lies below.
     * @param pkg The package of its classes.
     */
    private record Module(String name, Path root, String pkg) implements Comparable<Module> {

        static Module app(final String directory, final String pkg) {
            return new Module(directory, Path.of("apps", directory + MAIN), APPS + pkg);
        }

        Path folder(final Path base) {
            return base.resolve(root).resolve(pkg.replace('.', '/'));
        }

        @Override
        public int compareTo(final Module other) {
            return name.compareTo(other.name);
        }
    }

    /**
     * One class's usage.
     *
     * @param name Its module and simple name.
     * @param lines Its code lines.
     * @param areas The areas whose main code uses it.
     * @param siblings The classes of its own module that name it.
     */
    private record Usage(String name, int lines, Set<String> areas, Set<String> siblings) {}

    /** Shares one repository scan without running it for the small source-scan tests. */
    private static final class RepositoryUsage {

        private static final Map<String, Usage> USAGE = scan(RepositoryFiles.root(), SHARED, AREAS);
    }
}
