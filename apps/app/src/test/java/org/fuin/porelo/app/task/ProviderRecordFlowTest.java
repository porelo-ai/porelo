package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.base.StandardInput;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.CredentialKindUnsaid;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * The commands that write a provider's credential leave records, a key and a subscription side by
 * side, and removing the provider forgets them all.
 */
class ProviderRecordFlowTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    @TempDir Path dir;

    private PoreloContext context;

    private ProviderDefinition provider;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @BeforeEach
    void open() throws IOException {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        final Path providers = Files.createDirectories(xdg.data().resolve("providers"));
        Files.writeString(
                providers.resolve("example.yaml"),
                """
                name: example
                upstream: https://provider.example.org
                dialects: {anthropic-messages: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        provider = context.providers().get("example");
    }

    @AfterEach
    void forget() {
        PoreloContext.forgetAsked();
    }

    private int run(final String input, final String... arguments) {
        final CommandLine line =
                PoreloCli.commandLine(
                        context.reading(
                                new StandardInput(
                                        new java.io.ByteArrayInputStream(
                                                input.getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8)),
                                        false)));
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        return line.execute(arguments);
    }

    private List<String> kinds() {
        return CredentialRegistry.read(context.paths().vault().credentialRegistry()).all().stream()
                .map(record -> record.kind())
                .sorted()
                .toList();
    }

    @Test
    void aPutForAProviderLeavesARecordAndAKeyBesideASignInAreTwoRecords() {
        assertThat(run("key-marker\n", "vault", "put", "example", "--type", "api-key"))
                .as("a key: %s", err)
                .isZero();
        assertThat(run("token-marker\n", "vault", "put", "example", "--type", "access-token"))
                .as("a second kind: %s", err)
                .isZero();

        assertThat(kinds())
                .as("each kind its own record")
                .containsExactly("access-token", "api-key");
        final ProviderCredentials credentials = new ProviderCredentials(context);
        assertThat(credentials.held(provider, "api-key", List.of()).orElseThrow().view().value())
                .isEqualTo("key-marker");
        assertThat(
                        credentials
                                .held(provider, "access-token", List.of())
                                .orElseThrow()
                                .view()
                                .value())
                .isEqualTo("token-marker");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> credentials.held(provider, null, List.of()))
                .as("two kinds answer and nothing says which")
                .isInstanceOf(CredentialKindUnsaid.class);
        assertThat(out.toString() + err).doesNotContain("key-marker", "token-marker");
    }

    @Test
    void removingTheProviderForgetsEveryRecordAndItsSecret() {
        run("key-marker\n", "vault", "put", "example", "--type", "api-key");
        run("token-marker\n", "vault", "put", "example", "--type", "access-token");

        assertThat(run("", "vault", "remove", "example")).as("removed: %s", err).isZero();

        assertThat(kinds()).as("no record is left").isEmpty();
        assertThat(context.vault().read(PASSPHRASE)).as("and no secret they bound").isEmpty();
    }

    private void plainEntryNamedAfterTheProvider() {
        context.vault()
                .update(
                        org.fuin.porelo.vault.VaultFile.Opener.passphrase(PASSPHRASE),
                        entries -> {
                            entries.put(
                                    "example", org.fuin.porelo.vault.VaultEntry.of("plain-marker"));
                            return entries;
                        });
    }

    private int serve(final String credential) {
        final CommandLine line = PoreloCli.commandLine(context);
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        return line.execute(
                "vault",
                "serve",
                "--socket",
                dir.resolve("s").toString(),
                "--credential",
                credential,
                "--upstream",
                "https://provider.example.org",
                "--token-file",
                dir.resolve("t").toString(),
                "--pid-file",
                dir.resolve("p").toString());
    }

    @Test
    void aPlainEntryUnderTheProvidersNameIsNeitherLentByTheBrokerNorFoundAtARestart() {
        plainEntryNamedAfterTheProvider();

        assertThat(serve("example"))
                .as("the broker refuses a provider's name: %s", err)
                .isEqualTo(2);
        assertThat(err.toString()).contains("is a provider");
        assertThat(CredentialWiring.credentialUnavailable(context, "example"))
                .as("a recorded --credential of a provider's name is not found in the entry")
                .isEqualTo(StartCredentials.State.MISSING);
    }

    @Test
    void aRecordAtAnotherUpstreamIsNotTheProvidersAndTheBrokerDoesNotLendIt() throws IOException {
        run("key-marker\n", "vault", "put", "example", "--type", "api-key");
        final org.fuin.porelo.core.credential.Credential record =
                CredentialRegistry.read(context.paths().vault().credentialRegistry()).all().get(0);
        assertThat(ProviderViews.of(provider, record)).isTrue();
        Files.writeString(
                context.paths().xdg().data().resolve("providers/example.yaml"),
                """
                name: example
                upstream: https://provider.example.org:8443
                dialects: {anthropic-messages: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        final ProviderDefinition moved = context.providers().get("example");

        assertThat(ProviderViews.of(moved, record))
                .as("the same host at another port is another upstream")
                .isFalse();
        assertThat(serve("credential/" + record.id())).as("%s", err).isEqualTo(2);
        assertThat(err.toString()).contains("is not the credential of provider 'example'");
    }

    @Test
    void twoKindsAreSaidWithBothIdsAndNotCalledMissing() {
        final String reason =
                CredentialWiring.reason(
                        StartCredentials.State.MISSING,
                        "example",
                        "credentials of two kinds answer a call: 'a-api-key' and 'a-oauth'");

        assertThat(reason)
                .contains("'a-api-key'", "'a-oauth'")
                .doesNotContain("holds no credential");
    }
}
