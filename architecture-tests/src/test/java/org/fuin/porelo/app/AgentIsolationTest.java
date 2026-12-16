package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps Porelo from knowing which agents exist.
 *
 * <p>The point of the agent modules is that the dependency arrow runs one way: an agent knows about
 * Porelo, Porelo does not know about agents. That is easy to state, easy to believe, and easy to
 * break by accident - so it is checked rather than trusted.
 *
 * <p>The reference implementation shows exactly how it breaks. Its {@code claude.yaml} declares
 * {@code capabilities.log_format: claude-stream-json}, the roster parses it into a typed field and
 * carries it faithfully to the code that needs it, and then that code ignores it and writes {@code
 * if effective_agent == "claude"} instead. A thirteenth agent declaring the same capability would
 * be shown as plain text, silently. These two rules are what would have caught that.
 */
class AgentIsolationTest {

    /** Package holding the agent API, which everything is allowed to depend on. */
    private static final String API = "org.fuin.porelo.agent.api";

    /** Everything under here is agent-shaped and exempt from both rules. */
    private static final String AGENTS_DIRECTORY = "agents";

    /**
     * Forbidden words, not a roster: the names of providers whose declarations are not porelo's,
     * which no string literal of porelo's product code may hold. Porelo keeps no declaration to
     * take them from, so they are listed here and searched for.
     */
    private static final List<String> PROVIDER_NAMES =
            List.of(
                    "anthropic",
                    "chatgpt",
                    "github-copilot",
                    "google-sign-in",
                    "google",
                    "openai",
                    "openrouter");

    /** What a provider's wire format looks like in code: a path or a format's own name. */
    private static final java.util.regex.Pattern WIRE_FORMAT =
            java.util.regex.Pattern.compile(
                    "chat_completions|/chat/completions|/responses|/v1/messages|generateContent|gemini",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    @Test
    void noCodeOutsideTheAgentModulesDependsOnAnAgent() {

        final JavaClasses classes = new ClassFileImporter().importPackages("org.fuin.porelo");

        final ArchRule rule =
                noClasses()
                        .that()
                        .resideOutsideOfPackage("org.fuin.porelo.agent..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("org.fuin.porelo.agent.impl..")
                        .because(
                                "an agent is discovered through the agent API, never named. Depending"
                                        + " on one"
                                        + " here would make adding the next agent a change to this module")
                        .allowEmptyShould(true);

        rule.check(classes);
    }

    @Test
    void onlyTheSpiIsVisibleOutsideTheAgentModules() {

        final JavaClasses classes = new ClassFileImporter().importPackages("org.fuin.porelo.app");

        final ArchRule rule =
                noClasses()
                        .should()
                        .dependOnClassesThat(
                                com.tngtech.archunit.base.DescribedPredicate.describe(
                                        "an agent package other than " + API,
                                        javaClass ->
                                                javaClass
                                                                .getPackageName()
                                                                .startsWith(
                                                                        "org.fuin.porelo.agent.")
                                                        && !javaClass.getPackageName().equals(API)))
                        .because(
                                "porelo-app is the composition root: it may call the agent API and must"
                                        + " not know"
                                        + " what implements it")
                        .allowEmptyShould(true);

        rule.check(classes);
    }

    @Test
    void noAgentNameAppearsAsAStringLiteralOutsideTheAgentModules() throws IOException {

        // ArchUnit reads types and members, not constant-pool literals, so this one is a source
        // scan. It is the rule that catches `if name == "claude"`, which is the failure mode that
        // no dependency rule can see.
        final Path root = RepositoryFiles.root();
        final List<String> agentNames = agentNames(root);

        if (agentNames.isEmpty()) {
            // Before the first agent exists there is nothing to find, and a scan that can never
            // fail should say so rather than pass quietly.
            assertThat(root.resolve(AGENTS_DIRECTORY)).exists();
            return;
        }

        final List<String> offences = new ArrayList<>();
        sources(root, false).stream()
                .filter(path -> !root.relativize(path).startsWith(AGENTS_DIRECTORY))
                .forEach(path -> scan(root, path, agentNames, offences));

        assertThat(offences)
                .as("agent names used as string literals outside %s/", AGENTS_DIRECTORY)
                .isEmpty();
    }

    @Test
    void theLiteralScansFindTheNamesWhereTheyMayStand() throws IOException {
        // Each scan above passes on finding nothing, so each is shown to find a name where one
        // stands by right: the agent's in its own module, the ecosystem's in its own, a provider's
        // in a test.
        final Path root = RepositoryFiles.root();
        final List<String> agentNames = agentNames(root);
        assertThat(agentNames).as("the agents defined under %s/", AGENTS_DIRECTORY).isNotEmpty();
        final List<String> providerNames = PROVIDER_NAMES;
        final List<String> found = new ArrayList<>();
        for (final Path path : sources(root, false)) {
            scan(root, path, agentNames, found);
            scan(root, path, List.of("stub-ecosystem"), found);
            scan(root, path, providerNames, found);
        }
        assertThat(found)
                .as("the names the scans find in the sources they read")
                .anyMatch(
                        line ->
                                line.startsWith(
                                        "agents/stub/src/main/java/org/fuin/porelo/agent/impl/stub/StubAgent.java:"))
                .anyMatch(
                        line ->
                                line.startsWith(
                                        "ecosystems/stub/src/main/java/org/fuin/porelo/ecosystem/stub/StubEcosystem.java:"))
                .anyMatch(
                        line ->
                                line.startsWith(
                                        "agents/api/src/test/java/org/fuin/porelo/agent/api/AgentDefinitionReaderTest.java:"));
    }

    @Test
    void theLiteralScanReadsCodeAloneAndReportsItsLine(@TempDir final Path root)
            throws IOException {
        final Path file = root.resolve("Planted.java");
        Files.writeString(
                file,
                "/**\n * Runs \"marker-agent\".\n */\nclass Planted {\n"
                        + "  /* \"marker-agent\" */ String a = \"marker-agent\";\n"
                        + "  String b = \"\"\"\n      /* no comment\n"
                        + "      \"\"\"; String c = \"marker-agent\"; // \"marker-agent\"\n}\n");
        final List<String> found = new ArrayList<>();

        scan(root, file, List.of("marker-agent"), found);

        assertThat(found)
                .as("the lines of a planted file whose code names an agent")
                .containsExactly(
                        "Planted.java:5  String a = \"marker-agent\";",
                        "Planted.java:8  \"\"\"; String c = \"marker-agent\";");
    }

    @Test
    void noProviderNameAppearsAsAStringLiteralInJava() throws IOException {

        // The same rule as for agents, for the same reason: a provider is selected by name at run
        // time, so `if (provider.equals("..."))` in Porelo would make adding the next one a change
        // to this codebase.
        //
        // Narrower than the agent rule in one way, and deliberately. That rule scans tests too,
        // because an agent has a module of its own to be exempt. A provider has no module - it is a
        // YAML file and nothing else - so a test that checks the shipped declarations has nowhere
        // to live that is exempt, and would have to describe them without naming them. That would
        // test less. Product code is where the rule has teeth, so that is what is scanned.
        //
        // Declarations themselves may name providers: an agent says which it uses by default, which
        // is data, and moving that into data is the whole point.
        final Path root = RepositoryFiles.root();
        final List<String> providerNames = PROVIDER_NAMES;

        final List<String> offences = new ArrayList<>();
        sources(root, true).forEach(path -> scan(root, path, providerNames, offences));

        assertThat(offences).as("provider names used as string literals in Java").isEmpty();
    }

    @Test
    void onlyTheEcosystemApiIsVisibleOutsideTheEcosystemModules() {
        final JavaClasses classes = new ClassFileImporter().importPackages("org.fuin.porelo");
        noClasses()
                .that()
                .resideOutsideOfPackage("org.fuin.porelo.ecosystem..")
                .should()
                .dependOnClassesThat(
                        com.tngtech.archunit.base.DescribedPredicate.describe(
                                "an ecosystem package outside its API",
                                type ->
                                        type.getPackageName()
                                                        .startsWith("org.fuin.porelo.ecosystem.")
                                                && !type.getPackageName()
                                                        .equals("org.fuin.porelo.ecosystem.api")
                                                && !type.getPackageName()
                                                        .startsWith(
                                                                "org.fuin.porelo.ecosystem.api.")))
                .because("plugins are discovered through the ecosystem API")
                .allowEmptyShould(true)
                .check(classes);
    }

    @Test
    void noEcosystemStubNameAppearsAsAStringLiteralOutsideTheEcosystemModules() throws IOException {
        final Path root = RepositoryFiles.root();
        assertThat(root.resolve("ecosystems/stub/src/main/java"))
                .as("the implementation excluded from the scan exists")
                .isDirectory();
        final List<String> offences = new ArrayList<>();
        sources(root, true).stream()
                .filter(path -> !root.relativize(path).startsWith("ecosystems"))
                .forEach(path -> scan(root, path, List.of("stub-ecosystem"), offences));
        assertThat(offences).as("ecosystem names used outside ecosystems/").isEmpty();
    }

    @Test
    void noProviderWireFormatIsInThePathThatCountsUsage() throws IOException {
        // Porelo reads no provider's format: the agent's adapter does. The scan is shown to see a
        // wire path where one stands, so that finding none means something.
        assertThat(WIRE_FORMAT.matcher("path.endsWith(\"/v1/messages\")").find())
                .as("the scan finds a planted wire path")
                .isTrue();

        final Path root = RepositoryFiles.root();
        final List<String> offences = new ArrayList<>();
        final List<String> scanned = new ArrayList<>();
        for (final Path path : sources(root, true)) {
            final String relative = root.relativize(path).toString();
            if (!relative.startsWith("supervisor/src/main/")
                    && !relative.startsWith("core/src/main/")
                    && !relative.startsWith("core-file/src/main/")
                    && !relative.startsWith("core-process/src/main/")
                    && !relative.startsWith("apps/app-vault/src/main/")) {
                continue;
            }
            scanned.add(relative);
            final List<String> lines = Files.readAllLines(path);
            for (int i = 0; i < lines.size(); i++) {
                if (WIRE_FORMAT.matcher(lines.get(i)).find()) {
                    offences.add(relative + ":" + (i + 1));
                }
            }
        }
        assertThat(scanned)
                .as(
                        "the walk reaches the code that counts usage, so finding nothing means something")
                .contains(
                        "supervisor/src/main/java/org/fuin/porelo/supervisor/UsageReading.java",
                        "supervisor/src/main/java/org/fuin/porelo/supervisor/VaultProxy.java",
                        "core/src/main/java/org/fuin/porelo/core/project/McpEndpoint.java",
                        "core-file/src/main/java/org/fuin/porelo/core/project/file/ProjectReader.java",
                        "core-process/src/main/java/org/fuin/porelo/core/process/Command.java",
                        "apps/app-vault/src/main/java/org/fuin/porelo/app/vault/UsageAdapter.java");
        assertThat(offences)
                .as("a provider's wire format named in the supervisor, core or the vault app")
                .isEmpty();
    }

    /**
     * Tells whether a path is Java this project builds.
     *
     * <p>Scoped to Maven source roots rather than every {@code .java} file under the repository.
     * The first version was not, and reported a spike probe under {@code .porelo/} - a scratch file
     * from Phase 0 that is not compiled, not shipped, and not subject to any of this.
     */
    private static boolean isProductSource(Path root, Path path) {
        // Below the root only: the checkout itself may sit under a hidden directory, and judged by
        // its absolute path every file of it was left out and the scans passed on nothing.
        final String name = "/" + root.relativize(path);
        // Nor under a hidden directory, which git ignores here: a worktree kept in '.worktrees/' is
        // another checkout of this repository, and its sources were reported as this one's.
        return name.endsWith(".java")
                && !name.contains("/target/")
                && !name.contains("/.")
                && (name.contains("/src/main/java/") || name.contains("/src/test/java/"));
    }

    /**
     * Returns the sources a scan reads, refusing to read none: a scan that finds no file passes
     * whatever the sources say.
     */
    private static List<Path> sources(Path root, boolean mainOnly) throws IOException {
        final List<Path> found =
                RepositoryFiles.of(root).stream()
                        .filter(path -> isProductSource(root, path))
                        .filter(path -> !mainOnly || path.toString().contains("/src/main/java/"))
                        .toList();
        assertThat(found)
                .as("the sources scanned under %s", root)
                .contains(
                        root.resolve("apps/app/src/main/java/org/fuin/porelo/app/PoreloCli.java"));
        return found;
    }

    private static void scan(Path root, Path file, List<String> agentNames, List<String> offences) {
        try {
            // Prose may name an agent; only code may not.
            final String[] lines =
                    JavaSource.withoutComments(Files.readString(file, StandardCharsets.UTF_8))
                            .split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                final String line = lines[i];
                for (final String name : agentNames) {
                    if (line.contains('"' + name + '"')) {
                        offences.add(root.relativize(file) + ":" + (i + 1) + "  " + line.strip());
                    }
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read " + file, ex);
        }
    }

    /**
     * Returns the agents this repository has, taken from the definition files themselves so the
     * rule needs no maintaining when one is added.
     */
    private static List<String> agentNames(Path root) throws IOException {
        final Path agents = root.resolve(AGENTS_DIRECTORY);
        if (!Files.isDirectory(agents)) {
            return List.of();
        }
        try (Stream<Path> definitions = Files.walk(agents)) {
            return definitions
                    // Not target/: a built module holds a copy of its own definition, and counting
                    // it would report every offense twice.
                    .filter(path -> !path.toString().contains("/target/"))
                    .filter(
                            path ->
                                    path.getParent() != null
                                            && path.getParent()
                                                    .getFileName()
                                                    .toString()
                                                    .equals("agent"))
                    .filter(path -> path.getFileName().toString().endsWith(".yaml"))
                    .map(path -> path.getFileName().toString().replace(".yaml", ""))
                    .distinct()
                    .sorted()
                    .toList();
        }
    }
}
