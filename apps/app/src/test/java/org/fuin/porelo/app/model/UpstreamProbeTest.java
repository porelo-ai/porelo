package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.ForgeKeyPageFixture;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.AccessStamp;
import org.fuin.porelo.app.task.KeptAnswers;
import org.fuin.porelo.app.task.LaunchOptions;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.app.task.UpstreamCheck;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An upstream read as the gate's clone reads it, before a start makes anything.
 *
 * <p><strong>What is measured is that the cause is named with its fix.</strong> A key the forge
 * refused surfaced from the clone as "no git gate for this task" with git's raw words, after the
 * task was half made (found on 2026-10-13).
 */
class UpstreamProbeTest {

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void aHostForgeProbeDisablesPromptsWithoutDroppingItsLentHeader(@TempDir Path dir)
            throws Exception {
        final var commands = new java.util.ArrayList<org.fuin.porelo.core.process.Command>();
        final var machine =
                new PoreloContext(
                        command -> {
                            commands.add(command);
                            return new org.fuin.porelo.core.process.CommandResult(
                                    command,
                                    0,
                                    command.program().equals(HostForgeLending.SUDO.toString())
                                            ? "lent-token"
                                            : "",
                                    "");
                        },
                        context(dir).paths(),
                        arguments -> 0);
        final Path conf = dir.resolve("forge.conf");
        Files.writeString(conf, "web_port=3000\ngit_port=3001\nadapter=forge-a\n");
        ForgeKeyPageFixture.installHostForge(machine, "forge-a", "host-user");
        final var lending =
                new HostForgeLending(
                        machine, org.fuin.porelo.gate.GitCredentials.NONE, conf, () -> true);
        assertThat(UpstreamProbe.probe(machine, lending, "http://127.0.0.1:3001/acme/repo.git"))
                .as("the bounded probe still gets its successful answer")
                .isNull();
        assertThat(commands)
                .filteredOn(command -> command.arguments().contains("ls-remote"))
                .singleElement()
                .satisfies(
                        command -> {
                            assertThat(command.environment())
                                    .containsEntry("GIT_ASKPASS", "/bin/false")
                                    .containsEntry("GIT_TERMINAL_PROMPT", "0")
                                    .containsEntry("GIT_CONFIG_COUNT", "2");
                            assertThat(command.arguments())
                                    .containsSequence("-c", "credential.helper=");
                            assertThat(command.environment().get("GIT_CONFIG_VALUE_0"))
                                    .startsWith("Authorization: Basic ");
                        });
    }

    // Harm: every window a person opens starts one more git, or one waits without an end.
    @Test
    void aListingWithoutAPlaceWithinItsTimeIsRefusedBeforeGitRuns(@TempDir final Path dir) {
        final var places = new java.util.concurrent.Semaphore(0);

        assertThatThrownBy(() -> listed(dir, places, java.time.Duration.ofMillis(50)))
                .as("while every place is taken")
                .isInstanceOf(UpstreamProbe.Unread.class)
                .hasMessageContaining("other listings");
        assertThat(runner.lines()).as("commands run").isEmpty();

        places.release();
        runner.failing("ls-remote", 128, "said");
        assertThatThrownBy(() -> listed(dir, places, java.time.Duration.ofSeconds(20)))
                .as("git's own failure")
                .isInstanceOf(UpstreamProbe.Unread.class);
        assertThat(places.availablePermits()).as("places after it failed").isEqualTo(1);
        assertThat(runner.only("ls-remote").timeout())
                .as("what is left of its time")
                .isLessThan(java.time.Duration.ofSeconds(20));
    }

    private void listed(
            final Path dir,
            final java.util.concurrent.Semaphore places,
            final java.time.Duration limit) {
        UpstreamProbe.branches(
                context(dir),
                org.fuin.porelo.gate.GitCredentials.NONE,
                "git@forge.example:acme/shop.git",
                places,
                limit);
    }

    @Test
    void theProbesConnectBoundIsTwiceAsLongAtServices2(@TempDir Path dir) throws Exception {
        final var commands = new java.util.ArrayList<org.fuin.porelo.core.process.Command>();
        final PoreloContext plain =
                new PoreloContext(
                        command -> {
                            commands.add(command);
                            return new org.fuin.porelo.core.process.CommandResult(
                                    command, 0, "", "");
                        },
                        context(dir).paths(),
                        arguments -> 0);
        final PoreloContext slow =
                plain.withAccount(
                        AccountConfig.read(
                                new java.io.StringReader("limits:\n  services: 2\n"), "t"));
        final String url = "ssh://git@forge.example.org/acme/repo.git";

        UpstreamProbe.probe(plain, org.fuin.porelo.gate.GitCredentials.NONE, url);
        UpstreamProbe.probe(slow, org.fuin.porelo.gate.GitCredentials.NONE, url);

        assertThat(commands)
                .extracting(command -> command.environment().get("GIT_HTTP_LOW_SPEED_TIME"))
                .as("5 s after the limit of 30 s, and of 60 s at services 2")
                .containsExactly("35", "65");
        assertThat(commands.getLast().environment().get("GIT_SSH_COMMAND"))
                .contains("ConnectTimeout=65");
    }

    @Test
    void aTaskDoesNotOfferToCopyADeclaredExternalKeyIntoTheVault(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                "",
                                "ssh-key",
                                "ssh://forge.example.org:7999",
                                null,
                                "git",
                                org.fuin.porelo.core.credential.Credential.Source.AGENT));
        final var questions = new java.util.ArrayList<String>();
        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("task")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(UPSTREAM)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .build();
        final var launch =
                new TaskLaunch(
                        context,
                        launchRequest,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(launchRequest)
                                .offering(
                                        new Offer(
                                                question -> {
                                                    questions.add(question);
                                                    return null;
                                                },
                                                false,
                                                false,
                                                new java.io.PrintWriter(
                                                        new java.io.StringWriter())))
                                .build());
        final var finding =
                new UpstreamProbe.Finding(
                        new UpstreamProbe.Answer(UpstreamProbe.Cause.KEY_REFUSED, "no agent", ""),
                        true,
                        null);

        launch.storeRefusedKey(
                finding,
                project(dir, "guarded"),
                new java.io.PrintWriter(new java.io.StringWriter()));

        assertThat(questions)
                .as("the person chose an agent, so vault storage cannot repair it")
                .isEmpty();
    }

    @Test
    void aMissingDeclaredFileIsNotReplacedByAdviceToCreateAVaultCopy(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path missing = dir.resolve("missing-key");
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                missing.toString(),
                                "ssh-key",
                                "ssh://forge.example.org:7999",
                                null,
                                "git",
                                org.fuin.porelo.core.credential.Credential.Source.FILE));

        final var answer =
                UpstreamProbe.answer(context, UPSTREAM, "Permission denied (publickey).");

        assertThat(answer.detail())
                .as("the recorded source is the one that needs repair")
                .contains(missing.toString(), "cannot be read")
                .doesNotContain("nothing is stored");
        assertThat(answer.fix())
                .as("the owner chose a file, not a vault copy")
                .doesNotContain("vault put");
    }

    @Test
    void aCleanupFailureDoesNotClaimTheRemoteWasNeverRead(@TempDir final Path dir) {
        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(
                        context(dir),
                        url ->
                                new org.fuin.porelo.gate.GitCredentials.Lease() {
                                    @Override
                                    public java.util.Map<String, String> environment() {
                                        return java.util.Map.of();
                                    }

                                    @Override
                                    public java.util.List<String> arguments() {
                                        return java.util.List.of();
                                    }

                                    @Override
                                    public void close() {
                                        throw new IllegalStateException("cleanup failed");
                                    }
                                },
                        UPSTREAM);

        assertThat(runner.only("ls-remote"))
                .as("the read happened before cleanup failed")
                .isNotNull();
        assertThat(answer.detail())
                .as("a cleanup failure says nothing about whether reading happened")
                .doesNotContain("nothing was read", "could not be lent");
    }

    @Test
    void aFailedLeaseCannotExposeACredentialInItsException(@TempDir final Path dir) {
        final String privateValue = "credential-from-a-failed-helper";
        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(
                        context(dir),
                        url -> {
                            throw new IllegalStateException(privateValue);
                        },
                        UPSTREAM);

        assertThat(answer.toString())
                .as("a helper's exception can contain the credential it was handed")
                .doesNotContain(privateValue);
        assertThat(answer.fix())
                .as("the owner can inspect declarations without connecting")
                .isEqualTo("porelo credentials list");
        assertThat(runner.invocations()).as("no remote read follows a failed lease").isEmpty();
    }

    @Test
    void aRefusedNeedIsNamedByItsOutcomeAndAnyOtherFailureByItsKindAlone(@TempDir final Path dir) {
        final UpstreamProbe.Answer refused =
                UpstreamProbe.probe(
                        context(dir),
                        url -> {
                            throw new org.fuin.porelo.core.credential.CredentialRefusal(
                                    "INSTANCE_AMBIGUOUS", "text with private-value-from-lease");
                        },
                        UPSTREAM);
        final UpstreamProbe.Answer other =
                UpstreamProbe.probe(
                        context(dir),
                        url -> {
                            throw new IllegalStateException("private-value-from-lease");
                        },
                        UPSTREAM);

        assertThat(refused.detail())
                .as("the owner is told which refusal, not only that the check stopped")
                .contains("could not finish (INSTANCE_AMBIGUOUS)")
                .doesNotContain("private-value-from-lease");
        assertThat(other.detail())
                .contains("could not finish (IllegalStateException)")
                .doesNotContain("private-value-from-lease");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(
            org.fuin.porelo.core.net.GitTrustRefused.Reason.class)
    void aTrustFailureIsNamedByItsReasonAndTheFileThisAccountOwnsForIt(
            final org.fuin.porelo.core.net.GitTrustRefused.Reason reason, @TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final XdgPaths xdg = context.paths().xdg();
        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(
                        context,
                        url -> {
                            throw new org.fuin.porelo.core.net.GitTrustRefused(
                                    reason, "private-value-from-lease", null);
                        },
                        UPSTREAM);
        final String expected =
                switch (reason) {
                    case NO_SYSTEM_BUNDLE ->
                            "no system CA bundle; looked for "
                                    + String.join(
                                            ", ",
                                            org.fuin.porelo.core.net.GitCertificates.SYSTEM_BUNDLES
                                                    .stream()
                                                    .map(Path::toString)
                                                    .toList());
                    case SYSTEM_BUNDLE_UNREADABLE ->
                            "the system CA bundle cannot be read as certificates: "
                                    + org.fuin.porelo.core.net.GitCertificates.SYSTEM_BUNDLES
                                            .stream()
                                            .filter(Files::isRegularFile)
                                            .findFirst()
                                            .map(Path::toString)
                                            .orElse("none is there now")
                                    + ". Reinstall the distribution's CA certificates package";
                    case ACCOUNT_CERTIFICATES_UNREADABLE ->
                            "the certificates this account adds, in "
                                    + org.fuin.porelo.core.net.TrustedCertificates.file(xdg)
                                    + ", cannot be read as certificates. Put the authority's"
                                    + " PEM certificate there, or remove the file";
                    case BUNDLE_NOT_WRITTEN ->
                            "the CA bundle for git, "
                                    + xdg.gitCaCertificates()
                                    + ", cannot be made. Check that this account can write its"
                                    + " state directory";
                };

        assertThat(answer.detail())
                .as("the person reads what failed and where, as Porelo words it")
                .contains("could not set up TLS trust: " + expected)
                .doesNotContain(
                        "private-value-from-lease", "GitTrustRefused", "credential declaration");
        assertThat(answer.fix()).as("no fix line is built from a path").doesNotContain("/");
    }

    @Test
    void aTrustRefusalForgedByALendingShowsNoTextItCarries(@TempDir final Path dir) {
        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(
                        context(dir),
                        url -> {
                            throw new org.fuin.porelo.core.net.GitTrustRefused(
                                    org.fuin.porelo.core.net.GitTrustRefused.Reason
                                            .ACCOUNT_CERTIFICATES_UNREADABLE,
                                    "private-value-from-lease",
                                    new IllegalStateException("private-value-from-lease"));
                        },
                        UPSTREAM);

        assertThat(answer.toString())
                .as("a lending can pick a reason, never the words or the path shown")
                .doesNotContain("private-value-from-lease");
    }

    @Test
    void unrecognizedToolOutputCannotExposeACredential(@TempDir final Path dir) {
        for (final String said :
                java.util.List.of(
                        "fatal: private-value-from-git",
                        "ssh: connection refused private-value-from-git")) {
            final UpstreamProbe.Answer answer = UpstreamProbe.answer(context(dir), UPSTREAM, said);
            assertThat(answer.toString())
                    .as("untrusted tool output may echo a credential")
                    .doesNotContain("private-value-from-git");
            assertThat(answer.detail()).as("the owner gets a next action").contains("Check");
        }
    }

    @Test
    void aRefusedHttpsTokenDoesNotSendItsOwnerToInstallAPublicKey(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path tokenFile = Files.createFile(dir.resolve("token"));
        final String url = "https://forge.example.org/project/backend.git";
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                tokenFile.toString(),
                                "token",
                                url,
                                "alice",
                                "git",
                                org.fuin.porelo.core.credential.Credential.Source.FILE));

        final UpstreamProbe.Answer answer =
                UpstreamProbe.answer(context, url, "fatal: Authentication failed");

        assertThat(answer.cause())
                .as("authentication failure is preserved")
                .isEqualTo(UpstreamProbe.Cause.KEY_REFUSED);
        assertThat(answer.detail())
                .as("HTTPS needs rights or a replacement credential")
                .contains("token", "access")
                .doesNotContain("public half");
        assertThat(answer.fix())
                .as("the existing file is managed by its owner")
                .startsWith("porelo credentials ");
    }

    @Test
    void aKeyIsNotOfferedForAHostTheAddressDoesNotReach(@TempDir final Path dir) throws Exception {
        // ssh connects to forge.example, so a key stored as git.ssh.evil.example would be offered
        // there.
        final var questions = new java.util.ArrayList<String>();
        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("task")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream("ssh://evil.example#@forge.example/x")
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .build();
        final var launch =
                new TaskLaunch(
                        context(dir),
                        launchRequest,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(launchRequest)
                                .offering(
                                        new Offer(
                                                question -> {
                                                    questions.add(question);
                                                    return null;
                                                },
                                                false,
                                                false,
                                                new java.io.PrintWriter(
                                                        new java.io.StringWriter())))
                                .build());
        final var finding =
                new UpstreamProbe.Finding(
                        new UpstreamProbe.Answer(UpstreamProbe.Cause.KEY_REFUSED, "refused", ""),
                        true,
                        null);

        launch.storeRefusedKey(
                finding,
                project(dir, "guarded"),
                new java.io.PrintWriter(new java.io.StringWriter()));

        assertThat(questions).as("no key name is offered for an address of two hosts").isEmpty();
    }

    @Test
    void aRefusedHttpsAddressWithAUserIsToldItTakesNoImpliedToken(@TempDir final Path dir) {
        final UpstreamProbe.Answer answer =
                UpstreamProbe.answer(
                        context(dir),
                        "https://someone@forge.example.org/project/backend.git",
                        "fatal: Authentication failed");

        assertThat(answer.detail())
                .as("the fix that works, not a name that implies nothing")
                .contains("holding an '@' takes no implied token")
                .contains("drop the user part")
                .contains("declare a credential");
    }

    @Test
    void anHttpsUpstreamAtAnIpAndAPortReadsWithTheVaultTokenDeclaredForItsInstance(
            @TempDir final Path dir) throws Exception {
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final PoreloContext context = context(dir).asking(prompt -> passphrase.clone());
        final org.fuin.porelo.core.credential.Credential record =
                TestCredentials.of(
                        "forge-a-git",
                        "token",
                        "https://192.0.2.10:3443/",
                        "alice",
                        "any",
                        org.fuin.porelo.core.credential.Credential.Source.VAULT);
        context.vault()
                .write(
                        java.util.Map.of(
                                record.vaultName(),
                                org.fuin.porelo.app.account.CredentialSecrets.bind(
                                        record, "marker")),
                        passphrase);
        context.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter()));
        new CredentialDeclarations(context).recordOnly(record);
        // The account trusts one more authority, as the acceptance kit adds the forge's.
        final String system = Files.readString(Path.of("/etc/ssl/certs/ca-certificates.crt"));
        final int end = system.indexOf("-----END CERTIFICATE-----") + 25;
        Files.createDirectories(context.paths().caCertificates().getParent());
        Files.writeString(context.paths().caCertificates(), system.substring(0, end) + "\n");
        final String url = "https://192.0.2.10:3443/owner/scratch.git";

        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(context, new VaultGitCredentials(context, "t"), url);

        assertThat(answer).as("the read goes through").isNull();
        assertThat(runner.only("ls-remote")).isNotNull();
    }

    private static final String UPSTREAM = "ssh://git@forge.example.org:7999/project/backend.git";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context(final Path dir) {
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
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    private static Project project(final Path dir, final String securityClass) throws Exception {
        final Path file = dir.resolve("project/project.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "%s"
                image:
                  from: "ubuntu:24.04"
                repositories:
                  backend:
                    upstream: "%s"
                  local:
                    upstream: "/srv/git/local.git"
                """
                        .formatted(securityClass, UPSTREAM));
        return ProjectReader.plain().read(file);
    }

    private void forgeSays(final String said) {
        runner.failing("ls-remote", 128, said);
    }

    @Test
    void aKeyTheForgeRefusedIsNamedWithWhatWasOfferedAndWhatStoresOne(@TempDir final Path dir) {

        forgeSays(
                "git@forge.example.org: Permission denied (publickey).\n"
                        + "fatal: Could not read from remote repository.");

        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(
                        context(dir),
                        GateSupport.credentials(context(dir), "uc", "backend"),
                        UPSTREAM);

        assertThat(answer).isNotNull();
        assertThat(answer.cause()).isEqualTo(UpstreamProbe.Cause.KEY_REFUSED);
        assertThat(answer.detail())
                .contains("forge.example.org:7999 refused this machine")
                .contains("default key files")
                .contains("Through the daemon a key works that is in the vault");
        assertThat(answer.fix()).startsWith("porelo credentials declare --id");
    }

    @Test
    void eachCauseIsToldFromWhatGitAndSshSaid(@TempDir final Path dir) {

        final PoreloContext context = context(dir);

        assertThat(
                        UpstreamProbe.answer(
                                        context,
                                        UPSTREAM,
                                        "No ED25519 host key is known for [forge.example.org]:7999"
                                                + " and you have requested strict checking.\nHost key verification failed.")
                                .fix())
                .isEqualTo("porelo credentials trust-host forge.example.org:7999");
        assertThat(UpstreamProbe.answer(context, UPSTREAM, "ERROR: Repository not found.").cause())
                .isEqualTo(UpstreamProbe.Cause.NOT_FOUND);
        assertThat(
                        UpstreamProbe.answer(
                                        context,
                                        UPSTREAM,
                                        "ssh: Could not resolve hostname forge.example.org: Name or service not known")
                                .cause())
                .isEqualTo(UpstreamProbe.Cause.UNREACHABLE);
        assertThat(
                        UpstreamProbe.answer(
                                        context,
                                        UPSTREAM,
                                        "ssh: connect to host 192.0.2.10 port 7999: Connection timed out")
                                .cause())
                .isEqualTo(UpstreamProbe.Cause.UNREACHABLE);
        assertThat(
                        UpstreamProbe.answer(
                                        context,
                                        "https://forge.example.org/project/backend.git",
                                        "fatal: could not read Username for 'https://forge.example.org': terminal prompts disabled")
                                .cause())
                .isEqualTo(UpstreamProbe.Cause.KEY_REFUSED);
        final UpstreamProbe.Answer other =
                UpstreamProbe.answer(context, UPSTREAM, "fatal: something else\n");
        assertThat(other.cause()).isEqualTo(UpstreamProbe.Cause.UNREADABLE);
    }

    @Test
    void neverAsksOnATerminalAndNeverWaitsWithoutEnd(@TempDir final Path dir) {

        // A start has no terminal for ssh to ask a passphrase on, and an unreachable host must cost
        // seconds.
        UpstreamProbe.probe(
                context(dir), GateSupport.credentials(context(dir), "uc", "backend"), UPSTREAM);

        final var asked = runner.only("ls-remote");
        assertThat(asked.arguments())
                .containsSubsequence("ls-remote", "--heads", "--end-of-options", UPSTREAM);
        assertThat(asked.environment().get("GIT_SSH_COMMAND"))
                .startsWith("ssh -o BatchMode=yes -o ConnectTimeout=35 ")
                .contains("StrictHostKeyChecking=yes");
        assertThat(asked.environment()).containsEntry("GIT_TERMINAL_PROMPT", "0");
    }

    @Test
    void withoutAMirrorTheStartIsRefusedAndWithOneItGoesOnFromIt(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        forgeSays("git@forge.example.org: Permission denied (publickey).");

        assertThat(
                        UpstreamProbe.forStart(
                                        context, project, project.repository("backend"), null)
                                .refuses())
                .as("the clone needs the upstream")
                .isTrue();

        Files.createDirectories(
                GateSupport.mirror(context, project, project.repository("backend"))
                        .resolve("objects"));
        assertThat(
                        UpstreamProbe.forStart(
                                        context, project, project.repository("backend"), null)
                                .refuses())
                .as("a mirror is there to start from")
                .isFalse();
    }

    @Test
    void aLocalPathThisAccountReadsIsNoQuestionAndAsksNoTool(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        final Path readable = Files.createDirectories(dir.resolve("readable.git"));

        assertThat(
                        UpstreamProbe.forStart(
                                context, project, project.repository("local"), readable.toString()))
                .as("a directory this account can read is no question")
                .isNull();
        assertThat(
                        UpstreamProbe.forStart(
                                context,
                                project,
                                project.repository("local"),
                                readable.toUri().toString()))
                .as("nor is it as a file:// address")
                .isNull();
        assertThat(runner.invocations()).as("a local path is read without git").isEmpty();
    }

    @Test
    void anUnreadableLocalUpstreamIsNamedAsSuchWithoutAGitCommandLine(@TempDir final Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root reads every directory");
        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        final Path locked = Files.createDirectories(dir.resolve("locked.git"));
        Files.setPosixFilePermissions(locked, java.util.Set.of());
        try {
            for (final String address : java.util.List.of(locked.toString(), "file://" + locked)) {
                final UpstreamProbe.Finding finding =
                        UpstreamProbe.forStart(
                                context, project, project.repository("local"), address);

                assertThat(finding).as(address + " is in the way").isNotNull();
                assertThat(finding.answer().cause())
                        .as(address + " is unreadable, not missing")
                        .isEqualTo(UpstreamProbe.Cause.UNREADABLE);
                assertThat(finding.answer().detail())
                        .as(address + " is named with how to give access")
                        .contains(locked.toString())
                        .contains("cannot be read by this account")
                        .contains("give it read access")
                        .doesNotContain("does not exist")
                        .doesNotContain("clone");
                assertThat(finding.refuses()).as("there is no mirror to start from").isTrue();
            }
            final Path inside = locked.resolve("inner.git");
            assertThat(
                            UpstreamProbe.forStart(
                                            context,
                                            project,
                                            project.repository("local"),
                                            inside.toString())
                                    .answer()
                                    .cause())
                    .as("a place behind a directory this account cannot enter is unreadable")
                    .isEqualTo(UpstreamProbe.Cause.UNREADABLE);
            assertThat(runner.invocations()).as("no git was asked").isEmpty();
        } finally {
            Files.setPosixFilePermissions(
                    locked, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void aMissingLocalUpstreamIsNamedAsMissing(@TempDir final Path dir) throws Exception {

        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        final Path gone = dir.resolve("gone").resolve("local.git");
        Files.createDirectories(gone.getParent());

        final UpstreamProbe.Finding finding =
                UpstreamProbe.forStart(
                        context, project, project.repository("local"), gone.toString());

        assertThat(finding).as("%s is not there", gone).isNotNull();
        assertThat(finding.answer().cause())
                .as("it is named as missing")
                .isEqualTo(UpstreamProbe.Cause.NOT_FOUND);
        assertThat(finding.answer().detail())
                .as("with its path and without git's words")
                .contains(gone.toString())
                .contains("does not exist")
                .doesNotContain("clone");
        assertThat(runner.invocations()).as("no git was asked").isEmpty();
    }

    /** Gives a directory a mode while a check runs, and its owner's rwx back after. */
    private static void withMode(
            final Path directory, final String mode, final ThrowingRunnable check)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root reads every directory");
        Files.setPosixFilePermissions(
                directory, java.nio.file.attribute.PosixFilePermissions.fromString(mode));
        try {
            check.run();
        } finally {
            Files.setPosixFilePermissions(
                    directory,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void assertUnreadable(final Path upstream, final String why) {
        final UpstreamProbe.Answer answer = UpstreamProbe.local(upstream.toString());
        assertThat(answer).as(why).isNotNull();
        assertThat(answer.cause()).as(why).isEqualTo(UpstreamProbe.Cause.UNREADABLE);
        assertThat(answer.detail())
                .as("%s: named with how to give access", why)
                .contains(upstream.toString())
                .contains("cannot be read by this account");
    }

    @Test
    void aBareRepositoryWhoseObjectsCannotBeReadIsUnreadable(@TempDir final Path dir)
            throws Exception {
        final Path bare = Files.createDirectories(dir.resolve("x.git"));
        final Path objects = Files.createDirectories(bare.resolve("objects"));

        assertThat(UpstreamProbe.local(bare.toString()))
                .as("a bare repository this account reads whole is no question")
                .isNull();
        withMode(
                objects,
                "---------",
                () -> assertUnreadable(bare, "objects/ of mode 000, which git's clone reads"));
        withMode(
                objects,
                "r--------",
                () -> assertUnreadable(bare, "objects/ readable but not searchable"));
    }

    @Test
    void aWorkingTreeWhoseGitDirectoryCannotBeReadIsUnreadable(@TempDir final Path dir)
            throws Exception {
        final Path tree = Files.createDirectories(dir.resolve("tree"));
        final Path dotGit = Files.createDirectories(tree.resolve(".git"));
        final Path objects = Files.createDirectories(dotGit.resolve("objects"));

        assertThat(UpstreamProbe.local(tree.toString()))
                .as("a working tree this account reads whole is no question")
                .isNull();
        withMode(dotGit, "---------", () -> assertUnreadable(tree, ".git of mode 000"));
        withMode(objects, "---------", () -> assertUnreadable(tree, ".git/objects of mode 000"));
        withMode(
                objects,
                "r--------",
                () -> assertUnreadable(tree, ".git/objects readable but not searchable"));
    }

    @Test
    void aTopDirectoryReadableButNotSearchableIsUnreadable(@TempDir final Path dir)
            throws Exception {
        final Path bare = Files.createDirectories(dir.resolve("x.git"));
        Files.createDirectories(bare.resolve("objects"));

        withMode(bare, "r--------", () -> assertUnreadable(bare, "a top directory of mode r--"));
    }

    @Test
    void aPathInTheWordsCarriesNoControlOrFormatCharacter(@TempDir final Path dir) {
        // A project.yml names the path, and the words reach a terminal.
        final Path gone = dir.resolve("a\u001b[31mb\u202ec\u0007.git");

        final UpstreamProbe.Answer answer = UpstreamProbe.local(gone.toString());

        assertThat(answer).as("the path is not there").isNotNull();
        assertThat(answer.detail())
                .as("no escape, bell or direction mark reaches the terminal")
                .doesNotContain("\u001b", "\u202e", "\u0007")
                .contains("a?[31mb?c?.git");
    }

    @Test
    void anUpstreamThatIsReadIsNoQuestion(@TempDir final Path dir) throws Exception {

        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        runner.answering(
                "ls-remote", "0123456789abcdef0123456789abcdef01234567\trefs/heads/main\n");

        assertThat(UpstreamProbe.forStart(context, project, project.repository("backend"), null))
                .isNull();
    }

    private static final String OPEN = "https://forge.example.org/project/open.git";

    private UpstreamProbe.Finding asked(
            final PoreloContext context,
            final Project project,
            final String address,
            final KeptAnswers kept) {
        final Path file = context.paths().xdg().home().resolve("project/project.yml");
        return UpstreamCheck.of(
                context,
                project,
                project.repository("backend"),
                address,
                kept.reading(
                        () -> AccessStamp.of(AccessStamp.Parts.of(context), project.name(), file),
                        context.limits()));
    }

    // Harm: a start goes on with an access that was taken away since the check read the upstream.
    @Test
    void aCheckTakesOverWhatTheOneBeforeReadAndAStartReadsAnew(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        final KeptAnswers kept = new KeptAnswers();

        assertThat(asked(context, project, OPEN, kept)).isNull();
        assertThat(asked(context, project, OPEN, kept)).isNull();
        assertThat(runner.invocations()).as("the check read once").hasSize(1);

        forgeSays("remote: Repository not found.");
        assertThat(asked(context, project, OPEN, kept)).as("the check again").isNull();
        assertThat(UpstreamProbe.forStart(context, project, project.repository("backend"), OPEN))
                .as("a start")
                .isNotNull();
    }

    // Harm: what the forge says to a key the person took out of their agent counts on.
    @Test
    void aReadWithTheKeysOfTheAccountIsNeverKept(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        final KeptAnswers kept = new KeptAnswers();

        asked(context, project, UPSTREAM, kept);
        asked(context, project, UPSTREAM, kept);

        assertThat(runner.lines()).filteredOn(line -> line.contains("ls-remote")).hasSize(2);
    }

    // Harm: a check nobody waits for any more says the upstream cannot be read.
    @Test
    void aReadCalledOffIsNoAnswer(@TempDir final Path dir) {
        final PoreloContext plain = context(dir);
        final PoreloContext waiting =
                new PoreloContext(
                        command -> {
                            Thread.currentThread().interrupt();
                            return new org.fuin.porelo.core.process.ProcessCommandRunner()
                                    .run(org.fuin.porelo.core.process.Command.of("sleep", "30"));
                        },
                        plain.paths(),
                        arguments -> 0);
        try {
            assertThatThrownBy(
                            () ->
                                    UpstreamProbe.probe(
                                            waiting,
                                            org.fuin.porelo.gate.GitCredentials.NONE,
                                            UPSTREAM))
                    .isInstanceOf(org.fuin.porelo.core.process.CalledOff.class);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aRefusalIsAskedAgainSoAFixIsSeenAtOnce(@TempDir final Path dir) throws Exception {

        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        final KeptAnswers kept = new KeptAnswers();
        forgeSays("remote: Repository not found.");

        assertThat(asked(context, project, OPEN, kept)).isNotNull();
        assertThat(asked(context, project, OPEN, kept)).isNotNull();

        assertThat(runner.invocations()).hasSize(2);
    }

    // Harm: a check nobody waits for any more says the default branch cannot be read.
    @Test
    void aReadOfTheHeadsCalledOffIsNoAnswer(@TempDir final Path dir) {
        final PoreloContext plain = context(dir);
        final PoreloContext waiting =
                new PoreloContext(
                        command -> {
                            Thread.currentThread().interrupt();
                            return new org.fuin.porelo.core.process.ProcessCommandRunner()
                                    .run(org.fuin.porelo.core.process.Command.of("sleep", "30"));
                        },
                        plain.paths(),
                        arguments -> 0);
        try {
            assertThatThrownBy(
                            () ->
                                    UpstreamProbe.heads(
                                            waiting,
                                            org.fuin.porelo.gate.GitCredentials.NONE,
                                            OPEN,
                                            "work"))
                    .isInstanceOf(org.fuin.porelo.core.process.CalledOff.class);
        } finally {
            Thread.interrupted();
        }
    }

    // Harm: a silent host holds the check of a start for ten minutes, and the person is then sent
    // to
    // their credentials, which are not at fault.
    @Test
    void aHostThatStaysSilentIsLeftAtTheLimitAndNamedAsSilent(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Project project = project(dir, "guarded");
        runner.timingOut("ls-remote");

        final UpstreamProbe.Finding found =
                UpstreamProbe.forStart(context, project, project.repository("backend"), null);

        final java.time.Duration limit = java.time.Duration.ofSeconds(30);
        assertThat(runner.only("ls-remote").timeout()).isEqualTo(limit);
        assertThat(runner.only("ls-remote").limitInstead())
                .as("a services factor above 20 passes the runner's own limit")
                .isTrue();
        assertThat(found.answer().cause()).isEqualTo(UpstreamProbe.Cause.UNREACHABLE);
        assertThat(found.answer().detail()).contains("did not answer within");
        assertThat(found.silentFor()).as("so the start does not wait for it again").isNotNull();
    }
}
