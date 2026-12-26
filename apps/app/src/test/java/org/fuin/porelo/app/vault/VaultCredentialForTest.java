package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.ForgeKeyPageFixture;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.VaultSession;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.app.model.OldForgeEntries;
import org.fuin.porelo.app.model.OrganizationAccess;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * {@code porelo vault credential --for <url>} answers git for an https address with the token
 * Porelo would lend for it itself, so a program reading a private repository passes only the
 * address: no entry name, no map from addresses to entries, and never a bare token it could keep.
 */
class VaultCredentialForTest {

    private static final char[] PASSPHRASE = "test-passphrase".toCharArray();

    private static final String FOR = "https://forge.example.org/acme/p.git";

    private static final String DECLARED = "declared-test-value";

    private static final String IMPLIED = "implied-test-value";

    private static final String FALLBACK = "fallback-test-value";

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final AtomicInteger asked = new AtomicInteger();

    /** What the fixture vault holds, kept to be written again with each secret bound. */
    private final Map<String, VaultEntry> held = new java.util.LinkedHashMap<>();

    /** A machine with an adapter that names the user of a token at any host. */
    private PoreloContext context() {
        final PoreloContext context = machine();
        try {
            ForgeKeyPageFixture.installTokenUser(context);
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        return context;
    }

    private PoreloContext machine() {
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0,
                        name -> null)
                .asking(
                        prompt -> {
                            asked.incrementAndGet();
                            return null;
                        });
    }

    /** A vault holding these entries, opened in this process as a typed passphrase opens it. */
    private PoreloContext openVault(final Map<String, VaultEntry> entries) {
        return openVault(entries, new VaultSession());
    }

    /** As {@link #openVault(Map)}, its context holding the given session. */
    private PoreloContext openVault(
            final Map<String, VaultEntry> entries, final VaultSession session) {
        final PoreloContext writing =
                session.heldBy(context())
                        .asking(
                                prompt -> {
                                    asked.incrementAndGet();
                                    return PASSPHRASE.clone();
                                });
        held.putAll(entries);
        writing.vault().write(entries, PASSPHRASE);
        assertThat(writing.openerAsking(false, new PrintWriter(Writer.nullWriter())))
                .as("the fixture opens its own vault")
                .isPresent();
        asked.set(0);
        // What was typed stays with the context and its copies, as in one command.
        return writing.asking(VaultPrompt.NOBODY);
    }

    /** A vault holding these entries that nothing in this process or account opens. */
    private PoreloContext shutVault(final Map<String, VaultEntry> entries) {
        final PoreloContext context = context();
        held.putAll(entries);
        context.vault().write(entries, PASSPHRASE);
        return context;
    }

    /** Declares a record for what the vault holds under {@code entry}, binding the secret to it. */
    private void declare(final PoreloContext context, final String entry, final String match)
            throws Exception {
        declare(context, entry, match, null);
    }

    private void declare(
            final PoreloContext context,
            final String entry,
            final String match,
            final @Nullable String login)
            throws Exception {
        final Credential record =
                TestCredentials.of(entry, "token", match, login, "git", Credential.Source.VAULT);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), record);
        held.put(
                record.vaultName(),
                org.fuin.porelo.app.account.CredentialSecrets.bind(
                        record, held.get(entry).value()));
        context.vault().write(held, PASSPHRASE);
    }

    private int run(final PoreloContext context, final String request, final String... arguments) {
        final VaultCredentialCommand command = new VaultCredentialCommand();
        command.setContext(context);
        command.standardOutputIsATerminal = () -> false;
        final InputStream before = System.in;
        System.setIn(new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)));
        try {
            return new CommandLine(command)
                    .setOut(new PrintWriter(out))
                    .setErr(new PrintWriter(err))
                    .execute(arguments);
        } finally {
            System.setIn(before);
        }
    }

    private static String request(final String host, final String path) {
        return request("https", host, path);
    }

    private static String request(final String protocol, final String host, final String path) {
        return "protocol="
                + protocol
                + "\nhost="
                + host
                + "\n"
                + (path == null ? "" : "path=" + path + "\n")
                + "\n";
    }

    private PoreloContext declaredAndImplied() throws Exception {
        final PoreloContext context =
                openVault(
                        Map.of(
                                "forge-work", VaultEntry.of(DECLARED),
                                "forge-host", VaultEntry.of(IMPLIED)));
        declare(context, "forge-host", "https://forge.example.org/");
        declare(context, "forge-work", "https://forge.example.org/acme");
        return context;
    }

    private PoreloContext impliedOnly() {
        final PoreloContext context = openVault(Map.of("forge-host", VaultEntry.of(IMPLIED)));
        try {
            declare(context, "forge-host", "https://forge.example.org/");
        } catch (final Exception ex) {
            throw new IllegalStateException(ex);
        }
        return context;
    }

    private void assertNoTokenAnywhere() {
        for (final String token : List.of(DECLARED, IMPLIED, FALLBACK)) {
            assertThat(out.toString()).as("standard output").doesNotContain(token);
            assertThat(err.toString()).as("standard error").doesNotContain(token);
        }
    }

    @Test
    void aDeclaredCredentialAnswersWithItsToken() throws Exception {
        final PoreloContext context = declaredAndImplied();

        final int exit =
                run(context, request("forge.example.org", "acme/p.git"), "--for", FOR, "get");

        assertThat(exit).as(err.toString()).isZero();
        assertThat(out.toString())
                .as("what the account declared for the address wins over the names it implies")
                .isEqualTo(
                        "username="
                                + ForgeKeyPageFixture.TOKEN_USER
                                + "\npassword="
                                + DECLARED
                                + "\n");
        assertThat(err.toString()).doesNotContain(DECLARED);
        assertThat(asked).as("nobody is asked").hasValue(0);
    }

    @Test
    void anOldForgeEntryMovesBeforeTheHelperChoosesItsToken() {
        // Not done at the fixture's opening, and looked at again at once: the command's counts.
        final AtomicBoolean armed = new AtomicBoolean();
        final PoreloContext context =
                openVault(
                        Map.of("git.token.forge.example.org", VaultEntry.of(IMPLIED)),
                        new VaultSession(
                                (machine, opener) ->
                                        armed.get()
                                                && OldForgeEntries.hook().opened(machine, opener),
                                Duration.ZERO,
                                System::nanoTime));
        armed.set(true);

        final int exit =
                run(context, request("forge.example.org", "acme/p.git"), "--for", FOR, "get");

        assertThat(exit).as(err.toString()).isZero();
        assertThat(
                        out.toString()
                                .equals(
                                        "username="
                                                + ForgeKeyPageFixture.TOKEN_USER
                                                + "\npassword="
                                                + IMPLIED
                                                + "\n"))
                .as("git receives the token from the old entry")
                .isTrue();
        assertThat(context.credentialRegistry().all())
                .singleElement()
                .satisfies(
                        record -> {
                            assertThat(record.instance())
                                    .isEqualTo(
                                            Credential.Instance.at(
                                                    "example-forge", "https://forge.example.org/"));
                            assertThat(context.vault().read(PASSPHRASE))
                                    .containsOnlyKeys(record.vaultName());
                        });
        assertThat(err.toString()).doesNotContain(IMPLIED);
        assertThat(asked).as("the helper never prompts").hasValue(0);
    }

    @Test
    void aShutVaultWithOnlyAnOldEntryFailsWithoutOpeningOrAsking() throws Exception {
        final AtomicInteger opened = new AtomicInteger();
        final PoreloContext context =
                VaultSession.opening(
                                (machine, opener) -> {
                                    opened.incrementAndGet();
                                    return OldForgeEntries.hook().opened(machine, opener);
                                })
                        .heldBy(
                                shutVault(
                                        Map.of(
                                                "git.token.forge.example.org",
                                                VaultEntry.of(IMPLIED))));
        final byte[] before = java.nio.file.Files.readAllBytes(context.vault().path());

        final int exit =
                run(context, request("forge.example.org", "acme/p.git"), "--for", FOR, "get");

        assertThat(exit).as("git fails when the vault is shut").isEqualTo(1);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("vault is shut").hasLineCount(1);
        assertThat(asked).as("the helper never prompts").hasValue(0);
        assertThat(opened).as("a shut vault never runs the opening hook").hasValue(0);
        assertThat(context.credentialRegistry().all()).isEmpty();
        assertThat(java.nio.file.Files.readAllBytes(context.vault().path())).isEqualTo(before);
        assertNoTokenAnywhere();
    }

    /** Harm: another forge's user name goes out with the token, and the forge refuses it. */
    @Test
    void aTokenWithoutAUserIsRefusedByTheNameOfAnAdapterThatDeclaresNone() throws Exception {
        final PoreloContext context = impliedOnly();
        ForgeKeyPageFixture.install(
                context.paths().adapterRoots().getFirst(),
                "example-forge",
                "https://forge.example.org/",
                "user/settings/keys");

        final int exit = run(context, request("forge.example.org", "acme/p.git"), "--for", FOR);

        assertThat(exit).isEqualTo(1);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString())
                .contains("the forge adapter example-forge does not name the user for a token")
                .contains("--account")
                .hasLineCount(1);
        assertNoTokenAnywhere();
    }

    @Test
    void aUserGivenOnTheCommandLineStandsWhereTheCredentialStatesNone() throws Exception {
        run(
                impliedOnly(),
                request("forge.example.org", "acme/p.git"),
                "--for",
                FOR,
                "--username",
                "given");

        assertThat(out.toString()).contains("username=given\n");
    }

    /** The value is no credential's: the forge git asks for is what names the user. */
    @Test
    void aValueWithoutACredentialGoesOutUnderTheUserOfTheForgeGitAsksFor() throws Exception {
        final PoreloContext context = openVault(Map.of("room-token", VaultEntry.of(DECLARED)));

        assertThat(
                        run(
                                context,
                                request("http", "127.0.0.1:3022", null),
                                "--entry",
                                "room-token",
                                "get"))
                .as(err.toString())
                .isZero();
        assertThat(out.toString())
                .isEqualTo(
                        "username="
                                + ForgeKeyPageFixture.TOKEN_USER
                                + "\npassword="
                                + DECLARED
                                + "\n");
    }

    @Test
    void aValueWithoutACredentialIsRefusedWhereGitsRequestNamesNoForge() throws Exception {
        final PoreloContext context = openVault(Map.of("room-token", VaultEntry.of(DECLARED)));

        assertThat(run(context, "protocol=https\n\n", "--entry", "room-token", "get")).isEqualTo(1);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("--username");
        assertNoTokenAnywhere();
    }

    @Test
    void aDeclaredUserIsTheOneSent() throws Exception {
        final PoreloContext context = openVault(Map.of("forge-work", VaultEntry.of(DECLARED)));
        declare(context, "forge-work", "https://forge.example.org", "alice");

        run(context, request("forge.example.org", "acme/p.git"), "--for", FOR);

        assertThat(out.toString()).contains("username=alice\n");
    }

    /** The address's own host and port, however git writes them, and its path or below it. */
    @ParameterizedTest
    @CsvSource({
        "forge.example.org,      acme/p.git",
        "FORGE.Example.ORG,      acme/p.git",
        "forge.example.org:443,  acme/p.git",
        "forge.example.org,      acme/p.git/info/refs",
        "forge.example.org,      /acme/p.git",
    })
    void theAddressItselfIsAnswered(final String host, final String path) throws Exception {
        final int exit = run(impliedOnly(), request(host, path), "--for", FOR);

        assertThat(exit).as(err.toString()).isZero();
        assertThat(out.toString()).contains("password=" + IMPLIED);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "other.example.org",
                "forge.example.org.other.example",
                "xforge.example.org",
                "forge.example.or",
                "forge.example.org:8443",
                "forge.example.org:444",
                "forge.exampIe.org",
                "forge.example.ırg",
                "forge.example.org@other.example.org",
            })
    void anotherHostOrPortGetsNothing(final String host) throws Exception {
        final int exit = run(declaredAndImplied(), request(host, "acme/p.git"), "--for", FOR);

        assertThat(out.toString()).as("a lookalike, another host or port gets no token").isEmpty();
        assertThat(exit).isZero();
        assertNoTokenAnywhere();
    }

    /** A path beside the address's, above it, or one that only climbs out of it gets nothing. */
    @ParameterizedTest
    @ValueSource(
            strings = {"acme/p2", "acme/p.git2", "acme", "other/p.git", "acme/p.git/../q.git", ""})
    void aPathBesideTheAddressGetsNothing(final String path) throws Exception {
        final int exit =
                run(
                        declaredAndImplied(),
                        request("forge.example.org", path.isEmpty() ? null : path),
                        "--for",
                        "https://forge.example.org/acme/p.git");

        assertThat(out.toString()).isEmpty();
        assertThat(exit).isZero();
        assertNoTokenAnywhere();
    }

    @Test
    void aPathBesideTheAddressWithoutItsSuffixGetsNothing() throws Exception {
        run(
                impliedOnly(),
                request("forge.example.org", "acme/p2"),
                "--for",
                "https://forge.example.org/acme/p");

        assertThat(out.toString()).isEmpty();
        assertNoTokenAnywhere();
    }

    @Test
    void anAddressOnItsOwnPortAnswersThatPortAlone() throws Exception {
        final String onItsPort = "https://forge.example.org:8443/acme/p.git";

        run(impliedOnly(), request("forge.example.org", "acme/p.git"), "--for", onItsPort);
        assertThat(out.toString()).as("443 is another port").isEmpty();

        final PoreloContext both = impliedOnly();
        held.put("forge-port", VaultEntry.of(IMPLIED));
        declare(both, "forge-port", "https://forge.example.org:8443/");
        run(both, request("forge.example.org:8443", "acme/p.git"), "--for", onItsPort);
        assertThat(out.toString()).contains("password=" + IMPLIED);
    }

    @Test
    void aRequestOverPlainHttpGetsNothing() throws Exception {
        final int exit =
                run(
                        impliedOnly(),
                        "protocol=http\nhost=forge.example.org\npath=acme/p.git\n\n",
                        "--for",
                        FOR);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertNoTokenAnywhere();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ssh://git@forge.example.org/acme/p.git",
                "git@forge.example.org:acme/p.git",
                "http://forge.example.org/acme/p.git"
            })
    void anAddressOtherThanHttpsGetsNothing(final String address) throws Exception {
        final PoreloContext context =
                openVault(
                        Map.of(
                                "git.ssh.forge.example.org", VaultEntry.of(DECLARED),
                                "forge-host", VaultEntry.of(IMPLIED)));

        final int exit = run(context, request("forge.example.org", "acme/p.git"), "--for", address);

        assertThat(exit).isZero();
        assertThat(out.toString()).as("a key goes through the agent, not this helper").isEmpty();
        assertNoTokenAnywhere();
    }

    @Test
    void aShutVaultIsSaidOnOneLineAndFailsWithoutAPrompt() throws Exception {
        final PoreloContext context = shutVault(Map.of("forge-host", VaultEntry.of(IMPLIED)));
        declare(context, "forge-host", "https://forge.example.org/");

        final int exit = run(context, request("forge.example.org", "acme/p.git"), "--for", FOR);

        assertThat(exit).as("git's own failure follows").isNotZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString().strip().lines()).hasSize(1);
        assertThat(err.toString()).contains("shut");
        assertThat(asked).as("the caller is at no terminal: nobody is asked").hasValue(0);
        assertNoTokenAnywhere();
    }

    @Test
    void aShutVaultBehindADeclarationIsSaidTheSameWay() throws Exception {
        final PoreloContext context = shutVault(Map.of("forge-work", VaultEntry.of(DECLARED)));
        declare(context, "forge-work", "https://forge.example.org");

        final int exit = run(context, request("forge.example.org", "acme/p.git"), "--for", FOR);

        assertThat(exit).isNotZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString().strip().lines()).hasSize(1);
        assertThat(err.toString())
                .as("no entry name reaches the caller")
                .doesNotContain("forge-work");
        assertThat(asked).hasValue(0);
    }

    @Test
    void nothingHeldForTheAddressAnswersNothingAndNamesNoEntry() throws Exception {
        final PoreloContext context = openVault(Map.of("other-host", VaultEntry.of(IMPLIED)));

        final int exit = run(context, request("forge.example.org", "acme/p.git"), "--for", FOR);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).doesNotContain("git.token");
        assertNoTokenAnywhere();
    }

    @ParameterizedTest
    @ValueSource(strings = {"store", "erase"})
    void storeAndEraseAreIgnored(final String operation) throws Exception {
        final int exit =
                run(
                        declaredAndImplied(),
                        request("forge.example.org", "acme/p.git") + "password=x\n",
                        "--for",
                        FOR,
                        operation);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertNoTokenAnywhere();
    }

    /** git's limit on a credential line, which a request past it is not. */
    private static final int GIT_LIMIT = 64 * 1024;

    @Test
    void aRequestWithALinePastGitsLimitIsAnsweredWithNothing() throws Exception {
        final String request =
                "protocol=https\nhost=forge.example.org\npath=acme/p.git\n"
                        + "wwwauth[]="
                        + "x".repeat(GIT_LIMIT)
                        + "\n\n";

        final int exit = run(impliedOnly(), request, "--for", FOR);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString().strip().lines()).hasSize(1);
        assertNoTokenAnywhere();
    }

    @Test
    void aRequestOfMoreLinesThanGitSendsIsAnsweredWithNothing() throws Exception {
        final String request =
                "protocol=https\nhost=forge.example.org\npath=acme/p.git\n"
                        + "capability[]=x\n".repeat(1000)
                        + "\n";

        final int exit = run(impliedOnly(), request, "--for", FOR);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString().strip().lines()).hasSize(1);
        assertNoTokenAnywhere();
    }

    /** What is said of an address the helper does not serve is said of that address, not a key. */
    @Test
    void aPlainHttpAddressIsNotSaidToBeAKey() throws Exception {
        run(
                impliedOnly(),
                request("forge.example.org", "acme/p.git"),
                "--for",
                "http://forge.example.org/acme/p.git");

        assertThat(out.toString()).isEmpty();
        assertThat(err.toString().strip().lines()).hasSize(1);
        assertThat(err.toString()).doesNotContain("agent").doesNotContain("key").contains("http");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.ex\u00e4mple.org/acme/p.git",
                "https://wor\u212a.example/acme/p.git"
            })
    void aHostBeyondAsciiIsNotSaidToBeAKey(final String address) throws Exception {
        run(impliedOnly(), request("forge.example.org", "acme/p.git"), "--for", address);
        final String said = err.toString();
        err.getBuffer().setLength(0);
        run(
                impliedOnly(),
                request("forge.example.org", "acme/p.git"),
                "--for",
                "http://forge.example.org/acme/p.git");

        assertThat(out.toString()).isEmpty();
        assertThat(said.strip().lines()).hasSize(1);
        assertThat(said)
                .doesNotContain("agent")
                .doesNotContain("key")
                .contains("ASCII")
                .as("words of its own, not the http line")
                .isNotEqualTo(err.toString());
    }

    /**
     * A Kelvin sign lowercases to {@code k}: only the ASCII-only host rule keeps it from being
     * taken for the host itself.
     */
    @Test
    void aKelvinSignIsNotTheLetterK() throws Exception {
        final PoreloContext context = openVault(Map.of("work-host", VaultEntry.of(IMPLIED)));
        declare(context, "work-host", "https://git.work.example/");
        final String address = "https://git.work.example/acme/p.git";

        run(context, request("git.wor\u212a.example", "acme/p.git"), "--for", address);
        assertThat(out.toString()).as("the lookalike").isEmpty();
        assertNoTokenAnywhere();

        run(context, request("git.work.example", "acme/p.git"), "--for", address);
        assertThat(out.toString()).as("the host itself").contains("password=" + IMPLIED);
    }

    /** A field sent twice, or protocol or host missing or empty, is no request for the address. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "protocol=https\nhost=forge.example.org\nhost=forge.example.org\npath=acme/p.git\n\n",
                "protocol=https\nprotocol=https\nhost=forge.example.org\npath=acme/p.git\n\n",
                "protocol=https\nhost=forge.example.org\npath=acme/p.git\npath=acme/p.git\n\n",
                "host=forge.example.org\npath=acme/p.git\n\n",
                "protocol=https\npath=acme/p.git\n\n",
                "protocol=https\nhost=\npath=acme/p.git\n\n",
            })
    void anIncompleteOrRepeatedRequestGetsNothing(final String request) throws Exception {
        final int exit = run(declaredAndImplied(), request, "--for", FOR);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertNoTokenAnywhere();
    }

    @Test
    void aUserInTheForAddressTakesNoVaultToken() throws Exception {
        // An https address with a user part is one a reader may take for two hosts: it names no
        // token of either, nor the plain one.
        final String address = "https://other.example.org@forge.example.org/acme/p.git";

        run(impliedOnly(), request("other.example.org", "acme/p.git"), "--for", address);
        assertThat(out.toString()).as("the user's part names no host").isEmpty();
        assertNoTokenAnywhere();

        run(impliedOnly(), request("forge.example.org", "acme/p.git"), "--for", address);
        assertThat(out.toString()).as("nor does the host after it take a token").isEmpty();
        assertNoTokenAnywhere();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example.org/acme/../p.git",
                "https://forge.example.org/acme/%2e%2e/p.git",
                "https://forge.example.org/acme//p.git"
            })
    void aForAddressWithAClimbingPathGetsNothing(final String address) throws Exception {
        final int exit =
                run(declaredAndImplied(), request("forge.example.org", "p.git"), "--for", address);

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).doesNotContain("agent");
        assertNoTokenAnywhere();
    }

    @ParameterizedTest
    @CsvSource({"--entry, forge-work", "--env, PORELO_TEST_TOKEN", "--file, /dev/null"})
    void forStandsAlone(final String option, final String value) throws Exception {
        final List<String> arguments = new ArrayList<>(List.of("--for", FOR, option, value));

        final int exit =
                run(
                        declaredAndImplied(),
                        request("forge.example.org", "acme/p.git"),
                        arguments.toArray(String[]::new));

        assertThat(exit).as("a usage error").isEqualTo(2);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("--for");
        assertNoTokenAnywhere();
    }

    /**
     * Asks the helper for an organization's address and Porelo's forge API for the same
     * organization, as a person's program and Porelo's own calls would. The API reads the
     * organization from its repository's address, which is how an organization is filed.
     */
    private record Organization(String forge, String organization) {

        /** The organization on the default port. */
        static final Organization ACME = new Organization("forge.example.org", "acme");

        /** The address the program names to the helper. */
        String address() {
            return "https://" + forge + "/" + organization + "/";
        }

        /** The organization's repository, as the organization's own address names it. */
        ForgeAddress filed() {
            return ForgeAddress.of("https://" + forge + "/" + organization + "/org.git");
        }
    }

    /** What Porelo's own calls to the forge's API take for the organization. */
    private static @Nullable String apiToken(
            final PoreloContext context, final Organization organization) {
        return OrganizationAccess.forgeToken(context, organization.filed());
    }

    /**
     * What the helper answers git for the organization's address.
     *
     * @return The token it answered, or {@code null} when it answered none.
     */
    private @Nullable String helperToken(
            final PoreloContext context, final Organization organization) {
        out.getBuffer().setLength(0);
        final int exit =
                run(
                        context,
                        request(organization.forge(), organization.organization() + "/"),
                        "--for",
                        organization.address(),
                        "get");
        assertThat(exit).as(err.toString()).isZero();
        final String answer = out.toString();
        final int at = answer.indexOf("password=");
        return at < 0 ? null : answer.substring(at + "password=".length()).strip();
    }

    @Test
    void forAnOrganizationTheHelperAnswersWithTheTokenDeclaredForIt() throws Exception {
        final PoreloContext context = declaredAndImplied();

        assertThat(helperToken(context, Organization.ACME))
                .as("the token declared for the organization is the one Porelo's API calls take")
                .isEqualTo(apiToken(context, Organization.ACME))
                .isEqualTo(DECLARED);
    }

    @Test
    void forAnOrganizationTheHelperAnswersWithATokenDeclaredInAFile() throws Exception {
        final Path file = dir.resolve("organization-token");
        java.nio.file.Files.writeString(file, DECLARED + "\n");
        final PoreloContext context = impliedOnly();
        CredentialSeams.recordOnly(
                new CredentialDeclarations(context),
                TestCredentials.of(
                        file.toString(),
                        "token",
                        "https://forge.example.org/acme",
                        null,
                        "git",
                        Credential.Source.FILE));

        assertThat(helperToken(context, Organization.ACME))
                .as("a token declared from a file is read by both alike")
                .isEqualTo(apiToken(context, Organization.ACME))
                .isEqualTo(DECLARED);
    }

    /** The helper answers http on this machine's loopback, found by the need there. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "127.0.0.1:3022, http://127.0.0.1:3022/",
                "localhost:3022, http://localhost:3022/"
            })
    void aLoopbackHttpAddressFindsTheCredentialOfItsInstanceByNeed(final String hostAndInstance)
            throws Exception {
        final String host = hostAndInstance.split(", ")[0];
        final String instance = hostAndInstance.split(", ")[1];
        final PoreloContext context = openVault(Map.of("local-forge", VaultEntry.of(DECLARED)));
        declare(context, "local-forge", instance);

        final int exit =
                run(
                        context,
                        request("http", host, "owner/repo.git"),
                        "--for",
                        instance + "owner/repo.git",
                        "get");

        assertThat(exit).as(err.toString()).isZero();
        assertThat(out.toString())
                .isEqualTo(
                        "username="
                                + ForgeKeyPageFixture.TOKEN_USER
                                + "\npassword="
                                + DECLARED
                                + "\n");
    }

    /** Plain http anywhere but the loopback is still refused: the token would cross the wire. */
    @Test
    void aPlainHttpAddressOffTheLoopbackIsStillRefused() throws Exception {
        final PoreloContext context = openVault(Map.of("remote", VaultEntry.of(DECLARED)));
        // No record can be declared for such an address, so none answers it.
        final int exit =
                run(
                        context,
                        request("http", "example.org", "owner/repo.git"),
                        "--for",
                        "http://example.org/owner/repo.git",
                        "get");

        assertThat(exit).isZero();
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("loopback");
        assertNoTokenAnywhere();
    }

    /** A forge credential is found by what git needs, never by the name of its vault entry. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "credential/forge-work",
                "forge-work",
                "git.token",
                "git.token.forge.example.org",
                "git.ssh",
                "git.ssh.forge.example.org",
                "git.author.forge.example.org",
                "ssh.default",
                "forge.example.org.person",
                "forge.example.org.central"
            })
    void anEntryNamingAForgeCredentialIsRefusedAndPointsToFor(final String entry) throws Exception {
        final PoreloContext context = declaredAndImplied();

        final int exit =
                run(context, request("forge.example.org", "acme/p.git"), "--entry", entry, "get");

        assertThat(exit).isEqualTo(65);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("--for");
        assertNoTokenAnywhere();
    }

    /** A value that is no forge credential, such as a room token, is still read by its name. */
    @Test
    void anEntryThatIsNoForgeCredentialIsStillAnswered() throws Exception {
        final PoreloContext context = openVault(Map.of("room-token", VaultEntry.of("room-value")));

        final int exit = run(context, request("room.example.org", null), "--entry", "room-token");

        assertThat(exit).as(err.toString()).isZero();
        assertThat(out.toString()).contains("password=room-value");
    }
}
