package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards the line between what asks for the organization and how it is kept. Harm: a command that
 * reaches past the API into the Git adapter's state again, so that a second adapter could not stand
 * behind it; or an API type that says how the organization is kept, so that no other could.
 */
class OrganizationBoundaryTest {

    /** The adapter's state, which only the adapter may name. */
    private static final String ADAPTER_STATE =
            "org\\.fuin\\.porelo\\.organization\\.gittree\\."
                    + "(TreeModel|TreeWalk|TreeFiles|TreeRecord|TreeRepository)(\\$.*)?";

    /** A class the Git adapter's module holds, by which its classes' location is found. */
    private static final String OF_THE_ADAPTER = "org.fuin.porelo.organization.gittree.TreeWalk";

    /**
     * The forms a forge hands out for a repository, which a forge address names: of where the
     * organization is, not of how it is kept. Each is allowed in its one file alone, named by its
     * path under the API's sources, the longer form taken out first.
     */
    private static final Map<Path, List<String>> FORGE_ADDRESS_FORMS =
            Map.of(
                    Path.of("organization/ForgeAddress.java"),
                    List.of("ssh://git@", "git@", ".git"));

    /** The code of an API type with its comments, and the words its file may name, taken out. */
    static String code(final Path file, final String source) {
        String code = JavaSource.withoutComments(source);
        for (final String form : FORGE_ADDRESS_FORMS.getOrDefault(file, List.of())) {
            code = code.replace(form, "");
        }
        return code;
    }

    private static final Path OTHER = Path.of("organization/Other.java");

    /** Words that say how an organization is kept: a path, a commit, Git or a process. */
    private static final Pattern HOW_IT_IS_KEPT =
            Pattern.compile(
                    "git|commit|\\bblob|java\\.nio\\.file|java\\.io\\.File|java\\.util\\.function"
                            + "|CommandRunner|\\bProcess\\b|org\\.fuin\\.porelo\\.(vault|core)",
                    Pattern.CASE_INSENSITIVE);

    /** The API's sources, by package: what an exemption's path is relative to. */
    private static Path apiRoot() {
        return root().resolve("organization/api/src/main/java/org/fuin/porelo");
    }

    private static Path root() {
        return RepositoryFiles.root();
    }

    private static List<Path> sources(final Path under) throws IOException {
        try (Stream<Path> files = Files.walk(under)) {
            return files.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> path.toString().contains("/src/main/java/"))
                    .toList();
        }
    }

    @Test
    void nothing_outside_the_git_adapter_names_its_state() {
        adapterState().check(porelo());
    }

    @Test
    void the_import_holds_the_adapter_and_the_code_around_it() {
        final JavaClasses porelo = porelo();
        assertThat(porelo.contain(OF_THE_ADAPTER)).as("the adapter's state is imported").isTrue();
        assertThat(porelo.contain("org.fuin.porelo.app.organization.ForgeRepositoryMaker"))
                .as("a command around the organization is imported")
                .isTrue();
    }

    @Test
    void the_check_finds_a_name_of_the_adapters_state() {
        final JavaClasses planted =
                new ClassFileImporter()
                        .importClasses(
                                org.fuin.porelo.organization.gittree.PlantedTreeReader.class);
        assertThatThrownBy(() -> adapterState().check(planted))
                .as("the rule on a class outside the adapter that names its state")
                .hasMessageContaining("PlantedTreeReader")
                .hasMessageContaining("TreeFiles");
    }

    private static JavaClasses porelo() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("org.fuin.porelo");
    }

    /**
     * Its state is package-private, so only a class of the adapter's package in another module
     * could name it: the classes are told apart by where they were loaded from.
     */
    private static ArchRule adapterState() {
        final String adapter = origin(OF_THE_ADAPTER);
        return noClasses()
                .that(
                        DescribedPredicate.describe(
                                "lie outside the Git adapter's module",
                                type ->
                                        type.getSource()
                                                .map(
                                                        source ->
                                                                !source.getUri()
                                                                        .toString()
                                                                        .contains(adapter))
                                                .orElse(true)))
                .should()
                .dependOnClassesThat()
                .haveNameMatching(ADAPTER_STATE)
                .because("the code asking the organization goes through its API, never its state");
    }

    /** Where a class was loaded from: its jar, or its module's class folder in a reactor build. */
    private static String origin(final String className) {
        try {
            return Class.forName(className, false, OrganizationBoundaryTest.class.getClassLoader())
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI()
                    .getPath();
        } catch (ReflectiveOperationException | java.net.URISyntaxException ex) {
            throw new IllegalStateException("Cannot find where " + className + " lies", ex);
        }
    }

    /** Git started by the code around the organization, which only the adapter may do. */
    private static final Pattern RUNS_GIT =
            Pattern.compile("(Command\\.of|List\\.of)\\(\\s*\"git\"" + "|\\bTreeRepository\\b");

    /**
     * Harm guarded: a commit or a fetch of the organization's repository that the adapter's sealed
     * git and its checks never saw. The code asking the organization runs no git of its own.
     */
    @Test
    void no_class_around_the_organization_runs_git_on_it() throws IOException {
        final List<String> running = new ArrayList<>();
        for (final String area :
                List.of("apps/app-identity", "apps/app-vault", "apps/app-organization")) {
            running.addAll(runningGit(area));
        }

        assertThat(running).isEmpty();
    }

    @Test
    void the_scan_for_git_finds_the_adapter_running_it() throws IOException {
        assertThat(runningGit("organization/git-tree"))
                .as("the adapter's own sources, which run git")
                .contains(
                        "organization/git-tree/src/main/java/org/fuin/porelo/organization/gittree/TreeRepository.java");
    }

    /** The main sources of an area that start git, refusing an area with no source. */
    private static List<String> runningGit(final String area) throws IOException {
        final List<Path> sources = sources(root().resolve(area));
        assertThat(sources).as("the sources of %s", area).isNotEmpty();
        final List<String> running = new ArrayList<>();
        for (final Path source : sources) {
            if (RUNS_GIT.matcher(Files.readString(source)).find()) {
                running.add(root().relativize(source).toString());
            }
        }
        return running;
    }

    @Test
    void the_check_finds_a_class_that_runs_git() {
        assertThat(RUNS_GIT.matcher("Command.of(\"git\", \"fetch\")").find()).isTrue();
        assertThat(RUNS_GIT.matcher("List.of(\n    \"git\",\n \"push\")").find()).isTrue();
        assertThat(RUNS_GIT.matcher("new TreeRepository(runner)").find()).isTrue();
        assertThat(RUNS_GIT.matcher("Command.of(\"ssh-keygen\")").find()).isFalse();
    }

    @Test
    void the_api_says_nothing_of_how_the_organization_is_kept() throws IOException {
        final List<Path> types = sources(root().resolve("organization/api"));
        assertThat(types).as("the API's types are found").hasSizeGreaterThan(3);

        assertThat(namingHowItIsKept(types)).isEmpty();
    }

    @Test
    void the_scan_for_how_it_is_kept_finds_the_adapter_saying_so() throws IOException {
        assertThat(namingHowItIsKept(sources(root().resolve("organization/git-tree"))))
                .as("the adapter's own sources, which say how the organization is kept")
                .contains(
                        "organization/git-tree/src/main/java/org/fuin/porelo/organization/gittree/TreeRepository.java");
    }

    private static List<String> namingHowItIsKept(final List<Path> types) throws IOException {
        final List<String> naming = new ArrayList<>();
        for (final Path type : types) {
            final String code = code(apiRoot().relativize(type), Files.readString(type));
            if (HOW_IT_IS_KEPT.matcher(code).find()) {
                naming.add(root().relativize(type).toString());
            }
        }
        return naming;
    }

    @Test
    void the_check_finds_a_type_that_names_git() {
        assertThat(HOW_IT_IS_KEPT.matcher("record Revision(String commit) {}").find()).isTrue();
        assertThat(HOW_IT_IS_KEPT.matcher("import java.nio.file.Path;").find()).isTrue();
        assertThat(HOW_IT_IS_KEPT.matcher("record Revision(String gitRef) {}").find()).isTrue();
        assertThat(HOW_IT_IS_KEPT.matcher("import java.io.File;").find()).isTrue();
        assertThat(HOW_IT_IS_KEPT.matcher("import java.util.function.Supplier;").find()).isTrue();
        assertThat(HOW_IT_IS_KEPT.matcher("record Person(String login) {}").find()).isFalse();
    }

    @Test
    void a_literal_holding_a_url_is_kept_in_the_text_the_scan_reads() {
        final String source = "String url = \"https://git.example.test/x\";";

        // The stripping before this one cut a line at the first //, so "git.example.test" was lost.
        assertThat(code(OTHER, source)).isEqualTo(source);
        assertThat(HOW_IT_IS_KEPT.matcher(code(OTHER, source)).find()).isTrue();
    }

    @Test
    void a_word_in_a_comment_is_not_read_and_one_after_a_literal_holding_an_opener_is() {
        assertThat(HOW_IT_IS_KEPT.matcher(code(OTHER, "// git\n/* commit */")).find()).isFalse();
        assertThat(
                        HOW_IT_IS_KEPT
                                .matcher(code(OTHER, "String a = \"/* x\"; String git = \"y\";"))
                                .find())
                .isTrue();
    }

    @Test
    void a_forge_address_form_is_allowed_in_the_forge_address_alone() {
        final String forms = "\"ssh://git@\" + HOST, \"git@\" + HOST, \"x.git\"";
        assertThat(
                        HOW_IT_IS_KEPT
                                .matcher(code(Path.of("organization/ForgeAddress.java"), forms))
                                .find())
                .isFalse();
        assertThat(
                        HOW_IT_IS_KEPT
                                .matcher(
                                        code(
                                                Path.of("organization/Organization.java"),
                                                "\"refs/x.git\""))
                                .find())
                .as("a .git in another API file")
                .isTrue();
        assertThat(
                        HOW_IT_IS_KEPT
                                .matcher(
                                        code(
                                                Path.of("organization/Organization.java"),
                                                "\"git@\" + HOST"))
                                .find())
                .as("a git@ in another API file")
                .isTrue();
        assertThat(
                        HOW_IT_IS_KEPT
                                .matcher(
                                        code(
                                                Path.of("organization/ForgeAddress.java"),
                                                "String gitRef;"))
                                .find())
                .as("any other word of git in the forge address")
                .isTrue();
        assertThat(
                        HOW_IT_IS_KEPT
                                .matcher(
                                        code(
                                                Path.of("organization/other/ForgeAddress.java"),
                                                "\"git@\" + HOST, \"x.git\""))
                                .find())
                .as("a file of the same name in another package")
                .isTrue();
    }

    @Test
    void the_organization_is_answered_by_question_not_as_one_whole_read() {
        assertThat(org.fuin.porelo.organization.Organization.class.isInterface())
                .as("each adapter answers each question itself")
                .isTrue();
    }

    @Test
    void the_api_needs_wire_alone() throws IOException {
        final String pom = Files.readString(root().resolve("organization/api/pom.xml"));
        final String dependencies =
                pom.substring(pom.indexOf("<dependencies>"), pom.indexOf("</dependencies>"));

        assertThat(dependencies.split("<artifactId>", -1)).as("one dependency").hasSize(2);
        assertThat(dependencies).contains("<artifactId>porelo-wire</artifactId>");
    }
}
