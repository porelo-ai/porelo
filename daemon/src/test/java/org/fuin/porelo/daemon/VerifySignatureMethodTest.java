package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.task.ServiceSigner;
import org.fuin.porelo.app.task.TaskSignatureCheck;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Tests for {@code VerifySignature}: a service that took a wrong answer for a right one would do
 * what another task, another project or nobody's task asked.
 */
class VerifySignatureMethodTest {

    private static final String SERVICE = "ledger";

    @TempDir Path dir;

    private PoreloContext context;

    private DaemonSocket server;

    private DaemonClient client;

    @BeforeEach
    void serve() throws Exception {
        final Path home = dir.resolve("home");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        home);
        context =
                new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(xdg, home.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        keygen("person");
        keygen("stranger");
        keygen("task");
        server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"));
        Thread.ofVirtual().start(server);
        client = new DaemonClient(server.socket());
    }

    @AfterEach
    void close() throws Exception {
        client.close();
        server.close();
    }

    @Test
    void aCertifiedTasksSignatureIsAnsweredWithItsTaskInEitherBase64() throws Exception {
        listed("demo", "2999-01-01", "null");
        final String url = signed("person", "task:demo:fix", "-5m:+1d", form());
        final Map<String, Object> expected =
                Map.of("principal", "task:demo:fix", "project", "demo", "task", "fix");

        assertThat(verify("demo", form(), url)).as("base64url").isEqualTo(expected);
        assertThat(
                        verify(
                                "demo",
                                form(),
                                Base64.getEncoder()
                                        .encodeToString(Base64.getUrlDecoder().decode(url))))
                .as("base64")
                .isEqualTo(expected);
    }

    // Harm: a signature made in the namespace the one fixed service once had is still taken, so a
    // request signed for no listed service is read as a task's own, or a service's own signature
    // is refused for the namespace that names it.
    @Test
    void aSignatureInTheOldFixedNamespaceIsRefusedAndTheServicesOwnIsAccepted() throws Exception {
        listed("demo", "2999-01-01", "null");
        final byte[] form = form();
        final String old = signedIn("porelo-planner", "person", "task:demo:fix", "-5m:+1d", form);
        final String own = signed("person", "task:demo:fix", "-5m:+1d", form);

        assertThat(refused("demo", form, old))
                .as("a refusal of the signature, never an answer that nothing could be judged")
                .isEqualTo("notVerified");
        assertThat(verify("demo", form, own))
                .as("the same bytes in the namespace of the named service")
                .isEqualTo(Map.of("principal", "task:demo:fix", "project", "demo", "task", "fix"));
    }

    @Test
    void eachRefusalNamesItsReason() throws Exception {
        listed("demo", "2999-01-01", "null");
        listed("other", "2999-01-01", "null");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        final byte[] changed = form();
        changed[changed.length - 1] ^= 1;

        assertThat(refused("other", form, good)).isEqualTo("wrongPrincipal");
        assertThat(refused("demo", changed, good)).isEqualTo("notVerified");
        // A project this machine has a file for, which the organization does not list.
        file(
                context.paths().projects().defaultProjectFile("missing"),
                "missing",
                "signed: [" + SERVICE + "]\n");
        assertThat(refused("missing", form, missing(form))).isEqualTo("projectNotListed");
        assertThat(refused("demo", form, "")).isEqualTo("notASignature");
        for (final String principals : List.of("task:demo:fix,task:demo:other", "task:demo:*")) {
            assertThat(refused("demo", form, signed("person", principals, "-5m:+1d", form)))
                    .as(principals)
                    .isEqualTo("wrongPrincipal");
        }
        assertThat(refused("demo", form, signed("stranger", "task:demo:fix", "-5m:+1d", form)))
                .isEqualTo("certifierNotListed");
        assertThat(
                        refused(
                                "demo",
                                form,
                                signed("person", "task:demo:fix", "20200101:20200108", form)))
                .isEqualTo("notValidNow");
        assertThat(
                        refused(
                                "demo",
                                form,
                                signedIn("git", "person", "task:demo:fix", "-5m:+1d", form)))
                .as("a commit's signature")
                .isEqualTo("notVerified");
        final byte[] commit = "tree 1\n\nfix\n".getBytes(StandardCharsets.UTF_8);
        assertThat(refused("demo", commit, signed("person", "task:demo:fix", "-5m:+1d", commit)))
                .isEqualTo("notARequest");
        assertThat(refused("demo", form, plain(form)))
                .as("made with the bare key")
                .isEqualTo("notCertified");
    }

    @Test
    void aRevokedKeyLeavesNoPersonListed() throws Exception {
        listed("demo", "2999-01-01", "\"2001-01-01\"");
        assertThat(refused("demo", form(), signed("person", "task:demo:fix", "-5m:+1d", form())))
                .isEqualTo("noPersonListed");
    }

    @Test
    void aListingThatCannotBeReadIsNeitherARefusalNorAnAnswer() throws Exception {
        listed("demo", "2999-01-01", "null");
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form());
        Files.writeString(record("demo"), "{ not a listing");

        final ContractException ex = failing(parameters("demo", form(), good));
        assertThat(ex.error()).isEqualTo("CheckImpossible");
        assertThat(ex.parameters()).containsEntry("reason", "listingUnreadable");
    }

    @Test
    void whatIsNoServiceNoProjectOrNoBase64IsAnInvalidParameter() throws Exception {
        listed("demo", "2999-01-01", "null");
        for (final Map.Entry<String, String> wrong :
                Map.of("service", "Git", "project", "../demo", "bytes", "%", "signature", "a b")
                        .entrySet()) {
            final Map<String, Object> parameters = parameters("demo", form(), "AAAA");
            parameters.put(wrong.getKey(), wrong.getValue());

            final ContractException ex = failing(parameters);
            assertThat(ex.error()).isEqualTo("InvalidParameter");
            assertThat(ex.parameters()).containsEntry("parameter", wrong.getKey());
        }
    }

    @Test
    void aServiceTheProjectDoesNotListIsNotJudgedWhatEverTheSignature() throws Exception {
        listed("demo", "2999-01-01", "null");
        // The project's file lists no other service, so a signature in that service's own
        // namespace is not judged: the namespace is the service's, never the caller's.
        final byte[] form = form();
        final Map<String, Object> parameters =
                parameters("demo", form, signed("person", "task:demo:fix", "-5m:+1d", form));
        parameters.put("service", "other");

        final ContractException ex = failing(parameters);

        assertThat(ex.error()).isEqualTo("ServiceNotSigned");
        assertThat(ex.parameters()).containsEntry("service", "other");
    }

    @Test
    void aProjectWithoutSignedServicesJudgesNone() throws Exception {
        listed("demo", "2999-01-01", "null");
        file(
                context.paths().projects().organizationClone("demo").resolve("project.yml"),
                "demo",
                "");
        final byte[] form = form();

        final ContractException ex =
                failing(
                        parameters(
                                "demo", form, signed("person", "task:demo:fix", "-5m:+1d", form)));

        assertThat(ex.error()).isEqualTo("ServiceNotSigned");
    }

    @Test
    void aProjectWithNoFileHereIsJudgedAsBeforeBecauseTheNamespaceBindsTheService()
            throws Exception {
        // Listed by the organization for its persons, but no clone here to read the signed list
        // from.
        listed("demo", "2999-01-01", "null");
        Files.delete(context.paths().projects().organizationClone("demo").resolve("project.yml"));
        Files.delete(context.paths().projects().organizationClone("demo"));
        final byte[] form = form();

        assertThat(verify("demo", form, signed("person", "task:demo:fix", "-5m:+1d", form)))
                .containsEntry("principal", "task:demo:fix");
        assertThat(refused("demo", form, signed("stranger", "task:demo:fix", "-5m:+1d", form)))
                .isEqualTo("certifierNotListed");
    }

    @Test
    void aNameThatIsNoProjectOfTheOrganizationIsRefusedAsNotListed() throws Exception {
        final byte[] form = form();

        assertThat(refused("nowhere", form, signed("person", "task:nowhere:fix", "-5m:+1d", form)))
                .isEqualTo("projectNotListed");
    }

    @Test
    void aProjectFileThatIsFoundButCannotBeReadIsNeitherAnAnswerNorAnAbsence() throws Exception {
        listed("demo", "2999-01-01", "null");
        final Path clone =
                context.paths().projects().organizationClone("demo").resolve("project.yml");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        // An unknown key (a former key) and a YAML error.
        for (final String broken :
                List.of(Files.readString(clone) + "  former_key: true\n", "project: [unclosed\n")) {
            Files.writeString(clone, broken);

            final ContractException ex = failing(parameters("demo", form, good));

            assertThat(ex.error()).as(broken).isEqualTo("CheckImpossible");
            assertThat(ex.parameters()).containsEntry("reason", "listingUnreadable");
            assertThat(String.valueOf(ex.parameters().get("detail"))).contains("project.yml");
        }
    }

    // Harm: a service answers a call the person granted nobody, or one the file no longer releases.
    @Test
    void anOperationIsAnsweredOnlyWhileTheGrantAndTheFileBothAllowIt() throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getPage, setTitle]\n    access: read\n    sampling: true");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(
                            ToolRelease.of(
                                    Map.of(
                                            "tools",
                                            List.of("getPage", "dropPage"),
                                            "access",
                                            "read",
                                            "sampling",
                                            true)));

                    assertThat(asking(form, good, "tool", "getPage", null)).isEqualTo("fix");
                    assertThat(asking(form, good, null, "getPage", null))
                            .as("a request that names no kind asks for a tool")
                            .isEqualTo("fix");
                    assertThat(asking(form, good, "tool", "listPages", "read"))
                            .as("a tool the service says only reads")
                            .isEqualTo("fix");
                    assertThat(asking(form, good, "sampling", null, null)).isEqualTo("fix");
                    assertThat(asking(form, good, "none", null, null)).isEqualTo("fix");
                    assertThat(asking(form, good, "tool", "setTitle", null))
                            .as("released by the file, not taken by the start")
                            .isEqualTo("ToolNotGranted ledger tool setTitle");
                    assertThat(asking(form, good, "tool", "dropPage", null))
                            .as("recorded, and not released by the file now")
                            .isEqualTo("ToolNotGranted ledger tool dropPage");
                    assertThat(asking(form, good, "tool", "listPages", null))
                            .as("a tool without a class is covered by no access")
                            .isEqualTo("ToolNotGranted ledger tool listPages");
                    assertThat(asking(form, good, "tool", "addPage", "write"))
                            .isEqualTo("ToolNotGranted ledger tool addPage");
                    assertThat(asking(form, good, "resource", "getPage", null))
                            .as("a tool's name grants no resource")
                            .isEqualTo("ToolNotGranted ledger resource getPage");

                    released("tools: [setTitle]");
                    assertThat(asking(form, good, "tool", "getPage", null))
                            .as("the file releases less, so the next call is refused")
                            .isEqualTo("ToolNotGranted ledger tool getPage");
                    assertThat(asking(form, good, "sampling", null, null))
                            .isEqualTo("ToolNotGranted ledger sampling null");
                });
    }

    @Test
    void aListedServiceWithoutAnEntryGrantsNothing() throws Exception {
        listed("demo", "2999-01-01", "null");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(ToolRelease.of(Map.of("tools", List.of("getPage"))));

                    assertThat(asking(form, good, "tool", "getPage", null))
                            .isEqualTo("ToolNotGranted ledger tool getPage");
                    assertThat(asking(form, good, "none", null, null))
                            .as("who signed needs no entry")
                            .isEqualTo("fix");
                });
    }

    // Harm: a name that only begins like a pattern, or holds it, passes as covered by it.
    @Test
    void aGrantedPatternCoversTheNamesItMatchesWholeAndNoOther() throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getStory]\n    patterns: [\"set.*\"]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(ToolRelease.of(Map.of("patterns", List.of("set.*"))));

                    assertThat(asking(form, good, "tool", "setIssueFields", null)).isEqualTo("fix");
                    assertThat(asking(form, good, "tool", "getStory", null))
                            .as("released by the file alone")
                            .isEqualTo("ToolNotGranted ledger tool getStory");
                    // No dot of a pattern matches a line's end, so this one only begins like it.
                    for (final String other : List.of("setTitle\ndropAll", "resetIssue", "se")) {
                        assertThat(asking(form, good, "tool", other, null))
                                .as(other)
                                .isEqualTo("ToolNotGranted ledger tool " + other);
                    }
                });
    }

    @Test
    void aResourceUnderAGrantedPatternIsAnsweredAndAPromptOfAGrantedToolsNameIsNot()
            throws Exception {
        listed("demo", "2999-01-01", "null");
        released(
                "tools: [review]\n    resources:\n      patterns: [\"stories/.*\"]\n"
                        + "    prompts:\n      names: [review]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(
                            ToolRelease.of(
                                    Map.of(
                                            "tools",
                                            List.of("review"),
                                            "resources",
                                            Map.of("patterns", List.of("stories/.*")))));

                    assertThat(
                                    List.of(
                                            asking(form, good, "resource", "stories/1", null),
                                            asking(form, good, "prompt", "review", null)))
                            .as("the resource, then the prompt")
                            .containsExactly("fix", "ToolNotGranted ledger prompt review");
                });
    }

    // Harm: a task named as every new one is, or by a short name, is told its record is missing.
    @ParameterizedTest
    @CsvSource({
        "porelo-demo_fix,,",
        "porelo-dm_fix,dm,",
        "porelo-demo_fx,,fx",
        "porelo-dm_fx,dm,fx"
    })
    void aTaskIsFoundAndJudgedWhateverItsContainerIsNamed(
            final String container,
            final @Nullable String projectShort,
            final @Nullable String taskShort)
            throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getPage, setTitle]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(
                            container,
                            projectShort,
                            taskShort,
                            ToolRelease.of(Map.of("tools", List.of("getPage"))));

                    assertThat(asking(form, good, "tool", "getPage", null)).isEqualTo("fix");
                    assertThat(asking(form, good, "tool", "setTitle", null))
                            .isEqualTo("ToolNotGranted ledger tool setTitle");
                });
    }

    // Harm: a service reads an unknown grant as none, or as all.
    @Test
    void whereNothingSaysWhatWasGrantedTheCheckIsImpossible() throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getPage]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    assertThat(asking(form, good, "tool", "getPage", null))
                            .as("no record of the task here")
                            .isEqualTo(
                                    "CheckImpossible listingUnreadable the record of task fix of"
                                            + " project demo is not on this machine");
                    assertThat(asking(form, good, "none", null, null))
                            .as("who signed needs no record")
                            .isEqualTo("fix");

                    recorded(ToolRelease.of(Map.of("tools", List.of("getPage"))));
                    final Path place =
                            context.paths().tasks().taskRecord(CONTAINER).resolve(RunPlace.FILE);
                    final String kept = Files.readString(place);
                    Files.writeString(place, "{ not a record");
                    assertThat(asking(form, good, "tool", "getPage", null))
                            .startsWith("CheckImpossible listingUnreadable")
                            .contains("cannot be read");
                    Files.delete(place);
                    assertThat(asking(form, good, "tool", "getPage", null))
                            .startsWith("CheckImpossible listingUnreadable")
                            .contains("does not say what it was granted");
                    Files.writeString(place, kept);
                    assertThat(asking(form, good, "tool", "getPage", null)).isEqualTo("fix");

                    Files.delete(
                            context.paths()
                                    .projects()
                                    .organizationClone("demo")
                                    .resolve("project.yml"));
                    Files.delete(context.paths().projects().organizationClone("demo"));
                    assertThat(asking(form, good, "tool", "getPage", null))
                            .startsWith("CheckImpossible listingUnreadable")
                            .contains("is not on this machine");
                    assertThat(asking(form, good, "none", null, null))
                            .as("who signed needs no project file")
                            .isEqualTo("fix");
                });
    }

    // Harm: a task of the same name on another machine, or an earlier one, uses this one's grant.
    @Test
    void theGrantIsTheOneOfTheTaskWhoseKeySigned() throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getPage]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(ToolRelease.of(Map.of("tools", List.of("getPage"))));
                    // The other task of that name, whose certificate the same person issued.
                    certify("stranger", "person", "task:demo:fix", "-5m:+1d");
                    keep("stranger");

                    assertThat(asking(form, good, "tool", "getPage", null))
                            .startsWith("CheckImpossible listingUnreadable")
                            .contains("another task fix of project demo is recorded here");
                });
    }

    // Harm: a new task takes the name while an old one's request is judged, and lends it its grant.
    @Test
    void aTaskThatTakesTheNameMeanwhileLendsItsGrantToNobody() throws Exception {
        certify("person", "task:demo:fix", "-5m:+1d");
        final TaskSecrets.Signing old =
                new TaskSecrets.Signing("", Files.readString(dir.resolve("task-cert.pub")).strip());
        final TaskParts wider =
                TaskParts.of(
                        new TaskParts(
                                        TaskParts.Workspace.OWN,
                                        List.of(),
                                        false,
                                        java.util.Set.of(),
                                        false)
                                .document());
        // Whichever is read first, the other task owns the name before the second is read.
        final java.util.concurrent.atomic.AtomicBoolean replaced =
                new java.util.concurrent.atomic.AtomicBoolean();

        final Throwable said =
                org.assertj.core.api.Assertions.catchThrowable(
                        () ->
                                ServiceGrants.recorded(
                                        new TaskSignatureCheck.Answer(
                                                "task:demo:fix",
                                                "demo",
                                                "fix",
                                                SshCertificate.read(old.certificate()).key()),
                                        new TaskIdentity(
                                                TaskIdentity.Format.LEGACY,
                                                "demo",
                                                "fix",
                                                CONTAINER,
                                                "a".repeat(64),
                                                null,
                                                null),
                                        identity -> {
                                            replaced.set(true);
                                            return wider;
                                        },
                                        identity ->
                                                replaced.getAndSet(true)
                                                        ? java.util.Optional.empty()
                                                        : java.util.Optional.of(old)));

        assertThat(said).isInstanceOf(TaskSignatureCheck.Impossible.class);
    }

    @Test
    void aRunningRecordThatCannotBeLookedIntoIsNotReplacedByTheKeptOne() throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getPage]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(ToolRelease.of(Map.of("tools", List.of("getPage"))));
                    final Path state = context.paths().tasks().containerState(CONTAINER);
                    Files.createDirectories(state);
                    Files.setPosixFilePermissions(state, java.util.Set.of());
                    try {
                        Assumptions.assumeFalse(
                                Files.isReadable(state), "this account reads every folder");
                        assertThat(asking(form, good, "tool", "getPage", null))
                                .startsWith("CheckImpossible listingUnreadable");
                    } finally {
                        Files.setPosixFilePermissions(
                                state,
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "rwx------"));
                    }
                });
    }

    @Test
    void aKeptCertificateThatDoesNotReadIsAnUnknownGrant() throws Exception {
        listed("demo", "2999-01-01", "null");
        released("tools: [getPage]");
        final byte[] form = form();
        final String good = signed("person", "task:demo:fix", "-5m:+1d", form);
        held(
                () -> {
                    recorded(ToolRelease.of(Map.of("tools", List.of("getPage"))));
                    new TaskSecrets(context)
                            .keepSigning(
                                    CONTAINER, new TaskSecrets.Signing("AAAA", "no certificate"));

                    assertThat(asking(form, good, "tool", "getPage", null))
                            .startsWith("CheckImpossible listingUnreadable")
                            .contains("certificate");
                });
    }

    @Test
    void theSignatureIsJudgedBeforeTheGrant() throws Exception {
        listed("demo", "2999-01-01", "null");
        final byte[] form = form();

        assertThat(
                        asking(
                                form,
                                signed("stranger", "task:demo:fix", "-5m:+1d", form),
                                "tool",
                                "getPage",
                                null))
                .startsWith("SignatureRefused");
    }

    @Test
    void anOperationIsNamedWhereThereIsOneAndNowhereElse() throws Exception {
        listed("demo", "2999-01-01", "null");
        final byte[] form = form();

        assertThat(asking(form, "AAAA", null, null, null)).isEqualTo("InvalidParameter operation");
        assertThat(asking(form, "AAAA", "tool", "", null)).isEqualTo("InvalidParameter operation");
        assertThat(asking(form, "AAAA", "prompt", null, null))
                .isEqualTo("InvalidParameter operation");
        assertThat(asking(form, "AAAA", "none", "getPage", null))
                .isEqualTo("InvalidParameter operation");
        assertThat(asking(form, "AAAA", "sampling", "getPage", null))
                .isEqualTo("InvalidParameter operation");
        assertThat(asking(form, "AAAA", "none", null, "read")).isEqualTo("InvalidParameter access");
    }

    private static final String CONTAINER = "porelo-demo-fix";

    /** What a test does while the task's key lies in an open vault. */
    private interface Doing {
        void run() throws Exception;
    }

    private void held(final Doing doing) throws Exception {
        Assumptions.assumeTrue(KernelKeyring.available(), "no kernel keyring here");
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        try {
            Files.createDirectories(context.vault().path().getParent());
            context.vault().write(Map.<String, VaultEntry>of(), passphrase);
            keyring.store(passphrase);
            doing.run();
        } finally {
            keyring.forget();
        }
    }

    /** The task as its start on this machine recorded it, with the key that signs in this test. */
    private void recorded(final ToolRelease granted) throws Exception {
        recorded(CONTAINER, null, null, granted);
    }

    /** The same for a container of another name, whose record says the task's. */
    private void recorded(
            final String container,
            final @Nullable String projectShort,
            final @Nullable String taskShort,
            final ToolRelease granted)
            throws Exception {
        final Path record = context.paths().tasks().taskRecord(container);
        final Path state = context.paths().tasks().containerState(container);
        Sidecar.recordId(record, "a".repeat(64));
        new Sidecar(
                        Sidecar.VERSION,
                        "demo",
                        "guarded",
                        state.resolve("ruleset.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString(),
                        // A container named the old way says its task by its name alone.
                        container.equals(CONTAINER) ? null : "fix",
                        projectShort,
                        taskShort,
                        LimitFactors.DEFAULT)
                .writeTo(record.resolve("sidecar.json"));
        RunPlace.recordParts(
                record,
                new TaskParts(
                        TaskParts.Workspace.OWN,
                        List.of(),
                        false,
                        java.util.Set.of(),
                        false,
                        Map.of(SERVICE, granted)));
        keep(container, "task");
    }

    private void keep(final String key) throws Exception {
        keep(CONTAINER, key);
    }

    private void keep(final String container, final String key) throws Exception {
        assertThat(
                        new TaskSecrets(context)
                                .keepSigning(
                                        container,
                                        new TaskSecrets.Signing(
                                                OpenSshPrivateKey.seedBase64(
                                                        Files.readString(dir.resolve(key))),
                                                Files.readString(dir.resolve(key + "-cert.pub"))
                                                        .strip())))
                .as("what kept the key from the vault")
                .isEmpty();
    }

    /** What the file of the project releases of the service, beside listing it. */
    private void released(final String entry) throws Exception {
        file(
                context.paths().projects().organizationClone("demo").resolve("project.yml"),
                "demo",
                "signed: [" + SERVICE + "]\ntools:\n  " + SERVICE + ":\n    " + entry + "\n");
    }

    /** The task that is answered, or the refusal with what it says. */
    private String asking(
            final byte[] form,
            final String signature,
            final @Nullable String kind,
            final @Nullable String operation,
            final @Nullable String access)
            throws Exception {
        final Map<String, Object> parameters = parameters("demo", form, signature);
        parameters.remove("kind");
        if (kind != null) {
            parameters.put("kind", kind);
        }
        if (operation != null) {
            parameters.put("operation", operation);
        }
        if (access != null) {
            parameters.put("access", access);
        }
        try {
            return String.valueOf(client.call("VerifySignature", parameters).get("task"));
        } catch (ContractException ex) {
            final Map<String, Object> said = ex.parameters();
            return ex.error()
                    + " "
                    + switch (ex.error()) {
                        case "ToolNotGranted" ->
                                said.get("service")
                                        + " "
                                        + said.get("kind")
                                        + " "
                                        + said.get("operation");
                        case "CheckImpossible" -> said.get("reason") + " " + said.get("detail");
                        case "InvalidParameter" -> said.get("parameter");
                        default -> said.get("reason");
                    };
        }
    }

    private String missing(final byte[] form) throws Exception {
        return signed("person", "task:missing:fix", "-5m:+1d", form);
    }

    private Path record(final String project) {
        return context.paths().projects().organizationProjects().resolve(project + ".json");
    }

    /** A project's file as the organization's clone holds it, listing the services it signs for. */
    private void file(final Path where, final String project, final String signed)
            throws Exception {
        Files.createDirectories(where.getParent());
        Files.writeString(
                where,
                "project:\n  name: \""
                        + project
                        + "\"\n  security_class: \"guarded\"\nimage:\n  from: \"ubuntu:24.04\"\n"
                        + "mcp:\n  methods: [\"List\"]\n  agents:\n    alpha:\n"
                        + signed);
    }

    /** A project the organization lists the person for, whose file lists the service. */
    private void listed(final String project, final String until, final String revoked)
            throws Exception {
        file(
                context.paths().projects().organizationClone(project).resolve("project.yml"),
                project,
                "signed: [" + SERVICE + "]\n");
        Files.createDirectories(record(project).getParent());
        Files.writeString(
                record(project),
                """
                {"project": "%s", "revision": "56420b3", "address": "git@forge.example:acme/%s.git",
                 "fetch_from": null,
                 "signing_keys": [{"login": "alice", "role": "admin", "key": "%s",
                                   "valid_from": "2000-01-01", "valid_until": "%s",
                                   "revoked_since": %s}],
                 "homeserver": null, "room": null}
                """
                        .formatted(
                                project,
                                project,
                                Files.readString(dir.resolve("person.pub")).strip(),
                                until,
                                revoked));
    }

    private static Map<String, Object> parameters(
            final String project, final byte[] form, final String signature) {
        return new HashMap<>(
                Map.of(
                        "service",
                        SERVICE,
                        "project",
                        project,
                        "bytes",
                        Base64.getEncoder().encodeToString(form),
                        "signature",
                        signature,
                        "kind",
                        "none"));
    }

    private Map<String, Object> verify(
            final String project, final byte[] form, final String signature) throws Exception {
        return client.call("VerifySignature", parameters(project, form, signature));
    }

    private String refused(final String project, final byte[] form, final String signature) {
        final ContractException ex = failing(parameters(project, form, signature));
        assertThat(ex.error()).isEqualTo("SignatureRefused");
        return String.valueOf(ex.parameters().get("reason"));
    }

    private ContractException failing(final Map<String, Object> parameters) {
        return catchThrowableOfType(
                ContractException.class, () -> client.call("VerifySignature", parameters));
    }

    /** The signature the task's bare key makes, with no certificate beside it. */
    private String plain(final byte[] form) throws Exception {
        Files.deleteIfExists(dir.resolve("task-cert.pub"));
        final Path message = Files.write(dir.resolve("form"), form);
        Files.deleteIfExists(dir.resolve("form.sig"));
        run(
                "ssh-keygen",
                "-q",
                "-Y",
                "sign",
                "-f",
                path("task"),
                "-n",
                ServiceSigner.namespace(SERVICE),
                message.toString());
        return blob(Files.readString(dir.resolve("form.sig")));
    }

    /** A request form as porelo-mcp builds one: the label, a zero byte, length-prefixed fields. */
    private static byte[] form() {
        final ByteArrayOutputStream form = new ByteArrayOutputStream();
        form.writeBytes(ServiceSigner.label(SERVICE).getBytes(StandardCharsets.US_ASCII));
        form.write(0);
        for (final String field :
                new String[] {
                    "POST", "/projects/demo/states", "127.0.0.1:4711", "application/json"
                }) {
            final byte[] bytes = field.getBytes(StandardCharsets.US_ASCII);
            form.write(bytes.length >>> 24);
            form.write(bytes.length >>> 16);
            form.write(bytes.length >>> 8);
            form.write(bytes.length);
            form.writeBytes(bytes);
        }
        return form.toByteArray();
    }

    /** The SSHSIG ssh-keygen writes with a certificate the named person issued, as base64url. */
    private String signed(
            final String certifier,
            final String principal,
            final String validity,
            final byte[] form)
            throws Exception {
        return signedIn(ServiceSigner.namespace(SERVICE), certifier, principal, validity, form);
    }

    private String signedIn(
            final String namespace,
            final String certifier,
            final String principal,
            final String validity,
            final byte[] form)
            throws Exception {
        certify(certifier, principal, validity);
        final Path message = Files.write(dir.resolve("form"), form);
        Files.deleteIfExists(dir.resolve("form.sig"));
        final Process sign =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-Y",
                                "sign",
                                "-f",
                                // The certificate, its key beside it, names the signer.
                                path("task-cert.pub"),
                                "-n",
                                namespace,
                                message.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(sign.waitFor()).isZero();
        return blob(Files.readString(dir.resolve("form.sig")));
    }

    private static String blob(final String armored) {
        final String body =
                armored.replace("-----BEGIN SSH SIGNATURE-----", "")
                        .replace("-----END SSH SIGNATURE-----", "")
                        .replaceAll("\\s", "");
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(Base64.getDecoder().decode(body));
    }

    private void certify(final String certifier, final String principal, final String validity)
            throws Exception {
        certify("task", certifier, principal, validity);
    }

    private void certify(
            final String key, final String certifier, final String principal, final String validity)
            throws Exception {
        Files.deleteIfExists(dir.resolve(key + "-cert.pub"));
        run(
                "ssh-keygen",
                "-q",
                "-s",
                path(certifier),
                "-I",
                "porelo task fix by alice",
                "-n",
                principal,
                "-V",
                validity,
                path(key + ".pub"));
    }

    private void keygen(final String name) throws Exception {
        run("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-C", name, "-f", path(name));
    }

    private String path(final String name) {
        return dir.resolve(name).toString();
    }

    private static void run(final String... command) throws Exception {
        assertThat(
                        new ProcessBuilder(command)
                                .redirectErrorStream(true)
                                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                                .start()
                                .waitFor())
                .isZero();
    }
}
