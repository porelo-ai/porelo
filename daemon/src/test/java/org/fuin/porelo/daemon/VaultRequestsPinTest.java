package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the vault, credential, keyslot and destination methods answer for each shape of call a
 * client can send, over the socket: a change to how they read their parameters keeps every one of
 * these answers, a refusal and its fields included.
 *
 * <p>The harm guarded: a credential declared, checked, sealed or received under another name,
 * holder or instance than the call gave; a destination written where a dry run was meant; a vault
 * that is not the daemon's answered as its own; and a method that refuses a call it answered before
 * or answers one it refused. The secret values are harmless markers.
 */
class VaultRequestsPinTest {

    private static final char[] PASSPHRASE = "fixture passphrase".toCharArray();

    private static final String INVALID = "org.varlink.service.InvalidParameter";

    private static final String NO_VAULT_YET = "there is no vault on this machine yet";

    @TempDir Path dir;

    private PoreloContext context;

    private PoreloContext made(final boolean asking) {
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
        final PoreloContext plain =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        return asking ? plain.asking(prompt -> PASSPHRASE.clone()) : plain;
    }

    /** A machine whose vault does not exist. */
    private void shutVault() {
        context = made(false);
    }

    /** A machine whose vault holds the entries, opened as a person at the machine did. */
    private void openVault(final Map<String, VaultEntry> entries) throws Exception {
        context = made(true);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(entries, PASSPHRASE);
        assertThat(context.openerAsking(false, new PrintWriter(Writer.nullWriter())))
                .as("the fixture opens its own vault without a kernel keyring")
                .isPresent();
    }

    @AfterEach
    void forgetThePassphrase() {
        if (context != null) {
            context.forgetTyped();
        }
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    /** The reply, or the error as {@code error} and {@code parameters}, so both compare alike. */
    private static Map<String, Object> answer(
            final VarlinkClient client, final String method, final Map<String, Object> fields) {
        try {
            return client.call(PoreloDaemon.INTERFACE + "." + method, fields);
        } catch (VarlinkException ex) {
            final Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", ex.getErrorName());
            error.put("parameters", ex.getParameters());
            return error;
        }
    }

    private static Map<String, Object> error(final String name, final Map<String, Object> fields) {
        final Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", name.startsWith("org.varlink") ? name : PoreloDaemon.INTERFACE + name);
        error.put("parameters", fields);
        return error;
    }

    private static Map<String, Object> invalid(final String field) {
        return error(INVALID, Map.of("parameter", field));
    }

    /** A map in the order given, which may hold any value a client can send. */
    private static Map<String, Object> fields(final Object... pairs) {
        final Map<String, Object> fields = new LinkedHashMap<>();
        for (int at = 0; at < pairs.length; at += 2) {
            fields.put((String) pairs[at], pairs[at + 1]);
        }
        return fields;
    }

    // --- methods without fields

    @Test
    void theMethodsWithoutFieldsAnswerAnUnknownFieldAsWithoutIt() throws Exception {
        openVault(Map.of("forge", VaultEntry.of("marker-value-1")));
        serving(
                client -> {
                    for (final String method :
                            List.of(
                                    "HostIdentities",
                                    "CredentialReceiver",
                                    "ImportableCredentials",
                                    "Credentials",
                                    "Keyslots",
                                    "SshKeys",
                                    "Destinations")) {
                        final Map<String, Object> plain = answer(client, method, Map.of());
                        assertThat(plain).as("%s answers", method).doesNotContainKey("error");
                        if (!"CredentialReceiver".equals(method)) {
                            // Each receiver is a new key; its outcome is what a call decides.
                            assertThat(answer(client, method, fields("unknown", "x")))
                                    .as("%s with a field it does not take", method)
                                    .isEqualTo(plain);
                        }
                    }
                    assertThat(answer(client, "CredentialReceiver", fields("unknown", 7)))
                            .containsEntry("outcome", "READY");
                    assertThat(answer(client, "HostIdentities", Map.of()))
                            .isEqualTo(Map.of("hosts", List.of()));
                    assertThat(answer(client, "ImportableCredentials", Map.of()))
                            .isEqualTo(Map.of("rows", List.of()));
                    assertThat(answer(client, "Destinations", Map.of()))
                            .isEqualTo(Map.of("destinations", List.of()));
                });
    }

    @Test
    void theStreamingMethodsRefuseACallThatIsNoStreamWhateverItCarries() throws Exception {
        shutVault();
        serving(
                client -> {
                    for (final String method : List.of("Authorizations", "Authorize")) {
                        final Map<String, Object> refused = error(".StreamRequired", Map.of());
                        refused.put("parameters", Map.of("method", method));
                        assertThat(answer(client, method, Map.of())).isEqualTo(refused);
                        assertThat(answer(client, method, fields("name", 5)))
                                .as("%s with a name that is no string", method)
                                .isEqualTo(refused);
                    }
                });
    }

    // --- the host vault's share

    @Test
    void aHostVaultShareCallNamingNoVaultOrANumberIsAnsweredAsAnotherVault() throws Exception {
        shutVault();
        serving(
                client -> {
                    for (final Map<String, Object> call :
                            List.of(
                                    Map.<String, Object>of(),
                                    fields("vault", 5),
                                    fields("vault", dir.resolve("elsewhere").toString()))) {
                        assertThat(answer(client, "HostVaultShare", call))
                                .as("HostVaultShare %s", call)
                                .isEqualTo(Map.of("open", false));
                        assertThat(answer(client, "ForgetHostVaultShare", call))
                                .as("ForgetHostVaultShare %s", call)
                                .isEqualTo(Map.of("wasHeld", false));
                    }
                    final Map<String, Object> other =
                            answer(
                                    client,
                                    "ReadHostVaultShare",
                                    fields("vault", dir.resolve("elsewhere").toString()));
                    assertThat(other)
                            .containsEntry("error", PoreloDaemon.INTERFACE + ".Failed")
                            .extractingByKey("parameters")
                            .asString()
                            .contains("porelod owns a different vault");
                    assertThat(answer(client, "ReadHostVaultShare", fields("vault", 5)))
                            .isEqualTo(other);
                    assertThat(answer(client, "ReadHostVaultShare", Map.of())).isEqualTo(other);
                });
    }

    @Test
    void aKeepWithoutItsFieldsOrWithNumbersIsAnsweredAlike() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> none = answer(client, "KeepHostVaultShare", Map.of());
                    assertThat(none)
                            .as("a keep naming no vault names another vault than the daemon's")
                            .isEqualTo(
                                    error(
                                            ".Failed",
                                            Map.of(
                                                    "message",
                                                    "porelod owns a different vault; run it with"
                                                            + " the same PORELO_VAULT setting")));
                    assertThat(answer(client, "KeepHostVaultShare", fields("vault", 5, "share", 5)))
                            .isEqualTo(none);
                    assertThat(
                                    answer(
                                            client,
                                            "KeepHostVaultShare",
                                            fields("vault", "", "share", "")))
                            .isEqualTo(none);
                });
    }

    // --- host identities

    @Test
    void aHostIdentityCallWithoutAHostOrWithANumberNamesTheHost() throws Exception {
        shutVault();
        serving(
                client -> {
                    for (final String method :
                            List.of("HostIdentityKeep", "HostIdentityRead", "HostIdentityPublic")) {
                        assertThat(answer(client, method, Map.of()))
                                .as(method)
                                .isEqualTo(invalid("host"));
                        assertThat(answer(client, method, fields("host", 5)))
                                .as(method)
                                .isEqualTo(invalid("host"));
                    }
                    assertThat(
                                    answer(
                                            client,
                                            "HostIdentityKeep",
                                            fields("host", "build-1", "replace", "yes")))
                            .as("a shut vault is said before the identity is looked at")
                            .isEqualTo(error(".VaultLocked", Map.of()));
                });
    }

    @Test
    void aKeptIdentityThatIsNoObjectIsRefusedByNameWhateverReplaceSays() throws Exception {
        openVault(Map.of());
        serving(
                client -> {
                    for (final Map<String, Object> call :
                            List.of(
                                    fields("host", "build-1"),
                                    fields("host", "build-1", "identity", 5),
                                    fields("host", "build-1", "identity", "x", "replace", "yes"),
                                    fields("host", "build-1", "identity", List.of(), "replace", 1),
                                    fields("host", "build-1", "identity", Map.of()))) {
                        assertThat(answer(client, "HostIdentityKeep", call))
                                .as("HostIdentityKeep %s", call)
                                .isEqualTo(
                                        invalid(
                                                call.get("identity") instanceof Map<?, ?>
                                                        ? "identity.host"
                                                        : "identity"));
                    }
                    assertThat(answer(client, "HostIdentityRead", fields("host", "build-1")))
                            .isEqualTo(error(".HostIdentityUnknown", Map.of("host", "build-1")));
                });
    }

    // --- vault clearing

    @Test
    void aClearNamingAnotherVaultOrANumberIsRefusedAlikeAndADryRunChangesNothing()
            throws Exception {
        openVault(Map.of("forge", VaultEntry.of("marker-value-2")));
        serving(
                client -> {
                    final Map<String, Object> other =
                            answer(
                                    client,
                                    "VaultClear",
                                    fields(
                                            "vault",
                                            dir.resolve("elsewhere").toString(),
                                            "dryRun",
                                            true));
                    assertThat(other).containsEntry("error", PoreloDaemon.INTERFACE + ".Failed");
                    assertThat(answer(client, "VaultClear", fields("vault", 5, "dryRun", true)))
                            .as("a vault that is no string is a vault named \"\", not none")
                            .isEqualTo(other);

                    final Map<String, Object> dry =
                            answer(client, "VaultClear", fields("dryRun", true));
                    assertThat(dry).doesNotContainKey("error");
                    assertThat(
                                    answer(
                                            client,
                                            "VaultClear",
                                            fields("dryRun", true, "force", "yes", "x", 1)))
                            .isEqualTo(dry);
                    assertThat(
                                    answer(
                                            client,
                                            "VaultClear",
                                            fields(
                                                    "vault",
                                                    context.vault().path().toString(),
                                                    "dryRun",
                                                    true)))
                            .as("the daemon's own vault, named")
                            .isEqualTo(dry);
                });
        assertThat(context.vault().read(PASSPHRASE)).containsOnlyKeys("forge");
    }

    // --- importing, sealing and receiving

    @Test
    void anImportReadsANumberOrABlankAgentAsNoneAndANumberProviderAsNone() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> none = answer(client, "ImportCredential", Map.of());
                    assertThat(none).doesNotContainKey("error");
                    for (final Map<String, Object> call :
                            List.of(
                                    fields("agent", 5),
                                    fields("agent", " ", "configDirectory", ""),
                                    fields("configDirectory", 5),
                                    fields("provider", 5))) {
                        assertThat(answer(client, "ImportCredential", call))
                                .as("ImportCredential %s", call)
                                .isEqualTo(none);
                    }
                });
    }

    @Test
    void aSealReadsAFieldOfAnotherTypeAsLeftOut() throws Exception {
        shutVault();
        serving(
                client -> {
                    assertThat(answer(client, "SealCredential", fields("key", "k", "name", "a")))
                            .isEqualTo(
                                    sealed("VAULT_LOCKED", "a", "the vault is not unlocked here"));
                    assertThat(answer(client, "SealCredential", fields("name", 5, "key", 5)))
                            .as("a name that is no string is the name \"\"")
                            .isEqualTo(
                                    sealed("VAULT_LOCKED", "", "the vault is not unlocked here"));
                    assertThat(
                                    answer(
                                            client,
                                            "SealCredential",
                                            fields(
                                                    "key",
                                                    "k",
                                                    "name",
                                                    "a",
                                                    "agent",
                                                    5,
                                                    "provider",
                                                    5)))
                            .as("an agent or provider that is no string asks for no sign-in")
                            .isEqualTo(
                                    sealed("VAULT_LOCKED", "a", "the vault is not unlocked here"));
                    assertThat(
                                    answer(
                                            client,
                                            "SealCredential",
                                            fields("key", "k", "name", "a", "agent", "")))
                            .as("a blank agent still asks for a sign-in")
                            .isEqualTo(
                                    sealed(
                                            "FAILED",
                                            "a",
                                            "give either the name of a vault entry or an agent's"
                                                    + " sign-in, not both"));
                    assertThat(
                                    answer(
                                            client,
                                            "SealCredential",
                                            fields("key", "k", "name", "a", "provider", " ")))
                            .isEqualTo(
                                    answer(
                                            client,
                                            "SealCredential",
                                            fields("key", "k", "name", "a", "agent", "x")));
                    final Map<String, Object> signIn =
                            answer(client, "SealCredential", fields("key", "k", "agent", " "));
                    assertThat(signIn).doesNotContainKey("error");
                    assertThat(
                                    answer(
                                            client,
                                            "SealCredential",
                                            fields(
                                                    "key",
                                                    "k",
                                                    "agent",
                                                    "",
                                                    "configDirectory",
                                                    " ")))
                            .as("a blank agent and directory name none")
                            .isEqualTo(signIn);
                });
    }

    private static Map<String, Object> sealed(
            final String outcome, final String name, final String detail) {
        return fields("outcome", outcome, "sealed", "", "name", name, "kind", "", "detail", detail);
    }

    @Test
    void aReceiveReadsAFieldOfAnotherTypeAsLeftOut() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> locked =
                            fields(
                                    "outcome",
                                    "VAULT_LOCKED",
                                    "detail",
                                    "the vault is not unlocked here");
                    assertThat(
                                    answer(
                                            client,
                                            "ReceiveCredential",
                                            fields(
                                                    "sealed", "s", "name", "a", "kind", "k",
                                                    "replace", true)))
                            .isEqualTo(locked);
                    assertThat(answer(client, "ReceiveCredential", Map.of())).isEqualTo(locked);
                    assertThat(
                                    answer(
                                            client,
                                            "ReceiveCredential",
                                            fields(
                                                    "sealed", 5, "name", 5, "kind", 5, "replace",
                                                    "yes")))
                            .isEqualTo(locked);
                });
        context.forgetTyped();
        openVault(Map.of());
        serving(
                client -> {
                    final Map<String, Object> noReceiver =
                            fields(
                                    "outcome",
                                    "NO_RECEIVER",
                                    "detail",
                                    "no receiving key is alive: it was used or ended");
                    assertThat(
                                    answer(
                                            client,
                                            "ReceiveCredential",
                                            fields(
                                                    "sealed", "s", "name", "a", "kind", "k",
                                                    "replace", false)))
                            .isEqualTo(noReceiver);
                    assertThat(
                                    answer(
                                            client,
                                            "ReceiveCredential",
                                            fields(
                                                    "sealed", 5, "name", "a", "kind", List.of(),
                                                    "replace", "true")))
                            .isEqualTo(noReceiver);
                });
    }

    // --- keyslots

    @Test
    void theKeyslotVerbsReadANumberAsTheEmptyText() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> enroll = answer(client, "EnrollDevice", Map.of());
                    assertThat(enroll)
                            .as("an enrollment where no vault exists")
                            .isEqualTo(
                                    fields(
                                            "outcome",
                                            "VAULT_WITHOUT_KEYSLOTS",
                                            "detail",
                                            NO_VAULT_YET));
                    assertThat(
                                    answer(
                                            client,
                                            "EnrollDevice",
                                            fields("name", 5, "share", 5, "storage", 5)))
                            .isEqualTo(enroll);
                    assertThat(
                                    answer(
                                            client,
                                            "EnrollDevice",
                                            fields("name", "", "share", "", "storage", "")))
                            .isEqualTo(enroll);
                    final Map<String, Object> revoke = answer(client, "RevokeKeyslot", Map.of());
                    assertThat(revoke)
                            .as("a revocation where no vault exists")
                            .isEqualTo(
                                    fields(
                                            "outcome",
                                            "VAULT_WITHOUT_KEYSLOTS",
                                            "remaining",
                                            List.of(),
                                            "detail",
                                            NO_VAULT_YET));
                    assertThat(answer(client, "RevokeKeyslot", fields("id", 5))).isEqualTo(revoke);
                    assertThat(answer(client, "RevokeKeyslot", fields("id", ""))).isEqualTo(revoke);
                    final Map<String, Object> unlock = answer(client, "UnlockWithShare", Map.of());
                    assertThat(unlock)
                            .as("an unlock where no vault exists")
                            .isEqualTo(
                                    fields(
                                            "outcome",
                                            "VAULT_WITHOUT_KEYSLOTS",
                                            "until",
                                            "",
                                            "detail",
                                            NO_VAULT_YET));
                    assertThat(answer(client, "UnlockWithShare", fields("share", 5)))
                            .isEqualTo(unlock);
                    assertThat(answer(client, "UnlockWithShare", fields("share", "", "minutes", 3)))
                            .isEqualTo(unlock);
                });
    }

    @Test
    void anUnlockRefusesMinutesThatAreNoWholeNumberAndAnotherVault() throws Exception {
        shutVault();
        serving(
                client -> {
                    for (final Object minutes : List.of("3", 1.5, true, List.of(3))) {
                        assertThat(
                                        answer(
                                                client,
                                                "UnlockWithShare",
                                                fields("share", "s", "minutes", minutes)))
                                .as("minutes %s", minutes)
                                .isEqualTo(invalid("minutes"));
                    }
                    final Map<String, Object> other =
                            answer(
                                    client,
                                    "UnlockWithShare",
                                    fields("vault", dir.resolve("elsewhere").toString()));
                    assertThat(other)
                            .containsEntry("error", PoreloDaemon.INTERFACE + ".Failed")
                            .extractingByKey("parameters")
                            .asString()
                            .contains("porelod owns a different vault");
                    assertThat(answer(client, "UnlockWithShare", fields("vault", 5)))
                            .as("a vault that is no string is a vault named \"\", not none")
                            .isEqualTo(other);
                    assertThat(
                                    answer(
                                            client,
                                            "UnlockWithShare",
                                            fields(
                                                    "vault",
                                                    dir.resolve("elsewhere").toString(),
                                                    "minutes",
                                                    "3")))
                            .as("another vault is said before minutes that are no number")
                            .isEqualTo(other);
                });
    }

    // --- declaring and checking credentials

    private static Map<String, Object> instance() {
        return fields("adapter", "example", "address", "https://forge.example/");
    }

    private static Map<String, Object> declaration(final Object... more) {
        final Map<String, Object> call =
                fields(
                        "id",
                        "forge-token",
                        "instance",
                        instance(),
                        "holder",
                        fields("kind", "person"),
                        "kind",
                        "token",
                        "dryRun",
                        true);
        call.putAll(fields(more));
        return call;
    }

    @Test
    void aDeclarationReadsAnOptionalFieldOfAnotherTypeAsLeftOut() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> plain =
                            answer(client, "CredentialDeclare", declaration());
                    assertThat(plain).doesNotContainKey("error");
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "source",
                                                    5,
                                                    "account",
                                                    5,
                                                    "location",
                                                    " ",
                                                    "fromFile",
                                                    5,
                                                    "instance",
                                                    fields(
                                                            "adapter",
                                                            "example",
                                                            "address",
                                                            "https://forge.example/",
                                                            "path",
                                                            ""),
                                                    "holder",
                                                    fields("kind", "person", "identity", ""),
                                                    "parameters",
                                                    "x")))
                            .isEqualTo(plain);
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration("source", "vault", "account", "")))
                            .isEqualTo(plain);
                });
    }

    @Test
    void aDeclarationRefusesEachMalformedFieldByItsName() throws Exception {
        shutVault();
        serving(
                client -> {
                    assertThat(answer(client, "CredentialDeclare", Map.of()))
                            .isEqualTo(invalid("instance"));
                    assertThat(answer(client, "CredentialDeclare", declaration("instance", 5)))
                            .isEqualTo(invalid("instance"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "instance",
                                                    fields("address", "https://forge.example/"))))
                            .isEqualTo(invalid("instance.adapter"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "instance",
                                                    fields("adapter", "example", "address", 5))))
                            .isEqualTo(invalid("instance.address"));
                    assertThat(answer(client, "CredentialDeclare", declaration("holder", "person")))
                            .isEqualTo(invalid("holder"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration("holder", fields("kind", 5))))
                            .isEqualTo(invalid("holder.kind"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "exception", fields("functions", List.of()))))
                            .isEqualTo(invalid("exception.service"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "exception",
                                                    fields(
                                                            "service",
                                                            "s",
                                                            "functions",
                                                            List.of("f", 5)))))
                            .isEqualTo(invalid("exception.functions"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration("parameters", fields("scope", 5))))
                            .isEqualTo(invalid("parameters.scope"));
                    final Map<String, Object> source =
                            error(
                                    ".Failed",
                                    Map.of(
                                            "message",
                                            "source is VAULT, FILE, ENVIRONMENT or AGENT"));
                    assertThat(answer(client, "CredentialDeclare", declaration("source", "nope")))
                            .isEqualTo(source);
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            fields("source", "nope", "holder", 5)))
                            .as("the source is read first")
                            .isEqualTo(source);
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "instance",
                                                    fields(
                                                            "adapter",
                                                            "example",
                                                            "address",
                                                            "ftp://x/"),
                                                    "holder",
                                                    5)))
                            .as("an instance that does not hold is said before the holder")
                            .isEqualTo(
                                    error(
                                            ".Failed",
                                            Map.of(
                                                    "message",
                                                    "instance address is https, or http on this"
                                                            + " machine's loopback")));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration("holder", fields("kind", "task"))))
                            .isEqualTo(
                                    error(
                                            ".Failed",
                                            Map.of(
                                                    "message",
                                                    "holder is PERSON, TASK:id, PROJECT:name, HOST"
                                                            + " or ORGANIZATION")));
                });
    }

    @Test
    void aRefusedDeclarationEchoesWhatWasProposed() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> reply =
                            answer(
                                    client,
                                    "CredentialDeclare",
                                    declaration(
                                            "id",
                                            "Not-An-Id",
                                            "account",
                                            "octo",
                                            "source",
                                            "file",
                                            "exception",
                                            fields("service", "s", "functions", List.of("b", "a")),
                                            "parameters",
                                            fields("scope", "repo")));
                    final Map<String, Object> record = new LinkedHashMap<>();
                    record.put("id", "Not-An-Id");
                    record.put("instance", instance());
                    record.put("exception", fields("service", "s", "functions", List.of("b", "a")));
                    record.put("holder", fields("kind", "person"));
                    record.put("account", Map.of("login", "octo"));
                    record.put("kind", "token");
                    record.put("parameters", fields("scope", "repo"));
                    record.put("carried", List.of());
                    record.put("source", "file");
                    record.put("protected", false);
                    record.put("present", false);
                    record.put("confirmed", false);
                    assertThat(reply)
                            .isEqualTo(
                                    fields(
                                            "record",
                                            record,
                                            "storeCommand",
                                            List.of(),
                                            "storeStdin",
                                            "",
                                            "replaced",
                                            false,
                                            "recorded",
                                            false,
                                            "outcome",
                                            "ID_INVALID",
                                            "identity",
                                            "",
                                            "detail",
                                            "credential id must match [a-z][a-z0-9-]{0,62}"));
                });
    }

    @Test
    void aCheckRefusesEachMalformedNeedByItsName() throws Exception {
        shutVault();
        final Map<String, Object> person = fields("kind", "PERSON");
        serving(
                client -> {
                    assertThat(answer(client, "CredentialCheck", Map.of()))
                            .isEqualTo(invalid("need"));
                    assertThat(answer(client, "CredentialCheck", fields("need", "x")))
                            .isEqualTo(invalid("need"));
                    assertThat(answer(client, "CredentialCheck", fields("need", Map.of())))
                            .isEqualTo(invalid("holder"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields("instance", 5, "holder", person))))
                            .isEqualTo(invalid("instance"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "instance",
                                                            fields("adapter", 5),
                                                            "holder",
                                                            person))))
                            .isEqualTo(invalid("instance.adapter"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields("address", "-x", "holder", person))))
                            .isEqualTo(invalid("address"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "address",
                                                            "https://forge.example/",
                                                            "holder",
                                                            fields("kind", 5)))))
                            .isEqualTo(invalid("holder.kind"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields("need", fields("holder", person))))
                            .isEqualTo(
                                    error(
                                            ".Failed",
                                            Map.of(
                                                    "message",
                                                    "a need names exactly one of instance and"
                                                            + " address")));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "address",
                                                            "https://forge.example/",
                                                            "holder",
                                                            fields("kind", "nobody")))))
                            .isEqualTo(
                                    error(
                                            ".Failed",
                                            Map.of(
                                                    "message",
                                                    "holder is PERSON, TASK:id, PROJECT:name, HOST"
                                                            + " or ORGANIZATION")));
                });
    }

    @Test
    void aCheckReadsAnOptionalFieldOfAnotherTypeAsLeftOut() throws Exception {
        shutVault();
        final Map<String, Object> person = fields("kind", "PERSON");
        serving(
                client -> {
                    final Map<String, Object> byInstance =
                            answer(
                                    client,
                                    "CredentialCheck",
                                    fields(
                                            "need",
                                            fields(
                                                    "instance",
                                                    instance(),
                                                    "service",
                                                    "git",
                                                    "holder",
                                                    person)));
                    assertThat(byInstance).doesNotContainKey("error");
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "instance",
                                                            instance(),
                                                            "service",
                                                            "git",
                                                            "function",
                                                            " ",
                                                            "holder",
                                                            fields(
                                                                    "kind",
                                                                    "person",
                                                                    "identity",
                                                                    ""),
                                                            "account",
                                                            5,
                                                            "kind",
                                                            ""))))
                            .isEqualTo(byInstance);
                    final Map<String, Object> byAddress =
                            answer(
                                    client,
                                    "CredentialCheck",
                                    fields("need", fields("address", "", "holder", person)));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "address", 5, "service", 5, "holder",
                                                            person))))
                            .as("an address that is no string is the address \"\"")
                            .isEqualTo(byAddress);
                });
    }

    @Test
    void forgettingADeclarationReadsANumberIdAsTheEmptyId() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> none = answer(client, "CredentialForget", Map.of());
                    assertThat(none).isEqualTo(fields("forgotten", false, "leftBehind", ""));
                    assertThat(answer(client, "CredentialForget", fields("id", 5))).isEqualTo(none);
                });
    }

    // --- vault entries

    @Test
    void aRemoveOrReplaceReadsANumberAsTheEmptyText() throws Exception {
        openVault(Map.of("forge", VaultEntry.of("marker-value-3")));
        serving(
                client -> {
                    final Map<String, Object> remove = answer(client, "CredentialRemove", Map.of());
                    assertThat(answer(client, "CredentialRemove", fields("name", 5)))
                            .isEqualTo(remove);
                    final Map<String, Object> replace =
                            answer(client, "CredentialReplace", Map.of());
                    assertThat(answer(client, "CredentialReplace", fields("name", 5, "value", 5)))
                            .isEqualTo(replace);
                });
        assertThat(context.vault().read(PASSPHRASE).get("forge").value())
                .isEqualTo("marker-value-3");
    }

    // --- destinations

    @Test
    void aDestinationReadsAnOptionalFieldOfAnotherTypeAsLeftOut() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> plain =
                            answer(
                                    client,
                                    "WriteDestination",
                                    fields(
                                            "name",
                                            "relay",
                                            "upstream",
                                            "https://relay.example",
                                            "dryRun",
                                            true));
                    assertThat(plain).doesNotContainKey("error").containsEntry("written", false);
                    assertThat(
                                    answer(
                                            client,
                                            "WriteDestination",
                                            fields(
                                                    "name",
                                                    "relay",
                                                    "upstream",
                                                    "https://relay.example",
                                                    "dryRun",
                                                    true,
                                                    "label",
                                                    5,
                                                    "authHeader",
                                                    "",
                                                    "authPrefix",
                                                    5,
                                                    "authQuery",
                                                    5)))
                            .isEqualTo(plain);
                    assertThat(
                                    answer(
                                            client,
                                            "WriteDestination",
                                            fields(
                                                    "name",
                                                    "relay",
                                                    "upstream",
                                                    "-x",
                                                    "dryRun",
                                                    true)))
                            .isEqualTo(invalid("upstream"));
                    final Map<String, Object> written =
                            answer(
                                    client,
                                    "WriteDestination",
                                    fields(
                                            "name",
                                            "relay",
                                            "upstream",
                                            "https://relay.example",
                                            "dryRun",
                                            "true"));
                    assertThat(written)
                            .as("a dryRun that is no boolean writes the file")
                            .containsEntry("written", true);
                    assertThat(answer(client, "Destination", fields("name", "relay")))
                            .containsKey("destination");
                    assertThat(answer(client, "RemoveDestination", fields("name", 5)))
                            .isEqualTo(fields("removed", false, "file", ""));
                    final Map<String, Object> removed =
                            answer(client, "RemoveDestination", fields("name", "relay"));
                    assertThat(removed).containsEntry("removed", true);
                    assertThat(answer(client, "Destination", fields("name", 5)))
                            .isEqualTo(error(".NoSuchDestination", Map.of("name", "")));
                    assertThat(answer(client, "Destination", Map.of()))
                            .isEqualTo(error(".NoSuchDestination", Map.of("name", "")));
                });
    }
}
