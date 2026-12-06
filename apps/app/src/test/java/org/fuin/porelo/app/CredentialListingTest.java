package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.CredentialSecrets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.Json;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Tests for the one listing of what the vault keeps and what lies outside it. */
class CredentialListingTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String SECRET = "secret-marker-0123456789";

    private static final String UTF_8_LISTING =
            """
            anthropic
              Type:       oauth
              Source:     🔒 Vault
              Expires:    2026-11-20 ⚠

            bad?[31mname
              Type:       token
              Source:     🔒 Vault
              Parameters: note = a?b

            legacy
              Type:       unknown
              Source:     🔒 Vault

            github-porelo-ai-token
              Type:       token
              For:        github https://github.com/porelo-ai/
              Holder:     Person
              Account:    michael-schnell
              Confirmed:  yes
              Source:     🔒 Vault

            github-fuinorg-ssh
              Type:       ssh-key
              For:        git ssh://github.com/fuinorg/
              Holder:     Person
              Confirmed:  no
              Source:     ~/.ssh/github.com/michael-schnell/id_rsa

            vault-missing
              Type:       header
              For:        git https://missing.example.org/
              Only:       git: push
              Holder:     Task t-1
              Confirmed:  no
              Source:     🔒 Vault ⚠ missing
              Parameters: header = X-Api-Key
              Carried:    account-id

            agent-named
              Type:       ssh-key
              For:        git ssh://agent.example.org/
              Holder:     Host
              Confirmed:  no
              Source:     ssh-agent SHA256:fingerprint

            agent-bare
              Type:       ssh-key
              For:        git ssh://bare.example.org/
              Holder:     Project porelo
              Confirmed:  no
              Source:     ssh-agent
              Expires:    2099-01-01

            env-token
              Type:       token
              For:        git https://env.example.org/
              Holder:     Organization
              Confirmed:  no
              Source:     PORELO_LISTING_TOKEN
            """;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @AfterEach
    void forgetThePassphrase() {
        PoreloContext.forgetAsked();
    }

    private int execute(final PoreloContext context, final String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }

    private static Credential record(
            final String id,
            final String adapter,
            final String address,
            final Credential.Holder holder,
            final String kind,
            final Credential.Source source,
            final String location,
            final String expires,
            final boolean confirmed) {
        return new Credential(
                id,
                Credential.Instance.at(adapter, address),
                null,
                holder,
                null,
                kind,
                Map.of(),
                Map.of(),
                source,
                location,
                expires,
                confirmed);
    }

    private static List<Credential> records() {
        final Credential porelo =
                new Credential(
                        "github-porelo-ai-token",
                        Credential.Instance.at("github", "https://github.com/porelo-ai/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "michael-schnell"),
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        true);
        final Credential missing =
                new Credential(
                        "vault-missing",
                        Credential.Instance.at("git", "https://missing.example.org/"),
                        new Credential.Scope("git", List.of("push")),
                        new Credential.Holder("TASK", "t-1"),
                        null,
                        "header",
                        Map.of("header", "X-Api-Key"),
                        Map.of("account-id", "carried-secret-marker"),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        return List.of(
                porelo,
                record(
                        "github-fuinorg-ssh",
                        "git",
                        "ssh://github.com/fuinorg/",
                        new Credential.Holder("PERSON", null),
                        "ssh-key",
                        Credential.Source.FILE,
                        "~/.ssh/github.com/michael-schnell/id_rsa",
                        null,
                        false),
                missing,
                record(
                        "agent-named",
                        "git",
                        "ssh://agent.example.org/",
                        new Credential.Holder("HOST", null),
                        "ssh-key",
                        Credential.Source.AGENT,
                        "SHA256:fingerprint",
                        null,
                        false),
                record(
                        "agent-bare",
                        "git",
                        "ssh://bare.example.org/",
                        new Credential.Holder("PROJECT", "porelo"),
                        "ssh-key",
                        Credential.Source.AGENT,
                        null,
                        "2099-01-01T00:00:00Z",
                        false),
                record(
                        "env-token",
                        "git",
                        "https://env.example.org/",
                        new Credential.Holder("ORGANIZATION", null),
                        "token",
                        Credential.Source.ENVIRONMENT,
                        "PORELO_LISTING_TOKEN",
                        null,
                        false));
    }

    /** A machine holding the plain entries, the records and the secrets of the vault's records. */
    private static PoreloContext machine(final Path dir, final String lang, final boolean open)
            throws IOException {
        return machine(dir, lang, open, open ? new AtomicInteger() : null, true);
    }

    /**
     * A machine whose vault is shut unless {@code open}; {@code asked} counts how often a person is
     * asked for the passphrase, and is {@code null} when nobody can be asked.
     */
    private static PoreloContext machine(
            final Path dir,
            final String lang,
            final boolean open,
            final @Nullable AtomicInteger asked,
            final boolean withRecords)
            throws IOException {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        final Map<String, String> environment = new LinkedHashMap<>();
        environment.put("LANG", lang);
        PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0,
                        environment::get);
        if (asked != null) {
            context =
                    context.asking(
                            prompt -> {
                                asked.incrementAndGet();
                                return PASSPHRASE.clone();
                            });
        }
        final List<Credential> records = withRecords ? records() : List.of();
        final Path registry = context.paths().vault().credentialRegistry();
        Files.createDirectories(registry.getParent());
        Files.writeString(
                registry,
                Json.write(Map.of("credentials", records.stream().map(Credential::asMap).toList()))
                        + "\n");
        final Map<String, VaultEntry> held = new LinkedHashMap<>();
        held.put("legacy", new VaultEntry(SECRET, null, Map.of()));
        held.put(
                "anthropic",
                new VaultEntry(SECRET, "oauth", Map.of("expires_at", "2026-11-20T00:00:00Z")));
        // Named like a record, so that its section is the record's and the entry is not shown
        // twice.
        held.put("env-token", new VaultEntry(SECRET, "token", Map.of()));
        held.put("bad\u001b[31mname", new VaultEntry(SECRET, "token", Map.of("note", "a\nb")));
        if (withRecords) {
            final Credential vaultHeld = records.get(0);
            held.put(vaultHeld.vaultName(), CredentialSecrets.bind(vaultHeld, SECRET));
        }
        context.vault().write(held, PASSPHRASE);
        if (open) {
            context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        }
        return context;
    }

    @Test
    void bothCommandsPrintTheSectionsOfTheListingForAUtf8Terminal(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", true);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();
        final String fromVault = out.toString();
        out.getBuffer().setLength(0);
        assertThat(execute(context, "credentials", "list")).as(err.toString()).isZero();
        final String fromCredentials = out.toString();

        assertThat(fromVault).isEqualTo(UTF_8_LISTING);
        assertThat(fromCredentials).isEqualTo(fromVault);
        assertThat(fromVault)
                .doesNotContain(SECRET)
                .doesNotContain("carried-secret-marker")
                .doesNotContain("characters")
                .doesNotContain("no expiry")
                .doesNotContain("does not protect")
                .doesNotContain("value is not there");
    }

    @Test
    void withoutAUtf8TerminalTheSymbolsAreLeftOutAndTheWordsStandAlone(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machine(dir, "C", true);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();
        final String fromVault = out.toString();
        out.getBuffer().setLength(0);
        assertThat(execute(context, "credentials", "list")).as(err.toString()).isZero();

        assertThat(out.toString()).isEqualTo(fromVault);
        assertThat(fromVault)
                .isEqualTo(
                        UTF_8_LISTING
                                .replace("🔒 ", "")
                                .replace(" ⚠ missing", " missing")
                                .replace(" ⚠", ""))
                .doesNotContain("🔒")
                .doesNotContain("⚠");
    }

    @Test
    void aShutVaultShowsTheRecordsToCredentialsListAndFailsVaultListWhenNobodyCanBeAsked(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", false, null, true);

        assertThat(execute(context, "vault", "list")).isEqualTo(70);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).startsWith("porelo: ");
        err.getBuffer().setLength(0);

        assertThat(execute(context, "credentials", "list")).isZero();
        assertThat(out.toString())
                .contains("github-fuinorg-ssh\n  Type:       ssh-key")
                .contains("env-token\n")
                .doesNotContain("anthropic")
                .doesNotContain("legacy")
                .doesNotContain("⚠ missing")
                .doesNotContain(SECRET)
                .doesNotContain("unlock");
        assertThat(err.toString()).contains("porelo vault unlock");
    }

    @Test
    void vaultListAsksForThePassphraseAndCredentialsListNeverDoes(@TempDir final Path dir)
            throws Exception {
        final AtomicInteger asked = new AtomicInteger();
        final PoreloContext context = machine(dir, "en_US.UTF-8", false, asked, true);

        assertThat(execute(context, "credentials", "list")).isZero();
        assertThat(asked).as("credentials list never asks").hasValue(0);
        assertThat(err.toString()).contains("porelo vault unlock");
        assertThat(out.toString()).doesNotContain("anthropic");
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();
        assertThat(asked.get()).as("vault list asks").isPositive();
        assertThat(out.toString()).contains("anthropic\n  Type:       oauth").contains("legacy\n");
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void aPlainEntryNamedLikeARecordIsShownOnceAsTheRecord(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", true);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();

        assertThat(out.toString().lines().filter(line -> line.equals("env-token"))).hasSize(1);
        assertThat(out.toString()).contains("env-token\n  Type:       token\n  For:        git ");
    }

    @Test
    void nothingIsDeclaredIsSaidByCredentialsListAlone(@TempDir final Path dir) throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", true, new AtomicInteger(), false);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();
        assertThat(out.toString()).doesNotContain("Nothing is declared");
        out.getBuffer().setLength(0);

        assertThat(execute(context, "credentials", "list")).as(err.toString()).isZero();
        assertThat(out.toString()).contains("Nothing is declared");
    }

    @Test
    void controlCharactersInANameOrAValueNeverReachTheTerminal(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", true);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();

        assertThat(out.toString())
                .contains("bad?[31mname\n")
                .contains("  Parameters: note = a?b")
                .doesNotContain("\u001b");
    }

    /** Forgets a record whose secret lies in the vault, and adds a task's entry beside it. */
    private PoreloContext machineWithAForgottenRecord(final Path dir) throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", true);
        assertThat(execute(context, "credentials", "forget", "github-porelo-ai-token"))
                .as(err.toString())
                .isZero();
        final var opener = context.requireOpener();
        final Map<String, VaultEntry> held = new LinkedHashMap<>(context.vault().read(opener));
        held.put("task/t-1/token", new VaultEntry(SECRET, "token", Map.of()));
        context.vault().write(held, PASSPHRASE);
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        return context;
    }

    @Test
    void aSecretWhoseRecordWasForgottenIsListedByVaultListWithTheLineToRemoveIt(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = machineWithAForgottenRecord(dir);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();

        assertThat(out.toString())
                .contains(
                        """
                        credential/github-porelo-ai-token
                          Type:       token
                          Source:     \uD83D\uDD12 Vault
                          Record:     gone; 'porelo vault remove credential/github-porelo-ai-token'\
                         removes this secret
                        """)
                .doesNotContain(SECRET)
                .doesNotContain("task/t-1")
                .doesNotContain("characters");
        assertThat(out.toString().lines().filter(line -> line.startsWith("credential/")))
                .hasSize(1);
    }

    @Test
    void credentialsListDoesNotListASecretWhoseRecordIsGone(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machineWithAForgottenRecord(dir);

        assertThat(execute(context, "credentials", "list")).as(err.toString()).isZero();

        assertThat(out.toString()).doesNotContain("credential/").doesNotContain("Record:");
    }

    @Test
    void aSecretWhoseRecordWasForgottenIsInTheJsonWithRecordGoneAndNoSecret(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machineWithAForgottenRecord(dir);

        assertThat(execute(context, "vault", "list", "--json")).as(err.toString()).isZero();

        final List<?> listed = (List<?>) Json.parse(out.toString());
        final List<?> gone =
                listed.stream()
                        .filter(
                                each ->
                                        ((Map<?, ?>) each)
                                                .get("name")
                                                .equals("credential/github-porelo-ai-token"))
                        .toList();
        assertThat(gone).hasSize(1);
        final Map<?, ?> entry = (Map<?, ?>) gone.get(0);
        assertThat(entry.get("type")).isEqualTo("token");
        assertThat(entry.get("source")).isEqualTo(Map.of("place", "vault"));
        assertThat(entry.get("recordGone")).isEqualTo(true);
        assertThat(entry.containsKey("length") || entry.containsKey("value")).isFalse();
        assertThat(out.toString()).doesNotContain(SECRET).doesNotContain("task/t-1");
        assertThat(listed)
                .noneMatch(each -> ((Map<?, ?>) each).get("name").equals("task/t-1/token"));
    }

    @Test
    void aSecretWhoseRecordExistsIsNotListedAsGone(@TempDir final Path dir) throws Exception {
        final PoreloContext context = machine(dir, "en_US.UTF-8", true);

        assertThat(execute(context, "vault", "list")).as(err.toString()).isZero();
        assertThat(out.toString()).doesNotContain("credential/").doesNotContain("Record:");
        out.getBuffer().setLength(0);

        assertThat(execute(context, "vault", "list", "--json")).as(err.toString()).isZero();
        assertThat(out.toString()).doesNotContain("credential/").doesNotContain("recordGone");
    }
}
