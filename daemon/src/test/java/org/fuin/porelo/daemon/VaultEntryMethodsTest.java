package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for removing and replacing a vault entry over the socket. */
class VaultEntryMethodsTest {

    private static final char[] PASSPHRASE = "fixture passphrase".toCharArray();

    private static final String OLD_VALUE = "old-secret-4f1c9a";

    private static final String NEW_VALUE = "new-secret-8d2e7b";

    @TempDir Path dir;

    private PoreloContext context;

    private PoreloContext context(final boolean asking) {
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
                        dir);
        final PoreloContext made =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        return asking ? made.asking(prompt -> PASSPHRASE.clone()) : made;
    }

    /** Writes a vault holding the entries and opens it the way a person at the machine did. */
    private void openVault(final Map<String, VaultEntry> entries) throws Exception {
        context = context(true);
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

    private Map<String, Object> call(final String method, final Map<String, Object> parameters)
            throws Exception {
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                return client.call(method, parameters);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private ContractException refusal(final String method, final Map<String, Object> parameters) {
        return catchThrowableOfType(ContractException.class, () -> call(method, parameters));
    }

    @Test
    void aRemovedEntryIsGoneFromTheVaultFileWithItsValue() throws Exception {
        openVault(Map.of("forge", VaultEntry.of(OLD_VALUE), "keep", VaultEntry.of("kept")));

        final Map<String, Object> reply = call("CredentialRemove", Map.of("name", "forge"));

        final Map<String, VaultEntry> left = context.vault().read(PASSPHRASE);
        assertThat(left)
                .as("only the other entry stays in the vault file")
                .containsOnlyKeys("keep");
        assertThat(left.values())
                .as("no entry left in the vault file holds the removed value")
                .noneMatch(entry -> entry.value().equals(OLD_VALUE));
        assertThat(Json.write(reply))
                .as("the reply carries no part of the value")
                .doesNotContain(OLD_VALUE);
    }

    @Test
    void aReplacedValueIsReadBackAndAppearsInNoReplyAndNoLogLine() throws Exception {
        openVault(
                Map.of(
                        "forge",
                        new VaultEntry(
                                OLD_VALUE, "token", Map.of("token_url", "https://a.invalid/t"))));
        final ByteArrayOutputStream logged = new ByteArrayOutputStream();
        final PrintStream out = System.out;
        final PrintStream err = System.err;
        final Map<String, Object> reply;
        System.setOut(new PrintStream(logged, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(logged, true, StandardCharsets.UTF_8));
        try {
            reply = call("CredentialReplace", Map.of("name", "forge", "value", NEW_VALUE));
        } finally {
            System.setOut(out);
            System.setErr(err);
        }

        final VaultEntry read = context.vault().read(PASSPHRASE).get("forge");
        assertThat(read.value()).as("the new value is read back").isEqualTo(NEW_VALUE);
        assertThat(read.type()).as("the entry keeps its kind").isEqualTo("token");
        assertThat(read.settings())
                .as("the entry keeps its settings")
                .containsEntry("token_url", "https://a.invalid/t");
        assertThat(reply).as("the reply says the vault was written").containsEntry("changed", true);
        assertThat(Json.write(reply))
                .as("the reply carries no part of either value")
                .doesNotContain(NEW_VALUE)
                .doesNotContain(OLD_VALUE);
        assertThat(logged.toString(StandardCharsets.UTF_8))
                .as("no line printed while replacing carries the value")
                .doesNotContain(NEW_VALUE);
    }

    @Test
    void aShutVaultIsRefusedByNameAndTheRefusalCarriesNoValue() throws Exception {
        openVault(Map.of("forge", VaultEntry.of(OLD_VALUE)));
        context.forgetTyped();
        context = context(false);

        final ContractException removing = refusal("CredentialRemove", Map.of("name", "forge"));
        final ContractException replacing =
                refusal("CredentialReplace", Map.of("name", "forge", "value", NEW_VALUE));

        assertThat(removing.error())
                .as("a shut vault refuses a removal by its own error")
                .isEqualTo("CredentialRefused");
        assertThat(removing.parameters())
                .as("the refusal names the shut vault")
                .containsEntry("reason", "VAULT_LOCKED")
                .containsEntry("name", "forge");
        assertThat(replacing.parameters())
                .as("a replace into a shut vault is refused the same way")
                .containsEntry("reason", "VAULT_LOCKED");
        assertThat(Json.write(replacing.parameters()) + replacing.getMessage())
                .as("the refusal carries no part of the value")
                .doesNotContain(NEW_VALUE);
        assertThat(context.vault().read(PASSPHRASE).get("forge").value())
                .as("nothing changed in the shut vault")
                .isEqualTo(OLD_VALUE);
    }

    @Test
    void anUnknownEntryIsRefusedByItsOwnName() throws Exception {
        openVault(Map.of("keep", VaultEntry.of("kept")));

        final ContractException removing = refusal("CredentialRemove", Map.of("name", "absent"));
        final ContractException replacing =
                refusal("CredentialReplace", Map.of("name", "absent", "value", NEW_VALUE));

        assertThat(removing.parameters())
                .as("removing an entry the vault does not hold is refused by name")
                .containsEntry("reason", "NO_SUCH_CREDENTIAL")
                .containsEntry("name", "absent");
        assertThat(replacing.parameters())
                .as("a replace does not create an entry")
                .containsEntry("reason", "NO_SUCH_CREDENTIAL");
        assertThat(Json.write(replacing.parameters()))
                .as("the refusal carries no part of the value")
                .doesNotContain(NEW_VALUE);
        assertThat(context.vault().read(PASSPHRASE))
                .as("the vault is as it was")
                .containsOnlyKeys("keep");
    }

    /** Harm: the window says there is no such key while its record and secret stay. */
    @Test
    void aKeyOfAProviderWhoseFileIsRefusedStaysAndTheAnswerSaysWhy() throws Exception {
        openVault(Map.of());
        final Path file =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"))
                        .resolve("example.yaml");
        Files.writeString(
                file,
                """
                name: example
                upstream: https://provider.example.org
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        new ProviderCredentials(context)
                .store(
                        java.util.Objects.requireNonNull(context.providers().get("example")),
                        ProviderCredentials.Signed.of(
                                ProviderCredentials.API_KEY, OLD_VALUE, null, null, Map.of(), null),
                        context.opener().orElseThrow());
        Files.writeString(
                file, "name: example\nupstream: https://walnut:plumtree@provider.example.org\n");
        final Map<String, VaultEntry> before = context.vault().read(PASSPHRASE);
        assertThat(before).as("the key's secret is stored").isNotEmpty();

        final ContractException removing = refusal("CredentialRemove", Map.of("name", "example"));

        assertThat(removing.error()).as("%s", removing.parameters()).isEqualTo("Failed");
        assertThat(Json.write(removing.parameters()))
                .contains("'example' is refused", "porelo doctor", "nothing was removed")
                .doesNotContain("walnut", "plumtree", OLD_VALUE);
        assertThat(CredentialRegistry.read(context.paths().vault().credentialRegistry()).all())
                .as("the record is still there")
                .hasSize(1);
        assertThat(context.vault().read(PASSPHRASE)).as("and its secret").isEqualTo(before);
    }

    @Test
    void aTasksOwnEntryIsRefusedAsReserved() throws Exception {
        openVault(Map.of("task/porelo-uc-shell-1/route/a", VaultEntry.of(OLD_VALUE)));

        final ContractException removing =
                refusal("CredentialRemove", Map.of("name", "task/porelo-uc-shell-1/route/a"));

        assertThat(removing.parameters())
                .as("an entry Credentials never lists is not a name here")
                .containsEntry("reason", "RESERVED");
        assertThat(context.vault().read(PASSPHRASE))
                .as("the task's own token stays")
                .containsKey("task/porelo-uc-shell-1/route/a");
    }

    @Test
    void aShutVaultMakesNoReceivingKeyOverTheSocket() throws Exception {
        // A vault that is there but not opened: shut, not missing.
        context = context(false);
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), PASSPHRASE);

        assertThat(call("CredentialReceiver", Map.of()))
                .containsEntry("outcome", "VAULT_LOCKED")
                .containsEntry("key", "");
    }

    /** The harm: a secret typed into a window comes back in an error, and from there into a log. */
    @Test
    void aRefusedReplaceNamesNoValue() throws Exception {
        openVault(Map.of("forge", VaultEntry.of(OLD_VALUE)));
        final Map<String, Object> notAText = new java.util.LinkedHashMap<>();
        notAText.put("name", "forge");
        notAText.put("value", java.util.List.of(NEW_VALUE));
        final Map<String, Object> noName = new java.util.LinkedHashMap<>();
        noName.put("name", 5);
        noName.put("value", NEW_VALUE);
        final Map<String, Map<String, Object>> refused = new java.util.LinkedHashMap<>();
        refused.put("InvalidParameter value", notAText);
        refused.put("InvalidParameter name", noName);
        refused.put("CredentialRefused", Map.of("name", "nothing", "value", NEW_VALUE));

        for (final Map.Entry<String, Map<String, Object>> each : refused.entrySet()) {
            final ContractException ex = refusal("CredentialReplace", each.getValue());
            assertThat(ex).as(each.getKey()).isNotNull();
            assertThat(each.getKey()).as("refused as expected").startsWith(ex.error());
            assertThat(Json.write(ex.parameters()) + ex + ex.getMessage())
                    .as("%s says neither the new nor the kept value", each.getKey())
                    .doesNotContain(NEW_VALUE)
                    .doesNotContain(OLD_VALUE);
        }
        assertThat(context.vault().read(PASSPHRASE).get("forge").value())
                .as("nothing was changed")
                .isEqualTo(OLD_VALUE);
    }
}
