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
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.CredentialKindUnsaid;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.testing.FakeCommandRunner;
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
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        provider = context.providers().get("example");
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

    /** Harm: the person believes a key is gone while its record and secret stay. */
    @Test
    void aRemovalIsRefusedWhileTheProvidersFileIsRefusedAndNothingIsRemoved() throws IOException {
        run("key-marker\n", "vault", "put", "example", "--type", "api-key");
        Files.writeString(
                context.paths().xdg().data().resolve("providers/example.yaml"),
                "name: example\nupstream: https://walnut:plumtree@provider.example.org\n");
        final var before = context.vault().read(PASSPHRASE);
        assertThat(before).as("the key's secret is stored").isNotEmpty();

        final int exit = run("", "vault", "remove", "example");

        assertThat(exit).as("said: %s%s", out, err).isEqualTo(64);
        assertThat(err.toString())
                .contains("'example' is refused", "porelo doctor", "nothing was removed");
        assertThat(out.toString()).doesNotContain("nothing named");
        assertThat(kinds()).as("the record is still there").containsExactly("api-key");
        assertThat(context.vault().read(PASSPHRASE)).as("and its secret").isEqualTo(before);
        assertThat(out.toString() + err).doesNotContain("walnut", "plumtree", "key-marker");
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
                "--port",
                "0",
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
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        final ProviderDefinition moved = context.providers().get("example");

        assertThat(ProviderViews.of(moved, record))
                .as("the same host at another port is another upstream")
                .isFalse();
        assertThat(serve("credential/" + record.id())).as("%s", err).isEqualTo(2);
        assertThat(err.toString()).contains("is not the credential of provider 'example'");
    }

    /** Harm: the person stores a key again that was there all along. */
    @Test
    void aBrokerOfAShutHostVaultNamesTheCommandThatOpensIt() throws IOException {
        Files.delete(context.vault().path());
        try (var owner = new org.fuin.porelo.app.base.HostVaultOwner()) {
            context = context.withHostVault(owner);
            context.vault().write(Map.of(), new byte[32]);
            owner.keep(new byte[32]);
            assertThat(run("key-marker\n", "vault", "put", "example", "--type", "api-key"))
                    .as("said: %s", err)
                    .isZero();
            final String name =
                    "credential/"
                            + CredentialRegistry.read(context.paths().vault().credentialRegistry())
                                    .all()
                                    .getFirst()
                                    .id();
            owner.forget();

            assertThat(serve(name)).isEqualTo(2);

            assertThat(err.toString())
                    .contains(
                            "credential '"
                                    + name
                                    + "' cannot be read: the vault is locked; run 'porelo host unlock"
                                    + " <host>'")
                    .doesNotContain("holds no secret", "store it again");
        }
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

    /** Harm: a key is lent or stored under a refused provider's name and goes elsewhere. */
    @Test
    void nothingIsLentOrStoredUnderTheNameOfAProviderWhoseFileIsRefused() throws IOException {
        run("key-marker\n", "vault", "put", "example", "--type", "api-key");
        final org.fuin.porelo.core.credential.Credential record =
                CredentialRegistry.read(context.paths().vault().credentialRegistry()).all().get(0);
        plainEntryNamedAfterTheProvider();
        Files.writeString(
                context.paths().xdg().data().resolve("providers/example.yaml"),
                "name: example\nupstream: https://walnut:plumtree@provider.example.org\n");
        final var before = context.vault().read(PASSPHRASE);

        assertThat(ProviderViews.readable(context).orElseThrow())
                .as("the plain entry is not taken for the provider's credential")
                .doesNotContainKey("example");
        assertThat(CredentialWiring.credentialUnavailable(context, "example"))
                .as("nor found at a restart")
                .isEqualTo(StartCredentials.State.MISSING);
        assertThat(ProviderCredentials.isModel(context, record))
                .as("its record is still a provider's")
                .isTrue();
        assertThat(serve("example")).as("the broker: %s", err).isEqualTo(2);
        assertThat(serve("credential/" + record.id())).as("its record: %s", err).isEqualTo(2);
        assertThat(err.toString()).contains("is not lent: ", "porelo doctor");
        assertThat(run("other-marker\n", "vault", "put", "example")).as("a put").isEqualTo(64);
        assertThat(run("", "vault", "authorize", "example")).as("a grant").isEqualTo(2);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                org.fuin.porelo.app.model.LoginCredentials.keep(
                                        context,
                                        org.fuin.porelo.vault.VaultFile.Opener.passphrase(
                                                PASSPHRASE),
                                        "example",
                                        new org.fuin.porelo.agent.api.Credential(
                                                "api-key", "sign-in-marker", Map.of()),
                                        true,
                                        java.util.Set.of()))
                .as("a sign-in")
                .isInstanceOf(org.fuin.porelo.vault.VaultException.class)
                .hasMessageContaining("porelo doctor");
        assertThat(context.vault().read(PASSPHRASE)).as("the vault is as it was").isEqualTo(before);
        assertThat(out.toString() + err).doesNotContain("walnut", "plumtree");
    }

    /** Harm: a stopped task comes back to fail, or its refusal names an entry nobody can act on. */
    @Test
    void aStoppedTasksRecordedSignInThatEndedIsRefusedByItsProvidersName() throws IOException {
        final String end =
                org.fuin.porelo.app.ProviderRecords.ended(
                        context, "example", ProviderCredentials.OAUTH, false, PASSPHRASE);

        final StartResult.Refused gone = recorded().refused();

        assertThat(gone).isNotNull();
        assertThat(gone.reason()).isEqualTo(StartRefusal.SIGN_IN_NEEDED);
        assertThat(String.join("\n", gone.detail()))
                .contains("sign-in for 'example' ended at " + end)
                .as("a key would stand beside the ended sign-in and replace nothing")
                .contains("'porelo vault put example --type oauth'")
                .doesNotContain("credential/");

        org.fuin.porelo.app.ProviderRecords.ended(
                context, "example", ProviderCredentials.OAUTH, true, PASSPHRASE);
        assertThat(recorded().refuses()).as("the broker renews it").isFalse();
    }

    /** What a stopped task whose broker was started with the provider's sign-in is answered. */
    private StartCredentialChecks.Verdict recorded() throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project: {name: p, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                """);
        new org.fuin.porelo.app.taskstate.TaskHelpers(
                        List.of(
                                new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                                        "vault",
                                        List.of(
                                                "porelo",
                                                "vault",
                                                "serve",
                                                "--credential",
                                                "credential/example-oauth"),
                                        Map.of(),
                                        org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE)))
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().taskRecord("porelo-p-work")));
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("work")
                        .projectFile(file)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                        .minutes(1)
                        .repository("p")
                        .build();
        final StartCredentialChecks checks =
                new StartCredentialChecks(
                        context,
                        org.fuin.porelo.app.account.RecordLending.of(context),
                        () -> request,
                        () -> {
                            throw new AssertionError("the installed agent is not asked here");
                        },
                        () -> {
                            throw new AssertionError("the wiring is not asked here");
                        },
                        () -> org.fuin.porelo.app.account.Offer.NOBODY,
                        java.util.Optional::empty,
                        () -> false,
                        project -> "porelo-p-work",
                        agent -> List.of(),
                        agent -> "");
        return checks.recordedCredentialsRefusal(
                new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "agent-a",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        null,
                        null,
                        "",
                        "deny",
                        null,
                        "example",
                        null,
                        null,
                        0),
                "porelo-p-work",
                org.fuin.porelo.core.project.file.ProjectReader.plain().read(file),
                org.fuin.porelo.wire.TaskMode.AGENT,
                new PrintWriter(err));
    }
}
