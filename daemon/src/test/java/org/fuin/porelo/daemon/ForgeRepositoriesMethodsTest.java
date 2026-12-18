package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.Adapters;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The repositories the person's credentials reach, through the daemon and an installed adapter. */
class ForgeRepositoriesMethodsTest {

    private static final String FORGE = "https://forge.example/";

    /** A harmless marker, never a token. */
    private static final String TOKEN = "marker-of-the-person";

    @TempDir Path dir;

    private PoreloContext context;

    private final List<Map<String, Object>> credentials = new ArrayList<>();

    @BeforeEach
    void machine() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        Adapters.install(
                context.paths().adapterRoots().get(0),
                StubReader.FORGE,
                "#!/bin/sh\necho \"$1\" >> '"
                        + dir.resolve("starts")
                        + "'\n"
                        + StubReader.ANSWERS
                        + "='"
                        + dir.resolve("answers.json")
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        answers(2, "acme/shop", "acme/barn", "someone/shop-notes");
        credential("forge-token", StubReader.FORGE, FORGE, null, TOKEN);
    }

    private void answers(final int pageSize, final String... names) throws IOException {
        Files.writeString(
                dir.resolve("answers.json"),
                Json.write(
                        Map.of(
                                "gitAddresses",
                                List.of("https://<host>/", "http://127.0.0.1:<port>/"),
                                "token",
                                TOKEN,
                                "directory",
                                Map.of(
                                        "reachablePage",
                                        pageSize,
                                        "reachable",
                                        java.util.Arrays.stream(names)
                                                .map(
                                                        each ->
                                                                Map.of(
                                                                        "fullName",
                                                                        each,
                                                                        "https",
                                                                        FORGE + each,
                                                                        "defaultBranch",
                                                                        "main",
                                                                        "private",
                                                                        true,
                                                                        "push",
                                                                        false))
                                                .toList()))));
    }

    private void credential(
            final String id,
            final String adapter,
            final String address,
            final Credential.@Nullable Scope scope,
            final @Nullable String value)
            throws IOException {
        credential(id, new Credential.Instance(adapter, address, null), scope, value);
    }

    private void credential(
            final String id,
            final Credential.Instance instance,
            final Credential.@Nullable Scope scope,
            final @Nullable String value)
            throws IOException {
        final Path file = dir.resolve(id);
        if (value != null) {
            Files.writeString(file, value);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
        credentials.add(
                new Credential(
                                id,
                                instance,
                                scope,
                                new Credential.Holder("PERSON", null),
                                null,
                                "token",
                                Map.of(),
                                Map.of(),
                                Credential.Source.FILE,
                                file.toString(),
                                null,
                                false)
                        .asMap());
        final Path registry = context.paths().xdg().config().resolve("credentials.yml");
        Files.createDirectories(registry.getParent());
        Files.writeString(registry, Json.write(Map.of("credentials", credentials)) + "\n");
    }

    /** Declares a credential whose value lies in the vault. */
    private void inTheVault(final String id, final String address) throws IOException {
        credentials.add(
                new Credential(
                                id,
                                new Credential.Instance(StubReader.FORGE, address, null),
                                null,
                                new Credential.Holder("PERSON", null),
                                null,
                                "token",
                                Map.of(),
                                Map.of(),
                                Credential.Source.VAULT,
                                null,
                                null,
                                false)
                        .asMap());
        Files.writeString(
                context.paths().xdg().config().resolve("credentials.yml"),
                Json.write(Map.of("credentials", credentials)) + "\n");
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    /** Declares a credential for a part of the forge alone. */
    private void forPart(final String id, final String part, final String value)
            throws IOException {
        credential(id, new Credential.Instance(StubReader.FORGE, FORGE, part), null, value);
    }

    /** The forge shows each token repositories of its own, and honors no other token. */
    private void reachableOf(final Map<String, List<String>> names) throws IOException {
        final Map<String, Object> rows = new java.util.HashMap<>();
        names.forEach(
                (token, each) ->
                        rows.put(
                                StubReader.tokenKey(token),
                                each.stream()
                                        .map(
                                                name ->
                                                        Map.of(
                                                                "fullName",
                                                                name,
                                                                "https",
                                                                FORGE + name,
                                                                "private",
                                                                true,
                                                                "push",
                                                                !TOKEN.equals(token)))
                                        .toList()));
        Files.writeString(
                dir.resolve("answers.json"),
                Json.write(
                        Map.of(
                                "gitAddresses",
                                List.of("https://<host>/"),
                                "directory",
                                Map.of("reachableOf", rows))));
    }

    // Harm: a person whose tokens belong to one owner each is told to store a token they have.
    @Test
    void credentialsForPartsOfAForgeAloneListWhatEachReaches() throws Exception {
        credentials.clear();
        forPart("of-acme", "acme", "marker-acme");
        forPart("of-other", "other", "marker-other");
        reachableOf(
                Map.of("marker-acme", List.of("acme/shop"), "marker-other", List.of("other/barn")));

        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "ForgeRepositories", Map.of());
                    assertThat(reply.get("refused")).as("the refused").isEqualTo(List.of());
                    assertThat(field(reply, "fullName"))
                            .as("the repositories of both")
                            .containsExactlyInAnyOrder("acme/shop", "other/barn");
                });
    }

    // Harm: another owner's repositories are missing without a word.
    @Test
    void aCredentialForAPartIsAskedBesideTheOneForTheWholeAndEachRepositoryIsThereOnce()
            throws Exception {
        forPart("of-other", "other", "marker-other");
        reachableOf(
                Map.of(
                        TOKEN,
                        List.of("acme/shop", "other/public"),
                        "marker-other",
                        List.of("other/public", "other/barn", "acme/shop")));

        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "ForgeRepositories", Map.of());
                    assertThat(reply.get("refused")).as("the refused").isEqualTo(List.of());
                    assertThat(field(reply, "fullName"))
                            .as("each repository once")
                            .containsExactlyInAnyOrder("acme/shop", "other/public", "other/barn");
                    final Map<Object, Object> push = new java.util.HashMap<>();
                    for (final Object row : (List<?>) reply.get("repositories")) {
                        push.put(((Map<?, ?>) row).get("fullName"), ((Map<?, ?>) row).get("push"));
                    }
                    assertThat(push)
                            .as("what the credential for that part says of it")
                            .isEqualTo(
                                    Map.of(
                                            "acme/shop",
                                            false,
                                            "other/public",
                                            true,
                                            "other/barn",
                                            true));
                });
    }

    // Harm: the person renews the wrong one of two tokens.
    @Test
    void aRefusalNamesTheCredentialAndThePartItIsForAndTheOthersStillAnswer() throws Exception {
        credentials.clear();
        forPart("of-acme", "acme", "marker-acme");
        forPart("of-other", "other", "marker-ended");
        reachableOf(Map.of("marker-acme", List.of("acme/shop")));

        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "ForgeRepositories", Map.of());
                    assertThat(field(reply, "fullName")).containsExactly("acme/shop");
                    assertThat((List<?>) reply.get("refused")).as("the refused").hasSize(1);
                    final Map<?, ?> refused = (Map<?, ?>) ((List<?>) reply.get("refused")).get(0);
                    assertThat(refused.get("instance")).isEqualTo(FORGE);
                    assertThat(refused.get("reason")).isEqualTo("credential-refused");
                    assertThat(String.valueOf(refused.get("detail")))
                            .startsWith("credential of-other for other: ")
                            .doesNotContain("marker");
                });
    }

    // Harm: a token stored for Git alone is sent to the forge's interface.
    @Test
    void aCredentialForAnotherServiceIsNotAskedBesideOneThatLists() throws Exception {
        credential(
                "for-git",
                new Credential.Instance(StubReader.FORGE, FORGE, "other"),
                new Credential.Scope("git", List.of("fetch")),
                "marker-git");

        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "ForgeRepositories", Map.of());
                    assertThat(reply.get("refused")).as("the refused").isEqualTo(List.of());
                    assertThat(served()).as("starts of the adapter's service").isEqualTo(1);
                });
    }

    // Harm: the log names the person's private repositories, or holds the token that reads them.
    @Test
    void noLogLineHoldsTheTokenOrARepository() throws Exception {
        answers(1, "acme/marker-private", "acme/a\u202eb");
        final ByteArrayOutputStream logged = new ByteArrayOutputStream();
        final PrintStream out = System.out;
        final PrintStream err = System.err;
        System.setOut(new PrintStream(logged, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(logged, true, StandardCharsets.UTF_8));
        try {
            serving(
                    client ->
                            assertThat(call(client, "ForgeRepositories", Map.of()))
                                    .as("the reply")
                                    .containsKey("reading"));
        } finally {
            System.setOut(out);
            System.setErr(err);
        }

        assertThat(logged.toString(StandardCharsets.UTF_8))
                .as("what was printed")
                .doesNotContain(TOKEN)
                .doesNotContain("marker-private");
    }

    private static Map<String, Object> call(
            final VarlinkClient client, final String method, final Map<String, Object> fields) {
        return client.call(PoreloDaemon.INTERFACE + "." + method, fields);
    }

    private static List<Object> field(final Map<String, Object> reply, final String name) {
        return ((List<?>) reply.get("repositories"))
                .stream().<Object>map(each -> ((Map<?, ?>) each).get(name)).toList();
    }

    private long served() throws IOException {
        return Files.readAllLines(dir.resolve("starts")).stream()
                .filter(each -> !"describe".equals(each))
                .count();
    }

    // Harm: the window has no list to choose a repository from, or the token leaves with it.
    @Test
    void everyPageOfTheForgeIsAnsweredWithWhatAStartTakes() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "ForgeRepositories", Map.of());

                    assertThat(reply.get("refused")).as("the refused").isEqualTo(List.of());
                    assertThat(field(reply, "fullName"))
                            .as("the rows of both pages")
                            .containsExactly("acme/shop", "acme/barn", "someone/shop-notes");
                    assertThat(((List<?>) reply.get("repositories")).getFirst())
                            .as("a row")
                            .isEqualTo(
                                    Map.of(
                                            "instance",
                                            FORGE,
                                            "adapter",
                                            StubReader.FORGE,
                                            "fullName",
                                            "acme/shop",
                                            "https",
                                            FORGE + "acme/shop",
                                            "defaultBranch",
                                            "main",
                                            "private",
                                            true,
                                            "push",
                                            false));
                    assertThat(Json.write(reply)).as("the whole reply").doesNotContain(TOKEN);
                });
    }

    // Harm: each letter typed reads every page of every forge again.
    @Test
    void aReadingIsSearchedAgainWithoutStartingTheAdapter() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> first =
                            call(client, "ForgeRepositories", Map.of("search", "BARN"));
                    assertThat(field(first, "fullName")).as("found").containsExactly("acme/barn");
                    final long before = served();

                    final Map<String, Object> again =
                            call(
                                    client,
                                    "ForgeRepositories",
                                    Map.of("search", "shop", "reading", first.get("reading")));

                    assertThat(field(again, "fullName"))
                            .as("found in all that was read")
                            .containsExactly("acme/shop", "someone/shop-notes");
                    assertThat(before).as("starts of the adapter's service").isEqualTo(1);
                    assertThat(served()).as("starts after the second search").isEqualTo(before);
                });
    }

    @Test
    void aReadingThatIsNotKeptIsNamedByBothMethods() throws Exception {
        serving(
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> each :
                            Map.<String, Map<String, Object>>of(
                                            "ForgeRepositories", Map.of("reading", "gone"),
                                            "ForgeRepositoriesPage",
                                                    Map.of("reading", "gone", "from", 1))
                                    .entrySet()) {
                        final VarlinkException refused =
                                catchThrowableOfType(
                                        VarlinkException.class,
                                        () -> call(client, each.getKey(), each.getValue()));
                        assertThat(refused).as(each.getKey()).isNotNull();
                        assertThat(refused.getErrorName())
                                .as(each.getKey())
                                .isEqualTo(PoreloDaemon.INTERFACE + ".ForgeReadingGone");
                        assertThat(refused.getParameters()).isEqualTo(Map.of("reading", "gone"));
                    }
                });
    }

    /** The refusal of the one instance asked, without any repository. */
    private Map<String, Object> refusal(final String instance) throws Exception {
        final List<Map<String, Object>> found = new ArrayList<>();
        serving(
                client -> {
                    final Map<String, Object> reply =
                            call(client, "ForgeRepositories", Map.of("instance", instance));
                    assertThat(reply.get("repositories")).as("its rows").isEqualTo(List.of());
                    assertThat((List<?>) reply.get("refused")).as("the refused").hasSize(1);
                    ((Map<?, ?>) ((List<?>) reply.get("refused")).getFirst())
                            .forEach(
                                    (key, value) -> {
                                        if (found.isEmpty()) {
                                            found.add(new java.util.HashMap<>());
                                        }
                                        found.getFirst().put(String.valueOf(key), value);
                                    });
                });
        assertThat(found.getFirst()).as("the instance named").containsEntry("instance", instance);
        assertThat(Json.write(found.getFirst())).as("its words").doesNotContain(TOKEN);
        return found.getFirst();
    }

    // Harm: a person is told that there is nothing, where storing one token would show it.
    @Test
    void aCredentialForAnotherServiceOrWithoutAValueSaysWhatToStore() throws Exception {
        credential(
                "for-git",
                StubReader.FORGE,
                "https://git.example/",
                new Credential.Scope("git", List.of("fetch")),
                TOKEN);
        credential("empty", StubReader.FORGE, "https://empty.example/", null, null);

        final Map<String, Object> other = refusal("https://git.example/");
        assertThat(other).as("no credential answers").containsEntry("reason", "no-credential");
        assertThat(new java.util.HashMap<Object, Object>((Map<?, ?>) other.get("missing")))
                .as("what to store")
                .containsKeys("need", "storeCommand")
                .doesNotContainKey("credential");
        final Map<String, Object> empty = refusal("https://empty.example/");
        assertThat(empty).as("no value is held").containsEntry("reason", "no-credential");
        assertThat(((Map<?, ?>) empty.get("missing")).get("credential"))
                .as("whose value is missing")
                .isEqualTo("empty");
    }

    // Harm: a token is sent unencrypted, or to an adapter it was not stored for.
    @Test
    void anInstanceNotReachedOverHttpsIsRefusedInWordsAndLentNoToken() throws Exception {
        credential("plain", StubReader.FORGE, "http://127.0.0.1:3000/", null, TOKEN);

        final Map<String, Object> plain = refusal("http://127.0.0.1:3000/");

        assertThat(plain).as("the reason").containsEntry("reason", "unreachable");
        assertThat(String.valueOf(plain.get("detail")))
                .as("why")
                .contains("not reached over https");
        assertThat(served()).as("starts of the adapter's service").isZero();
    }

    @Test
    void aTokenTheForgeDoesNotHonorIsRefusedByName() throws Exception {
        credential("old", StubReader.FORGE, "https://old.example/", null, "marker-of-another");

        assertThat(refusal("https://old.example/"))
                .as("the reason")
                .containsEntry("reason", "credential-refused");
    }

    // Harm: a person is told to store a token that lies in the vault already.
    @Test
    void aCredentialInALockedVaultSaysThatTheVaultIsLocked() throws Exception {
        context.vault().write(Map.of(), new byte[32]);
        inTheVault("kept", "https://kept.example/");

        assertThat(refusal("https://kept.example/"))
                .as("the refusal")
                .containsEntry("reason", "vault-locked")
                .doesNotContainKey("missing");
    }

    @Test
    void anAdapterThatListsNoRepositoriesIsNotSupportedAndLentNoToken() throws Exception {
        final Path file = dir.resolve("answers.json");
        Files.writeString(
                file,
                Files.readString(file).replaceFirst("\\{", "{\"leaveOut\": [\"reachable\"], "));

        assertThat(refusal(FORGE)).as("the refusal").containsEntry("reason", "not-supported");
        assertThat(served()).as("starts of the adapter's service").isZero();
    }

    // Harm: an adapter for any host is lent the token of a host another adapter is made for.
    @Test
    void anInstanceAnotherAdapterCoversMoreSpecificallyLendsNoToken() throws Exception {
        final AdapterDescription stub = new StubReader(dir.resolve("answers.json")).describe();
        Adapters.install(
                context.paths().adapterRoots().get(0),
                "specific",
                "#!/bin/sh\ncat <<'EOF'\n"
                        + Json.write(
                                new AdapterDescription("specific", stub.services(), List.of(FORGE))
                                        .asMap())
                        + "\nEOF\n");

        assertThat(refusal(FORGE))
                .as("the refusal")
                .containsEntry("reason", "not-supported")
                .hasEntrySatisfying(
                        "detail", detail -> assertThat(detail).asString().contains("no token"));
        assertThat(served()).as("starts of the adapter's service").isZero();
    }

    // Harm: the list is shorter than the person's credentials, and nothing says so.
    @Test
    void anInstanceWhoseAdapterIsNotInstalledIsNamed() throws Exception {
        credential("left", "gone", "https://left.example/", null, TOKEN);

        assertThat(refusal("https://left.example/"))
                .as("the refusal")
                .containsEntry("reason", "not-supported")
                .containsEntry("detail", "the adapter gone is not installed");
    }

    // Harm: an adapter that fails to start, which no answer is kept of, holds up each instance
    // anew.
    @Test
    void aCallDescribesTheAdaptersOnceForAllItsInstances() throws Exception {
        credential("second", StubReader.FORGE, "https://second.example/", null, TOKEN);
        final Path described = dir.resolve("failing-starts");
        Adapters.install(
                context.paths().adapterRoots().get(0),
                "failing",
                "#!/bin/sh\necho \"$1\" >> '" + described + "'\nexit 1\n");

        serving(
                client -> {
                    final int before = starts(described);
                    call(client, "ForgeRepositories", Map.of());
                    assertThat(starts(described) - before)
                            .as("times the failing adapter was asked to describe itself")
                            .isEqualTo(1);
                });
    }

    private static int starts(final Path file) throws IOException {
        return Files.exists(file) ? Files.readAllLines(file).size() : 0;
    }

    // Harm: what does not fit one message fails the call or is cut short.
    @Test
    void moreThanOneMessageHoldsIsPagedOverTheWire() throws Exception {
        final String[] names = new String[4000];
        for (int i = 0; i < names.length; i++) {
            names[i] = "acme/" + ("r".repeat(99) + "/").repeat(6) + i;
        }
        answers(500, names);
        serving(
                client -> {
                    final Map<String, Object> first = call(client, "ForgeRepositories", Map.of());
                    assertThat(first.get("refused")).as("the refused").isEqualTo(List.of());
                    final Map<?, ?> paged = (Map<?, ?>) first.get("paged");
                    assertThat(paged.get("total")).as("rows in all").isEqualTo((long) names.length);
                    final List<Object> all = new ArrayList<>(field(first, "fullName"));
                    Object next = paged.get("next");
                    while (next != null) {
                        final Map<String, Object> page =
                                call(
                                        client,
                                        "ForgeRepositoriesPage",
                                        Map.of("reading", paged.get("reading"), "from", next));
                        all.addAll(field(page, "fullName"));
                        next = page.get("next");
                    }
                    assertThat(all.equals(List.of(names))).as("every row once, in order").isTrue();
                });
    }

    // Harm: a provider's key is sent to a forge, or named as a forge that does not answer.
    @Test
    void aCredentialForWhatIsNoForgeNamesNoInstance() throws Exception {
        credential("model", "someprovider", "https://model.example/", null, TOKEN);
        final Path provider =
                context.paths().xdg().data().resolve("providers").resolve("someprovider.yaml");
        Files.createDirectories(provider.getParent());
        Files.writeString(
                provider,
                """
                name: someprovider
                upstream: https://model.example
                dialects: { preview: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """);
        assertThat(context.providers()).as("the providers").containsKey("someprovider");
        credential(
                "packages",
                "gone",
                "https://packages.example/",
                new Credential.Scope("packages", List.of()),
                TOKEN);

        serving(
                client ->
                        assertThat(call(client, "ForgeRepositories", Map.of()).get("refused"))
                                .as("the refused")
                                .isEqualTo(List.of()));
    }
}
