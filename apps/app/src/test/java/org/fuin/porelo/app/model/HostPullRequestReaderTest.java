package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.account.ReviewLendingAt;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.ProjectTaking;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HostPullRequestReaderTest {

    // Harm: a pull request of work no gate held reads as any other, its one line crowded out.
    @Test
    void theGatesTrailerIsKeptBesideTheHelpersAndNeverCrowdedOut() {
        final java.util.List<String> lines =
                new java.util.ArrayList<>(
                        java.util.Collections.nCopies(60, "Assisted-by: a tool, a model"));
        lines.add("Reviewed-by: somebody");
        lines.add("Porelo-Gate: none");

        assertThat(HostPullRequestReader.trailers(lines))
                .hasSize(50)
                .contains("Porelo-Gate: none")
                .doesNotContain("Reviewed-by: somebody");
    }

    @TempDir Path dir;
    private PoreloContext context;
    private Project project;
    private Path conf;
    private String head;
    private static final String TOKEN = "a".repeat(40);
    private static final char[] PASSWORD = "test-only-password".toCharArray();

    @BeforeEach
    void fixture() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir.resolve("home"));
        context =
                new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0);
        holdToken(3001);
        context.asking(prompt -> PASSWORD.clone())
                .openIfShut(true, true, new PrintWriter(Writer.nullWriter()));
        conf = context.paths().hostDirectory().resolve("forge.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(
                conf, "name=forge.example\naccount=forge\nadapter=forgejo\ngit_port=3001\n");
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project:\n"
                        + "  name: demo\n"
                        + "  security_class: guarded\n"
                        + "  central: https://central.example/demo.git\n"
                        + "image:\n"
                        + "  from: ubuntu:24.04\n");
        final Path carried = conf.resolveSibling("organization/projects");
        Files.createDirectories(carried);
        Files.writeString(
                carried.resolve("demo.json"),
                Json.write(
                        Map.of(
                                "project",
                                "demo",
                                "revision",
                                "",
                                "address",
                                "https://central.example/demo.git",
                                "signing_keys",
                                List.of())));
        // The host's published carry state: the project carried, its repositories not named.
        hostStatus(
                "{\"project\":\"demo\",\"read_at\":\"2026-11-09T10:00:00Z\",\"repositories\":[]}");
        project = ProjectReader.plain().read(file);
        final Path mirror = GateSupport.mirror(context, project);
        Files.createDirectories(mirror);
        git(mirror, "init", "--bare");
        final String tree = git(mirror, "mktree");
        head =
                context.runner()
                        .runOrFail(
                                Command.of("git", "--git-dir=" + mirror, "commit-tree", tree)
                                        .withEnvironment(
                                                Map.of(
                                                        "GIT_CONFIG_GLOBAL",
                                                        "/dev/null",
                                                        "GIT_CONFIG_NOSYSTEM",
                                                        "1",
                                                        "GIT_AUTHOR_NAME",
                                                        "Writer",
                                                        "GIT_AUTHOR_EMAIL",
                                                        "writer@example.org",
                                                        "GIT_COMMITTER_NAME",
                                                        "Signer",
                                                        "GIT_COMMITTER_EMAIL",
                                                        "signer@example.org"))
                                        .withInput(
                                                "Reviewed work\n\n"
                                                        + "Assisted-by: Tool\n"
                                                        + "Co-Authored-By: Helper"
                                                        + " <help@example.org>\n"))
                        .trimmedOutput();
    }

    /**
     * The person's token at the host's forge, declared where the host's forge settings say it is.
     */
    private void holdToken(final int port) {
        final org.fuin.porelo.core.credential.Credential record =
                new org.fuin.porelo.core.credential.Credential(
                        "host-forge-example-person",
                        new org.fuin.porelo.core.credential.Credential.Instance(
                                "forgejo", "http://127.0.0.1:" + port + "/", null),
                        null,
                        NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false);
        try {
            new CredentialDeclarations(context).recordOnly(record);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        context.vault()
                .write(
                        Map.of(record.vaultName(), CredentialSecrets.bind(record, TOKEN)),
                        PASSWORD.clone());
    }

    @AfterEach
    void forget() {
        if (context != null)
            new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                    .forget();
    }

    private String git(Path mirror, String... arguments) {
        final var command = new java.util.ArrayList<>(List.of("git", "--git-dir=" + mirror));
        command.addAll(List.of(arguments));
        return context.runner()
                .runOrFail(
                        Command.of(command)
                                .withInput("")
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1")))
                .trimmedOutput();
    }

    /** What the stand-in adapter is asked for one page. */
    private record Ask(String upstream, ReviewFacts.State state, @Nullable String cursor) {
        /** The repository asked, as {@code <owner>/<repo>}. */
        String copy() {
            final String path = URI.create(upstream).getPath();
            return path.substring(1, path.length() - ".git".length());
        }

        /** Whether the repository asked is this copy. */
        boolean of(String copy) {
            return copy().equals(copy);
        }
    }

    /** A stand-in for the host forge's adapter. */
    @FunctionalInterface
    private interface Forge {
        PullRequestPage answer(Ask ask);
    }

    /** What the stand-in says of itself: where it keeps a head is nowhere a real forge does. */
    private AdapterDescription described =
            new AdapterDescription("stand-in", List.of(), List.of())
                    .withFacts(facts("refs/proposed/<number>/tip"));

    private static ForgeFacts facts(final @Nullable String ref) {
        return new ForgeFacts(
                List.of(), List.of(), null, null, List.of(), null, null, ref, "host-user", null);
    }

    /** A reader whose adapter is the given stand-in, asked only as the host forge is. */
    private HostPullRequestReader reader(Forge forge) {
        final Supplier<HostReview> review =
                () ->
                        new HostReview() {
                            @Override
                            public PullRequestPage page(
                                    ForgeAccess access,
                                    String upstream,
                                    ReviewFacts.State state,
                                    @Nullable String cursor) {
                                assertThat(access.api())
                                        .as("only the configured host forge's loopback")
                                        .isEqualTo("http://127.0.0.1:" + port() + "/");
                                assertThat(access.token())
                                        .as("the person's stored token is used")
                                        .isEqualTo(TOKEN);
                                return forge.answer(new Ask(upstream, state, cursor));
                            }

                            @Override
                            public PullRequest open(
                                    ForgeAccess access,
                                    String upstream,
                                    String branch,
                                    String title,
                                    String body) {
                                throw new AssertionError("a read opens nothing");
                            }

                            @Override
                            public AdapterDescription description() {
                                return described;
                            }

                            @Override
                            public void close() {}
                        };
        return new HostPullRequestReader(
                context,
                conf,
                HostPullRequestReaderTest::roots,
                review,
                ReviewLendingAt.files(
                        conf, FeatureLocks.at(features()), HostPullRequestReaderTest::roots));
    }

    private static Map<String, Object> roots(Path path) {
        return Map.of("uid", 0, "mode", Files.isDirectory(path) ? 0040755 : 0100644);
    }

    /** The host's feature folder, with the forge's lock as its installation leaves it. */
    private Path features() {
        final Path features = conf.resolveSibling("features");
        try {
            if (Files.notExists(features)) {
                Files.createDirectories(features.resolve("forge.d"));
                Files.createFile(features.resolve("forge.lock"));
            }
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        return features;
    }

    // Harm: the forge is removed between the list and the fetch, another program takes its port,
    // and the person's token goes there.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"another-port", "no-forge-file", "no-lock-file"})
    void aForgeThatChangedAfterTheListWasReadIsAskedForNoHead(String change) throws Exception {
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        try (var server = new ReviewForge(forge)) {
            final var reader =
                    reader(
                            ask -> {
                                final var listed = openList(ask);
                                try {
                                    switch (change) {
                                        case "another-port" ->
                                                Files.writeString(
                                                        conf,
                                                        Files.readString(conf)
                                                                .replaceAll(
                                                                        "git_port=\\d+",
                                                                        "git_port=3001"));
                                        case "no-forge-file" -> Files.delete(conf);
                                        default -> Files.delete(features().resolve("forge.lock"));
                                    }
                                } catch (java.io.IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                                return listed;
                            });
            assertThatThrownBy(() -> reader.open(project))
                    .isInstanceOfSatisfying(
                            HostPullRequestReader.Refused.class,
                            refused -> assertThat(refused.reason()).isEqualTo("forge"))
                    .hasMessageContaining("no token is lent");
            assertThat(server.asked).as("requests git made of the port").isEmpty();
        }
    }

    /** The port the host's forge settings name now. */
    private int port() {
        try {
            for (String line : Files.readAllLines(conf)) {
                if (line.startsWith("git_port=")) return Integer.parseInt(line.substring(9));
            }
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        throw new AssertionError("no git_port");
    }

    private PullRequestRow row(Ask ask, long number, ReviewFacts.State state) {
        return new PullRequestRow(
                "http://127.0.0.1:" + port() + "/" + ask.copy() + "/pulls/" + number,
                number,
                "Review\nthis\u001b[31m",
                head,
                state,
                PullRequestOpening.UNKNOWN);
    }

    private static PullRequestPage page(PullRequestRow... rows) {
        return new PullRequestPage(List.of(rows), null);
    }

    /** The forge's one open review, number 7, in the repository asked. */
    private PullRequestPage openList(Ask ask) {
        return ask.state() == ReviewFacts.State.OPEN
                ? page(row(ask, 7, ReviewFacts.State.OPEN))
                : none();
    }

    private static PullRequestPage none() {
        return page();
    }

    /** The forge's review 7 as it ends: merged once {@code merged} is set. */
    private PullRequestPage lifecycle(Ask ask, AtomicBoolean merged) {
        return switch (ask.state()) {
            case OPEN -> merged.get() ? none() : openList(ask);
            case MERGED -> merged.get() ? page(row(ask, 7, ReviewFacts.State.MERGED)) : none();
            case CLOSED -> none();
        };
    }

    /** A forge that refuses every call, as the adapter says it. */
    private static PullRequestPage refused(ForgeReviewRefused.Reason reason) {
        throw new ForgeReviewRefused(reason);
    }

    private void carriedFor(String account) throws Exception {
        Files.deleteIfExists(dir.resolve("project.yml"));
        final Path persons = conf.resolveSibling("organization/persons");
        Files.createDirectories(persons);
        Files.writeString(persons.resolve(account + ".json"), "{\"projects\":[\"demo\"]}");
        Files.writeString(
                conf.resolveSibling("organization/projects/demo.json"),
                Json.write(
                        Map.of(
                                "project", "demo",
                                "revision", "",
                                "address", "https://central.example/demo.git",
                                "signing_keys", List.of(),
                                "repositories", List.of("shop", "docs"))));
        hostStatus(
                """
                {"project":"demo","read_at":"2026-11-09T10:00:00Z","repositories":[],
                 "state":"carried","host_repositories":[
                   {"repository":"shop","state":"taken"},
                   {"repository":"docs","state":"not-carried"}]}
                """);
        final Path shop = GateSupport.mirror(context, "demo", "shop");
        Files.createDirectories(shop);
        git(shop, "init", "--bare");
        Files.writeString(
                shop.resolve("objects/info/alternates"),
                GateSupport.mirror(context, project).resolve("objects") + "\n");
        assertThat(ProjectSource.resolve(context, "demo").file())
                .as("no project file placed, written or registered")
                .isNull();
    }

    @Test
    void aCarriedProjectAnswersBeforeItsFirstStart() throws Exception {
        carriedFor(System.getProperty("user.name"));
        takeForReview();
        final List<String> asked = new java.util.ArrayList<>();
        final var reader =
                reader(
                        ask -> {
                            asked.add(ask.copy());
                            return openList(ask);
                        });

        assertThat(reader.open("demo"))
                .extracting(HostPullRequestReader.Pull::repository)
                .containsExactly("demo", "shop");
        assertThat(asked).containsExactly("demo/demo", "demo/shop");
    }

    @Test
    void aCarriedProjectCanBePolledAgainAfterTaking() throws Exception {
        carriedFor(System.getProperty("user.name"));
        takeForReview();
        final AtomicBoolean merged = new AtomicBoolean();
        final var reader = reader(ask -> lifecycle(ask, merged));
        final var first = reader.poll("demo", List.of());
        merged.set(true);

        final var second = reader.poll("demo", first.open());

        assertThat(second.open()).isEmpty();
        assertThat(second.ended())
                .extracting(HostPullRequestReader.Pull::repository)
                .containsExactly("demo", "shop");
        assertThat(second.ended()).allMatch(row -> row.state().equals("merged"));
    }

    @Test
    void anotherPersonsCarriedProjectIsStillRefused() throws Exception {
        carriedFor(System.getProperty("user.name") + "-other");
        final var reader =
                reader(
                        ask -> {
                            throw new AssertionError(
                                    "another person's repositories must not be read");
                        });

        assertThatThrownBy(() -> reader.open("demo"))
                .isInstanceOf(org.fuin.porelo.core.project.ProjectException.class)
                .hasMessage("no project 'demo' here. This machine has: default");
    }

    @Test
    void carryingTheWholeProjectUsesItsPublishedRepositoryNames() throws Exception {
        carriedFor(System.getProperty("user.name"));
        final Path record = conf.resolveSibling("organization/projects/demo.json");
        Files.writeString(record, Files.readString(record).replace("[\"shop\",\"docs\"]", "[]"));
        takeForReview();
        final var reader = reader(ask -> openList(ask));

        assertThat(reader.open("demo"))
                .extracting(HostPullRequestReader.Pull::repository)
                .containsExactly("demo", "shop");
    }

    @Test
    void aProjectFileStillBoundsTheRepositoriesReadByName() throws Exception {
        carriedFor(System.getProperty("user.name"));
        final Path file = context.paths().projects().defaultProjectFile("demo");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: demo
                  security_class: guarded
                  central: https://central.example/demo.git
                image:
                  from: ubuntu:24.04
                """);
        final var reader = reader(ask -> openList(ask));

        assertThat(reader.open("demo"))
                .extracting(HostPullRequestReader.Pull::repository)
                .containsExactly("demo");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void anUnplacedProjectAnswersWithFetchedMakersAfterTaking(boolean existingMirror)
            throws Exception {
        carriedFor(System.getProperty("user.name"));
        takeForReview();
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        if (existingMirror) {
            Files.createDirectories(mirror);
            git(mirror, "init", "--bare");
            Files.writeString(mirror.resolve("kept"), "the gate alone writes here");
        }
        final Map<String, String> before = snapshot(mirror);
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        try (var server = new ReviewForge(forge)) {
            final var rows =
                    reader(ask -> ask.of("demo/shop") ? none() : openList(ask)).open("demo");
            assertThat(rows)
                    .singleElement()
                    .satisfies(
                            row -> {
                                assertThat(row.author()).isEqualTo("Writer <writer@example.org>");
                                assertThat(row.committer())
                                        .isEqualTo("Signer <signer@example.org>");
                                assertThat(row.trailers())
                                        .containsExactly(
                                                "Assisted-by: Tool",
                                                "Co-Authored-By: Helper <help@example.org>");
                            });
            assertThat(server.asked).contains("/demo/demo.git/info/refs");
            assertThat(snapshot(mirror)).as("the gate's mirror is never written").isEqualTo(before);
            if (!existingMirror) assertThat(mirror).doesNotExist();
            final Path store = context.paths().xdg().state().resolve("reviews/demo/demo.git");
            assertThat(git(store, "rev-parse", "refs/porelo/review")).isEqualTo(head);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 33})
    void aFetchedHeadIsKeptInOnePackAndNeverFetchedAgain(int mebibytes) throws Exception {
        // A fetch every round of a watch would grow the store and ask the forge without end.
        carriedFor(System.getProperty("user.name"));
        takeForReview();
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        if (mebibytes > 0) {
            final byte[] content = new byte[mebibytes * 1024 * 1024];
            new java.util.Random(17).nextBytes(content);
            final var env =
                    Map.of(
                            "GIT_CONFIG_GLOBAL",
                            "/dev/null",
                            "GIT_CONFIG_NOSYSTEM",
                            "1",
                            "GIT_AUTHOR_NAME",
                            "Writer",
                            "GIT_AUTHOR_EMAIL",
                            "writer@example.org",
                            "GIT_COMMITTER_NAME",
                            "Signer",
                            "GIT_COMMITTER_EMAIL",
                            "signer@example.org");
            final String blob =
                    context.runner()
                            .runOrFail(
                                    Command.of(
                                                    "git",
                                                    "--git-dir=" + forge,
                                                    "hash-object",
                                                    "-w",
                                                    "--stdin")
                                            .withBinaryInput(content)
                                            .withChosenEnvironment(env))
                            .trimmedOutput();
            final String tree =
                    context.runner()
                            .runOrFail(
                                    Command.of("git", "--git-dir=" + forge, "mktree")
                                            .withInput("100644 blob " + blob + "\tlarge.bin\n")
                                            .withChosenEnvironment(env))
                            .trimmedOutput();
            head =
                    context.runner()
                            .runOrFail(
                                    Command.of("git", "--git-dir=" + forge, "commit-tree", tree)
                                            .withInput("A large review head\n")
                                            .withChosenEnvironment(env))
                            .trimmedOutput();
        }
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        try (var server = new ReviewForge(forge)) {
            final var reader = reader(ask -> ask.of("demo/shop") ? none() : openList(ask));
            assertThat(reader.open("demo")).hasSize(1);
            assertThat(reader.open("demo")).hasSize(1);
            assertThat(server.asked.stream().filter(path -> path.endsWith("/info/refs")))
                    .as("a head kept from the first round is read again, not fetched again")
                    .hasSize(1);
            final Path store = context.paths().xdg().state().resolve("reviews/demo/demo.git");
            try (var files = Files.walk(store.resolve("objects"))) {
                assertThat(
                                files.filter(Files::isRegularFile)
                                        .map(each -> store.resolve("objects").relativize(each))
                                        .filter(each -> !each.startsWith("pack"))
                                        .toList())
                        .as("the shallow head stays packed")
                        .isEmpty();
            }
            try (var packs = Files.list(store.resolve("objects/pack"))) {
                final var files = packs.filter(each -> each.toString().endsWith(".pack")).toList();
                assertThat(files).hasSize(1);
                if (mebibytes > 0)
                    assertThat(Files.size(files.getFirst())).isGreaterThan(32L * 1024 * 1024);
            }
        }
    }

    @Test
    void aStoreOfTheOtherHashIsMadeAnewRatherThanRefusingForever() throws Exception {
        // One answer naming a 64-digit head made a sha256 store that refused every later read.
        carriedFor(System.getProperty("user.name"));
        takeForReview();
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        final Path store = context.paths().xdg().state().resolve("reviews/demo/demo.git");
        Files.createDirectories(store);
        git(store, "init", "--bare", "--object-format=sha256");
        try (var server = new ReviewForge(forge)) {
            assertThat(reader(ask -> ask.of("demo/shop") ? none() : openList(ask)).open("demo"))
                    .singleElement()
                    .satisfies(
                            row ->
                                    assertThat(row.author())
                                            .isEqualTo("Writer <writer@example.org>"));
        }
    }

    @Test
    void aRedirectOfTheReviewFetchNeverReceivesThePersonsToken() throws Exception {
        carriedFor(System.getProperty("user.name"));
        takeForReview();
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        try (var server = new ReviewForge(forge, true)) {
            assertThatThrownBy(
                            () ->
                                    reader(ask -> ask.of("demo/shop") ? none() : openList(ask))
                                            .open("demo"))
                    .isInstanceOfSatisfying(
                            HostPullRequestReader.Refused.class,
                            refusal -> assertThat(refusal.reason()).isEqualTo("makers"));
            assertThat(server.asked)
                    .as("git follows no redirect with the person's token")
                    .containsExactly("/demo/demo.git/info/refs");
        }
    }

    @Test
    void onlyAnUnplacedProjectCarriedForThisPersonIsTakenFirst() throws Exception {
        assertThat(reader(ask -> openList(ask)).takesFirst("demo"))
                .as("not carried for this person: left to the read's own refusal, untaken")
                .isFalse();
        carriedFor(System.getProperty("user.name"));
        assertThat(reader(ask -> openList(ask)).takesFirst("demo")).isTrue();
        takeForReview();
        assertThat(reader(ask -> openList(ask)).takesFirst("demo")).as("placed already").isFalse();
    }

    // Harm: the head is looked for where another forge keeps one, and its makers are not found or
    // are another's.
    @Test
    void anAdapterThatNamesNoRefOfAHeadRefusesTheRepositoryByTheAdaptersName() throws Exception {
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        try (var server = new ReviewForge(forge)) {
            described = described.withFacts(facts(null));

            final var round = reader(ask -> openList(ask)).poll(project, List.of());

            assertThat(round.open()).isEmpty();
            assertThat(round.refused())
                    .singleElement()
                    .satisfies(
                            refusal -> {
                                assertThat(refusal.reason()).isEqualTo("forge");
                                assertThat(refusal.message())
                                        .isEqualTo(
                                                "the forge adapter stand-in does not name the ref"
                                                        + " of a pull request's head; install one"
                                                        + " that does");
                            });
            assertThat(server.asked).as("git asked the forge nothing").isEmpty();
        }
    }

    @Test
    void aReviewWhoseHeadIsHereIsReadWithoutTheRef() {
        described = described.withFacts(facts(null));

        assertThat(reader(ask -> openList(ask)).open(project)).hasSize(1);
    }

    @Test
    void aFetchedHeadMustEqualTheRowAndNeverCreatesTheGateMirror() throws Exception {
        final Path mirror = GateSupport.mirror(context, project);
        final Path forge = mirror.resolveSibling("forge.git");
        Files.move(mirror, forge);
        git(forge, "update-ref", "refs/proposed/7/tip", head);
        try (var server = new ReviewForge(forge)) {
            head = "b".repeat(40);
            assertThatThrownBy(() -> reader(ask -> openList(ask)).open(project))
                    .isInstanceOfSatisfying(
                            HostPullRequestReader.Refused.class,
                            refusal -> assertThat(refusal.reason()).isEqualTo("makers"));
            assertThat(server.asked).contains("/demo/demo.git/info/refs");
            assertThat(mirror).doesNotExist();
        }
    }

    @Test
    void anUnplacedProjectNeverGuessesCopiesFromRepositoryKeys() throws Exception {
        carriedFor(System.getProperty("user.name"));
        final List<String> asked = new java.util.ArrayList<>();
        final var reader =
                reader(
                        ask -> {
                            asked.add(ask.copy());
                            return none();
                        });
        assertThatThrownBy(() -> reader.open("demo"))
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        refusal -> assertThat(refusal.reason()).isEqualTo("not-carried"));
        assertThat(asked).isEmpty();
    }

    @Test
    void aRepositoryKeyUsesTheCopyNamedByItsCentralAddress() throws Exception {
        carriedFor(System.getProperty("user.name"));
        takeForReview("product");
        final List<String> asked = new java.util.ArrayList<>();
        reader(
                        ask -> {
                            asked.add(ask.copy());
                            return none();
                        })
                .open("demo");
        assertThat(asked).containsExactly("demo/demo", "demo/product");
    }

    private Map<String, String> snapshot(Path directory) throws Exception {
        final Map<String, String> result = new java.util.TreeMap<>();
        if (!Files.exists(directory)) return result;
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(
                        directory.relativize(path).toString(),
                        java.util.HexFormat.of()
                                .formatHex(
                                        java.security.MessageDigest.getInstance("SHA-256")
                                                .digest(Files.readAllBytes(path))));
            }
        }
        return result;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"pending", "waiting-for-token", "held", "refused", "cannot-say"})
    void anUnplacedProjectRequiresACarriedState(String state) throws Exception {
        carriedFor(System.getProperty("user.name"));
        if (state.equals("cannot-say")) hostStatus("not JSON");
        else
            hostStatus(
                    Json.write(
                            Map.of(
                                    "project",
                                    "demo",
                                    "state",
                                    state,
                                    "read_at",
                                    java.time.Instant.now().toString(),
                                    "repositories",
                                    List.of())));
        assertThat(
                        new HostCentral(
                                        conf.resolveSibling("organization/central"),
                                        path ->
                                                Map.of(
                                                        "uid",
                                                        0,
                                                        "mode",
                                                        Files.isDirectory(path)
                                                                ? 0040755
                                                                : 0100644))
                                .status("demo")
                                .state())
                .isEqualTo(state);
        assertThatThrownBy(
                        () ->
                                reader(
                                                ask -> {
                                                    throw new AssertionError(
                                                            "no request without carrying");
                                                })
                                        .open("demo"))
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        refusal -> assertThat(refusal.reason()).isEqualTo("not-carried"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"pending", "waiting-for-token", "held", "refused", "cannot-say"})
    void aWithheldProjectIsRefusedBeforeItIsTaken(String state) throws Exception {
        // Taking lends this person a forge token and fetches: never for what the host withholds.
        carriedFor(System.getProperty("user.name"));
        if (state.equals("cannot-say")) hostStatus("not JSON");
        else
            hostStatus(
                    Json.write(
                            Map.of(
                                    "project",
                                    "demo",
                                    "state",
                                    state,
                                    "read_at",
                                    java.time.Instant.now().toString(),
                                    "repositories",
                                    List.of())));
        assertThatThrownBy(() -> reader(ask -> openList(ask)).takesFirst("demo"))
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        refusal -> assertThat(refusal.reason()).isEqualTo("not-carried"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"organization/projects/demo.json", "organization/persons/"})
    void anUnplacedProjectRefusesMalformedHostFiles(String file) throws Exception {
        carriedFor(System.getProperty("user.name"));
        final Path malformed =
                conf.resolveSibling(
                        file.endsWith("/")
                                ? file + System.getProperty("user.name") + ".json"
                                : file);
        Files.writeString(malformed, "{not JSON");
        assertThatThrownBy(
                        () ->
                                reader(
                                                ask -> {
                                                    throw new AssertionError(
                                                            "no request from a malformed record");
                                                })
                                        .open("demo"))
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        refusal -> assertThat(refusal.reason()).isEqualTo("not-carried"));
    }

    private void takeForReview() throws Exception {
        takeForReview("shop");
    }

    private void takeForReview(String copyName) throws Exception {
        final var carried =
                OrganizationProjects.host(conf.resolveSibling("organization/projects"), "demo");
        assertThat(carried).isNotNull();
        try (var source =
                new RegistryCheckout(Files.createDirectory(dir.resolve("signed-project")))) {
            source.write(
                    "project.yml",
                    "project:\n  name: demo\n  security_class: guarded\n  central: https://central.example/demo.git\nimage:\n  from: ubuntu:24.04\nrepositories:\n  shop:\n    upstream: https://upstream.example/shop.git\n    central: https://central.example/shop.git\n"
                            .replace(
                                    "central.example/shop.git",
                                    "central.example/" + copyName + ".git"));
            source.commit("michael");
            Files.writeString(
                    conf.resolveSibling("organization/projects/demo.json"),
                    Json.write(
                            Map.of(
                                    "project",
                                    "demo",
                                    "revision",
                                    "",
                                    "address",
                                    "https://central.example/demo.git",
                                    "fetch_from",
                                    "file://" + source.repo,
                                    "repositories",
                                    carried.repositories(),
                                    "signing_keys",
                                    List.of(
                                            Map.of(
                                                    "login",
                                                    "admin",
                                                    "role",
                                                    "admin",
                                                    "key",
                                                    source.key("michael"),
                                                    "valid_from",
                                                    "2000-01-01",
                                                    "valid_until",
                                                    "2999-01-01")))));
            assertThat(ProjectSource.resolve(context, "demo").file()).isNull();
            ProjectTaking.takeToAsk(context, "demo");
            assertThat(ProjectSource.resolve(context, "demo").file()).isNotNull();
        }
    }

    private final class ReviewForge implements AutoCloseable {
        private final com.sun.net.httpserver.HttpServer server;
        private final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();

        ReviewForge(Path repository) throws Exception {
            this(repository, false);
        }

        ReviewForge(Path repository, boolean redirect) throws Exception {
            git(repository, "update-server-info");
            server =
                    com.sun.net.httpserver.HttpServer.create(
                            new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    exchange -> {
                        final String path = exchange.getRequestURI().getPath();
                        if (redirect) {
                            asked.add(path);
                            exchange.getResponseHeaders()
                                    .set(
                                            "Location",
                                            "http://127.0.0.1:"
                                                    + ReviewForge.this.server.getAddress().getPort()
                                                    + "/stolen"
                                                    + path);
                            exchange.sendResponseHeaders(307, -1);
                            exchange.close();
                            return;
                        }
                        assertThat(path)
                                .isIn("/demo/demo.git/info/refs", "/demo/demo.git/git-upload-pack");
                        asked.add(path);
                        final String authorization =
                                "Basic "
                                        + java.util.Base64.getEncoder()
                                                .encodeToString(
                                                        ("host-user:" + TOKEN)
                                                                .getBytes(StandardCharsets.UTF_8));
                        assertThat(exchange.getRequestHeaders().getFirst("Authorization"))
                                .isEqualTo(authorization);
                        assertThat(exchange.getLocalAddress().getAddress().isLoopbackAddress())
                                .isTrue();
                        final boolean advertise = path.endsWith("/info/refs");
                        final var arguments =
                                new java.util.ArrayList<>(
                                        List.of("git", "upload-pack", "--stateless-rpc"));
                        if (advertise) arguments.add("--advertise-refs");
                        arguments.add(repository.toString());
                        final var builder = new ProcessBuilder(arguments);
                        builder.environment()
                                .putAll(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1"));
                        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
                        final var process = builder.start();
                        try (var input = process.getOutputStream()) {
                            if (!advertise) exchange.getRequestBody().transferTo(input);
                        }
                        final byte[] bytes = process.getInputStream().readAllBytes();
                        try {
                            assertThat(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
                                    .isTrue();
                            assertThat(process.exitValue()).isZero();
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new java.io.IOException(ex);
                        } finally {
                            process.destroyForcibly();
                        }
                        exchange.getResponseHeaders()
                                .set(
                                        "Content-Type",
                                        "application/x-git-upload-pack-"
                                                + (advertise ? "advertisement" : "result"));
                        exchange.sendResponseHeaders(200, 0);
                        try (var out = exchange.getResponseBody()) {
                            if (advertise)
                                out.write(
                                        "001e# service=git-upload-pack\n0000"
                                                .getBytes(StandardCharsets.UTF_8));
                            out.write(bytes);
                        }
                        exchange.close();
                    });
            server.start();
            Files.writeString(
                    conf,
                    "name=forge.example\naccount=forge\nadapter=forgejo\ngit_port="
                            + server.getAddress().getPort()
                            + "\n");
            holdToken(server.getAddress().getPort());
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    @Test
    void anOpenReviewNamesOnlyTheMakersOfItsMirrorCommit() {
        // Forge-supplied maker names must not impersonate the people whose work is reviewed.
        final var reader =
                reader(
                        ask -> {
                            assertThat(ask.upstream())
                                    .as("the copy's git address at the configured host forge")
                                    .isEqualTo("http://127.0.0.1:3001/demo/demo.git");
                            assertThat(ask.state())
                                    .as("the open ones")
                                    .isEqualTo(ReviewFacts.State.OPEN);
                            assertThat(ask.cursor()).as("the first page").isNull();
                            return openList(ask);
                        });

        assertThat(reader.open(project))
                .as("one review with makers measured from git")
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.number()).as("the forge's review number").isEqualTo(7);
                            assertThat(row.head()).as("the exact commit reviewed").isEqualTo(head);
                            assertThat(row.author())
                                    .as("git's author")
                                    .isEqualTo("Writer <writer@example.org>");
                            assertThat(row.committer())
                                    .as("git's committer")
                                    .isEqualTo("Signer <signer@example.org>");
                            assertThat(row.trailers())
                                    .as("git's help trailers")
                                    .containsExactly(
                                            "Assisted-by: Tool",
                                            "Co-Authored-By: Helper <help@example.org>");
                            assertThat(row.title())
                                    .as("outside text is one safe shown line")
                                    .doesNotContain("\n", "\u001b");
                        });
    }

    @Test
    void aReviewThatMergesBetweenPollsEndsWithMerged() {
        // A vanished open row must not leave an already merged review awaiting approval forever.
        final AtomicBoolean merged = new AtomicBoolean();
        final var reader = reader(ask -> lifecycle(ask, merged));
        final var first = reader.open(project);
        merged.set(true);

        final var second = reader.poll(project, first);

        assertThat(second.open()).as("merged reviews leave the open list").isEmpty();
        assertThat(second.ended())
                .as("one confirmed terminal event")
                .singleElement()
                .satisfies(
                        row ->
                                assertThat(row.state())
                                        .as("merged is distinct from closed")
                                        .isEqualTo("merged"));
        assertThat(reader.poll(project, second.open()).ended())
                .as("the terminal event is not repeated")
                .isEmpty();
    }

    @Test
    void aReviewThatClosesBetweenPollsEndsWithClosedFoundAfterTheMergedList() {
        final AtomicBoolean gone = new AtomicBoolean();
        final List<ReviewFacts.State> asked = new java.util.ArrayList<>();
        final var reader =
                reader(
                        ask -> {
                            asked.add(ask.state());
                            return switch (ask.state()) {
                                case OPEN -> gone.get() ? none() : openList(ask);
                                case MERGED -> none();
                                case CLOSED -> page(row(ask, 7, ReviewFacts.State.CLOSED));
                            };
                        });
        final var first = reader.open(project);
        gone.set(true);

        final var round = reader.poll(project, first);

        assertThat(round.ended())
                .singleElement()
                .satisfies(row -> assertThat(row.state()).as("closed").isEqualTo("closed"));
        assertThat(asked.subList(asked.size() - 3, asked.size()))
                .as("the open list, then the merged, then the closed")
                .containsExactly(
                        ReviewFacts.State.OPEN, ReviewFacts.State.MERGED, ReviewFacts.State.CLOSED);
    }

    @Test
    void aReviewFoundInNeitherEndedListIsKeptAndRefusedAsAnUnusableAnswer() {
        final AtomicBoolean gone = new AtomicBoolean();
        final var reader = reader(ask -> gone.get() ? none() : openList(ask));
        final var first = reader.open(project);
        gone.set(true);

        final var round = reader.poll(project, first);

        assertThat(round.ended()).as("never ended on the forge's silence").isEmpty();
        assertThat(round.kept()).as("kept").isEqualTo(first);
        assertThat(round.refused())
                .singleElement()
                .satisfies(
                        refusal -> {
                            assertThat(refusal.reason()).isEqualTo("forge-answer");
                            assertThat(refusal.asMap())
                                    .as("what crosses the wire: no status, no path")
                                    .isEqualTo(
                                            Map.of(
                                                    "repository",
                                                    "demo",
                                                    "reason",
                                                    "forge-answer",
                                                    "message",
                                                    "the host forge returned an unusable review"
                                                            + " answer; repair the forge and ask"
                                                            + " again"));
                        });
    }

    @Test
    void anEndedListPastTheBoundKeepsTheReviewAndRefusesTheRepository() {
        final AtomicBoolean gone = new AtomicBoolean();
        final var mergedPages = new java.util.concurrent.atomic.AtomicInteger();
        final var reader =
                reader(
                        ask -> {
                            if (ask.state() == ReviewFacts.State.MERGED)
                                mergedPages.incrementAndGet();
                            return ask.state() == ReviewFacts.State.OPEN
                                    ? gone.get() ? none() : openList(ask)
                                    : endless(ask);
                        });
        final var first = reader.open(project);
        gone.set(true);

        final var round = reader.poll(project, first);

        assertThat(mergedPages.get())
                .as("the merged scan stops at the bound")
                .isEqualTo(HostReviews.MOST_PAGES);
        assertThat(round.kept()).as("kept past the bound").isEqualTo(first);
        assertThat(round.refused())
                .singleElement()
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("forge-answer"));
    }

    @Test
    void aNumberTwiceInAnEndedListKeepsTheReviewAndRefusesTheRepository() {
        final AtomicBoolean gone = new AtomicBoolean();
        final var reader =
                reader(
                        ask ->
                                switch (ask.state()) {
                                    case OPEN -> gone.get() ? none() : openList(ask);
                                    case MERGED ->
                                            page(
                                                    row(ask, 7, ReviewFacts.State.MERGED),
                                                    row(ask, 7, ReviewFacts.State.MERGED));
                                    case CLOSED -> none();
                                });
        final var first = reader.open(project);
        gone.set(true);

        final var round = reader.poll(project, first);

        assertThat(round.ended()).as("not ended on an answer that repeats a number").isEmpty();
        assertThat(round.kept()).as("kept").isEqualTo(first);
        assertThat(round.refused())
                .singleElement()
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("forge-answer"));
    }

    @Test
    void aNumberBothMergedAndClosedKeepsTheReviewAndRefusesTheRepository() {
        final AtomicBoolean gone = new AtomicBoolean();
        final var reader =
                reader(
                        ask ->
                                switch (ask.state()) {
                                    case OPEN -> gone.get() ? none() : openList(ask);
                                    case MERGED -> page(row(ask, 7, ReviewFacts.State.MERGED));
                                    case CLOSED -> page(row(ask, 7, ReviewFacts.State.CLOSED));
                                });
        final var first = reader.open(project);
        gone.set(true);

        final var round = reader.poll(project, first);

        assertThat(round.ended())
                .as("not ended on two answers that contradict each other")
                .isEmpty();
        assertThat(round.kept()).as("kept").isEqualTo(first);
        assertThat(round.refused())
                .singleElement()
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("forge-answer"));
    }

    /** A list that never ends: a page with the next one's number as its cursor, past the bound. */
    private PullRequestPage endless(Ask ask) {
        final int page = ask.cursor() == null ? 0 : Integer.parseInt(ask.cursor());
        return new PullRequestPage(
                List.of(row(ask, 1000L + page, ask.state())), String.valueOf(page + 1));
    }

    @Test
    void anAnswerNotTheHostForgesIsRefusedAsAnUnusableAnswer() {
        final String origin = "http://127.0.0.1:3001/demo/demo/pulls/7";
        for (final PullRequestRow bad :
                List.of(
                        withUrl("http://127.0.0.1:3002/demo/demo/pulls/7"),
                        withUrl("https://127.0.0.1:3001/demo/demo/pulls/7"),
                        withUrl("http://localhost:3001/demo/demo/pulls/7"),
                        withUrl("http://127.0.0.1:3001/demo/shop/pulls/7"),
                        withUrl("http://127.0.0.1:3001/demo/demo/../../demo/shop/pulls/7"),
                        withUrl("http://127.0.0.1:3001/demo/demo/%2e%2e/shop/pulls/7"),
                        withUrl("http://127.0.0.1:3001/demo/demo//pulls/7"),
                        withNumber(0),
                        withUrl("http://u@127.0.0.1:3001/demo/demo/pulls/7"),
                        withUrl(origin + "?t=" + TOKEN),
                        withUrl("http://127.0.0.1:3001/demo/demo/pulls/7#" + TOKEN),
                        withState(ReviewFacts.State.MERGED),
                        withHead(TOKEN),
                        withHead("a".repeat(39)))) {
            final var reader = reader(ask -> page(bad));

            assertThatThrownBy(() -> reader.open(project))
                    .as(bad.toString())
                    .isInstanceOfSatisfying(
                            HostPullRequestReader.Refused.class,
                            ex -> assertThat(ex.reason()).isEqualTo("forge-answer"))
                    .hasMessageNotContaining(TOKEN);
        }
    }

    private PullRequestRow withUrl(String url) {
        return new PullRequestRow(
                url, 7, "Review", head, ReviewFacts.State.OPEN, PullRequestOpening.UNKNOWN);
    }

    private PullRequestRow withNumber(long number) {
        return new PullRequestRow(
                "http://127.0.0.1:3001/demo/demo/pulls/7",
                number,
                "Review",
                head,
                ReviewFacts.State.OPEN,
                PullRequestOpening.UNKNOWN);
    }

    private PullRequestRow withState(ReviewFacts.State state) {
        return new PullRequestRow(
                "http://127.0.0.1:3001/demo/demo/pulls/7",
                7,
                "Review",
                head,
                state,
                PullRequestOpening.UNKNOWN);
    }

    private PullRequestRow withHead(String commit) {
        return new PullRequestRow(
                "http://127.0.0.1:3001/demo/demo/pulls/7",
                7,
                "Review",
                commit,
                ReviewFacts.State.OPEN,
                PullRequestOpening.UNKNOWN);
    }

    @Test
    void aNumberTwiceOrACursorRepeatedIsRefused() {
        final var twice =
                reader(
                        ask ->
                                page(
                                        row(ask, 7, ReviewFacts.State.OPEN),
                                        row(ask, 7, ReviewFacts.State.OPEN)));
        final var pages = new java.util.concurrent.atomic.AtomicInteger();
        final var repeated =
                reader(
                        ask -> {
                            pages.incrementAndGet();
                            return new PullRequestPage(
                                    List.of(
                                            row(
                                                    ask,
                                                    ask.cursor() == null ? 1 : 2,
                                                    ReviewFacts.State.OPEN)),
                                    "same");
                        });

        for (final var reader : List.of(twice, repeated)) {
            assertThatThrownBy(() -> reader.open(project))
                    .isInstanceOfSatisfying(
                            HostPullRequestReader.Refused.class,
                            ex -> assertThat(ex.reason()).isEqualTo("forge-answer"));
        }
        assertThat(pages.get())
                .as("the repeated cursor is refused at the second page, not at the bound")
                .isEqualTo(2);
    }

    @Test
    void aVaultWithoutThePersonsTokenAnswersATypedErrorNamingTheNeedAndTheCredential() {
        // Missing person credentials must not silently fall back to another identity or mint a
        // token.
        context.vault().write(Map.of(), PASSWORD.clone());
        final var reader =
                reader(
                        ask -> {
                            throw new AssertionError("no request without the person's token");
                        });

        assertThatThrownBy(() -> reader.open(project))
                .as("a named missing-token outcome with the available next action")
                .satisfies(
                        ex ->
                                assertThat(ex.getClass().getSimpleName())
                                        .as("typed missing-token outcome")
                                        .isEqualTo("MissingToken"))
                .hasMessageContainingAll(
                        "review: read",
                        "forgejo@http://127.0.0.1:3001/",
                        "person",
                        "porelo host forge-token")
                .hasMessageNotContaining(".person");
    }

    private Project threeRepositories(String carried) throws Exception {
        final Path file = dir.resolve("three.yml");
        Files.writeString(
                file,
                """
                project:
                  name: demo
                  security_class: guarded
                  central: https://central.example/demo.git
                image:
                  from: ubuntu:24.04
                repositories:
                  shop:
                    upstream: "https://upstream.example/shop.git"
                    central: "https://central.example/shop.git"
                  docs:
                    upstream: "https://upstream.example/docs.git"
                    central: "https://central.example/docs.git"
                """);
        Files.writeString(
                conf.resolveSibling("organization/projects/demo.json"),
                Json.write(
                        Map.of(
                                "project",
                                "demo",
                                "revision",
                                "",
                                "address",
                                "https://central.example/demo.git",
                                "signing_keys",
                                List.of(),
                                "repositories",
                                List.of(carried.split(",")))));
        return ProjectReader.plain().read(file);
    }

    private void hostStatus(String content) throws Exception {
        final Path central = conf.resolveSibling("organization/central");
        Files.createDirectories(central);
        Files.writeString(central.resolve("demo.json"), content);
    }

    @Test
    void onlyTheRepositoriesTheHostStatusNamesTakenAreAsked() throws Exception {
        // A repository the window shows as not carried here must be neither asked nor refused.
        final StringBuilder yml =
                new StringBuilder(
                        """
                        project:
                          name: demo
                          security_class: guarded
                          central: https://central.example/demo.git
                        image:
                          from: ubuntu:24.04
                        repositories:
                        """);
        final StringBuilder rows = new StringBuilder();
        for (int i = 1; i <= 18; i++) {
            yml.append("  r")
                    .append(i)
                    .append(":\n    upstream: \"https://upstream.example/r")
                    .append(i)
                    .append(".git\"\n    central: \"https://central.example/r")
                    .append(i)
                    .append(".git\"\n");
            rows.append(i == 1 ? "" : ",")
                    .append("{\"repository\":\"r")
                    .append(i)
                    .append("\",\"state\":\"")
                    .append(i <= 3 ? "taken" : "not-carried")
                    .append("\"}");
        }
        final Path file = dir.resolve("nineteen.yml");
        Files.writeString(file, yml);
        hostStatus(
                "{\"project\":\"demo\",\"read_at\":\"2026-11-09T10:00:00Z\",\"repositories\":[],"
                        + "\"state\":\"carried\",\"host_repositories\":["
                        + rows
                        + "]}");
        final Project nineteen = ProjectReader.plain().read(file);
        final List<String> asked = new java.util.ArrayList<>();
        final var reader =
                reader(
                        ask -> {
                            asked.add(ask.copy());
                            // Only the copies taken here exist on the host's forge.
                            return ask.copy().matches("demo/(demo|r[123])")
                                    ? none()
                                    : refused(ForgeReviewRefused.Reason.NO_SUCH_REPOSITORY);
                        });

        final var round = reader.poll(nineteen, List.of());

        assertThat(asked)
                .as("the project's own and the three the host status names taken")
                .containsExactly("demo/demo", "demo/r1", "demo/r2", "demo/r3");
        assertThat(round.refused()).as("no repository not carried is refused").isEmpty();
    }

    @Test
    void aHostStatusThatDoesNotReadRefusesTheWholeRead() throws Exception {
        // Asking nothing must not answer as an empty review list when the carry state is unknown.
        hostStatus("not json");
        final var reader =
                reader(
                        ask -> {
                            throw new AssertionError("nothing is asked: " + ask.copy());
                        });

        assertThatThrownBy(() -> reader.poll(project, List.of()))
                .as("the read is refused as not carried, saying the carry state does not read")
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        ex -> assertThat(ex.reason()).as("why").isEqualTo("not-carried"))
                .hasMessageContaining("carry state");
    }

    @Test
    void aProjectTheHostHoldsRefusesTheReadRatherThanAnsweringNoReviews() throws Exception {
        // A project held, pending or refused here skipped every repository and answered an empty
        // list, which reads as no reviews.
        hostStatus(
                "{\"project\":\"demo\",\"read_at\":\"2026-11-09T10:00:00Z\",\"repositories\":[],"
                        + "\"state\":\"held\",\"why\":\"held by the organization\"}");
        final var reader =
                reader(
                        ask -> {
                            throw new AssertionError("nothing is asked: " + ask.copy());
                        });

        assertThatThrownBy(() -> reader.poll(project, List.of()))
                .as("refused as not carried, naming the host's state")
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        ex -> assertThat(ex.reason()).as("why").isEqualTo("not-carried"))
                .hasMessageContaining("held");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldReviewLoanOfAnyCodeKeepsOnlyItsWordsInTheHostsRead(final int code) {
        // The host's read answers a reason and words, no exit code: every code ends the same.
        final var reader =
                reader(
                        ask -> {
                            throw new org.fuin.porelo.build.api.LendingRefused(
                                    "the forge loan is withheld", code);
                        });
        assertThatThrownBy(() -> reader.open(project))
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo("forge"))
                .hasMessage("the forge loan is withheld");
    }

    @Test
    void aRefusedTokenRefusesTheWholeReadAndSaysHowToRenewIt() {
        // A token the forge refuses is shared by every repository; the person must learn to renew
        // it.
        final var reader = reader(ask -> refused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));

        assertThatThrownBy(() -> reader.open(project))
                .as("a refused token refuses the read as the token's")
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        ex ->
                                assertThat(ex.reason())
                                        .as("the token's own reason")
                                        .isEqualTo("forge-token"))
                .hasMessage(
                        "the host forge refuses the person token; renew it with porelo host"
                                + " forge-token")
                .satisfies(
                        ex ->
                                assertThat(ex.getMessage())
                                        .as("neither the token nor the host's address")
                                        .doesNotContain(TOKEN, "127.0.0.1"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "NO_SUCH_REPOSITORY,forge-access,the host forge's repository is not there for this person -"
                + " its first copy is not made yet or the person is not admitted; an administrator of"
                + " the host makes it or admits them",
        "UNREACHABLE,forge,the host forge failed or could not be asked through its adapter; ask for"
                + " reviews again later",
        "RATE_LIMITED,forge,the host forge failed or could not be asked through its adapter; ask"
                + " for reviews again later"
    })
    void oneRepositorysErrorRefusesThatRepositoryAloneAndSaysWhy(
            ForgeReviewRefused.Reason said, String reason, String words) throws Exception {
        // One repository's error must not hide the reviews of the others, nor leave which one
        // unsaid.
        final Project three = threeRepositories("demo,shop,docs");
        final var reader =
                reader(
                        ask ->
                                ask.of("demo/shop")
                                        ? refused(said)
                                        : ask.of("demo/demo") ? openList(ask) : none());

        final var round = reader.poll(three, List.of());

        assertThat(round.open())
                .as("the other repositories' reviews are answered")
                .singleElement()
                .satisfies(
                        row -> assertThat(row.repository()).as("its repository").isEqualTo("demo"));
        assertThat(round.refused())
                .as("the refused repository is named with its reason")
                .singleElement()
                .satisfies(
                        refusal ->
                                assertThat(refusal.asMap())
                                        .as(
                                                "the reply map pinned: its keys and values, with no"
                                                        + " status and no path")
                                        .isEqualTo(
                                                Map.of(
                                                        "repository",
                                                        "shop",
                                                        "reason",
                                                        reason,
                                                        "message",
                                                        words)));
        assertThat(round.asMap())
                .as("the refusal crosses the wire beside the open list")
                .containsKey("refused");
        assertThat(Json.write(round.asMap()))
                .as("no status, no path, no secret, no address")
                .doesNotContain("\"status\"", "\"path\"", TOKEN, "127.0.0.1", "/api/");
    }

    @Test
    void aReviewOfARefusedRepositoryIsKeptAndEndedOnceItAnswersAgain() {
        // A review merged while its repository could not be read must neither vanish nor end twice.
        final AtomicBoolean refused = new AtomicBoolean();
        final AtomicBoolean merged = new AtomicBoolean();
        final var reader =
                reader(
                        ask ->
                                refused.get()
                                        ? refused(ForgeReviewRefused.Reason.UNREACHABLE)
                                        : lifecycle(ask, merged));
        final var first = reader.open(project);
        refused.set(true);
        merged.set(true);

        final var during = reader.poll(project, first);

        assertThat(during.open()).as("nothing is answered open while refused").isEmpty();
        assertThat(during.ended()).as("a refusal never ends a review").isEmpty();
        assertThat(during.kept()).as("the earlier row is kept for the next round").isEqualTo(first);
        refused.set(false);
        final var after =
                reader.poll(
                        project,
                        java.util.stream.Stream.concat(
                                        during.open().stream(), during.kept().stream())
                                .toList());
        assertThat(after.ended())
                .as("the merge is reported once the repository answers")
                .singleElement()
                .satisfies(row -> assertThat(row.state()).as("merged").isEqualTo("merged"));
        assertThat(after.refused()).as("no refusal once it answers").isEmpty();
    }

    @Test
    void aConfirmingReadThatFailsKeepsTheReviewInsteadOfEndingIt() {
        // A forge failure on one review's own page must not read as that review being closed.
        final AtomicBoolean gone = new AtomicBoolean();
        final var reader =
                reader(
                        ask ->
                                ask.state() != ReviewFacts.State.OPEN
                                        ? refused(ForgeReviewRefused.Reason.UNREACHABLE)
                                        : gone.get() ? none() : openList(ask));
        final var first = reader.open(project);
        gone.set(true);

        final var round = reader.poll(project, first);

        assertThat(round.ended()).as("not ended").isEmpty();
        assertThat(round.kept()).as("kept").isEqualTo(first);
        assertThat(round.refused())
                .as("the repository is refused with the forge's reason")
                .singleElement()
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("forge"));
    }

    @Test
    void aReviewOfARepositoryNoLongerCarriedRefusesThatRepositoryAlone() throws Exception {
        // Dropping one repository from the host must not stop the reviews of the others.
        final Project three = threeRepositories("demo,docs");
        final var old =
                new HostPullRequestReader.Pull(
                        "shop", 3, "Old", head, "Writer", "Signer", List.of(), "open");
        final var reader =
                reader(
                        ask -> {
                            assertThat(ask.copy())
                                    .as("a repository the host does not carry is never asked")
                                    .isNotEqualTo("demo/shop");
                            return ask.of("demo/demo") ? openList(ask) : none();
                        });

        final var round = reader.poll(three, List.of(old));

        assertThat(round.open()).as("the carried repositories answer").hasSize(1);
        assertThat(round.ended()).as("not ended").isEmpty();
        assertThat(round.kept()).as("kept").containsExactly(old);
        assertThat(round.refused())
                .as("named as no longer carried")
                .singleElement()
                .satisfies(
                        refusal -> {
                            assertThat(refusal.repository()).as("which").isEqualTo("shop");
                            assertThat(refusal.reason()).as("why").isEqualTo("not-carried");
                        });
    }

    @Test
    void keptRowsAreCarriedWhateverTheirNumber() throws Exception {
        // A project's open reviews are all watched, however many a refused repository keeps.
        final Project three = threeRepositories("demo,shop,docs");
        final List<HostPullRequestReader.Pull> earlier =
                java.util.stream.LongStream.rangeClosed(1, 500)
                        .mapToObj(
                                n ->
                                        new HostPullRequestReader.Pull(
                                                "shop", n, "Old", head, "Writer", "Signer",
                                                List.of(), "open"))
                        .toList();
        final var reader =
                reader(
                        ask ->
                                ask.of("demo/shop")
                                        ? refused(ForgeReviewRefused.Reason.UNREACHABLE)
                                        : ask.of("demo/demo") ? openList(ask) : none());

        final var round = reader.poll(three, earlier);

        assertThat(round.kept()).as("every kept row").isEqualTo(earlier);
        assertThat(round.open()).as("the open row besides them").hasSize(1);
    }

    @Test
    void aForgeWithMoreThanFiveHundredOpenPullsIsReadWholeWithinTheBound() {
        // Every page up to the bound is read: a project's open reviews are never cut at a count.
        final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        final var reader =
                reader(
                        ask -> {
                            asked.add(String.valueOf(ask.cursor()));
                            return numbered(ask, 501, 50);
                        });

        assertThat(reader.open(project))
                .as("all 501 open pulls")
                .extracting(HostPullRequestReader.Pull::number)
                .containsExactlyElementsOf(
                        java.util.stream.LongStream.rangeClosed(1, 501).boxed().toList());
        assertThat(asked)
                .as("eleven pages, each asked with the cursor the one before gave")
                .containsExactly(
                        "null", "50", "100", "150", "200", "250", "300", "350", "400", "450",
                        "500");
    }

    /** The first {@code total} open pulls, {@code size} to a page, the offset as the cursor. */
    private PullRequestPage numbered(Ask ask, long total, int size) {
        final int from = ask.cursor() == null ? 0 : Integer.parseInt(ask.cursor());
        final List<PullRequestRow> rows = new java.util.ArrayList<>();
        for (long n = from + 1L; n <= Math.min(total, from + size); n++) {
            rows.add(row(ask, n, ReviewFacts.State.OPEN));
        }
        return new PullRequestPage(rows, from + size < total ? String.valueOf(from + size) : null);
    }

    @Test
    void aReadPastTheLastPageTheBoundAllowsIsRefusedAsAnUnusableAnswer() {
        final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        final var reader =
                reader(
                        ask -> {
                            asked.add(String.valueOf(ask.cursor()));
                            return endless(ask);
                        });

        assertThatThrownBy(() -> reader.open(project))
                .isInstanceOfSatisfying(
                        HostPullRequestReader.Refused.class,
                        ex -> assertThat(ex.reason()).as("why").isEqualTo("forge-answer"));
        assertThat(asked).as("exactly the bound's pages").hasSize(HostReviews.MOST_PAGES);
    }

    @Test
    void refusalsFollowTheCarriedRepositoriesWhateverOrderTheRowsCameIn() throws Exception {
        // A watch sends only changed answers; a refusal list in shifting order would read as
        // changed.
        final Project three = threeRepositories("demo,shop,docs");
        final var reader =
                reader(
                        ask ->
                                ask.of("demo/demo")
                                        ? none()
                                        : ask.state() != ReviewFacts.State.OPEN
                                                ? refused(ForgeReviewRefused.Reason.UNREACHABLE)
                                                : ask.of("demo/shop")
                                                        ? refused(
                                                                ForgeReviewRefused.Reason
                                                                        .UNREACHABLE)
                                                        : none());
        final var docs =
                new HostPullRequestReader.Pull(
                        "docs", 4, "Old", head, "Writer", "Signer", List.of(), "open");
        final var gone =
                new HostPullRequestReader.Pull(
                        "gone", 5, "Old", head, "Writer", "Signer", List.of(), "open");

        assertThat(reader.poll(three, List.of(gone, docs)).refused())
                .as("carried repositories first in their order, then those no longer carried")
                .extracting(HostPullRequestReader.Refusal::repository)
                .containsExactly("shop", "docs", "gone");
    }
}
