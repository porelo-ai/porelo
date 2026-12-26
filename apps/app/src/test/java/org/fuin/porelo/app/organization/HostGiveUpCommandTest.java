package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.build.api.AdminProtocol;
import org.fuin.porelo.build.api.RawForgeAdapter;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.ForgeReadKeys;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.forge.InstalledForgeAdapter;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Guards giving a host up: its keys removed at the central forge and only then its identity
 * deleted; a key left there named with where it is removed; the token sent nowhere else.
 */
class HostGiveUpCommandTest {

    private static final String TOKEN = "invented-central-token-7c21";
    private static final String HOST = "build";
    private static final String ORG_KEY = key("org");
    private static final String APP_KEY = key("app");
    private static final String LIB_KEY = key("lib");
    private static final String TITLE = "porelo host build project shop";

    @TempDir private Path dir;
    private final byte[] share = new byte[32];
    private boolean open = true;
    private PoreloContext context;

    /** What each repository lists, by its path at the forge's API. */
    private final Map<String, List<Map<String, Object>>> listed = new HashMap<>();

    private final Map<String, Integer> listStatus = new HashMap<>();
    private final List<String> deleted = new ArrayList<>();
    private final List<String> tokens = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();
    private @Nullable Runnable onDelete;
    private final java.util.Set<String> repeating = new java.util.HashSet<>();

    /** What an adapter that writes its answers by hand says for the app repository, if set. */
    private @Nullable Map<String, List<Object>> raw;

    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    private static String key(final String seed) {
        final byte[] name = "ssh-ed25519".getBytes(StandardCharsets.US_ASCII);
        final byte[] bytes = new byte[4 + name.length + 4 + 32];
        bytes[3] = (byte) name.length;
        System.arraycopy(name, 0, bytes, 4, name.length);
        bytes[4 + name.length + 3] = 32;
        final byte[] tail = seed.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(tail, 0, bytes, bytes.length - tail.length, tail.length);
        return "ssh-ed25519 " + Base64.getEncoder().encodeToString(bytes);
    }

    private static Map<String, Object> row(
            final long id, final String key, final String title, final boolean readOnly) {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("key", key + " a comment");
        row.put("title", title);
        row.put("read_only", readOnly);
        return row;
    }

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withHostVault(
                                new HostVaultAccess() {
                                    public void keep(final byte[] value) {
                                        open = true;
                                    }

                                    public boolean isOpen() {
                                        return open;
                                    }

                                    public byte[] share() {
                                        return share.clone();
                                    }

                                    public boolean forget() {
                                        open = false;
                                        return true;
                                    }
                                });
        final Path config = context.paths().xdg().config();
        Files.createDirectories(config);
        Files.writeString(
                config.resolve("organization.yml"),
                "adapter: git\n"
                        + "settings:\n"
                        + "  repository: https://forge.example.org/acme/organization.git\n");
        Files.writeString(
                context.paths().vault().credentialRegistry(),
                TestCredentials.adminYaml(
                        "https://forge.example.org/acme/", "token", "vault", "central"));
        keep(identity("https://forge.example.org/acme/app.git"), true);
        listed.put(
                "/repos/acme/organization/keys",
                List.of(row(7, ORG_KEY, "porelo host read key " + fingerprint(ORG_KEY), true)));
        listed.put("/repos/acme/app/keys", List.of(row(8, APP_KEY, TITLE, true)));
    }

    private static String fingerprint(final String key) {
        return OrgAddReadKeyCommand.fingerprint(key);
    }

    private static String identity(final String address) {
        final Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("host", HOST);
        identity.put("organization", Map.of("public", ORG_KEY, "private", "the private half"));
        identity.put(
                "repositories",
                List.of(
                        Map.of(
                                "project",
                                "shop",
                                "repository",
                                "app",
                                "address",
                                address,
                                "key_id",
                                8,
                                "title",
                                TITLE,
                                "public",
                                APP_KEY,
                                "private",
                                "the private half")));
        identity.put("ssh_host_keys", List.of());
        return Json.write(identity);
    }

    private void keep(final String identity, final boolean withToken) {
        final Map<String, VaultEntry> entries = new LinkedHashMap<>();
        if (withToken) {
            final org.fuin.porelo.core.credential.Credential record =
                    org.fuin.porelo.core.credential.CredentialRegistry.read(
                                    context.paths().vault().credentialRegistry())
                            .all()
                            .get(0);
            entries.put(record.vaultName(), CredentialSecrets.bind(record, TOKEN));
        }
        entries.put(
                HostGiveUpCommand.ENTRY_PREFIX + HOST, new VaultEntry(identity, "host-identity"));
        if (Files.exists(context.vault().path())) {
            try {
                Files.delete(context.vault().path());
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        }
        context.vault().write(entries, share);
    }

    /** The forge's keys of one repository, as an installed adapter would answer for them. */
    private ForgeReadKeys forgeOf(final String owner, final String name, final String token) {
        final String path = "/repos/" + owner + "/" + name + "/keys";
        asked.add(path);
        tokens.add("token " + token);
        return new ForgeReadKeys() {
            @Override
            public boolean add(final String key, final String title) {
                throw new AssertionError("a give-up adds nothing");
            }

            @Override
            public boolean remove(final String key) {
                throw new AssertionError("a give-up removes only this host's key");
            }

            @Override
            public boolean removeHosts(final String key, final String title) {
                final Integer status = listStatus.get(path);
                if (status != null) {
                    throw new Refused(
                            status == 404 ? Refused.NOT_ALLOWED : Refused.CANNOT_SAY,
                            status == 404
                                    ? "the forge refuses this token for the repository"
                                    : "the forge did not say",
                            null);
                }
                if (repeating.contains(path)) {
                    throw new Refused(
                            Refused.CANNOT_SAY, "the forge lists the same keys on two pages", null);
                }
                for (final Map<String, Object> row : listed.getOrDefault(path, List.of())) {
                    if (!String.valueOf(row.get("key")).startsWith(key)) {
                        continue;
                    }
                    if (!title.equals(row.get("title"))
                            || !Boolean.TRUE.equals(row.get("read_only"))) {
                        throw new Refused(
                                Refused.NOT_ALLOWED,
                                "the repository holds this key under another title or with write"
                                        + " access; it is left as it is",
                                null);
                    }
                    deleted.add(path + "/" + row.get("id"));
                    if (onDelete != null) {
                        onDelete.run();
                    }
                    return true;
                }
                return false;
            }

            @Override
            public String revision() {
                return null;
            }
        };
    }

    private int run(final String input, final String... options) {
        final PoreloContext machine =
                context.reading(
                        new StandardInput(
                                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                                false,
                                false));
        final CommandLine line = PoreloCli.commandLine(machine);
        final CommandLine command =
                line.getSubcommands().get("host").getSubcommands().get("give-up");
        assertThat(command).as("host registers give-up").isNotNull();
        ((HostGiveUpCommand) command.getCommand()).forge =
                (host, organization, forge, owner, name, token) -> {
                    if (raw != null && "app".equals(name)) {
                        asked.add("/repos/" + owner + "/" + name + "/keys");
                        try {
                            return org.fuin.porelo.organization.forge.AdapterForgeReadKeys.of(
                                    new InstalledForgeAdapter(
                                            org.fuin.porelo.testing.Adapters.catalogOf(
                                                    RawForgeAdapter.install(dir, raw),
                                                    RawForgeAdapter.NAME),
                                            RawForgeAdapter.NAME,
                                            Files.createDirectories(dir.resolve("sockets")),
                                            LimitFactors.DEFAULT,
                                            address -> () -> {}),
                                    forge,
                                    owner,
                                    name,
                                    token);
                        } catch (IOException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                    // The adapter's own checks of the names, with no adapter behind them.
                    org.fuin.porelo.organization.forge.AdapterForgeReadKeys.of(
                            new NoAdapter(), forge, owner, name, token);
                    return forgeOf(owner, name, token);
                };
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        final List<String> args = new ArrayList<>(List.of("host", "give-up", HOST));
        args.addAll(List.of(options));
        return line.execute(args.toArray(String[]::new));
    }

    private boolean kept() {
        return context.vault().read(share).containsKey(HostGiveUpCommand.ENTRY_PREFIX + HOST);
    }

    @Test
    void everyKeyRemovedDeletesTheIdentityAndAnswersWhatWasRemoved() throws Exception {
        assertThat(run("", "--json")).as(err.toString()).isZero();

        assertThat(deleted)
                .containsExactlyInAnyOrder(
                        "/repos/acme/organization/keys/7", "/repos/acme/app/keys/8");
        assertThat(kept()).as("the identity is deleted once every key is gone").isFalse();
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(out.toString().strip());
        assertThat((List<?>) answer.get("kept")).isEmpty();
        assertThat((List<?>) answer.get("removed")).hasSize(2);
        assertThat(out.toString()).doesNotContain("private").doesNotContain(TOKEN);
        assertThat(tokens).containsOnly("token " + TOKEN);
    }

    @Test
    void aKeyNoLongerListedCountsAsGone() {
        listed.put("/repos/acme/app/keys", List.of());

        assertThat(run("", "--json")).as(err.toString()).isZero();

        assertThat(deleted).containsExactly("/repos/acme/organization/keys/7");
        assertThat(kept()).isFalse();
    }

    @Test
    void aRepositoryTheForgeDoesNotShowIsKeptWithItsLinkAndTheIdentityStays() throws Exception {
        org.fuin.porelo.app.ForgeKeyPageFixture.install(
                context.paths().adapterRoots().getFirst(),
                "example-forge",
                List.of("https://forge.example.org/"),
                new org.fuin.porelo.wire.adapter.ForgeFacts(
                        List.of(),
                        List.of(),
                        null,
                        null,
                        List.of(),
                        null,
                        "<owner>/<repository>/access/keys",
                        null,
                        null,
                        null));
        listStatus.put("/repos/acme/app/keys", 404);

        assertThat(run("", "--json")).isEqualTo(65);

        assertThat(kept()).as("a 404 is never taken as gone").isTrue();
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(out.toString().strip());
        assertThat((List<?>) answer.get("kept"))
                .singleElement()
                .satisfies(
                        row -> {
                            final Map<?, ?> kept = (Map<?, ?>) row;
                            assertThat(kept.get("project")).isEqualTo("shop");
                            assertThat(kept.get("repository")).isEqualTo("app");
                            assertThat(kept.get("title")).isEqualTo(TITLE);
                            assertThat(kept.get("link"))
                                    .isEqualTo("https://forge.example.org/acme/app/access/keys");
                            assertThat((String) kept.get("why")).contains("refuses this token");
                        });
        assertThat(out + err.toString())
                .as("a forge's words never reach the person")
                .doesNotContain(TOKEN);
    }

    @Test
    void aKeyThatStaysIsNamedWithoutALinkWhereNoAdapterDeclaresThePage() {
        listStatus.put("/repos/acme/app/keys", 404);

        assertThat(run("")).isEqualTo(65);

        assertThat(out.toString())
                .contains("refuses this token")
                .doesNotContain("its owner removes it at")
                .doesNotContain("/settings/keys");
    }

    @Test
    void aMatchingKeyUnderAnotherTitleOrWithWriteAccessIsLeftAsItIs() {
        listed.put("/repos/acme/app/keys", List.of(row(8, APP_KEY, "someone's own key", true)));
        assertThat(run("")).isEqualTo(65);
        assertThat(deleted).doesNotContain("/repos/acme/app/keys/8");
        assertThat(kept()).isTrue();
        assertThat(out.toString()).contains("another title or with write access");

        out.getBuffer().setLength(0);
        listed.put("/repos/acme/app/keys", List.of(row(8, APP_KEY, TITLE, false)));
        assertThat(run("")).isEqualTo(65);
        assertThat(deleted).doesNotContain("/repos/acme/app/keys/8");
        assertThat(kept()).isTrue();
        assertThat(out.toString()).contains("another title or with write access");
    }

    @Test
    void aForgeRepeatingItsPageIsNotReadAsTheEndOfTheList() {
        listed.put("/repos/acme/app/keys", List.of(row(9, LIB_KEY, "another key", true)));
        repeating.add("/repos/acme/app/keys");

        assertThat(run("")).isEqualTo(65);

        assertThat(kept()).isTrue();
        assertThat(out.toString()).contains("the same keys on two pages");
    }

    @Test
    void anAddressOnAnotherServerIsKeptWithoutARequestWhileTheOthersAreGivenUp() {
        keep(identity("https://elsewhere.example.net/acme/app.git"), true);
        listed.put(
                "/repos/acme/organization/keys",
                List.of(row(3, ORG_KEY, "porelo host read key " + fingerprint(ORG_KEY), true)));

        assertThat(run("", "--json")).isEqualTo(65);

        assertThat(asked)
                .as("the token goes to the central forge, and for its own repositories alone")
                .noneMatch(path -> path.contains("/acme/app/"));
        assertThat(deleted).containsExactly("/repos/acme/organization/keys/3");
        assertThat(kept()).isTrue();
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(out.toString());
        assertThat((List<?>) answer.get("kept"))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(((Map<?, ?>) row).get("why"))
                                    .isEqualTo("its address is not on the central forge");
                            assertThat(((Map<?, ?>) row).get("link")).isNull();
                        });
    }

    @Test
    void anAddressTheForgeCannotNameIsKeptAndNamedWhileTheOthersAreGivenUp() {
        keep(identity("https://forge.example.org/acme/app.git.git"), true);
        listed.put(
                "/repos/acme/organization/keys",
                List.of(row(3, ORG_KEY, "porelo host read key " + fingerprint(ORG_KEY), true)));

        assertThat(run("")).isEqualTo(65);

        assertThat(deleted).containsExactly("/repos/acme/organization/keys/3");
        assertThat(kept()).isTrue();
        assertThat(out.toString()).contains("removed   ").contains("kept      ");
        assertThat(err.toString()).doesNotContain("organization.yml");
    }

    @Test
    void anIdentityThatGainsAKeyWhileItIsGivenUpIsKept() {
        listed.put(
                "/repos/acme/organization/keys",
                List.of(row(3, ORG_KEY, "porelo host read key " + fingerprint(ORG_KEY), true)));
        listed.put("/repos/acme/app/keys", List.of(row(8, APP_KEY, TITLE, true)));
        final String grown =
                identity("https://forge.example.org/acme/app.git")
                        .replace("\"ssh_host_keys\":[]", "\"ssh_host_keys\":[],\"grown\":true");
        assertThat(grown).as("the stand-in for a gained key changes the value").contains("grown");
        onDelete = () -> keep(grown, true);

        assertThat(run("")).isEqualTo(65);

        assertThat(kept()).as("a key added meanwhile is never forgotten").isTrue();
        assertThat(context.vault().read(share).get(HostGiveUpCommand.ENTRY_PREFIX + HOST).value())
                .isEqualTo(grown);
        assertThat(err.toString()).contains("changed while it was given up");
    }

    @Test
    void withoutATokenInTheVaultOneOnStandardInputIsTaken() {
        keep(identity("https://forge.example.org/acme/app.git"), false);

        assertThat(run(TOKEN + "\n")).as(err.toString()).isZero();

        assertThat(tokens).containsOnly("token " + TOKEN);
        assertThat(kept()).isFalse();
    }

    @Test
    void withoutAnyTokenNothingIsAskedOrDeleted() {
        keep(identity("https://forge.example.org/acme/app.git"), false);

        assertThat(run("")).isEqualTo(69);

        assertThat(tokens).isEmpty();
        assertThat(kept()).isTrue();
    }

    @Test
    void aHostWithoutAnIdentityOrAShutVaultIsRefused() {
        assertThat(run("", "--json")).isZero();
        assertThat(run("")).as("given up already").isEqualTo(66);
        assertThat(err.toString()).contains("no identity of build");

        tokens.clear();
        open = false;
        assertThat(run("")).isEqualTo(77);
        assertThat(err.toString()).contains("porelo vault unlock");
        assertThat(tokens).as("nothing is asked while the vault is shut").isEmpty();
    }

    @Test
    void anIdentityOfAnotherHostIsNotGivenUp() {
        keep(
                identity("https://forge.example.org/acme/app.git")
                        .replace("\"host\":\"build\"", "\"host\":\"other\""),
                true);

        assertThat(run("")).isEqualTo(65);

        assertThat(tokens).isEmpty();
        assertThat(kept()).isTrue();
    }

    private static Map<String, Object> frame(final Object parameters) {
        return Map.of("parameters", parameters);
    }

    @Test
    void aDeployKeyRowWithoutItsKeyIsAMalformedAnswerAndTheIdentityStays() {
        raw =
                Map.of(
                        AdminProtocol.DEPLOY_KEYS,
                        List.of(
                                frame(
                                        Map.of(
                                                "keys",
                                                List.of(
                                                        Map.of(
                                                                "id",
                                                                "8",
                                                                "title",
                                                                TITLE,
                                                                "readOnly",
                                                                true))))),
                        AdminProtocol.REMOVE_DEPLOY_KEY,
                        List.of(frame(Map.of())));

        assertThat(run("", "--json")).isEqualTo(65);

        assertThat(kept())
                .as("a list that does not read is no proof that the key is gone")
                .isTrue();
        assertThat(deleted).containsExactly("/repos/acme/organization/keys/7");
    }

    @Test
    void aKeyListedAfterTwoHundredOthersIsFoundAndRemovedAndTheIdentityGoes() {
        final List<Object> rows = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            rows.add(
                    Map.of(
                            "id",
                            String.valueOf(1000 + i),
                            "title",
                            "another " + i,
                            "key",
                            key("other" + i),
                            "readOnly",
                            true));
        }
        rows.add(Map.of("id", "8", "title", TITLE, "key", APP_KEY, "readOnly", true));
        raw =
                Map.of(
                        AdminProtocol.DEPLOY_KEYS,
                        List.of(frame(Map.of("keys", rows)), frame(Map.of("keys", List.of()))),
                        AdminProtocol.REMOVE_DEPLOY_KEY,
                        List.of(frame(Map.of())));

        assertThat(run("", "--json")).as(err.toString()).isZero();

        assertThat(kept()).as("the key past the first page was found and removed").isFalse();
    }

    /** An adapter nothing may reach: only what is checked before any call is wanted of it. */
    private static final class NoAdapter
            implements org.fuin.porelo.organization.forge.ForgeAdapter {
        @Override
        public <T> T directory(
                final java.util.function.Function<
                                org.fuin.porelo.build.api.InstalledDirectoryReader, T>
                        ask) {
            throw new AssertionError("no call");
        }

        @Override
        public <T> T review(
                final java.util.function.Function<
                                org.fuin.porelo.build.api.InstalledReviewReader, T>
                        ask) {
            throw new AssertionError("no call");
        }

        @Override
        public <T> T admin(
                final java.util.function.Function<org.fuin.porelo.build.api.InstalledAdminWriter, T>
                        ask) {
            throw new AssertionError("no call");
        }
    }
}
