package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.app.FailingEcosystem;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.FirstStart;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.ecosystem.api.*;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Resolution;
import org.fuin.porelo.ecosystem.api.Tool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prevents detection from changing local work or leaking a checkout's credentials. */
class ProjectInitCommandTest {
    @TempDir Path directory;
    boolean localDetection;
    final ProcessCommandRunner runner = new ProcessCommandRunner();
    java.util.function.UnaryOperator<String> environment = key -> null;
    java.util.function.ToIntFunction<List<String>> exec = args -> 0;

    /**
     * What this test's process knows about opening the vault, shared by every context it builds.
     */
    final org.fuin.porelo.app.base.VaultSession session =
            new org.fuin.porelo.app.base.VaultSession();

    PoreloContext context() {
        return session.heldBy(
                new PoreloContext(
                        runner,
                        new PoreloPaths(
                                XdgPaths.of(key -> null, directory), directory.resolve("bin")),
                        exec,
                        environment));
    }

    Path checkout(String origin) throws Exception {
        Path checkout = Files.createDirectory(directory.resolve("checkout"));
        git(checkout, "init", "-q");
        git(checkout, "remote", "add", "origin", origin);
        Files.writeString(
                checkout.resolve("settings.xml"),
                "<settings><servers><server><password>password-fixture</password></server></servers></settings>\n");
        git(checkout, "add", "settings.xml");
        Files.writeString(checkout.resolve("untracked"), "unfinished work\n");
        return checkout;
    }

    void git(Path checkout, String... args) {
        var all = new java.util.ArrayList<>(List.of("git"));
        all.addAll(List.of(args));
        runner.runOrFail(
                Command.of(all)
                        .in(checkout)
                        .withEnvironment(
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1")));
    }

    Map<String, String> snapshot(Path root) throws Exception {
        Map<String, String> bytes = new TreeMap<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList())
                bytes.put(
                        root.relativize(file).toString(),
                        java.util.Base64.getEncoder().encodeToString(Files.readAllBytes(file)));
        }
        return bytes;
    }

    Map<?, ?> answer(Path checkout, String... options) {
        var line = PoreloCli.commandLine(context());
        if (localDetection) {
            ProjectInitCommand init =
                    (ProjectInitCommand)
                            line.getSubcommands()
                                    .get("project")
                                    .getSubcommands()
                                    .get("init")
                                    .getCommand();
            init.detector =
                    (plugin, directory, home) ->
                            new FakePlugin(plugin.name()).detect(directory, home);
        }
        var out = new StringWriter();
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(new StringWriter()));
        var args =
                new java.util.ArrayList<>(
                        List.of("project", "init", checkout.toString(), "--json"));
        args.addAll(List.of(options));
        assertThat(line.execute(args.toArray(String[]::new)))
                .as("detection answers successfully: %s", out)
                .isZero();
        return (Map<?, ?>) Json.parse(out.toString());
    }

    @Test
    void thePlainAnswerPrintsTheDraftAsYamlLines() throws Exception {
        final Path checkout = checkout("https://example.org/sample.git");
        final var line = PoreloCli.commandLine(context());
        final var out = new StringWriter();
        line.setOut(new PrintWriter(out));
        assertThat(line.execute("project", "init", checkout.toString()))
                .as("the plain proposal succeeds")
                .isZero();
        assertThat(out.toString())
                .as("the printed draft keeps its YAML line breaks")
                .startsWith("project:\n  name: sample-project\n");
    }

    @Test
    void forAProjectItAnswersTheEntryAPersonWritesAndChangesNothing() throws Exception {
        final Path checkout = checkout("https://example.org/sample.git");
        final var before = snapshot(directory);
        final var line = PoreloCli.commandLine(context());
        final var out = new StringWriter();
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(new StringWriter()));

        assertThat(
                        line.execute(
                                "project",
                                "init",
                                checkout.toString(),
                                "--project",
                                "demo",
                                "--json"))
                .as("the proposal answers without asking the organization")
                .isZero();

        assertThat(out.toString())
                .as("the row to add, as the file holds it")
                .contains("\"project\":\"demo\"")
                .contains(
                        "\"entry\":\"repositories:\\n  sample:\\n"
                                + "    central: https://example.org/sample.git\\n\"");
        assertThat(snapshot(directory))
                .as("neither checkout nor account files change")
                .isEqualTo(before);
    }

    @Test
    void aProjectWhoseNameLeavesATaskNoRoomIsRefusedWithTheRoomNamed() throws Exception {

        // 'porelo-' + 51 + '-' leaves a task 5 characters of a container name's 64: not even
        // 'work-2', the name a second unnamed task gets, fits beside it.
        final Path checkout = checkout("https://example.org/sample.git");
        final var line = PoreloCli.commandLine(context());
        final var err = new StringWriter();
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(err));

        assertThat(
                        line.execute(
                                "project",
                                "init",
                                checkout.toString(),
                                "--project",
                                "p".repeat(51)))
                .as("a usage error: %s", err)
                .isEqualTo(64);
        assertThat(err.toString())
                .as("the room left, and how long a name may be")
                .contains("5 characters")
                .contains("at most 50");

        final var fits = PoreloCli.commandLine(context());
        fits.setOut(new PrintWriter(new StringWriter()));
        fits.setErr(new PrintWriter(new StringWriter()));
        assertThat(
                        fits.execute(
                                "project",
                                "init",
                                checkout.toString(),
                                "--project",
                                "p".repeat(50),
                                "--json"))
                .as("a name that leaves 'work-2' its room is taken")
                .isZero();
    }

    @Test
    void filingIntoAProjectsFileIsRefusedWithTheEntry() throws Exception {
        final Path checkout = checkout("https://example.org/sample.git");
        final var line = PoreloCli.commandLine(context());
        final var err = new StringWriter();
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(err));

        assertThat(
                        line.execute(
                                "project",
                                "init",
                                checkout.toString(),
                                "--project",
                                "demo",
                                "--yes"))
                .as("Porelo changes no project file that exists")
                .isEqualTo(65);
        assertThat(err.toString())
                .contains("Porelo changes no project file")
                .contains(
                        "add this entry:\n"
                                + "repositories:\n"
                                + "  sample:\n"
                                + "    central: https://example.org/sample.git\n");
    }

    @Test
    void discoveryListsUsableAndRefusedPlugins() throws Exception {
        install("healthy");
        var line = PoreloCli.commandLine(context());
        var out = new StringWriter();
        line.setOut(new PrintWriter(out));
        assertThat(line.execute("ecosystems", "--json")).as("discovery succeeds").isZero();
        assertThat(out.toString())
                .as("the discovery row includes name, path and nullable refusal")
                .contains("\"name\":\"healthy\"", "\"path\":", "\"refusal\":null");
    }

    @Test
    void anAdapterThatDescribesItselfAndThenCrashesIsShownAsFailedWithItsCause() throws Exception {
        // Harm: a broken installation counts as sound, or an error quoting a password is shown.
        final Path adapters = context().paths().adapterRoots().getFirst();
        FailingEcosystem.install(adapters, "crashing", true);
        FailingEcosystem.install(adapters, "sound", false);

        final var line = PoreloCli.commandLine(context());
        final var out = new StringWriter();
        line.setOut(new PrintWriter(out));
        assertThat(line.execute("ecosystems")).as("the listing itself succeeds").isZero();

        assertThat(out.toString().lines().filter(each -> !each.startsWith("  service: ")))
                .as("the crashed one alone is failed, at its name")
                .containsExactly(
                        "crashing  " + adapters.resolve("crashing/adapter"),
                        "  failed: " + FailingEcosystem.REASON,
                        "sound  " + adapters.resolve("sound/adapter"));
        assertThat(answer(checkout("https://example.org/sample.git")).get("plugins").toString())
                .as("a project file's proposal gives the same reason")
                .contains(FailingEcosystem.REASON)
                .doesNotContain(FailingEcosystem.SECRET);
    }

    /** Harm: without any adapter the answer reads as if the project needed no tools. */
    @Test
    void withoutAnyAdapterEveryListIsAnsweredAndTheNotesSayThatNoneIsInstalled() throws Exception {
        final var answer = answer(checkout("https://example.org/sample.git"));

        assertThat(answer.get("repository")).isEqualTo("sample");
        assertThat(answer.get("upstream")).isEqualTo("https://example.org/sample.git");
        for (final String list :
                List.of(
                        "plugins",
                        "values",
                        "disagreements",
                        "unplaced",
                        "not_placed",
                        "credentials_offered",
                        "credentials_not_offered",
                        "refused")) {
            assertThat(answer.get(list)).as(list).isEqualTo(List.of());
        }
        assertThat(answer.get("notes"))
                .isEqualTo(
                        List.of(
                                "No build-tool adapter is installed here, so nothing about the"
                                        + " project's tools is proposed."));
    }

    @Test
    void theJsonAnswerKeepsItsSourceAndDiscoveryFieldNames() throws Exception {
        localDetection = true;
        install("healthy");
        final var answer = answer(checkout("https://example.org/sample.git"));

        assertThat(Json.write(answer.get("notes")))
                .as("an adapter is installed")
                .doesNotContain("No build-tool adapter");
        assertThat(answer.get("plugins"))
                .as("existing readers still find the discovery outcomes")
                .isEqualTo(List.of(Map.of("name", "healthy", "state", "recognized", "why", "")));
        final var findings = (List<?>) answer.get("values");
        assertThat(findings).as("the adapter contributes a noncredential finding").hasSize(1);
        assertThat(((Map<?, ?>) findings.getFirst()).get("plugin"))
                .as("existing readers still attribute a finding to its source adapter")
                .isEqualTo("healthy");
    }

    /** What a test's proxy setting holds: a credential in its address, as a proxy may have. */
    static final String PROXY = "http://someone:not-a-real-one@proxy.example:3128";

    @Test
    void initLooksUpThroughThePersonsProxyAndNeverSaysIt() throws Exception {
        environment = key -> key.equals("HTTPS_PROXY") ? PROXY : null;
        install("resolving");

        final var answer = answer(checkout("https://example.org/sample.git"));

        assertThat(answer.get("draft").toString())
                .as("the plugin's own process looked up through the person's proxy")
                .contains("RUN true # looked up through the proxy given");
        assertThat(Json.write(answer))
                .as("a proxy's address may hold a credential")
                .doesNotContain("not-a-real-one");
    }

    @Test
    void aRefusedYesLooksNothingUp() throws Exception {
        environment = key -> key.equals("HTTPS_PROXY") ? PROXY : null;
        install("resolving");
        final Path checkout = checkout("https://example.org/sample.git");
        final var line = PoreloCli.commandLine(context());
        line.setOut(new PrintWriter(new StringWriter()));
        line.setErr(new PrintWriter(new StringWriter()));

        assertThat(
                        line.execute(
                                "project",
                                "init",
                                checkout.toString(),
                                "--project",
                                "demo",
                                "--yes"))
                .isEqualTo(65);
        assertThat(context().paths().xdg().home().resolve("looked-up"))
                .as("nothing is made, so nothing is looked up through the proxy")
                .doesNotExist();
    }

    @Test
    void aPluginThatCannotSayLeavesWhatItFoundAndANote() throws Exception {
        install("healthy");

        final var answer = answer(checkout("https://example.org/sample.git"));

        assertThat(answer.get("draft").toString()).contains("repo.example.org");
        assertThat((List<Object>) answer.get("notes"))
                .as("a plugin built before the lookup cannot say, which is never nothing found")
                .containsExactly(
                        "healthy could not look up what it read: the program healthy does not serve"
                                + " the function resolve; what it read stands");
    }

    @Test
    void detectionLeavesTrackedUntrackedAndAccountFilesByteForByteUnchanged() throws Exception {
        final var checkout = checkout("https://example.org/sample.git");
        final var before = snapshot(directory);
        answer(checkout);
        assertThat(snapshot(directory))
                .as("detection may not change any tracked, untracked or account file")
                .isEqualTo(before);
    }

    @Test
    void aTokenInOriginIsRefusedAndEveryCheckoutByteStaysUntouched() throws Exception {
        var checkout = checkout("https://user:password-fixture@example.org/sample.git");
        var before = snapshot(checkout);
        var answer = answer(checkout);
        assertThat(answer.get("repository"))
                .as("the name comes from the remote path")
                .isEqualTo("sample");
        assertThat(answer.get("upstream"))
                .as("a credential-bearing address is never copied")
                .isNull();
        assertThat(answer.toString())
                .as("the refusal describes the problem without exposing the password")
                .contains("holds a password")
                .doesNotContain("password-fixture");
        assertThat(snapshot(checkout))
                .as("tracked, untracked and git files keep their exact bytes")
                .isEqualTo(before);
        assertThat(
                        ProjectReader.read(
                                        new StringReader(answer.get("draft").toString()), "draft")
                                .repositories())
                .as("an unrecognized checkout still gets a readable draft")
                .hasSize(1);
    }

    @Test
    void onAHostATaskReadsItsForgeAndTheCheckoutsAddressIsWhereItComesFrom() throws Exception {
        var checkout = checkout("git@example.org:acme/sample.git");

        var draft =
                String.valueOf(
                        answer(checkout, "--upstream", "http://127.0.0.1:3001/demo/sample.git")
                                .get("draft"));

        assertThat(draft)
                .as("the row names its central forge; the host derives its own address from it")
                .contains("  sample:\n    central: git@example.org:acme/sample.git\n")
                .doesNotContain("demo/sample.git")
                .contains("security_class: online");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"git@example.org:acme/sample.git", "ssh://git@example.org/acme/sample.git"})
    void theUsualSshAddressIsAnUpstreamForItsUserIsNoSecret(String origin) throws Exception {
        assertThat(answer(checkout(origin)).get("upstream")).isEqualTo(origin);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "https://private-user@example.org/sample.git",
                "private-user@example.org:sample.git",
                "https://example.org/sample.git?token=token-fixture"
            })
    void userAndTokenPartsAreNeverCopiedFromOrigin(String origin) throws Exception {
        var answer = answer(checkout(origin));
        assertThat(answer.get("upstream")).as("user and token parts are refused").isNull();
        assertThat(answer.toString())
                .as("neither the draft nor diagnostics disclose authentication parts")
                .doesNotContain("private-user", "token-fixture");
    }

    @Test
    void aMissingOriginUsesTheDirectoryNameAndTheNameOptionWins() throws Exception {
        final var checkout = checkout("https://example.org/sample.git");
        git(checkout, "remote", "remove", "origin");
        assertThat(answer(checkout).get("repository"))
                .as("without origin the directory names the repository")
                .isEqualTo("checkout");
        assertThat(answer(checkout, "--name", "chosen").get("repository"))
                .as("an explicit name wins")
                .isEqualTo("chosen");
    }

    /** What one run of the command said, on each stream, and its exit code. */
    record Said(int exit, String out, String err) {}

    Said said(String... arguments) {
        final var line = PoreloCli.commandLine(context());
        final var out = new StringWriter();
        final var err = new StringWriter();
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        final var all = new java.util.ArrayList<>(List.of("project", "init"));
        all.addAll(List.of(arguments));
        return new Said(line.execute(all.toArray(String[]::new)), out.toString(), err.toString());
    }

    /** A repository in a folder of its own name, as a clone makes it. */
    Path clone(String folder, String origin) throws Exception {
        final Path made = Files.createDirectories(directory.resolve("work").resolve(folder));
        git(made, "init", "-q");
        git(made, "remote", "add", "origin", origin);
        return made;
    }

    /** The name a first start in the checkout gives it, asked of the first start itself. */
    String nameAtFirstStart(Path checkout) throws Exception {
        final Path file = Files.writeString(checkout.resolve("porelo.yml"), "image: {}\n");
        try {
            return new FirstStart(context(), EcosystemDetector.INSTALLED)
                    .look(checkout)
                    .repository();
        } finally {
            Files.delete(file);
        }
    }

    @Test
    void aCapitalLetterInTheOriginsNameGivesTheNameAFirstStartGives() throws Exception {
        final Path clone = clone("HikariCP", "https://example.org/brettwooldridge/HikariCP.git");
        final Path inside = Files.createDirectory(clone.resolve("src"));
        final var before = snapshot(directory);

        final Said words = said(clone.toString());
        final Said json = said(clone.toString(), "--json");
        final Said below = said(inside.toString(), "--json");

        assertThat(words.exit()).as("the draft is made: %s", words).isZero();
        assertThat(json.exit()).as("the JSON draft is made: %s", json).isZero();
        assertThat(snapshot(directory)).as("nothing is written").isEqualTo(before);
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(json.out());
        assertThat(answer.get("repository"))
                .as("the name a first start in the same checkout gives it")
                .isEqualTo(nameAtFirstStart(clone))
                .isEqualTo("hikaricp");
        assertThat(words.out())
                .as("the words hold the draft the JSON holds")
                .startsWith(String.valueOf(answer.get("draft")))
                .contains("\n  hikaricp:\n");
        assertThat(((Map<?, ?>) Json.parse(below.out())).get("repository"))
                .as("a directory inside the checkout is the same repository")
                .isEqualTo("hikaricp");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "My_App, https://example.org/acme/My_App.git, my-app",
        "pool, https://example.org/brettwooldridge/HikariCP.git, pool"
    })
    void anOriginEndingInNoNameGivesTheNameAFirstStartGives(
            String folder, String origin, String expected) throws Exception {
        final Path clone = clone(folder, origin);

        final Said json = said(clone.toString(), "--json");

        assertThat(json.exit()).as("the draft is made: %s", json).isZero();
        assertThat(((Map<?, ?>) Json.parse(json.out())).get("repository"))
                .as("the name a first start in the same checkout gives it")
                .isEqualTo(nameAtFirstStart(clone))
                .isEqualTo(expected);
    }

    @Test
    void anOriginsSecretWithNoPathAfterItIsNeitherANameNorSaid() throws Exception {
        final String origin = "https://user:pw-fixture@example.org";
        final Path clone = clone("sample", origin);

        final Said words = said(clone.toString());
        final Said json = said(clone.toString(), "--json");

        assertThat(words.exit()).as("the draft is made").isZero();
        assertThat(json.exit()).as("the JSON draft is made").isZero();
        assertThat(((Map<?, ?>) Json.parse(json.out())).get("repository"))
                .as("the folder names it, as at a first start")
                .isEqualTo("sample");
        assertThat(words + json.toString())
                .as("no part of the address stands anywhere")
                .doesNotContain("pw-fixture");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "user:marker@example.org",
                "marker#rest@example.org:sample.git",
                "user:marker@example.org:acme/sample.git",
                "user:mark/marker@example.org:acme/sample.git",
                "marker@example.org/sample.git",
                "https://user:pa/marker@example.org/sample.git",
                "https://user:12/marker@example.org/sample.git",
                "https://marker/rest@example.org/sample.git",
                "https://user:marker#rest@example.org/sample.git",
                "https://user:marker?rest@example.org/sample.git",
                "https://user:one@marker/two@example.org/sample.git",
                "https://user:marker%40example.org/sample.git",
                "https://user:pa/marker%40example.org/sample.git",
                "https://user:marker/sample.git",
                "https://user%3Amarker/sample.git",
                "https://user%3Apa/marker",
                "ssh://git@user%3Amarker%40example.org/sample.git",
                "ssh://git:pa/marker@example.org/sample.git",
                "git@example.org:marker@example.net:sample.git",
                "hg::https://user:marker@example.org/sample.git",
                "https:/user:marker@example.org/sample.git",
                "//user:marker@example.org/sample.git",
                "\u00a0https://user:marker@example.org/sample.git"
            })
    void anOriginWhosePasswordCannotBeToldApartIsRefusedAndNeverRepeated(String origin)
            throws Exception {
        final Path clone = clone("folder", origin);
        final var before = snapshot(directory);

        final Said words = said(clone.toString());
        final Said json = said(clone.toString(), "--json");

        assertThat(words + json.toString())
                .as("no part of the address is said")
                .doesNotContain("marker", "example.org");
        assertThat(words.exit()).as("wrong input: %s", words).isEqualTo(64);
        assertThat(json.exit()).as("wrong input: %s", json).isEqualTo(64);
        assertThat(words.err())
                .as("the way out is named")
                .contains("origin may hold a password", "git remote set-url origin ADDRESS");
        assertThat(words.out()).as("no draft").isEmpty();
        assertThat(snapshot(directory)).as("nothing is written").isEqualTo(before);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "https://user:marker@example.org/sample.git",
                "HTTPS://user:marker@example.org/sample.git",
                "https://marker@example.org/sample.git",
                "https://user:one@marker@example.org:8443/sample.git",
                "https://user:one%40marker%2Ftwo@example.org/sample.git",
                "https://user%3Amarker@example.org/sample.git",
                "https://user:marker@[2001:db8::1]:8443/sample.git",
                "https://user:marker@example.org/sample.git?token=marker",
                "https://user:one\nmarker@example.org/sample.git",
                "ssh://git:marker@example.org:22/sample.git"
            })
    void anOriginsSeparablePasswordIsLeftOutAndThePathNamesTheRepository(String origin)
            throws Exception {
        final Path clone = clone("folder", origin);

        final Said words = said(clone.toString());
        final Said json = said(clone.toString(), "--json");

        assertThat(words.exit()).as("the draft is made: %s", words).isZero();
        assertThat(json.exit()).as("the JSON draft is made: %s", json).isZero();
        assertThat(words + json.toString()).as("the password is nowhere").doesNotContain("marker");
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(json.out());
        assertThat(answer.get("repository")).as("the path names it").isEqualTo("sample");
        assertThat(answer.get("upstream")).as("the address is left out").isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "git@example.org:acme/sample.git",
                "ssh://git@example.org:22/sample.git",
                "ssh://git@[2001:db8::1]:22/sample.git",
                "ssh://example.org/sample.git",
                "https://example.org:8443/acme/sample.git",
                "https://[2001:db8::1]:8443/sample.git",
                "http://127.0.0.1:3001/demo/sample.git",
                "forge:acme/sample.git",
                "/srv/me@work/a:b/sample.git",
                "../me@work/sample.git",
                "file:///srv/me@work/sample.git"
            })
    void anOriginSurelyWithoutAPasswordStaysTheUpstream(String origin) throws Exception {
        final var answer = answer(clone("folder", origin));

        assertThat(answer.get("upstream")).as("the address as it stands").isEqualTo(origin);
        assertThat(answer.get("repository")).as("the path names it").isEqualTo("sample");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "https://user:marker@example.org/sample.git",
                "https://marker@example.org/sample.git",
                "https://user:pa/marker@example.org/sample.git",
                "https://user%3Amarker/sample.git",
                "user:marker@example.org",
                "hg::https://user:marker@example.org/sample.git"
            })
    void aTypedAddressWithAPasswordIsRefusedAndNeverRepeated(String typed) throws Exception {
        final String checkout = checkout("https://example.org/sample.git").toString();
        for (final String option : List.of("--upstream", "--central")) {
            final Said words = said(checkout, option, typed);
            final Said json = said(checkout, option, typed, "--json");

            assertThat(words + json.toString()).as(option).doesNotContain("marker");
            assertThat(words.exit()).as("wrong input: %s", words).isEqualTo(64);
            assertThat(json.exit()).as("wrong input: %s", json).isEqualTo(64);
            assertThat(words.err()).as("the option is named").contains(option);
            assertThat(words.out()).as("no draft").isEmpty();
        }
    }

    /** git answers an address as its {@code insteadOf} settings expand it, not as it is set. */
    @Test
    void anOriginsPasswordIsLeftOutThoughGitExpandsItToALocalPath() throws Exception {
        final Path clone = clone("folder", "https://user:marker@example.org/sample.git");
        git(clone, "config", "url./srv/cache/.insteadOf", "https://");

        final Said words = said(clone.toString());
        final Said json = said(clone.toString(), "--json");

        assertThat(words + json.toString()).as("the password is nowhere").doesNotContain("marker");
        assertThat(json.exit()).as("the draft is made: %s", json).isZero();
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(json.out());
        assertThat(answer.get("upstream")).as("the address is left out").isNull();
        assertThat(answer.get("repository")).as("the path names it").isEqualTo("sample");
    }

    @Test
    void anOriginWithAnUnclearPasswordIsRefusedThoughGitExpandsItToALocalPath() throws Exception {
        final Path clone = clone("folder", "https://user:pa/marker@example.org/sample.git");
        git(clone, "config", "url./srv/cache/.insteadOf", "https://");

        final Said json = said(clone.toString(), "--json");

        assertThat(json.toString()).as("nothing of it is said").doesNotContain("marker");
        assertThat(json.exit()).as("wrong input: %s", json).isEqualTo(64);
    }

    @Test
    void anOriginGitExpandsWithoutAnyPasswordStaysTheUpstreamAsExpanded() throws Exception {
        final Path clone = clone("folder", "work:acme/sample.git");
        git(clone, "config", "url.https://example.org/.insteadOf", "work:");

        assertThat(answer(clone).get("upstream"))
                .as("the address git fetches from")
                .isEqualTo("https://example.org/acme/sample.git");
    }

    /** Of several addresses git answers the first, an empty one taking back those before it. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "https://user:marker@h.example/first.git, https://example.org/second.git, first, ",
        "https://example.org/first.git, https://user:marker@h.example/second.git, first,"
                + " https://example.org/first.git"
    })
    void ofSeveralOriginAddressesTheOneGitAnswersIsJudged(
            String first, String second, String name, String upstream) throws Exception {
        final Path clone = clone("folder", first);
        git(clone, "config", "--add", "remote.origin.url", second);
        git(clone, "config", "url./srv/cache/.insteadOf", "https://user:");

        final var answer = answer(clone);

        assertThat(answer.toString()).as("the password is nowhere").doesNotContain("marker");
        assertThat(answer.get("repository")).as("the first names it").isEqualTo(name);
        assertThat(answer.get("upstream")).as("the first is taken").isEqualTo(upstream);
    }

    @Test
    void anOriginAddressAfterAnEmptyOneIsTheOneJudged() throws Exception {
        final Path clone = clone("folder", "https://example.org/first.git");
        git(clone, "config", "--add", "remote.origin.url", "");
        git(clone, "config", "--add", "remote.origin.url", "https://user:marker@h.example/s.git");
        git(clone, "config", "url./srv/cache/.insteadOf", "https://user:");

        assertThat(answer(clone).toString()).as("the password is nowhere").doesNotContain("marker");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"HikariCP", "my_app"})
    void aTypedNameThatIsNoneIsRefusedAndNeverChanged(String typed) throws Exception {
        final String checkout = checkout("https://example.org/sample.git").toString();

        assertRefusedName(
                said(checkout, "--name", typed),
                said(checkout, "--name", typed, "--json"),
                "'" + typed + "'");
    }

    private static void assertRefusedName(Said words, Said json, String named) {
        assertThat(words.exit()).as("wrong input: %s", words).isEqualTo(64);
        assertThat(json.exit()).as("wrong input: %s", json).isEqualTo(64);
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(json.out());
        assertThat(answer.get("reason")).isEqualTo("usage");
        assertThat(String.valueOf(answer.get("words")))
                .as("the name and the characters one may have")
                .contains(named, "lower-case letters, digits, hyphens and dots");
        assertThat(words.err().strip())
                .as("the words and the JSON say the same")
                .isEqualTo("porelo: " + answer.get("words"));
        assertThat(words.out()).as("no draft").isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"other", "a.b", "a--b", "default"})
    void anAcceptedOriginsNameIsKeptWhateverTheFolderIsCalled(String name) throws Exception {
        assertThat(
                        answer(clone("Folder", "https://example.org/acme/" + name + ".git"))
                                .get("repository"))
                .isEqualTo(name);
    }

    @Test
    void pluginRefusalsDoNotDiscardOtherPluginsFindings() throws Exception {
        localDetection = true;
        checkPluginOutcomes();
    }

    @Test
    void usableUnreadableAndRefusedPluginsAreAllNamedWithoutChangingTheCheckout() throws Exception {
        checkPluginOutcomes();
    }

    private void checkPluginOutcomes() throws Exception {
        var checkout = checkout("https://example.org/sample.git");
        install("healthy");
        install("unreadable");
        install("unrecognized");
        final Path broken =
                org.fuin.porelo.testing.Adapters.file(
                        context().paths().adapterRoots().getFirst(), "broken");
        Files.writeString(broken, "#!/bin/sh\nexit 7\n");
        Files.setPosixFilePermissions(broken, PosixFilePermissions.fromString("rwx------"));
        var before = snapshot(checkout);
        var answer = answer(checkout);
        assertThat(answer.toString())
                .as("all plugin outcomes remain visible without the password")
                .contains("recognized", "Unreadable", "NotRecognized", "broken")
                .doesNotContain("password-fixture");
        assertThat(answer.get("draft").toString())
                .as("the recognized plugin contributes its host")
                .contains("repo.example.org");
        assertThat(snapshot(checkout))
                .as("detection leaves every checkout byte alone")
                .isEqualTo(before);
    }

    /** A made-up value typed for the credential the stand-in adapter names. */
    static final String TYPED = "typed-sentinel-not-a-secret";

    static final char[] VAULT_PASSPHRASE = "correct horse".toCharArray();

    final List<List<String>> ran = new java.util.ArrayList<>();
    final List<String> asked = new java.util.ArrayList<>();
    final java.util.ArrayDeque<String> answers = new java.util.ArrayDeque<>();
    final StringWriter commandSaid = new StringWriter();

    /** A vault holding {@code held}, opened for this process as a typed passphrase opens it. */
    void vault(boolean open, String... held) {
        final Map<String, org.fuin.porelo.vault.VaultEntry> entries = new java.util.HashMap<>();
        for (String each : held) entries.put(each, org.fuin.porelo.vault.VaultEntry.of("held"));
        context().vault().write(entries, VAULT_PASSPHRASE);
        if (open)
            assertThat(
                            context()
                                    .asking(prompt -> VAULT_PASSPHRASE.clone())
                                    .openerAsking(false, new PrintWriter(new StringWriter())))
                    .isPresent();
    }

    /** Runs a command as this terminal would: the person types {@link #TYPED} into it. */
    void typing() {
        exec =
                command -> {
                    ran.add(List.copyOf(command));
                    final var line =
                            PoreloCli.commandLine(
                                    context()
                                            .reading(
                                                    new StandardInput(
                                                            new java.io.ByteArrayInputStream(
                                                                    (TYPED + "\n")
                                                                            .getBytes(
                                                                                    java.nio.charset
                                                                                            .StandardCharsets
                                                                                            .UTF_8)),
                                                            false)));
                    line.setOut(new PrintWriter(commandSaid, true));
                    line.setErr(new PrintWriter(commandSaid, true));
                    return line.execute(command.subList(1, command.size()).toArray(String[]::new));
                };
    }

    /** Runs an init at a terminal whose person answers every question with {@code answer}. */
    int initAnswering(Path checkout, StringWriter said, String answer, String... args) {
        localDetection = true;
        final var line = PoreloCli.commandLine(context());
        final ProjectInitCommand init =
                (ProjectInitCommand)
                        line.getSubcommands()
                                .get("project")
                                .getSubcommands()
                                .get("init")
                                .getCommand();
        init.detector =
                (plugin, directory, home) -> new FakePlugin(plugin.name()).detect(directory, home);
        init.asker =
                question -> {
                    asked.add(question);
                    return answers.isEmpty() ? answer : answers.poll();
                };
        line.setOut(new PrintWriter(said, true));
        line.setErr(new PrintWriter(said, true));
        final var all = new java.util.ArrayList<>(List.of("project", "init", checkout.toString()));
        all.addAll(List.of(args));
        return line.execute(all.toArray(String[]::new));
    }

    Map<String, org.fuin.porelo.vault.VaultEntry> vaultHolds() {
        return context()
                .vault()
                .read(org.fuin.porelo.vault.VaultFile.Opener.passphrase(VAULT_PASSPHRASE.clone()));
    }

    @Test
    void withoutAVaultNoCredentialOfTheSettingsIsAskedFor() throws Exception {
        install("offering");
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout("https://example.org/sample.git"), said, "y"))
                .as("the proposal succeeds: %s", said)
                .isZero();

        assertThat(asked).as("questions without a vault").isEmpty();
        assertThat(said.toString()).doesNotContain("stored");
        assertThat(context().credentialRegistry().all()).isEmpty();
    }

    @Test
    void aCredentialTheSettingsOfferIsStoredWithOneConfirmationAndItsSecretIsSaidNowhere()
            throws Exception {
        install("offering");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout, said, "y"))
                .as("the proposal succeeds: %s", said)
                .isZero();

        assertThat(asked)
                .as("one question for the one offer")
                .singleElement()
                .satisfies(
                        question ->
                                assertThat(question)
                                        .contains("'corp-nexus'", "https://repo.example.org/maven")
                                        .contains("builder")
                                        .contains(".m2/settings.xml:7 in your settings")
                                        .endsWith("[y/N, or another id]"));
        assertThat(said.toString())
                .as("what the adapter left out is listed with its reason and place, no secret")
                .contains(
                        "not offered: 'Old Server' from the settings of offering,"
                                + " held in .m2/settings.xml:12 in your settings:"
                                + " 'it names no login'");
        assertThat(context().credentialRegistry().all())
                .singleElement()
                .satisfies(
                        record -> {
                            assertThat(record.id()).isEqualTo("corp-nexus");
                            assertThat(record.instance())
                                    .isEqualTo(
                                            new org.fuin.porelo.core.credential.Credential.Instance(
                                                    "packages",
                                                    "https://repo.example.org/",
                                                    "maven"));
                            assertThat(record.login()).isEqualTo("builder");
                            assertThat(record.kind()).isEqualTo("basic");
                        });
        assertThat(vaultHolds().get("credential/corp-nexus"))
                .as("the adapter's plain secret, the password alone, bound to the record")
                .isNotNull()
                .extracting(org.fuin.porelo.vault.VaultEntry::value)
                .isEqualTo(FakePlugin.OFFERED_SECRET);
        assertThat(ran).as("no command ran on the terminal: nothing was typed").isEmpty();
        assertThat(said.toString())
                .as("the secret is in no line said")
                .doesNotContain(FakePlugin.OFFERED_SECRET);
    }

    @Test
    void aSecretTheToolKeepsEncryptedIsTypedAtTheTerminalByTheStoreCommand() throws Exception {
        install("offering-typed");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();

        assertThat(initAnswering(checkout, new StringWriter(), "y")).isZero();

        assertThat(ran)
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.subList(1, command.size()))
                                        .containsExactly(
                                                "credentials",
                                                "declare",
                                                "--id",
                                                "corp-nexus",
                                                "--instance",
                                                "packages@https://repo.example.org/maven",
                                                "--holder",
                                                "PERSON",
                                                "--kind",
                                                "basic",
                                                "--account",
                                                "builder",
                                                "--json"));
        assertThat(vaultHolds().get("credential/corp-nexus"))
                .as("typed by the person, never asked of the adapter")
                .isNotNull()
                .extracting(org.fuin.porelo.vault.VaultEntry::value)
                .isEqualTo(TYPED);
    }

    @Test
    void anAddressOnlyTheCheckoutNamesIsNeverOfferedAndSaysWhy() throws Exception {
        install("offering-checkout");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout, said, "y")).as("%s", said).isZero();

        assertThat(asked)
                .as(
                        "a checkout may name any address: no question, the person's secret goes"
                                + " nowhere")
                .isEmpty();
        assertThat(context().credentialRegistry().all()).isEmpty();
        assertThat(vaultHolds()).containsOnlyKeys("a");
        assertThat(said.toString())
                .contains(
                        "not offered: 'Corp Nexus' from the settings of offering-checkout,"
                                + " held in .m2/settings.xml:7 in your settings:"
                                + " 'only the checkout names this address'");
        final Map<?, ?> drafted = answer(checkout);
        assertThat((List<?>) drafted.get("credentials_offered"))
                .as("the draft names no credential for it")
                .isEmpty();
        assertThat(String.valueOf(drafted.get("credentials_not_offered")))
                .contains("only the checkout names this address");
    }

    @Test
    void anIdThatIsNoCredentialIdIsSaidAndAskedAgain() throws Exception {
        install("offering");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();
        answers.addAll(List.of("My Nexus!", "Corp_Nexus", "my-nexus"));
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout, said, "n")).as("%s", said).isZero();

        assertThat(asked).as("asked again after each id that does not fit").hasSize(3);
        assertThat(said.toString())
                .contains("that is no credential id: a lower-case letter, then lower-case")
                .contains("answer y, n or an id");
        assertThat(context().credentialRegistry().all())
                .extracting(org.fuin.porelo.core.credential.Credential::id)
                .containsExactly("my-nexus");
    }

    @Test
    void anotherIdTypedForAnOfferNamesTheRecord() throws Exception {
        install("offering");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();

        assertThat(initAnswering(checkout, new StringWriter(), "my-nexus")).isZero();

        assertThat(context().credentialRegistry().all())
                .extracting(org.fuin.porelo.core.credential.Credential::id)
                .containsExactly("my-nexus");
    }

    @Test
    void aDeclinedOfferedCredentialIsNotStoredAndTheAnswerHoldsNoSecret() throws Exception {
        install("offering");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();

        assertThat(initAnswering(checkout, new StringWriter(), "n")).isZero();

        assertThat(context().credentialRegistry().all()).isEmpty();
        assertThat(vaultHolds()).containsOnlyKeys("a");
        final String answered = Json.write(answer(checkout));
        assertThat(answered)
                .as("the answer proposes the offer and holds no secret")
                .contains("credentials_offered", "corp-nexus", "builder")
                .doesNotContain(FakePlugin.OFFERED_SECRET);
    }

    @Test
    void anOfferWhoseSecretIsGoneFromTheSettingsIsSaidAndNothingIsStored() throws Exception {
        install("offering-gone");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout, said, "y")).as("said, no error: %s", said).isZero();

        assertThat(said.toString())
                .contains("'corp-nexus' was not stored: its secret is no longer in your settings");
        assertThat(context().credentialRegistry().all()).isEmpty();
        assertThat(vaultHolds()).containsOnlyKeys("a");
    }

    @Test
    void severalOffersOfOneServerIdAreOneCredentialEachAndTheSecretIsAskedOnce() throws Exception {
        install("offering-shared");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout, said, "y")).as("%s", said).isZero();

        assertThat(asked).as("one confirmation for each address").hasSize(2);
        assertThat(context().credentialRegistry().all())
                .extracting(org.fuin.porelo.core.credential.Credential::id)
                .as("the first keeps the server id, the repeat gets the host, none collides")
                .containsExactlyInAnyOrder("corp-nexus", "corp-nexus-mirror-example-org");
        assertThat(vaultHolds().get("credential/corp-nexus").value())
                .isEqualTo(FakePlugin.OFFERED_SECRET);
        assertThat(vaultHolds().get("credential/corp-nexus-mirror-example-org").value())
                .as("the server's one secret, stored for each record")
                .isEqualTo(FakePlugin.OFFERED_SECRET);
        assertThat(Files.readAllLines(directory.resolve("secret-asked")))
                .as("the adapter was asked for the secret of the id once")
                .hasSize(1);
        assertThat(said.toString()).doesNotContain(FakePlugin.OFFERED_SECRET);
    }

    @Test
    void aLockedVaultIsSaidAndNothingIsOffered() throws Exception {
        install("offering");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(false, "a");
        typing();
        final StringWriter said = new StringWriter();

        assertThat(initAnswering(checkout, said, "y")).as("a locked vault is no error").isZero();

        assertThat(asked).as("nothing offered").isEmpty();
        assertThat(ran).isEmpty();
        assertThat(said.toString()).contains("vault is locked");
    }

    @Test
    void withJsonNothingIsOffered() throws Exception {
        install("offering");
        final Path checkout = checkout("https://example.org/sample.git");
        vault(true, "a");
        typing();

        assertThat(initAnswering(checkout, new StringWriter(), "y", "--json")).isZero();

        assertThat(asked).as("a program reads the answer; nobody is asked").isEmpty();
        assertThat(ran).isEmpty();
    }

    void install(String name) throws Exception {
        Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context().paths().adapterRoots().getFirst(), name);
        Files.writeString(
                plugin,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin/java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + FakePlugin.class.getName()
                        + "' '"
                        + name
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(plugin, PosixFilePermissions.fromString("rwx------"));
    }

    /** A plugin fixture that reads only settings and returns credential identifiers. */
    public static final class FakePlugin implements Ecosystem {
        private final String name;

        FakePlugin(String name) {
            this.name = name;
        }

        /** Starts the fixture's protocol server. */
        public static void main(String[] args) {
            EcosystemMain.run(
                    new FakePlugin(args[0]), java.util.Arrays.copyOfRange(args, 1, args.length));
        }

        @Override
        public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
            return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                    name,
                    List.of(),
                    org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                            org.fuin.porelo.ecosystem.api.EcosystemContracts.BUILD_TOOL,
                            List.of("basic", "header"),
                            name.equals("resolving")
                                    ? new String[] {"detect", "configure", "resolve"}
                                    : name.startsWith("offering")
                                            ? new String[] {
                                                "detect",
                                                "configure",
                                                "offered-credentials",
                                                "offered-secret"
                                            }
                                            : new String[] {"detect", "configure"}));
        }

        @Override
        public Detection detect(Path checkout, Path home) {
            if (name.equals("unreadable"))
                throw new EcosystemRefused(
                        EcosystemRefused.Reason.UNREADABLE, "settings.xml cannot be read");
            if (name.equals("unrecognized"))
                throw new EcosystemRefused(EcosystemRefused.Reason.NOT_RECOGNIZED, "");
            if (name.startsWith("offering"))
                // What it offers is asked by its own function; it names no credential here.
                return new Detection(
                        new ProjectKind("test", "Test"),
                        List.of(
                                new Finding(
                                        Finding.Part.RULES,
                                        "host.repo.example.org",
                                        "yes",
                                        "settings.xml",
                                        1,
                                        Finding.Origin.CHECKOUT,
                                        false,
                                        "")),
                        List.of(),
                        List.of());
            if (!Files.exists(checkout.resolve("settings.xml")))
                throw new EcosystemRefused(EcosystemRefused.Reason.NOT_RECOGNIZED, "");
            try {
                if (!Files.readString(checkout.resolve("settings.xml")).contains("<server>"))
                    throw new IllegalStateException("fixture needs server settings");
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
            return new Detection(
                    new ProjectKind("test", "Test"),
                    List.of(
                            new Finding(
                                    Finding.Part.RULES,
                                    "host.repo.example.org",
                                    "yes",
                                    "settings.xml",
                                    1,
                                    Finding.Origin.CHECKOUT,
                                    false,
                                    "")),
                    List.of(),
                    List.of());
        }

        /** The secret an offering fixture answers, in the clear as a settings file holds it. */
        static final String OFFERED_SECRET = "adapter-secret-0123";

        private org.fuin.porelo.ecosystem.api.Offer offer(
                String id, String address, boolean typed) {
            return new org.fuin.porelo.ecosystem.api.Offer(
                    id,
                    address,
                    name.equals("offering-checkout")
                            ? org.fuin.porelo.ecosystem.api.Offer.Named.CHECKOUT
                            : org.fuin.porelo.ecosystem.api.Offer.Named.YOURS,
                    org.fuin.porelo.ecosystem.api.Offer.Kind.BASIC,
                    "builder",
                    "",
                    ".m2/settings.xml",
                    7,
                    org.fuin.porelo.ecosystem.api.Offer.Origin.YOURS,
                    typed);
        }

        @Override
        public org.fuin.porelo.ecosystem.api.Offers offeredCredentials(Path checkout, Path home) {
            final List<org.fuin.porelo.ecosystem.api.NotOffered> left =
                    List.of(
                            new org.fuin.porelo.ecosystem.api.NotOffered(
                                    "Old Server",
                                    "it names no login",
                                    ".m2/settings.xml",
                                    12,
                                    org.fuin.porelo.ecosystem.api.Offer.Origin.YOURS));
            if (name.equals("offering-shared"))
                // One server, several repositories: its one secret serves them all.
                return new org.fuin.porelo.ecosystem.api.Offers(
                        List.of(
                                offer("Corp Nexus", "https://repo.example.org/maven/", false),
                                offer("Corp Nexus", "https://mirror.example.org/maven/", false)),
                        left);
            return new org.fuin.porelo.ecosystem.api.Offers(
                    List.of(
                            offer(
                                    "Corp Nexus",
                                    "https://repo.example.org/maven/",
                                    name.equals("offering-typed"))),
                    left);
        }

        @Override
        public String offeredSecret(Path checkout, Path home, String id) {
            try {
                // Seen by a test how often a secret was asked: the plugin is a process of its own.
                Files.writeString(
                        home.resolve("secret-asked"),
                        id + "\n",
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
            if (name.equals("offering-typed") || name.equals("offering-gone"))
                throw new org.fuin.porelo.ecosystem.api.OfferGone(id);
            return OFFERED_SECRET;
        }

        @Override
        public Resolution resolve(
                Path checkout, Path home, List<Finding> findings, List<Tool> tools) {
            try {
                // Seen by a test that no lookup was made.
                Files.writeString(home.resolve("looked-up"), "");
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
            final List<Finding> resolved = new java.util.ArrayList<>(findings);
            resolved.add(
                    new Finding(
                            Finding.Part.TOOLS,
                            "run.proxy",
                            PROXY.equals(System.getenv("HTTPS_PROXY"))
                                    ? "RUN true # looked up through the proxy given"
                                    : "RUN true # looked up without it",
                            "settings.xml",
                            1,
                            Finding.Origin.CHECKOUT,
                            false,
                            ""));
            return new Resolution(resolved, tools);
        }

        @Override
        public List<org.fuin.porelo.ecosystem.api.File> configure(
                List<org.fuin.porelo.ecosystem.api.Repository> repositories) {
            return List.of();
        }
    }
}
