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
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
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

    private static final String INVALID = "InvalidParameter";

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
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    /** The reply, or the error as {@code error} and {@code parameters}, so both compare alike. */
    private static Map<String, Object> answer(
            final DaemonClient client, final String method, final Map<String, Object> fields)
            throws Exception {
        try {
            return client.call(method, fields);
        } catch (ContractException ex) {
            final Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", ex.error());
            error.put("parameters", ex.parameters());
            return error;
        }
    }

    private static Map<String, Object> error(final String name, final Map<String, Object> fields) {
        final Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", name);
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
                    final Map<String, Object> refused = error("StreamRequired", Map.of());
                    refused.put("parameters", Map.of("method", "Authorizations"));
                    assertThat(answer(client, "Authorizations", Map.of())).isEqualTo(refused);
                    assertThat(answer(client, "Authorizations", fields("name", 5)))
                            .as("a field the method does not take")
                            .isEqualTo(refused);

                    final Map<String, Object> notStreamed = error("StreamRequired", Map.of());
                    notStreamed.put("parameters", Map.of("method", "Authorize"));
                    assertThat(answer(client, "Authorize", fields("name", "forge")))
                            .isEqualTo(notStreamed);
                    // Whether it is a stream is judged before the call is read.
                    assertThat(answer(client, "Authorize", Map.of())).isEqualTo(notStreamed);
                    assertThat(answer(client, "Authorize", fields("name", 5)))
                            .isEqualTo(notStreamed);
                });
    }

    // --- the host vault's share

    @Test
    void aHostVaultShareCallNamingNoVaultOrANumberIsRefusedAndAnotherVaultIsAnswered()
            throws Exception {
        shutVault();
        serving(
                client -> {
                    for (final String method :
                            List.of(
                                    "HostVaultShare",
                                    "ForgetHostVaultShare",
                                    "ReadHostVaultShare")) {
                        assertThat(answer(client, method, Map.of()))
                                .as("%s naming no vault", method)
                                .isEqualTo(invalid("vault"));
                        assertThat(answer(client, method, fields("vault", 5)))
                                .as("%s naming a number", method)
                                .isEqualTo(invalid("vault"));
                    }
                    final Map<String, Object> elsewhere =
                            fields("vault", dir.resolve("elsewhere").toString());
                    assertThat(answer(client, "HostVaultShare", elsewhere))
                            .isEqualTo(Map.of("open", false));
                    assertThat(answer(client, "ForgetHostVaultShare", elsewhere))
                            .isEqualTo(Map.of("wasHeld", false));
                    final Map<String, Object> other =
                            answer(
                                    client,
                                    "ReadHostVaultShare",
                                    fields(
                                            "vault",
                                            dir.resolve("elsewhere").toString(),
                                            "share",
                                            "s"));
                    assertThat(other)
                            .containsEntry("error", "Failed")
                            .extractingByKey("parameters")
                            .asString()
                            .contains("porelod owns a different vault");
                });
    }

    @Test
    void aKeepWithoutItsFieldsOrWithNumbersIsRefusedAndAnEmptyVaultIsAnotherVault()
            throws Exception {
        shutVault();
        serving(
                client -> {
                    assertThat(answer(client, "KeepHostVaultShare", Map.of()))
                            .isEqualTo(invalid("vault"));
                    assertThat(answer(client, "KeepHostVaultShare", fields("vault", 5, "share", 5)))
                            .isEqualTo(invalid("vault"));
                    assertThat(
                                    answer(
                                            client,
                                            "KeepHostVaultShare",
                                            fields("vault", "", "share", 5)))
                            .isEqualTo(invalid("share"));
                    assertThat(
                                    answer(
                                            client,
                                            "KeepHostVaultShare",
                                            fields("vault", "", "share", "")))
                            .as("an empty vault names another vault than the daemon's")
                            .isEqualTo(
                                    error(
                                            "Failed",
                                            Map.of(
                                                    "message",
                                                    "porelod owns a different vault; run it with"
                                                            + " the same PORELO_VAULT setting")));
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
                            .as("a missing identity is refused as the call is read")
                            .isEqualTo(invalid("identity"));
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
                                    fields(
                                            "host",
                                            "build-1",
                                            "identity",
                                            List.of(),
                                            "replace",
                                            1))) {
                        assertThat(answer(client, "HostIdentityKeep", call))
                                .as("HostIdentityKeep %s", call)
                                .isEqualTo(invalid("identity"));
                    }
                    // A fault inside the identity names its place there.
                    assertThat(
                                    answer(
                                            client,
                                            "HostIdentityKeep",
                                            fields("host", "build-1", "identity", Map.of())))
                            .isEqualTo(invalid("identity.host"));
                    assertThat(answer(client, "HostIdentityRead", fields("host", "build-1")))
                            .isEqualTo(error("HostIdentityUnknown", Map.of("host", "build-1")));
                });
    }

    // --- vault clearing

    @Test
    void aClearNamingAnotherVaultOrANumberIsRefusedAndADryRunChangesNothing() throws Exception {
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
                    assertThat(other).containsEntry("error", "Failed");
                    assertThat(answer(client, "VaultClear", fields("vault", 5, "dryRun", true)))
                            .as("a vault that is no string is refused, never read as none")
                            .isEqualTo(invalid("vault"));

                    final Map<String, Object> dry =
                            answer(client, "VaultClear", fields("dryRun", true));
                    assertThat(dry).doesNotContainKey("error");
                    assertThat(answer(client, "VaultClear", fields("dryRun", true, "x", 1)))
                            .as("a field the method does not take")
                            .isEqualTo(dry);
                    assertThat(answer(client, "VaultClear", fields("dryRun", true, "force", "yes")))
                            .isEqualTo(invalid("force"));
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
    void anImportReadsABlankAgentAsNoneAndRefusesAFieldThatIsNoString() throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> none = answer(client, "ImportCredential", Map.of());
                    assertThat(none).doesNotContainKey("error");
                    assertThat(
                                    answer(
                                            client,
                                            "ImportCredential",
                                            fields("agent", " ", "configDirectory", "")))
                            .isEqualTo(none);
                    for (final String field : List.of("agent", "configDirectory", "provider")) {
                        assertThat(answer(client, "ImportCredential", fields(field, 5)))
                                .as("ImportCredential %s as a number", field)
                                .isEqualTo(invalid(field));
                    }
                });
    }

    @Test
    void aSealRefusesAFieldOfAnotherType() throws Exception {
        shutVault();
        serving(
                client -> {
                    assertThat(answer(client, "SealCredential", fields("key", "k", "name", "a")))
                            .isEqualTo(
                                    sealed("VAULT_LOCKED", "a", "the vault is not unlocked here"));
                    assertThat(answer(client, "SealCredential", fields("name", 5, "key", 5)))
                            .isEqualTo(invalid("key"));
                    assertThat(answer(client, "SealCredential", fields("name", 5, "key", "k")))
                            .isEqualTo(invalid("name"));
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
                            .as("an agent that is no string is refused, never read as none")
                            .isEqualTo(invalid("agent"));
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
    void aReceiveRefusesAFieldMissingOrOfAnotherType() throws Exception {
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
                    assertThat(answer(client, "ReceiveCredential", Map.of()))
                            .isEqualTo(invalid("sealed"));
                    assertThat(
                                    answer(
                                            client,
                                            "ReceiveCredential",
                                            fields(
                                                    "sealed", 5, "name", 5, "kind", 5, "replace",
                                                    "yes")))
                            .isEqualTo(invalid("sealed"));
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
                                                    "sealed", "s", "name", "a", "kind", List.of(),
                                                    "replace", false)))
                            .isEqualTo(invalid("kind"));
                });
    }

    // --- keyslots

    @Test
    void theKeyslotVerbsRefuseAFieldMissingOrOfAnotherTypeAndAnswerAnEmptyOneAsBefore()
            throws Exception {
        shutVault();
        serving(
                client -> {
                    final Map<String, Object> enroll =
                            answer(
                                    client,
                                    "EnrollDevice",
                                    fields("name", "", "share", "", "storage", ""));
                    assertThat(enroll)
                            .as("an enrollment where no vault exists")
                            .isEqualTo(
                                    fields(
                                            "outcome",
                                            "VAULT_WITHOUT_KEYSLOTS",
                                            "detail",
                                            NO_VAULT_YET));
                    assertThat(answer(client, "EnrollDevice", Map.of())).isEqualTo(invalid("name"));
                    assertThat(
                                    answer(
                                            client,
                                            "EnrollDevice",
                                            fields("name", 5, "share", 5, "storage", 5)))
                            .isEqualTo(invalid("name"));
                    final Map<String, Object> revoke =
                            answer(client, "RevokeKeyslot", fields("id", ""));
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
                    assertThat(answer(client, "RevokeKeyslot", Map.of())).isEqualTo(invalid("id"));
                    assertThat(answer(client, "RevokeKeyslot", fields("id", 5)))
                            .isEqualTo(invalid("id"));
                    final Map<String, Object> unlock =
                            answer(client, "UnlockWithShare", fields("share", ""));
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
                    assertThat(answer(client, "UnlockWithShare", Map.of()))
                            .isEqualTo(invalid("share"));
                    assertThat(answer(client, "UnlockWithShare", fields("share", 5)))
                            .isEqualTo(invalid("share"));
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
                                    fields(
                                            "vault",
                                            dir.resolve("elsewhere").toString(),
                                            "share",
                                            "s"));
                    assertThat(other)
                            .containsEntry("error", "Failed")
                            .extractingByKey("parameters")
                            .asString()
                            .contains("porelod owns a different vault");
                    assertThat(answer(client, "UnlockWithShare", fields("vault", 5, "share", "s")))
                            .as("a vault that is no string is refused, never read as none")
                            .isEqualTo(invalid("vault"));
                    assertThat(
                                    answer(
                                            client,
                                            "UnlockWithShare",
                                            fields(
                                                    "vault",
                                                    dir.resolve("elsewhere").toString(),
                                                    "share",
                                                    "s",
                                                    "minutes",
                                                    "3")))
                            .as("minutes that are no number are refused as the call is read")
                            .isEqualTo(invalid("minutes"));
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
    void aDeclarationRefusesAnOptionalFieldOfAnotherTypeAndReadsAnEmptyOneAsLeftOut()
            throws Exception {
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
                                                    "account",
                                                    "",
                                                    "location",
                                                    " ",
                                                    "fromFile",
                                                    "",
                                                    "instance",
                                                    fields(
                                                            "adapter",
                                                            "example",
                                                            "address",
                                                            "https://forge.example/",
                                                            "path",
                                                            ""),
                                                    "holder",
                                                    fields("kind", "person", "identity", ""))))
                            .isEqualTo(plain);
                    for (final String field :
                            List.of("source", "account", "location", "fromFile", "parameters")) {
                        assertThat(answer(client, "CredentialDeclare", declaration(field, 5)))
                                .as("%s as a number", field)
                                .isEqualTo(invalid(field));
                    }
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
                            .isEqualTo(invalid("id"));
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
                            .isEqualTo(invalid("exception.functions[1]"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration("parameters", fields("scope", 5))))
                            .isEqualTo(invalid("parameters"));
                    final Map<String, Object> source =
                            error(
                                    "Failed",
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
                            .as("a malformed field is refused before the source is judged")
                            .isEqualTo(invalid("id"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialDeclare",
                                            declaration(
                                                    "source",
                                                    "nope",
                                                    "holder",
                                                    fields("kind", "nobody"))))
                            .as("the source is judged first")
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
                                                    fields("kind", "nobody"))))
                            .as("an instance that does not hold is said before the holder")
                            .isEqualTo(
                                    error(
                                            "Failed",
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
                                            "Failed",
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
                    // A fault inside the need names its place there.
                    assertThat(answer(client, "CredentialCheck", fields("need", Map.of())))
                            .isEqualTo(invalid("need.service"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields("instance", 5, "holder", person))))
                            .isEqualTo(invalid("need.instance"));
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
                            .isEqualTo(invalid("need.instance.adapter"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "address", "-x", "service", "git",
                                                            "holder", person))))
                            .isEqualTo(invalid("need.address"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields(
                                                            "address",
                                                            "https://forge.example/",
                                                            "service",
                                                            "git",
                                                            "holder",
                                                            fields("kind", 5)))))
                            .isEqualTo(invalid("need.holder.kind"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields("need", fields("holder", person))))
                            .as("a need without its service")
                            .isEqualTo(invalid("need.service"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialCheck",
                                            fields(
                                                    "need",
                                                    fields("service", "git", "holder", person))))
                            .isEqualTo(
                                    error(
                                            "Failed",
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
                                                            "service",
                                                            "git",
                                                            "holder",
                                                            fields("kind", "nobody")))))
                            .isEqualTo(
                                    error(
                                            "Failed",
                                            Map.of(
                                                    "message",
                                                    "holder is PERSON, TASK:id, PROJECT:name, HOST"
                                                            + " or ORGANIZATION")));
                });
    }

    @Test
    void aCheckReadsAnEmptyOptionalFieldAsLeftOutAndRefusesOneOfAnotherType() throws Exception {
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
                                                            "",
                                                            "kind",
                                                            ""))))
                            .isEqualTo(byInstance);
                    for (final String field : List.of("address", "function", "account", "kind")) {
                        final Map<String, Object> need =
                                fields("instance", instance(), "service", "git", "holder", person);
                        need.put(field, 5);
                        assertThat(answer(client, "CredentialCheck", fields("need", need)))
                                .as("%s as a number, named by its place in the need", field)
                                .isEqualTo(invalid("need." + field));
                    }
                });
    }

    @Test
    void forgettingADeclarationRefusesAnIdMissingOrOfAnotherType() throws Exception {
        shutVault();
        serving(
                client -> {
                    assertThat(answer(client, "CredentialForget", fields("id", "")))
                            .isEqualTo(fields("forgotten", false, "leftBehind", ""));
                    assertThat(answer(client, "CredentialForget", Map.of()))
                            .isEqualTo(invalid("id"));
                    assertThat(answer(client, "CredentialForget", fields("id", 5)))
                            .isEqualTo(invalid("id"));
                });
    }

    // --- vault entries

    @Test
    void aRemoveOrReplaceRefusesAFieldMissingOrOfAnotherTypeAndChangesNothing() throws Exception {
        openVault(Map.of("forge", VaultEntry.of("marker-value-3")));
        serving(
                client -> {
                    assertThat(answer(client, "CredentialRemove", Map.of()))
                            .isEqualTo(invalid("name"));
                    assertThat(answer(client, "CredentialRemove", fields("name", 5)))
                            .isEqualTo(invalid("name"));
                    assertThat(answer(client, "CredentialReplace", Map.of()))
                            .isEqualTo(invalid("name"));
                    assertThat(answer(client, "CredentialReplace", fields("name", 5, "value", 5)))
                            .isEqualTo(invalid("name"));
                    assertThat(
                                    answer(
                                            client,
                                            "CredentialReplace",
                                            fields("name", "forge", "value", 5)))
                            .isEqualTo(invalid("value"));
                });
        assertThat(context.vault().read(PASSPHRASE).get("forge").value())
                .isEqualTo("marker-value-3");
    }

    // --- destinations

    @Test
    void aDestinationReadsAnEmptyOptionalFieldAsLeftOutAndRefusesOneOfAnotherType()
            throws Exception {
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
                                                    "",
                                                    "authHeader",
                                                    "",
                                                    "authPrefix",
                                                    "",
                                                    "authQuery",
                                                    "")))
                            .isEqualTo(plain);
                    for (final String field :
                            List.of("label", "authHeader", "authPrefix", "authQuery", "dryRun")) {
                        final Map<String, Object> call =
                                fields(
                                        "name",
                                        "relay",
                                        "upstream",
                                        "https://relay.example",
                                        "dryRun",
                                        true);
                        call.put(field, field.equals("dryRun") ? "true" : 5);
                        assertThat(answer(client, "WriteDestination", call))
                                .as("%s of another type", field)
                                .isEqualTo(invalid(field));
                    }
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
                                            false));
                    assertThat(written).containsEntry("written", true);
                    assertThat(answer(client, "Destination", fields("name", "relay")))
                            .containsKey("destination");
                    assertThat(answer(client, "RemoveDestination", fields("name", 5)))
                            .isEqualTo(invalid("name"));
                    assertThat(answer(client, "RemoveDestination", fields("name", "")))
                            .isEqualTo(fields("removed", false, "file", ""));
                    final Map<String, Object> removed =
                            answer(client, "RemoveDestination", fields("name", "relay"));
                    assertThat(removed).containsEntry("removed", true);
                    assertThat(answer(client, "Destination", fields("name", 5)))
                            .isEqualTo(invalid("name"));
                    assertThat(answer(client, "Destination", Map.of())).isEqualTo(invalid("name"));
                    assertThat(answer(client, "Destination", fields("name", "")))
                            .isEqualTo(error("NoSuchDestination", Map.of("name", "")));
                });
    }
}
