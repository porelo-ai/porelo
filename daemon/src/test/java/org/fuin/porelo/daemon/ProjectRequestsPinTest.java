package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.daemon.common.Project;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what the project methods answer on the wire: to a good call, to one without its optional
 * fields, to a value of the wrong type, with each error of the part and its fields.
 *
 * <p>How a call is read may change behind these methods; what a client sees must not. A field that
 * becomes an argument of git or ssh-keyscan is refused when it starts with a dash, naming the
 * field, before any program runs.
 */
class ProjectRequestsPinTest {

    private static final String ORIGIN = "https://forge.example/acme/shop.git";

    /** Read as an option by ssh; harmless if it ever ran. */
    private static final String HOST_OPTION = "-oProxyCommand=echo marker";

    /** Read as an option by git; harmless if it ever ran. */
    private static final String GIT_OPTION = "--upload-pack=echo marker";

    private static final String INVALID = "InvalidParameter";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context;

    @BeforeEach
    void machine() throws Exception {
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
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "acme",
                                "c0",
                                "https://forge.example/acme.git",
                                null,
                                List.of(),
                                null));
        final Path clone =
                Files.createDirectories(context.paths().projects().organizationClone("acme"));
        Files.writeString(
                clone.resolve("project.yml"),
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  storefront:\n    upstream: \""
                        + ORIGIN
                        + "\"\n");
        final DefaultProject fallback = new DefaultProject(context);
        fallback.add(ORIGIN, "shop", "");
        fallback.add("https://forge.example/someone/notes.git", "notes", "");
    }

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    private static Map<String, Object> call(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        return client.answer(method, fields);
    }

    private static ContractException refused(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        final ContractException refused =
                catchThrowableOfType(ContractException.class, () -> call(client, method, fields));
        assertThat(refused).as(method + " " + fields + " is refused").isNotNull();
        return refused;
    }

    private static void invalid(
            final DaemonClient client,
            final String method,
            final Map<String, Object> fields,
            final String field) {
        final ContractException refused = refused(client, method, fields);
        assertThat(refused.error()).as(method + " " + fields).isEqualTo(INVALID);
        assertThat(refused.parameters())
                .as(method + " names the field it cannot read")
                .isEqualTo(Map.of("parameter", field));
    }

    private static void error(
            final DaemonClient client,
            final String method,
            final Map<String, Object> fields,
            final String error,
            final Map<String, Object> parameters) {
        final ContractException refused = refused(client, method, fields);
        assertThat(refused.error()).as(method + " " + fields).isEqualTo(error);
        assertThat(refused.parameters()).as(method + " " + fields).isEqualTo(parameters);
    }

    private List<String> defaults() {
        return new DefaultProject(context)
                .entries().stream().map(DefaultProject.Entry::name).toList();
    }

    /** A project of this machine alone, registered with its file, a mirror and a build folder. */
    private Path local(final String name) throws Exception {
        final Path mirror =
                Files.createDirectories(
                        dir.resolve("data/porelo/mirrors")
                                .resolve(name + ".git")
                                .resolve("objects"));
        Files.createDirectories(dir.resolve("data/porelo/build").resolve(name));
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        final Path file = dir.resolve(name + "-project.yml");
        Files.writeString(
                file,
                "project:\n  name: \""
                        + name
                        + "\"\n  security_class: \"guarded\"\n"
                        + "image:\n  from: \"ubuntu:24.04\"\n");
        Files.writeString(dir.resolve("data/porelo/projects").resolve(name), file + "\n");
        return mirror.getParent();
    }

    /** Makes every mirror hold one push nobody has reviewed. */
    private void holdingWork() {
        runner.answering("for-each-ref", "refs/porelo/incoming/task-one\n");
    }

    /** The names {@code Projects} lists. */
    private static List<Object> listed(final DaemonClient client) {
        return ((List<?>) call(client, "Projects", Map.of()).get("projects"))
                .stream().<Object>map(row -> ((Map<?, ?>) row).get("name")).toList();
    }

    /** The status of every item a clearing answered. */
    private static List<Object> statuses(final Map<String, Object> cleared) {
        return ((List<?>) cleared.get("items"))
                .stream().<Object>map(item -> ((Map<?, ?>) item).get("status")).toList();
    }

    // Harm: a method without fields starts refusing a client that sends one it does not know.
    @Test
    void aMethodWithoutFieldsAnswersAnExtraFieldAsItAnswersNone() throws Exception {
        serving(
                client -> {
                    for (final String method :
                            List.of(
                                    "Projects",
                                    "WatchProjects",
                                    "DefaultRepositories",
                                    "NamedDefaultRepositories",
                                    "ProjectFileSchema")) {
                        assertThat(call(client, method, Map.of("unknown", 5)))
                                .as(method)
                                .isEqualTo(call(client, method, Map.of()));
                    }
                });
    }

    // Harm: a person told a project is not carried takes it anyway, or one that is cannot be taken.
    @Test
    void takeProjectAnswersAProjectNotCarriedAndRefusesANameItCannotRead() throws Exception {
        serving(
                client -> {
                    final String words =
                            "this machine carries no project of that name for this person";
                    assertThat(call(client, "TakeProject", Map.of("project", "acme")))
                            .isEqualTo(Map.of("file", "", "reason", "not-carried", "words", words));
                    invalid(client, "TakeProject", Map.of(), "project");
                    invalid(client, "TakeProject", Map.of("project", 5), "project");
                });
    }

    // Harm: a restore or deletion of an unknown project's backup does something instead of
    // answering that there is nothing to restore or delete.
    @Test
    void backupsOfAProjectThisMachineDoesNotKnowAreAnsweredAsSuch() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "nope", "bundle", "/x.bundle"),
                                    Map.of(
                                            "project",
                                            "nope",
                                            "repository",
                                            "other",
                                            "bundle",
                                            "/x.bundle",
                                            "dryRun",
                                            true,
                                            "force",
                                            false))) {
                        final Map<String, Object> restored = call(client, "RestoreBackup", fields);
                        assertThat(restored.keySet())
                                .containsExactlyInAnyOrder(
                                        "outcome", "mirror", "unreviewed", "detail");
                        assertThat(restored.get("outcome"))
                                .as("RestoreBackup " + fields)
                                .isEqualTo("NO_SUCH_PROJECT");
                    }
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "nope", "bundle", "/x.bundle"),
                                    Map.of(
                                            "project",
                                            "nope",
                                            "bundle",
                                            "/x.bundle",
                                            "dryRun",
                                            true))) {
                        final Map<String, Object> deleted = call(client, "DeleteBackup", fields);
                        assertThat(deleted.keySet())
                                .containsExactlyInAnyOrder(
                                        "outcome", "fileRemoved", "refs", "detail");
                        assertThat(deleted.get("outcome"))
                                .as("DeleteBackup " + fields)
                                .isEqualTo("NO_SUCH_BACKUP");
                        assertThat(deleted.get("fileRemoved")).isEqualTo(false);
                    }
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "acme"),
                                    Map.of("project", "acme", "repository", "storefront"))) {
                        assertThat(call(client, "Backups", fields))
                                .as("Backups " + fields)
                                .isEqualTo(Map.of("backups", List.of()));
                    }
                    // A field of another type is refused before the project is looked up.
                    invalid(
                            client,
                            "RestoreBackup",
                            Map.of(
                                    "project",
                                    "nope",
                                    "repository",
                                    5,
                                    "bundle",
                                    "/x.bundle",
                                    "dryRun",
                                    "yes"),
                            "repository");
                    invalid(
                            client,
                            "DeleteBackup",
                            Map.of("project", "nope", "bundle", 5, "dryRun", "yes"),
                            "bundle");
                    invalid(
                            client,
                            "Backups",
                            Map.of("project", "acme", "repository", 5),
                            "repository");
                    invalid(client, "Backups", Map.of(), "project");
                });
    }

    // Harm: a measurement asked of a project this machine does not know reaches the network.
    @Test
    void syncUpstreamAnswersAProjectThisMachineDoesNotKnow() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "nope"),
                                    Map.of("project", "nope", "repository", "other"))) {
                        final Map<String, Object> synced = call(client, "SyncUpstream", fields);
                        assertThat(synced.keySet())
                                .containsExactlyInAnyOrder(
                                        "outcome", "behind", "measured", "reason", "detail");
                        assertThat(synced.get("outcome"))
                                .as("SyncUpstream " + fields)
                                .isEqualTo("NO_SUCH_PROJECT");
                    }
                    invalid(
                            client,
                            "SyncUpstream",
                            Map.of("project", "nope", "repository", 5),
                            "repository");
                    invalid(client, "SyncUpstream", Map.of(), "project");
                });
        assertThat(runner.invocations())
                .as("nothing reached the network")
                .noneSatisfy(command -> assertThat(command.program()).isIn("git", "ssh"));
    }

    // Harm: a host read as an option runs a command through ssh-keyscan, and a host that is no
    // host is scanned all the same.
    @Test
    void hostKeysNamesTheHostOnItsPortAndRefusesOneThatIsNoHost() throws Exception {
        final String key = Base64.getEncoder().encodeToString("a host key".getBytes());
        runner.answering("ssh-keyscan", "forge.example ssh-ed25519 " + key + "\n");
        serving(
                client -> {
                    final Map<String, Object> offered =
                            call(client, "HostKeys", Map.of("host", "forge.example:7999"));
                    assertThat(offered.get("host")).isEqualTo("forge.example:7999");
                    assertThat(offered.get("known")).isEqualTo(false);
                    assertThat((List<?>) offered.get("keys")).hasSize(1);
                    assertThat(call(client, "HostKeys", Map.of("host", "forge.example:22")))
                            .containsEntry("host", "forge.example");

                    invalid(client, "HostKeys", Map.of("host", HOST_OPTION), "host");
                    invalid(client, "HostKeys", Map.of(), "host");
                    invalid(client, "HostKeys", Map.of("host", 5), "host");
                    invalid(client, "HostKeys", Map.of("host", "two words"), "host");
                });
        assertThat(runner.invocations())
                .as("only the two good calls scanned")
                .hasSize(2)
                .noneSatisfy(command -> assertThat(command.describe()).contains("marker"));
    }

    @Test
    void trustHostKeySaysWhyNoKeyOfTheHostWasRead() throws Exception {
        runner.failing("ssh-keyscan", 1, "choose_kex: unsupported KEX method mlkem\n");
        serving(
                client ->
                        assertThat(
                                        call(
                                                        client,
                                                        "TrustHostKey",
                                                        Map.of(
                                                                "host",
                                                                "forge.example",
                                                                "fingerprint",
                                                                "SHA256:AAAA"))
                                                .get("detail"))
                                .isEqualTo(
                                        "Nothing was recorded, since no key of forge.example was"
                                                + " read: ssh-keyscan said: choose_kex: unsupported"
                                                + " KEX method mlkem"));
    }

    // Harm: a key the person did not confirm is written down, or one read as an option runs.
    @Test
    void trustHostKeyRecordsOnlyTheOfferedKeyAndRefusesAHostThatIsNoHost() throws Exception {
        final String key = Base64.getEncoder().encodeToString("a host key".getBytes());
        runner.answering("ssh-keyscan", "forge.example ssh-ed25519 " + key + "\n");
        serving(
                client -> {
                    final Map<?, ?> offered =
                            (Map<?, ?>)
                                    ((List<?>)
                                                    call(
                                                                    client,
                                                                    "HostKeys",
                                                                    Map.of("host", "forge.example"))
                                                            .get("keys"))
                                            .get(0);
                    final Object fingerprint = offered.get("fingerprint");

                    invalid(
                            client,
                            "TrustHostKey",
                            Map.of("host", "forge.example", "fingerprint", 5),
                            "fingerprint");
                    assertThat(
                                    call(
                                            client,
                                            "TrustHostKey",
                                            Map.of("host", "forge.example", "fingerprint", "")))
                            .isEqualTo(
                                    Map.of(
                                            "recorded",
                                            false,
                                            "type",
                                            "",
                                            "fingerprint",
                                            "",
                                            "detail",
                                            "forge.example offers no key with that fingerprint"
                                                    + " right now. Nothing was recorded."));
                    assertThat(
                                    call(
                                            client,
                                            "TrustHostKey",
                                            Map.of(
                                                    "host",
                                                    "forge.example",
                                                    "fingerprint",
                                                    fingerprint)))
                            .isEqualTo(
                                    Map.of(
                                            "recorded",
                                            true,
                                            "type",
                                            "ssh-ed25519",
                                            "fingerprint",
                                            fingerprint,
                                            "detail",
                                            "forge.example is known to this machine from now on"));

                    invalid(
                            client,
                            "TrustHostKey",
                            Map.of("host", HOST_OPTION, "fingerprint", fingerprint),
                            "host");
                    invalid(client, "TrustHostKey", Map.of("fingerprint", fingerprint), "host");
                });
        assertThat(runner.invocations())
                .noneSatisfy(command -> assertThat(command.describe()).contains("marker"));
    }

    // Harm: an upstream read as an option reaches git, or a refused one is added all the same.
    @Test
    void addToDefaultTakesAnUpstreamAndRefusesOneReadAsAnOption() throws Exception {
        serving(
                client -> {
                    final Map<?, ?> named =
                            (Map<?, ?>)
                                    call(
                                                    client,
                                                    "AddToDefault",
                                                    Map.of(
                                                            "upstream",
                                                            "https://forge.example/someone/one.git",
                                                            "name",
                                                            "first"))
                                            .get("repository");
                    assertThat(named.get("name")).isEqualTo("first");
                    assertThat(named.get("upstream"))
                            .isEqualTo("https://forge.example/someone/one.git");
                    assertThat(named.get("claimedBy")).isEqualTo("");

                    invalid(
                            client,
                            "AddToDefault",
                            Map.of("upstream", "https://forge.example/someone/two.git", "name", 5),
                            "name");
                    final Map<?, ?> unnamed =
                            (Map<?, ?>)
                                    call(
                                                    client,
                                                    "AddToDefault",
                                                    Map.of(
                                                            "upstream",
                                                            "https://forge.example/someone/two.git"))
                                            .get("repository");
                    assertThat(unnamed.get("name")).as("named after its upstream").isEqualTo("two");

                    invalid(client, "AddToDefault", Map.of("upstream", GIT_OPTION), "upstream");
                    invalid(client, "AddToDefault", Map.of("upstream", 5), "upstream");
                    for (final Object checkout : List.of("app", 5)) {
                        invalid(
                                client,
                                "AddToDefault",
                                Map.of(
                                        "upstream",
                                        "https://forge.example/someone/three.git",
                                        "checkout",
                                        checkout),
                                "checkout");
                    }
                });
        assertThat(defaults()).containsExactly("shop", "notes", "first", "two");
    }

    // Harm: a proposal is asked of a repository 'default' does not have, or taken with a choice
    // nobody made.
    @Test
    void aProposalNamesTheRepositoryItLacksAndAChoiceItCannotRead() throws Exception {
        serving(
                client -> {
                    error(
                            client,
                            "ProposeProject",
                            Map.of("project", "default", "repository", "shop"),
                            "StreamRequired",
                            Map.of("method", "ProposeProject"));
                    final List<Map<String, Object>> replies = new ArrayList<>();
                    final ContractException missing =
                            catchThrowableOfType(
                                    ContractException.class,
                                    () ->
                                            client.callMore(
                                                    "ProposeProject",
                                                    Map.of(
                                                            "project",
                                                            "default",
                                                            "repository",
                                                            "nope"),
                                                    replies::add));
                    assertThat(missing.error()).isEqualTo("NoSuchDefaultRepository");
                    assertThat(missing.parameters()).isEqualTo(Map.of("name", "nope"));

                    error(
                            client,
                            "TakeProposal",
                            Map.of("project", "default", "repository", "nope", "choice", "NONE"),
                            "NoSuchDefaultRepository",
                            Map.of("name", "nope"));
                    invalid(
                            client,
                            "TakeProposal",
                            Map.of("project", "default", "repository", 5, "choice", "NONE"),
                            "repository");
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of("project", "default", "repository", "shop"),
                                    Map.of("project", "default", "repository", "shop", "choice", 5),
                                    Map.of(
                                            "project",
                                            "default",
                                            "repository",
                                            "nope",
                                            "choice",
                                            "BOGUS"))) {
                        invalid(client, "TakeProposal", fields, "choice");
                    }
                });
        assertThat(defaults()).containsExactly("shop", "notes");
    }

    // Harm: a repository is taken out of 'default' that the person did not name.
    @Test
    void removeFromDefaultTakesOutOnlyTheOneNamed() throws Exception {
        serving(
                client -> {
                    assertThat(call(client, "RemoveFromDefault", Map.of("name", "nope")))
                            .isEqualTo(Map.of("removed", false, "keys", List.of()));
                    invalid(client, "RemoveFromDefault", Map.of("name", 5), "name");
                    assertThat(call(client, "RemoveFromDefault", Map.of("name", "notes")))
                            .isEqualTo(Map.of("removed", true, "keys", List.of()));
                    invalid(client, "LeaveDefault", Map.of("name", 5), "name");
                });
        assertThat(defaults()).containsExactly("shop");
    }

    // Harm: a prune asked without 'apply', or with a value that is no flag, removes something.
    @Test
    void pruneAppliesNothingUnlessApplyIsTrue() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of(), Map.of("apply", false, "includingWork", true))) {
                        final Map<String, Object> pruned = call(client, "Prune", fields);
                        assertThat(pruned.keySet())
                                .containsExactlyInAnyOrder(
                                        "applied", "removes", "keeps", "unchecked");
                        assertThat(pruned.get("applied")).as("Prune " + fields).isEqualTo(false);
                    }
                    // A flag that is no boolean is refused, never read as a prune.
                    invalid(client, "Prune", Map.of("apply", "yes"), "apply");
                    invalid(client, "Prune", Map.of("includingWork", "yes"), "includingWork");
                });
    }

    // Harm: a dry run, or one asked of a project this machine does not have, clears something.
    @Test
    void clearAndRemoveProjectAnswerAProjectThisMachineDoesNotHave() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> project =
                            call(client, "Clear", Map.of("project", "nope", "dryRun", true));
                    assertThat(project).containsKeys("items", "keys");
                    final Map<String, Object> account =
                            call(client, "Clear", Map.of("project", "", "dryRun", true));
                    assertThat(account).containsKeys("items", "keys");
                    assertThat(call(client, "Clear", Map.of("dryRun", true)))
                            .as("an empty project is the account, as none named is")
                            .isEqualTo(account);
                    // One of another type is refused, never read as the whole account.
                    invalid(client, "Clear", Map.of("project", 5, "dryRun", true), "project");

                    error(
                            client,
                            "RemoveProject",
                            Map.of("name", "nope"),
                            "NoSuchProject",
                            Map.of("project", "nope"));
                    invalid(
                            client,
                            "RemoveProject",
                            Map.of("name", "nope", "dryRun", "yes", "force", 1),
                            "dryRun");
                    invalid(client, "RemoveProject", Map.of("name", 5), "name");
                    final ContractException organization =
                            refused(client, "RemoveProject", Map.of("name", "acme"));
                    assertThat(organization.error()).isEqualTo("NotAllowed");
                    assertThat(organization.parameters()).containsOnlyKeys("message");
                });
        assertThat(defaults()).containsExactly("shop", "notes");
    }

    // Harm: a clear the person asked as a dry run removes a project, or one sent with a dryRun
    // that is no flag clears what the person meant only to preview.
    @Test
    void clearPreviewsForADryRunOfTrueAndRefusesOneOfAnotherType() throws Exception {
        final Path mirror = local("uc");
        serving(
                client -> {
                    final Map<String, Object> previewed =
                            call(client, "Clear", Map.of("project", "uc", "dryRun", true));
                    assertThat(statuses(previewed))
                            .as("Clear dryRun true %s", previewed)
                            .isNotEmpty()
                            .containsOnly("WOULD_REMOVE");
                    assertThat(previewed.get("refused")).isEqualTo(false);
                    assertThat(mirror).as("a dry run removes nothing").isDirectory();
                    assertThat(listed(client)).contains("uc");

                    invalid(client, "Clear", Map.of("project", "uc", "dryRun", "yes"), "dryRun");
                    assertThat(mirror).as("a refused clear removes nothing").isDirectory();
                    assertThat(listed(client)).contains("uc");

                    final Map<String, Object> cleared =
                            call(client, "Clear", Map.of("project", "uc", "dryRun", false));
                    assertThat(statuses(cleared))
                            .as("Clear dryRun false %s", cleared)
                            .hasSameSizeAs(statuses(previewed))
                            .containsOnly("REMOVED");
                    assertThat(cleared.get("refused")).isEqualTo(false);
                    assertThat(mirror).doesNotExist();
                    assertThat(listed(client)).doesNotContain("uc");
                });
    }

    // Harm: a clear sent with a force that is no flag removes work nobody reviewed.
    @Test
    void clearRefusesAForceOfAnotherTypeAndKeepsTheWork() throws Exception {
        final Path mirror = local("uc");
        holdingWork();
        serving(
                client -> {
                    for (final Object force : List.of("yes", 1)) {
                        invalid(client, "Clear", Map.of("project", "uc", "force", force), "force");
                    }
                    assertThat(mirror).as("the unreviewed work stays").isDirectory();
                    assertThat(listed(client)).contains("uc");
                });
    }

    // Harm: a removal asked as a dry run removes the project, or one sent with a dryRun or force
    // that is no flag is taken for the flag.
    @Test
    void removeProjectPreviewsForADryRunOfTrueAndRefusesAFlagOfAnotherType() throws Exception {
        final Path mirror = local("uc");
        serving(
                client -> {
                    final Map<String, Object> previewed =
                            call(client, "RemoveProject", Map.of("name", "uc", "dryRun", true));
                    assertThat(previewed.get("outcome"))
                            .as("RemoveProject dryRun true %s", previewed)
                            .isEqualTo("PREVIEWED");
                    assertThat(mirror).as("a dry run removes nothing").isDirectory();
                    assertThat(listed(client)).contains("uc");

                    invalid(
                            client,
                            "RemoveProject",
                            Map.of("name", "uc", "dryRun", "yes", "force", 1),
                            "dryRun");
                    invalid(client, "RemoveProject", Map.of("name", "uc", "force", 1), "force");
                    assertThat(mirror).as("a refused removal removes nothing").isDirectory();

                    final Map<String, Object> removed =
                            call(client, "RemoveProject", Map.of("name", "uc", "dryRun", false));
                    assertThat(removed.get("outcome"))
                            .as("RemoveProject dryRun false %s", removed)
                            .isEqualTo("DELETED");
                    assertThat(removed.get("removes")).isEqualTo(previewed.get("removes"));
                    assertThat(mirror).doesNotExist();
                    assertThat(listed(client)).doesNotContain("uc");
                });
    }

    // Harm: a removal sent with a force that is no flag removes work nobody reviewed.
    @Test
    void removeProjectRefusesAForceOfAnotherTypeAndKeepsTheWork() throws Exception {
        final Path mirror = local("uc");
        holdingWork();
        serving(
                client -> {
                    for (final Object force : List.of("yes", 1)) {
                        invalid(
                                client,
                                "RemoveProject",
                                Map.of("name", "uc", "force", force),
                                "force");
                    }
                    assertThat(call(client, "RemoveProject", Map.of("name", "uc")).get("outcome"))
                            .isEqualTo("HOLDS_WORK");
                    assertThat(mirror).as("the unreviewed work stays").isDirectory();
                    assertThat(listed(client)).contains("uc");
                });
    }

    // Harm: a deletion asked as a dry run deletes the backup, or one sent with a dryRun that is no
    // flag deletes the backup the person meant only to preview.
    @Test
    void deleteBackupPreviewsForADryRunOfTrueAndRefusesOneOfAnotherType() throws Exception {
        local("uc");
        final Path bundle = Files.writeString(dir.resolve("uc.bundle"), "a bundle");
        new org.fuin.porelo.app.base.BackupRecords(context.paths().gate().backupRecords())
                .add("uc", bundle, 3);
        serving(
                client -> {
                    final Map<String, Object> previewed =
                            call(
                                    client,
                                    "DeleteBackup",
                                    Map.of(
                                            "project",
                                            "uc",
                                            "bundle",
                                            bundle.toString(),
                                            "dryRun",
                                            true));
                    assertThat(previewed)
                            .as("DeleteBackup dryRun true")
                            .isEqualTo(
                                    Map.of(
                                            "outcome",
                                            "PREVIEWED",
                                            "fileRemoved",
                                            true,
                                            "refs",
                                            3L,
                                            "detail",
                                            ""));
                    assertThat(bundle).as("a dry run deletes nothing").exists();

                    invalid(
                            client,
                            "DeleteBackup",
                            Map.of("project", "uc", "bundle", bundle.toString(), "dryRun", "yes"),
                            "dryRun");
                    assertThat(bundle).as("a refused deletion deletes nothing").exists();

                    final Map<String, Object> deleted =
                            call(
                                    client,
                                    "DeleteBackup",
                                    Map.of("project", "uc", "bundle", bundle.toString()));
                    assertThat(deleted)
                            .as("DeleteBackup without dryRun")
                            .isEqualTo(
                                    Map.of(
                                            "outcome",
                                            "DELETED",
                                            "fileRemoved",
                                            true,
                                            "refs",
                                            3L,
                                            "detail",
                                            ""));
                    assertThat(bundle).doesNotExist();
                    assertThat(call(client, "Backups", Map.of("project", "uc")))
                            .isEqualTo(Map.of("backups", List.of()));
                });
    }

    // Harm: a restore asked as a dry run writes over the mirror, or one sent with a dryRun or force
    // that is no flag is taken for the flag: a force of another type destroys unreviewed work.
    @Test
    void restoreBackupRefusesADryRunOrForceOfAnotherType() throws Exception {
        final Path mirror = local("uc");
        final Path bundle = Files.writeString(dir.resolve("uc.bundle"), "a bundle");
        holdingWork();
        serving(
                client -> {
                    for (final Object force : List.of("yes", 1)) {
                        invalid(
                                client,
                                "RestoreBackup",
                                Map.of(
                                        "project",
                                        "uc",
                                        "bundle",
                                        bundle.toString(),
                                        "dryRun",
                                        true,
                                        "force",
                                        force),
                                "force");
                    }
                    final Map<String, Object> kept =
                            call(
                                    client,
                                    "RestoreBackup",
                                    Map.of(
                                            "project",
                                            "uc",
                                            "bundle",
                                            bundle.toString(),
                                            "dryRun",
                                            true));
                    assertThat(kept.get("outcome")).isEqualTo("HOLDS_WORK");
                    assertThat(kept.get("unreviewed")).isEqualTo(List.of("task-one"));
                    final Map<String, Object> forced =
                            call(
                                    client,
                                    "RestoreBackup",
                                    Map.of(
                                            "project",
                                            "uc",
                                            "bundle",
                                            bundle.toString(),
                                            "dryRun",
                                            true,
                                            "force",
                                            true));
                    assertThat(forced)
                            .as("RestoreBackup force true, dryRun true")
                            .isEqualTo(
                                    Map.of(
                                            "outcome",
                                            "PREVIEWED",
                                            "mirror",
                                            mirror.toString(),
                                            "unreviewed",
                                            List.of("task-one"),
                                            "detail",
                                            ""));
                    assertThat(mirror.resolve("objects"))
                            .as("a dry run writes nothing")
                            .isDirectory();

                    invalid(
                            client,
                            "RestoreBackup",
                            Map.of(
                                    "project",
                                    "uc",
                                    "bundle",
                                    bundle.toString(),
                                    "dryRun",
                                    "yes",
                                    "force",
                                    true),
                            "dryRun");
                    assertThat(runner.lines())
                            .as("a refused restore begins nothing")
                            .noneMatch(line -> line.contains("init --bare"));

                    final Map<String, Object> restored =
                            call(
                                    client,
                                    "RestoreBackup",
                                    Map.of(
                                            "project",
                                            "uc",
                                            "bundle",
                                            bundle.toString(),
                                            "force",
                                            true));
                    // Not a preview: the restore runs, and fails here only because this
                    // machine's git is a stand-in that makes nothing.
                    assertThat(restored)
                            .as("RestoreBackup without dryRun restores")
                            .isEqualTo(
                                    Map.of(
                                            "outcome",
                                            "FAILED",
                                            "mirror",
                                            mirror.toString(),
                                            "unreviewed",
                                            List.of("task-one"),
                                            "detail",
                                            "Cannot verify "
                                                    + bundle
                                                    + " without a repository: git needs one to"
                                                    + " check the bundle's prerequisites"));
                    assertThat(mirror.resolve("objects"))
                            .as("the mirror as it was is put back")
                            .isDirectory();
                });
        assertThat(runner.lines())
                .as("the restore began")
                .anyMatch(line -> line.contains("init --bare"));
    }

    // Harm: a retired method answers something a client takes for a deploy key.
    @Test
    void deployKeyIsAlwaysRefusedNamingTheHostItCanTell() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> fields :
                            List.<Map<String, Object>>of(
                                    Map.of(
                                            "project",
                                            "nope",
                                            "upstream",
                                            "https://forge.example/x.git",
                                            "readOnly",
                                            true,
                                            "new",
                                            true),
                                    Map.of("project", "nope"))) {
                        final ContractException refused = refused(client, "DeployKey", fields);
                        assertThat(refused.error()).isEqualTo("DeployKeyRefused");
                        assertThat(refused.parameters()).containsOnlyKeys("message");
                        assertThat(String.valueOf(refused.parameters().get("message")))
                                .as("DeployKey " + fields)
                                .endsWith(
                                        fields.get("upstream") instanceof String
                                                ? "for forge.example (an https address)"
                                                : "for <host> (an https address)");
                    }
                    invalid(
                            client,
                            "DeployKey",
                            Map.of("project", "nope", "upstream", 5),
                            "upstream");
                    invalid(client, "DeployKey", Map.of(), "project");
                });
    }

    // Harm: the refusal of a known project points the person at a host the repository is not at,
    // or a flag of another type is read as something.
    @Test
    void deployKeyOfAKnownProjectNamesTheHostOfItsOwnRepository() throws Exception {
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "acme",
                                "c0",
                                "https://placed.example/acme.git",
                                null,
                                List.of(),
                                null));
        serving(
                client -> {
                    final String elsewhere = "https://elsewhere.example/x.git";
                    final Map<String, Object> named =
                            refused(
                                            client,
                                            "DeployKey",
                                            Map.of(
                                                    "project",
                                                    "acme",
                                                    "repository",
                                                    "storefront",
                                                    "upstream",
                                                    elsewhere))
                                    .parameters();
                    assertThat(String.valueOf(named.get("message")))
                            .as("the repository's own upstream, not the one sent")
                            .endsWith("for forge.example (an https address)");

                    final Map<String, Object> own =
                            refused(
                                            client,
                                            "DeployKey",
                                            Map.of("project", "acme", "upstream", elsewhere))
                                    .parameters();
                    assertThat(String.valueOf(own.get("message")))
                            .as("the project's own repository is at the organization's address")
                            .endsWith("for placed.example (an https address)");

                    final Map<String, Object> plain =
                            Map.of("project", "acme", "repository", "storefront");
                    final ContractException without = refused(client, "DeployKey", plain);
                    final Map<String, Object> flagged = new java.util.HashMap<>(plain);
                    flagged.put("new", "yes");
                    flagged.put("readOnly", 5);
                    invalid(client, "DeployKey", flagged, "readOnly");
                    assertThat(without.error()).isEqualTo("DeployKeyRefused");
                    assertThat(String.valueOf(without.parameters().get("message")))
                            .endsWith("for forge.example (an https address)");
                });
    }

    // Harm: a start's model is shown for a project nobody named, or a refusal loses its kind.
    @Test
    void providerModelsRequiresAProjectAndFailsOnOneItCannotRead() throws Exception {
        serving(
                client -> {
                    invalid(client, "ProviderModels", Map.of(), "project");
                    invalid(
                            client,
                            "ProviderModels",
                            Map.of("project", 5, "repository", 5),
                            "project");
                    // A well-typed empty name is still no project named.
                    error(
                            client,
                            "ProviderModels",
                            Map.of("project", ""),
                            "ProjectRequired",
                            Map.of());
                    final ContractException unknown =
                            refused(
                                    client,
                                    "ProviderModels",
                                    Map.of("project", "nope", "repository", "x"));
                    assertThat(unknown.error()).isEqualTo("Failed");
                    assertThat(unknown.parameters()).containsOnlyKeys("message");
                });
    }

    // Harm: a watching client is sent every project again at each look, or misses a new one.
    @Test
    void watchProjectsSendsTheNextAnswerOnlyOnceAProjectChanged() throws Exception {
        final LimitFactors quick = LimitFactors.parse("polling=0.1");
        context = context.withLimits(quick);
        final List<List<String>> answers = new ArrayList<>();
        serving(
                client ->
                        client.callMore(
                                "WatchProjects",
                                Map.of(),
                                answer -> {
                                    answers.add(names(answer));
                                    if (answers.size() == 1) {
                                        added(PoreloDaemon.projectWatchInterval(quick));
                                    }
                                    return answers.size() < 2;
                                },
                                Duration.ofMinutes(1)));

        assertThat(answers.getFirst()).as("the first answer").doesNotContain("later");
        assertThat(answers.getLast()).as("the next one").contains("later");
    }

    private static List<String> names(final Map<String, Object> answer) {
        return ((List<?>) answer.get("projects"))
                .stream().map(row -> String.valueOf(((Map<?, ?>) row).get("name"))).toList();
    }

    /** Writes a project after some looks in which nothing changed. */
    private void added(final Duration interval) {
        try {
            Thread.sleep(interval.multipliedBy(4));
            final Path file = context.paths().projects().defaultProjectFile("later");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "project:\n  name: later\nimage:\n  from: ubuntu:24.04\n");
        } catch (final IOException | InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // Harm: a project of no host is shown as one whose host is unknown, or the reverse.
    @Test
    void projectsAnswersEveryRowWithItsHostWhereItIsKnown() {
        final List<Project> rows = ProjectRows.projects(context).projects();

        assertThat(rows).as("the rows").extracting(Project::name).contains("acme", "default");
        assertThat(rows)
                .filteredOn(row -> "default".equals(row.name()))
                .as("the built-in project is on no host")
                .extracting(Project::host)
                .containsExactly("");
    }

    // Harm: a draft that is no text is checked as if it were one.
    @Test
    void checkProjectFileRefusesADraftThatIsMissingOrNoText() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> empty =
                            call(client, "CheckProjectFile", Map.of("text", ""));
                    assertThat(empty.keySet())
                            .containsExactlyInAnyOrder("refused", "refusedHere", "warnings");
                    invalid(client, "CheckProjectFile", Map.of(), "text");
                    invalid(client, "CheckProjectFile", Map.of("text", 5), "text");
                });
    }
}
