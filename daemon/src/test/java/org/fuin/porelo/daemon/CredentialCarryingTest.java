package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.agent.api.CredentialExtractor;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.vault.CredentialImport;
import org.fuin.porelo.contracts.daemon.vault.ReceiveCredentialRequest;
import org.fuin.porelo.contracts.daemon.vault.SealCredentialRequest;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A vault entry carried from this machine's daemon to a host's, sealed to a key the host's daemon
 * made for that one copy: what the window carries between them is ciphertext only.
 */
class CredentialCarryingTest {

    private static final char[] PASSPHRASE = "fixture passphrase".toCharArray();

    private static final String VALUE = "fixture-value-7c1e";

    private static final VaultEntry ENTRY =
            new VaultEntry(VALUE, "api-key", Map.of("expires", "2027-01-01"));

    @TempDir Path dir;

    private final Instant now = Instant.parse("2026-11-14T16:00:00Z");

    private Clock clock = Clock.fixed(now, ZoneOffset.UTC);

    private PoreloContext here;

    private PoreloContext host;

    private PoreloContext context(final String name) {
        final Path home = dir.resolve(name);
        final XdgPaths xdg =
                XdgPaths.of(
                        variable ->
                                switch (variable) {
                                    case "XDG_CONFIG_HOME" -> home.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> home.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> home.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> home.resolve("run").toString();
                                    default -> null;
                                },
                        home);
        // The shorter way to the agents' sockets, so they fit the Unix limit wherever the
        // checkout lies.
        final XdgPaths shortSockets =
                new XdgPaths(
                        xdg.config(), xdg.data(), xdg.state(), shortest(xdg.runtime()), xdg.home());
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(shortSockets, home.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .asking(prompt -> PASSPHRASE.clone());
    }

    private static Path shortest(final Path directory) {
        Path from = Path.of("").toAbsolutePath();
        try {
            from = from.toRealPath();
        } catch (final java.io.IOException ex) {
            // Taken as written.
        }
        final Path relative = from.relativize(directory);
        return relative.toString().length() < directory.toString().length() ? relative : directory;
    }

    /** A vault holding the entries, opened the way a person at the machine opened it. */
    private PoreloContext unlocked(final String name, final Map<String, VaultEntry> entries)
            throws Exception {
        final PoreloContext made = context(name);
        Files.createDirectories(made.vault().path().getParent());
        made.vault().write(entries, PASSPHRASE);
        assertThat(made.openerAsking(false, new PrintWriter(Writer.nullWriter()))).isPresent();
        return made;
    }

    @AfterEach
    void forget() {
        for (final PoreloContext each : new PoreloContext[] {here, host}) {
            if (each != null) {
                each.forgetTyped();
            }
        }
    }

    private CredentialCarrying.Receiving receiving() {
        return new CredentialCarrying.Receiving(() -> clock);
    }

    @Test
    void anEntryCarriedSealedIsStoredOnTheHostAsItWasHere() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final CredentialCarrying.Receiving receiving = receiving();

        final Map<String, Object> key = ContractCalls.document(receiving.receiver(host));
        final Map<String, Object> sealed =
                sealing(here, Map.of("key", key.get("key"), "name", "provider-a"));
        final Map<String, Object> received =
                received(
                        receiving,
                        host,
                        Map.of(
                                "sealed", sealed.get("sealed"),
                                "name", sealed.get("name"),
                                "kind", sealed.get("kind"),
                                "replace", false));

        assertThat(key.get("until")).isEqualTo("2026-11-14T16:05:00Z");
        assertThat(sealed)
                .containsEntry("outcome", "SEALED")
                .containsEntry("name", "provider-a")
                .containsEntry("kind", "api-key");
        assertThat(sealed.toString()).doesNotContain(VALUE);
        assertThat(received).containsEntry("outcome", "STORED");
        assertThat(received.toString()).doesNotContain(VALUE);
        assertThat(host.vault().read(PASSPHRASE)).containsEntry("provider-a", ENTRY);
    }

    @Test
    void aKeyOpensOneBlobOnceAndAStrangeBlobEndsNoKey() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final CredentialCarrying.Receiving receiving = receiving();
        final Object key = receiving.receiver(host).key();
        final Map<String, Object> sealed = sealing(here, Map.of("key", key, "name", "provider-a"));
        final Map<String, Object> carried =
                Map.of(
                        "sealed",
                        sealed.get("sealed"),
                        "name",
                        "provider-a",
                        "kind",
                        "api-key",
                        "replace",
                        false);

        assertThat(
                        received(
                                receiving,
                                host,
                                Map.of(
                                        "sealed",
                                        "AAAA",
                                        "name",
                                        "provider-a",
                                        "kind",
                                        "api-key",
                                        "replace",
                                        false)))
                .containsEntry("outcome", "REFUSED");
        assertThat(received(receiving, host, carried)).containsEntry("outcome", "STORED");
        assertThat(received(receiving, host, carried)).containsEntry("outcome", "NO_RECEIVER");
    }

    @Test
    void aReceivingKeyAtItsFiveMinutesIsGone() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final CredentialCarrying.Receiving receiving = receiving();
        final Object key = receiving.receiver(host).key();
        final Map<String, Object> sealed = sealing(here, Map.of("key", key, "name", "provider-a"));
        clock = Clock.fixed(now.plus(Duration.ofMinutes(5)), ZoneOffset.UTC);

        assertThat(
                        received(
                                receiving,
                                host,
                                Map.of(
                                        "sealed",
                                        sealed.get("sealed"),
                                        "name",
                                        "provider-a",
                                        "kind",
                                        "api-key",
                                        "replace",
                                        false)))
                .containsEntry("outcome", "NO_RECEIVER");
    }

    @Test
    void aBlobCarriedUnderAnotherNameIsRefusedAndStoresNothing() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final CredentialCarrying.Receiving receiving = receiving();
        final Object key = receiving.receiver(host).key();
        final Map<String, Object> sealed = sealing(here, Map.of("key", key, "name", "provider-a"));

        assertThat(
                        received(
                                receiving,
                                host,
                                Map.of(
                                        "sealed",
                                        sealed.get("sealed"),
                                        "name",
                                        "openai",
                                        "kind",
                                        "api-key",
                                        "replace",
                                        false)))
                .containsEntry("outcome", "REFUSED");
        assertThat(host.vault().read(PASSPHRASE)).isEmpty();
    }

    @Test
    void anEntryAlreadyOnTheHostIsKeptUnlessReplaced() throws Exception {
        final VaultEntry older = new VaultEntry("older-value", "api-key", Map.of());
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of("provider-a", older));
        final CredentialCarrying.Receiving receiving = receiving();

        for (final boolean replace : new boolean[] {false, true}) {
            final Object key = receiving.receiver(host).key();
            final Map<String, Object> sealed =
                    sealing(here, Map.of("key", key, "name", "provider-a"));
            final Map<String, Object> received =
                    received(
                            receiving,
                            host,
                            Map.of(
                                    "sealed",
                                    sealed.get("sealed"),
                                    "name",
                                    "provider-a",
                                    "kind",
                                    "api-key",
                                    "replace",
                                    replace));
            assertThat(received).containsEntry("outcome", replace ? "STORED" : "EXISTS");
            assertThat(host.vault().read(PASSPHRASE).get("provider-a"))
                    .isEqualTo(replace ? ENTRY : older);
        }
    }

    @Test
    void aSealOfAnEntryThatIsNotThereOrToNoKeySaysSo() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final Object key = receiving().receiver(host).key();

        assertThat(sealing(here, Map.of("key", key, "name", "openai")))
                .containsEntry("outcome", "NO_SUCH_ENTRY")
                .containsEntry("sealed", "");
        assertThat(sealing(here, Map.of("key", "bm90IGEga2V5", "name", "provider-a")))
                .containsEntry("outcome", "BAD_KEY")
                .containsEntry("sealed", "");
    }

    @Test
    void aLockedVaultMakesNoKeyAndSealsNothing() throws Exception {
        here = context("here");
        Files.createDirectories(here.vault().path().getParent());
        here.vault().write(Map.of("provider-a", ENTRY), PASSPHRASE);
        host = context("host");
        Files.createDirectories(host.vault().path().getParent());
        host.vault().write(Map.of(), PASSPHRASE);

        assertThat(ContractCalls.document(receiving().receiver(host)))
                .containsEntry("outcome", "VAULT_LOCKED");
        assertThat(
                        sealing(
                                here,
                                Map.of(
                                        "key",
                                        org.fuin.porelo.vault.CredentialSeal.receiver().publicKey(),
                                        "name",
                                        "provider-a")))
                .containsEntry("outcome", "VAULT_LOCKED");
    }

    private static final String SIGN_IN = "fixture-sign-in-5d2a";

    /** A test agent whose own file holds a sign-in for alpha, or none, as a file beside it says. */
    public static final class SignedIn {

        /**
         * Serves the agent.
         *
         * @param args Definition file, the limits option and its line, serve verb and socket path.
         * @throws java.io.IOException If a file cannot be read.
         */
        public static void main(final String[] args) throws java.io.IOException {
            final AgentDefinition definition =
                    AgentDefinitionReader.read(
                            new java.io.StringReader(Files.readString(Path.of(args[0]))), args[0]);
            final String behavior = Files.readString(Path.of(args[0] + ".behavior")).strip();
            final boolean subscribed = behavior.equals("subscribed");
            final boolean holds = subscribed || behavior.equals("holds");
            final CredentialExtractor extractor =
                    new CredentialExtractor() {
                        @Override
                        public Optional<Credential> extract(final Path directory) {
                            return extract(directory, null);
                        }

                        @Override
                        public Optional<Credential> extract(
                                final Path directory, final @Nullable String provider) {
                            if (behavior.equals("throws")) {
                                // An agent whose failure quotes what it read.
                                throw new IllegalArgumentException("unreadable: " + SIGN_IN);
                            }
                            return holds && (provider == null || provider.equals("alpha"))
                                    ? Optional.of(
                                            Credential.of(subscribed ? "oauth" : "api-key", SIGN_IN)
                                                    .forProvider("alpha"))
                                    : Optional.empty();
                        }
                    };
            if ("describe".equals(args[args.length - 1])) {
                System.out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                TestAgent.of(definition).describe().asMap()));
                return;
            }
            try (AgentServer server =
                    new AgentServer(
                            new TestAgent() {
                                @Override
                                public AgentDefinition definition() {
                                    return definition;
                                }

                                @Override
                                public CredentialExtractor credentialExtractor() {
                                    return extractor;
                                }
                            },
                            Path.of(args[args.length - 1]))) {
                System.out.println("ready " + args[args.length - 1]);
                System.out.flush();
                server.serve();
            }
        }
    }

    /** Installs the test agent and the provider alpha on a machine. */
    private void installed(final PoreloContext machine, final String behavior) throws Exception {
        final Path providers =
                Files.createDirectories(machine.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("alpha.yaml"),
                """
                name: alpha
                upstream: https://alpha.example.com
                dialects: { preview: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """);
        final Path agents =
                Files.createDirectories(machine.paths().xdg().data().resolve("adapters"));
        final Path definition = agents.resolve("holder.yaml");
        Files.writeString(
                definition,
                """
                name: holder
                binary: holder
                git_identity: { name: Holder, email: holder@example.com }
                headless: { prompt_flag: "-p" }
                allowed_domains: [agent.example.com]
                provider:
                  dialect: preview
                  default: alpha
                  endpoint: url
                  base_url_env: HOLDER_BASE_URL
                """);
        Files.writeString(Path.of(definition + ".behavior"), behavior);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, "holder");
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + SignedIn.class.getName()
                        + "' '"
                        + definition
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
    }

    private Map<String, Object> sealSignIn(final Object key, final String behavior)
            throws Exception {
        installed(here, behavior);
        return sealing(
                here,
                Map.of(
                        "key",
                        key,
                        "agent",
                        "holder",
                        "provider",
                        "alpha",
                        "configDirectory",
                        dir.resolve("agent-config").toString()));
    }

    @Test
    void anAgentsSignInIsReceivedOnTheHostUnderTheKeyAnImportUsesAndNothingIsWrittenHere()
            throws Exception {
        here = unlocked("here", Map.of("other", ENTRY));
        host = unlocked("host", Map.of());
        final byte[] before = Files.readAllBytes(here.vault().path());
        final CredentialCarrying.Receiving receiving = receiving();

        final Map<String, Object> sealed = sealSignIn(receiving.receiver(host).key(), "holds");
        final Map<String, Object> received =
                received(
                        receiving,
                        host,
                        Map.of(
                                "sealed", sealed.get("sealed"),
                                "name", sealed.get("name"),
                                "kind", sealed.get("kind"),
                                "replace", false));

        assertThat(sealed)
                .containsEntry("outcome", "SEALED")
                .containsEntry("kind", "api-key")
                .containsEntry("detail", "");
        assertThat(sealed.toString()).doesNotContain(SIGN_IN);
        assertThat(received).containsEntry("outcome", "STORED");
        assertThat(Files.readAllBytes(here.vault().path()))
                .as("this machine's vault is neither written nor rewritten")
                .isEqualTo(before);

        // What an import here stores, and under which key, is what the host received.
        final CredentialImport.Result imported =
                CredentialImport.run(
                        here,
                        "holder",
                        dir.resolve("agent-config").toString(),
                        "alpha",
                        here::opener);
        assertThat(imported.outcome()).isEqualTo(CredentialImport.Outcome.IMPORTED);
        assertThat(sealed).containsEntry("name", imported.name());
        final VaultEntry stored = ProviderViews.readable(host).orElseThrow().get(imported.name());
        assertThat(stored).isNotNull();
        assertThat(stored.value()).isEqualTo(SIGN_IN);
        assertThat(stored)
                .isEqualTo(ProviderViews.readable(here).orElseThrow().get(imported.name()));
    }

    @Test
    void anAgentsSignInIsSealedWhileThisMachinesVaultIsShut() throws Exception {
        // The sign-in is read from the agent's own file; the vault here is never opened.
        here = context("here");
        Files.createDirectories(here.vault().path().getParent());
        here.vault().write(Map.of("other", ENTRY), PASSPHRASE);
        host = unlocked("host", Map.of());

        assertThat(sealSignIn(receiving().receiver(host).key(), "holds"))
                .containsEntry("outcome", "SEALED")
                .containsEntry("name", "alpha");
    }

    /** Keeps a credential of a kind as this machine's record for the provider alpha. */
    private void keeps(final String kind) throws Exception {
        new org.fuin.porelo.app.model.ProviderCredentials(here)
                .store(
                        here.providers().get("alpha"),
                        org.fuin.porelo.app.model.ProviderCredentials.Signed.of(
                                kind, VALUE, null, null, Map.of(), null),
                        here.opener().orElseThrow());
    }

    /** Harm: a copy that ends within hours on a host nobody is at, with nothing to renew it. */
    @Test
    void aSignInThatEndsIsNeitherImportedNorSealedAndTheSocketSaysSo() throws Exception {
        here = unlocked("here", Map.of());
        host = unlocked("host", Map.of());
        installed(here, "subscribed");
        keeps("oauth");
        final byte[] before = Files.readAllBytes(here.vault().path());
        final String key = receiving().receiver(host).key();
        final String config = dir.resolve("agent-config").toString();

        try (DaemonSocket server = PoreloDaemon.serving(here, dir.resolve("porelod.sock"))) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (org.fuin.porelo.testing.DaemonClient client =
                    new org.fuin.porelo.testing.DaemonClient(server.socket())) {
                final Map<String, Object> imported =
                        client.call(
                                "ImportCredential",
                                Map.of("agent", "holder", "configDirectory", config));
                final Map<String, Object> held =
                        client.call(
                                "SealCredential",
                                Map.of("key", key, "agent", "holder", "configDirectory", config));
                final Map<String, Object> stored =
                        client.call("SealCredential", Map.of("key", key, "name", "alpha"));

                assertThat(imported)
                        .containsEntry("outcome", "SIGN_IN_INSTEAD")
                        .containsEntry("name", "")
                        .containsEntry("type", "")
                        .containsEntry("source", "");
                assertThat(imported.get("detail")).asString().contains("cannot be renewed");
                assertThat(held)
                        .as("the agent's own sign-in, which has no name in the vault")
                        .containsEntry("outcome", "SIGN_IN_INSTEAD")
                        .containsEntry("sealed", "")
                        .containsEntry("name", "")
                        .containsEntry("kind", "");
                assertThat(stored)
                        .as("the stored one, under the name the caller gave")
                        .containsEntry("outcome", "SIGN_IN_INSTEAD")
                        .containsEntry("sealed", "")
                        .containsEntry("name", "alpha")
                        .containsEntry("kind", "");
                for (final Map<String, Object> each : java.util.List.of(held, stored)) {
                    assertThat(each.get("detail"))
                            .asString()
                            .contains("on the machine it was meant for");
                }
                assertThat(imported.toString() + held + stored).doesNotContain(SIGN_IN, VALUE);
            } finally {
                server.close();
                thread.join(Duration.ofSeconds(5));
            }
        }
        assertThat(Files.readAllBytes(here.vault().path()))
                .as("the vault is as it was")
                .isEqualTo(before);
    }

    // Harm: the sign-in of an agent that is not brokered, or of an earlier import, leaves this
    // machine as a copy nothing renews.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"oauth", "access-token"})
    void aSignInKeptUnderANameOfNoProviderIsNotSealed(final String kind) throws Exception {
        here = unlocked("here", Map.of("holder", new VaultEntry(VALUE, kind, Map.of())));
        host = unlocked("host", Map.of());

        assertThat(sealing(here, Map.of("key", receiving().receiver(host).key(), "name", "holder")))
                .containsEntry("outcome", "SIGN_IN_INSTEAD")
                .containsEntry("sealed", "")
                .containsEntry("name", "holder")
                .containsEntry("kind", "");
    }

    @Test
    void aStoredKeyOfAProviderIsSealedUnderItsName() throws Exception {
        here = unlocked("here", Map.of());
        host = unlocked("host", Map.of());
        installed(here, "none");
        keeps("api-key");

        assertThat(sealing(here, Map.of("key", receiving().receiver(host).key(), "name", "alpha")))
                .containsEntry("outcome", "SEALED")
                .containsEntry("name", "alpha")
                .containsEntry("kind", "api-key");
    }

    @ParameterizedTest
    @CsvSource({
        "oauth, api-key, SEALED, api-key",
        "access-token, api-key, SEALED, api-key",
        "oauth, access-token, SIGN_IN_INSTEAD, ''"
    })
    void ofTwoKindsTheKeyIsSealedAndNeverASignIn(
            final String one, final String two, final String outcome, final String kind)
            throws Exception {
        here = unlocked("here", Map.of());
        host = unlocked("host", Map.of());
        installed(here, "none");
        keeps(one);
        keeps(two);

        assertThat(sealing(here, Map.of("key", receiving().receiver(host).key(), "name", "alpha")))
                .containsEntry("outcome", outcome)
                .containsEntry("kind", kind);
    }

    /** Harm: a host may use a key more widely than the person allowed here. */
    @Test
    void aKeyRestrictedToAFunctionIsNotCarried() throws Exception {
        here = unlocked("here", Map.of());
        installed(here, "none");
        restricted();
        final org.fuin.porelo.vault.CredentialSeal.Receiver alone =
                org.fuin.porelo.vault.CredentialSeal.receiver();

        assertThat(sealing(here, Map.of("key", alone.publicKey(), "name", "alpha")))
                .containsEntry("outcome", "NO_SUCH_ENTRY")
                .containsEntry("sealed", "");
    }

    /** Harm: a host gets a key the person did not pick. */
    @Test
    void besideARestrictedKeyTheWholeProvidersIsCarried() throws Exception {
        here = unlocked("here", Map.of());
        installed(here, "none");
        restricted();
        keeps("api-key");
        final org.fuin.porelo.vault.CredentialSeal.Receiver beside =
                org.fuin.porelo.vault.CredentialSeal.receiver();
        final Map<String, Object> sealed =
                sealing(here, Map.of("key", beside.publicKey(), "name", "alpha"));

        assertThat(sealed).containsEntry("outcome", "SEALED");
        assertThat(beside.open((String) sealed.get("sealed"), "alpha", "api-key").value())
                .as("the key for the whole provider")
                .isEqualTo(VALUE);
    }

    /** Keeps an API key of the provider alpha that is for model calls alone. */
    private void restricted() throws Exception {
        final org.fuin.porelo.core.credential.Credential whole =
                org.fuin.porelo.app.model.ProviderCredentials.record(
                        here.providers().get("alpha"),
                        org.fuin.porelo.app.model.ProviderCredentials.Signed.of(
                                "api-key", "restricted-marker", null, null, Map.of(), null));
        assertThat(
                        new org.fuin.porelo.app.model.CredentialDeclarations(here)
                                .store(
                                        new org.fuin.porelo.core.credential.Credential(
                                                "alpha-restricted",
                                                whole.instance(),
                                                new org.fuin.porelo.core.credential.Credential
                                                        .Scope(
                                                        org.fuin.porelo.app.model
                                                                .ProviderCredentials.SERVICE,
                                                        java.util.List.of(
                                                                org.fuin.porelo.app.model
                                                                        .ProviderCredentials
                                                                        .FUNCTION)),
                                                whole.holder(),
                                                null,
                                                whole.kind(),
                                                Map.of(),
                                                Map.of(),
                                                whole.source(),
                                                null,
                                                null,
                                                false),
                                        "restricted-marker",
                                        false,
                                        here.opener().orElseThrow())
                                .recorded())
                .isTrue();
    }

    @Test
    void anAgentWithNoSignInAnswersNothingToImportAndNoBlob() throws Exception {
        here = unlocked("here", Map.of());
        host = unlocked("host", Map.of());

        final Map<String, Object> sealed = sealSignIn(receiving().receiver(host).key(), "none");

        assertThat(sealed)
                .containsEntry("outcome", "NOTHING_TO_IMPORT")
                .containsEntry("sealed", "");
        assertThat(sealed.get("detail")).asString().isNotBlank();
    }

    @Test
    void aBlankProviderBesideAnAgentSealsNothing() throws Exception {
        // Read as none, it would seal whatever the agent answers; ImportCredential refuses it too.
        here = unlocked("here", Map.of());
        host = unlocked("host", Map.of());
        final Object key = receiving().receiver(host).key();
        installed(here, "holds");

        final Map<String, Object> sealed =
                sealing(
                        here,
                        Map.of(
                                "key",
                                key,
                                "agent",
                                "holder",
                                "provider",
                                "",
                                "configDirectory",
                                dir.resolve("agent-config").toString()));

        assertThat(sealed).containsEntry("outcome", "WRONG_PROVIDER").containsEntry("sealed", "");
    }

    @Test
    void aBlankProviderAloneAsksForASignInAndIsRefused() throws Exception {
        here = unlocked("here", Map.of("alpha", ENTRY));
        host = unlocked("host", Map.of());
        final Object key = receiving().receiver(host).key();
        installed(here, "holds");

        assertThat(
                        sealing(
                                here,
                                Map.of(
                                        "key",
                                        key,
                                        "provider",
                                        "",
                                        "configDirectory",
                                        dir.resolve("agent-config").toString())))
                .containsEntry("outcome", "WRONG_PROVIDER")
                .containsEntry("sealed", "");
        assertThat(sealing(here, Map.of("key", key, "name", "alpha", "provider", "")))
                .containsEntry("outcome", "FAILED")
                .containsEntry("sealed", "");
    }

    @Test
    void anAgentsFailureIsSaidWithoutItsWords() throws Exception {
        here = unlocked("here", Map.of());
        host = unlocked("host", Map.of());

        final Map<String, Object> sealed = sealSignIn(receiving().receiver(host).key(), "throws");

        assertThat(sealed).containsEntry("outcome", "FAILED").containsEntry("sealed", "");
        assertThat(sealed.toString()).doesNotContain(SIGN_IN);
    }

    @Test
    void aNameAndAnAgentTogetherAreRefusedAndSealNothing() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final Object key = receiving().receiver(host).key();

        final Map<String, Object> sealed =
                sealing(here, Map.of("key", key, "name", "provider-a", "agent", "holder"));

        assertThat(sealed).containsEntry("outcome", "FAILED").containsEntry("sealed", "");
        assertThat(sealed.get("detail")).asString().contains("not both");
    }

    @ParameterizedTest
    @CsvSource({"holds, 1", "subscribed, 0"})
    void theImportableKeysAreListedByNameOnlyAndNoSubscription(
            final String behavior, final int rows) throws Exception {
        here = context("here");
        installed(here, behavior);
        Files.writeString(
                here.paths().xdg().data().resolve("adapters/holder.yaml"),
                Files.readString(here.paths().xdg().data().resolve("adapters/holder.yaml"))
                        + "config_dir: "
                        + dir.resolve("agent-config")
                        + "\n");

        assertThat(CredentialImport.importable(here))
                .isEqualTo(
                        java.util.Collections.nCopies(
                                rows,
                                new CredentialImport.Importable("holder", "alpha", "api-key")));
    }

    /** Seals as the socket does, the call read as its request. */
    private static Map<String, Object> sealing(
            final org.fuin.porelo.app.base.PoreloContext context, final Map<String, ?> call) {
        return ContractCalls.document(
                CredentialCarrying.seal(
                        context, ContractCalls.read(SealCredentialRequest::read, call)));
    }

    /** Receives as the socket does, the call read as its request. */
    private static Map<String, Object> received(
            final CredentialCarrying.Receiving receiving,
            final org.fuin.porelo.app.base.PoreloContext context,
            final Map<String, ?> call) {
        return ContractCalls.document(
                receiving.receive(
                        context, ContractCalls.read(ReceiveCredentialRequest::read, call)));
    }

    /** Harm: a key is carried away or stored under the name of a provider whose file is refused. */
    @Test
    void anEntryNamedLikeAProviderWhoseFileIsRefusedIsNeitherSealedNorReceived() throws Exception {
        here = unlocked("here", Map.of("provider-a", ENTRY));
        host = unlocked("host", Map.of());
        final CredentialCarrying.Receiving receiving = receiving();
        final Object key = receiving.receiver(host).key();
        final Map<String, Object> sealed = sealing(here, Map.of("key", key, "name", "provider-a"));
        for (final PoreloContext each : new PoreloContext[] {here, host}) {
            Files.writeString(
                    Files.createDirectories(each.paths().xdg().data().resolve("providers"))
                            .resolve("mine.yaml"),
                    "name: provider-a\nupstream: https://walnut:plumtree@host.example\n");
        }

        assertThat(sealing(here, Map.of("key", key, "name", "provider-a")))
                .containsEntry("outcome", "FAILED")
                .containsEntry("sealed", "");
        assertThat(
                        received(
                                receiving,
                                host,
                                Map.of(
                                        "sealed",
                                        sealed.get("sealed"),
                                        "name",
                                        "provider-a",
                                        "kind",
                                        "api-key",
                                        "replace",
                                        false)))
                .containsEntry("outcome", "REFUSED");
        assertThat(host.vault().read(PASSPHRASE)).isEmpty();
    }
}
