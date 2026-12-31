package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.ForgeKeyPageFixture;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.TaskSigner;
import org.fuin.porelo.app.identity.IdentityOrganization;
import org.fuin.porelo.app.messaging.MessageSigners;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostForgeLending;
import org.fuin.porelo.app.model.ProjectMembers;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.testing.OpeningRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start of an organization's project. Harm guarded: what a task runs under is the file a project
 * admin signed, judged with keys the organization answers now, and nothing older or unjudged.
 */
class ProjectTakingTest {

    private static final String FILE =
            """
            project:
              name: "demo"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            """;

    /** What the organization files; git is sent to the test's own repository in its place. */
    private static final String ADDRESS = "https://forge.example.org/acme/demo.git";

    /** A token: seen in no message, whatever way the helper's output goes. */
    private static final String SECRET = "token-of-the-person";

    @TempDir private Path dir;

    private RegistryCheckout machine;

    private TestOrganization organization;

    private final Deque<CommandResult> helper = new ArrayDeque<>();

    private final List<List<String>> asked = new ArrayList<>();

    private @Nullable HttpServer server;

    private PoreloContext context;

    private Path repository;

    private Path hostFiles;

    @BeforeEach
    void anOrganizationWithAProject() throws Exception {
        machine = new RegistryCheckout(dir);
        organization = new TestOrganization(machine);
        context =
                new PoreloContext(
                        new OpeningRunner(
                                machine.runner,
                                command ->
                                        isTheHostsHelper(command)
                                                ? helperAnswers(command)
                                                : machine.runner.run(
                                                        new Command(
                                                                answeredBy(command)
                                                                        .arguments()
                                                                        .stream()
                                                                        .map(
                                                                                this
                                                                                        ::toTheTestsRepository)
                                                                        .toList(),
                                                                command.workingDirectory(),
                                                                command.environment(),
                                                                command.input(),
                                                                command.inheritsEnvironment(),
                                                                command.binaryInput()))),
                        machine.paths,
                        args -> 0,
                        machine.environment());
        final Path conf = context.paths().hostDirectory().resolve("forge.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "adapter=forge-a\n");
        ForgeKeyPageFixture.installHostForge(context, "forge-a", "host-user");
        hostFiles = Files.createDirectory(dir.resolve("host-files"));
        repository = Files.createDirectory(dir.resolve("demo"));
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Project");
        git("config", "user.email", "project@example.org");
        git("config", "gpg.format", "ssh");
        commit("michael", FILE);
        organization.filed("michael");
        organization
                .writes()
                .addProject(
                        organization.change("michael", "michael", "add-demo"), "demo", "michael");
        organization
                .writes()
                .changeProjectRepository(
                        organization.change("michael", "michael", "address-demo"), "demo", ADDRESS);
    }

    @AfterEach
    void close() throws Exception {
        if (server != null) {
            server.stop(0);
        }
        machine.close();
    }

    /** The address whose host stays silent, and how often git was sent there. */
    private @Nullable String silentAddress;

    private int waited;

    private Command answeredBy(final Command command) {
        if (silentAddress != null && command.arguments().contains(silentAddress)) {
            waited++;
            throw org.fuin.porelo.core.process.CommandException.timedOut(
                    command, java.time.Duration.ofSeconds(30), "");
        }
        return command;
    }

    private boolean isTheHostsHelper(final Command command) {
        return HostForgeLending.SUDO.toString().equals(command.arguments().getFirst());
    }

    private CommandResult helperAnswers(final Command command) {
        assertThat(command.arguments())
                .as("sudo runs the context's helper alone")
                .containsExactly(
                        HostForgeLending.SUDO.toString(),
                        "-n",
                        context.paths().hostProgram().toString(),
                        "forge",
                        "lend-token");
        assertThat(command.input()).isEmpty();
        assertThat(command.binaryInput()).isNull();
        assertThat(command.inheritsEnvironment()).isFalse();
        assertThat(command.environment()).isEqualTo(HostForgeLending.HOST_ENVIRONMENT);
        asked.add(List.copyOf(command.arguments()));
        final CommandResult answer = helper.poll();
        assertThat(answer).as("what the helper answers the call %s", asked.size()).isNotNull();
        return new CommandResult(
                command, answer.exitCode(), answer.standardOutput(), answer.standardError());
    }

    private void helperGivesToken(final String token) {
        helper.add(new CommandResult(Command.of("sudo"), 0, token + "\n", ""));
    }

    private void helperFails(final int code) {
        helper.add(new CommandResult(Command.of("sudo"), code, SECRET, SECRET));
    }

    /** The project's repository behind a gate that lets these tokens through. */
    private String gate(final String... tokens) throws Exception {
        git("update-server-info");
        final Set<String> wanted =
                java.util.Arrays.stream(tokens)
                        .map(
                                token ->
                                        "Basic "
                                                + Base64.getEncoder()
                                                        .encodeToString(
                                                                ("host-user:" + token)
                                                                        .getBytes(
                                                                                StandardCharsets
                                                                                        .UTF_8)))
                        .collect(java.util.stream.Collectors.toSet());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/acme/demo.git/",
                exchange -> {
                    final String said = exchange.getRequestHeaders().getFirst("Authorization");
                    final Path file =
                            repository
                                    .resolve(".git")
                                    .resolve(
                                            exchange.getRequestURI()
                                                    .getPath()
                                                    .substring("/acme/demo.git/".length()));
                    if (!wanted.contains(said)) {
                        exchange.getResponseHeaders()
                                .add("WWW-Authenticate", "Basic realm=\"gate\"");
                        exchange.sendResponseHeaders(401, -1);
                    } else if (!Files.isRegularFile(file)) {
                        exchange.sendResponseHeaders(404, -1);
                    } else {
                        exchange.sendResponseHeaders(200, Files.size(file));
                        try (var body = exchange.getResponseBody()) {
                            Files.copy(file, body);
                        }
                    }
                    exchange.close();
                });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/acme/demo.git";
    }

    private void refusedHoldingNoToken(final int code, final String reason) {
        assertThatThrownBy(() -> taking().taken("demo"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(code);
                            assertThat(ex.reason()).isEqualTo(reason);
                            assertThat(ex.getMessage()).doesNotContain(SECRET);
                        });
    }

    private String toTheTestsRepository(final String argument) {
        return ADDRESS.equals(argument) ? repository.toString() : argument;
    }

    private String git(final String... args) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(args));
        return machine.runner
                .runOrFail(
                        Command.of(all)
                                .in(repository)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1")))
                .trimmedOutput();
    }

    private String commit(final String signer, final String text) throws IOException {
        Files.writeString(repository.resolve("project.yml"), text);
        git("add", "-A");
        git(
                "-c",
                "user.signingkey=" + machine.keyFiles.get(signer),
                "commit",
                "-q",
                "-S",
                "-m",
                "a change");
        return git("rev-parse", "HEAD");
    }

    private ProjectTaking taking() {
        final ProjectTaking taking =
                new ProjectTaking(
                        context,
                        organization.opener(),
                        FetchAccess.NONE,
                        new OrganizationProjects(
                                context.paths().projects().organizationProjects(), hostFiles));
        // Root's forge.conf names the host's forge: no test lays it out as root's.
        taking.hostForge = () -> true;
        return taking;
    }

    private void hostFile(final String homeserver, final String room) throws IOException {
        hostFile(homeserver, room, "file://" + repository);
    }

    private void hostFile(final String homeserver, final String room, final String fetchFrom)
            throws IOException {
        final Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("login", "michael");
        row.put("role", "admin");
        row.put("key", machine.key("michael"));
        row.put("valid_from", "2000-01-01");
        row.put("valid_until", "2999-01-01");
        row.put("revoked_since", null);
        final Map<String, Object> file = new java.util.LinkedHashMap<>();
        file.put("project", "demo");
        file.put("revision", "the-organizations");
        file.put("address", "git@forge.example.org:acme/demo.git");
        file.put("fetch_from", fetchFrom);
        file.put("signing_keys", List.of(row));
        if (!homeserver.isEmpty()) {
            final Map<String, Object> settings = new java.util.LinkedHashMap<>();
            settings.put("homeserver", homeserver);
            if (room != null) {
                settings.put("room", room);
            }
            file.put("transport", Map.of("adapter", "chat", "settings", settings));
        }
        Files.writeString(hostFiles.resolve("demo.json"), Json.write(file));
    }

    private void refused(final int code, final String reason) {
        assertThatThrownBy(() -> taking().taken("demo"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(code);
                            assertThat(ex.reason()).isEqualTo(reason);
                        });
    }

    @Test
    void a_start_places_the_file_and_the_clone_at_the_revision_it_judged() throws Exception {
        final String tip = git("rev-parse", "HEAD");

        taking().taken("demo");

        final ProjectSource.Found found = ProjectSource.resolve(context, "demo");
        assertThat(found.outcome()).isEqualTo(ProjectSource.Outcome.ORGANIZATION);
        assertThat(found.commit()).isEqualTo(tip);
        assertThat(found.file()).hasContent(FILE);
        final Path clone = context.paths().projects().organizationClone("demo");
        assertThat(clone.resolve(".git")).isDirectory();
        assertThat(ProjectMembers.certifiers(context, "demo"))
                .as("the keys it judged with are what certifies")
                .containsExactly(machine.key("michael"));
    }

    /**
     * Tasks and messages take their certifiers from one list, the project's members' current keys:
     * a backup key filed for the owner who administers the project is not in it, so ssh-keygen
     * traces no task's signature to that key.
     */
    @Test
    void a_backup_key_certifies_neither_a_task_nor_a_message() throws Exception {
        organization
                .writes()
                .addBackupKey(
                        organization.change("michael", "michael", "backup"),
                        null,
                        machine.key("hank"));

        taking().taken("demo");

        final org.fuin.porelo.core.project.Project project =
                ProjectReader.plain().read(ProjectSource.resolve(context, "demo").file());
        final List<String> certifiers = ProjectMembers.certifiers(context, "demo");
        assertThat(certifiers).containsExactly(machine.key("michael"));
        assertThat(TaskCertifying.certifiers(context, project))
                .as("for a task")
                .isEqualTo(certifiers);
        assertThat(MessageSigners.certifiers(context, project))
                .as("for a message")
                .isEqualTo(certifiers);
        final Path allowed = dir.resolve("certifiers");
        Files.write(
                allowed,
                certifiers.stream()
                        .map(key -> "task:demo:* cert-authority,namespaces=\"git\" " + key)
                        .toList());
        assertThat(signedByATaskCertifiedBy("michael", allowed))
                .as("ssh-keygen traces a task certified by the member's key")
                .isTrue();
        assertThat(signedByATaskCertifiedBy("hank", allowed))
                .as("and none certified by the backup key")
                .isFalse();
    }

    /** Whether ssh-keygen verifies a task's signature, its key certified by a login's key. */
    private boolean signedByATaskCertifiedBy(final String certifier, final Path allowed)
            throws Exception {
        final Path key = dir.resolve("task-of-" + certifier);
        machine.runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString()));
        machine.runner.runOrFail(
                Command.of(
                        "ssh-keygen",
                        "-q",
                        "-s",
                        machine.keyFiles.get(certifier).toString(),
                        "-I",
                        "porelo task fix",
                        "-n",
                        "task:demo:fix",
                        "-V",
                        "+1d",
                        key + ".pub"));
        final byte[] payload = "tree 1\n\nfix\n".getBytes(StandardCharsets.UTF_8);
        final TaskSecrets.Signing signing =
                new TaskSecrets.Signing(
                        org.fuin.porelo.vault.OpenSshPrivateKey.seedBase64(Files.readString(key)),
                        Files.readString(Path.of(key + "-cert.pub")).strip());
        final Path signature = dir.resolve("signed-by-" + certifier);
        Files.writeString(
                signature,
                TaskSigner.of("demo", "fix", () -> java.util.Optional.of(signing)).sign(payload));
        return machine.runner
                .run(
                        Command.of(
                                        "ssh-keygen",
                                        "-Y",
                                        "verify",
                                        "-n",
                                        "git",
                                        "-I",
                                        "task:demo:fix",
                                        "-f",
                                        allowed.toString(),
                                        "-s",
                                        signature.toString())
                                .withInput(new String(payload, StandardCharsets.UTF_8)))
                .successful();
    }

    @Test
    void every_start_reads_again() throws Exception {
        taking().taken("demo");
        final String tip = commit("michael", FILE + "# a later change\n");

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(tip);
        assertThat(ProjectSource.resolve(context, "demo").file()).content().contains("later");
    }

    @Test
    void a_change_of_the_file_a_start_takes_leaves_a_line_and_the_same_file_none()
            throws Exception {
        final String first = git("rev-parse", "HEAD");

        taking().taken("demo");
        taking().taken("demo");
        assertThat(applied()).as("one file, however often it is read").hasSize(1);
        assertThat(applied().getFirst().get("project")).isEqualTo("demo");
        assertThat(String.valueOf(applied().getFirst().get("detail")))
                .contains(first)
                .contains("signed by " + machine.key("michael"));

        final String later = commit("michael", FILE + "# a later change\n");
        taking().taken("demo");

        assertThat(applied()).as("a change of permissions shows afterwards").hasSize(2);
        assertThat(String.valueOf(applied().get(1).get("detail")))
                .contains(later)
                .contains("was " + first);
    }

    @Test
    void a_file_refused_leaves_no_line_that_it_was_applied() throws Exception {
        commit("alice", FILE + "# nobody may\n");

        refused(65, "refused-state");

        assertThat(applied()).isEmpty();
    }

    @Test
    void an_address_leaves_in_the_log_neither_what_it_carries_nor_what_it_steers() {
        assertThat(
                        ProjectTaking.logged(
                                "https://me:pw@forge.example.org/acme/demo.git?token=EXAMPLE#top"))
                .isEqualTo("https://forge.example.org/acme/demo.git");
        assertThat(ProjectTaking.logged("git@forge.example:acme/demo.git\n\u001b[2Jforged \u202e"))
                .isEqualTo("git@forge.example:acme/demo.gitforged");
    }

    @Test
    void a_file_taken_shows_in_the_log_though_its_record_could_not_be_written() throws Exception {
        final String tip = git("rev-parse", "HEAD");
        final ProjectTaking taking = taking();
        taking.recording =
                placed -> {
                    throw new IOException("no room");
                };

        assertThatThrownBy(() -> taking.taken("demo")).isInstanceOf(ProjectTaking.Refused.class);

        assertThat(applied())
                .as("its clone was already replaced, so the line comes before the record")
                .singleElement()
                .matches(each -> String.valueOf(each.get("detail")).contains(tip));
    }

    // Harm: a file whose record was not written is judged with the keys of the one before it.
    @Test
    void a_newer_file_whose_record_cannot_be_written_leaves_the_one_before_in_use()
            throws Exception {
        taking().taken("demo");
        final String before = ProjectSource.resolve(context, "demo").commit();
        commit("michael", FILE + "# changed\n");
        final ProjectTaking taking = taking();
        taking.recording =
                placed -> {
                    throw new IOException("no room");
                };

        assertThatThrownBy(() -> taking.taken("demo")).isInstanceOf(ProjectTaking.Refused.class);

        final Path clone = context.paths().projects().organizationClone("demo");
        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(before);
        assertThat(Files.readString(clone.resolve("project.yml"))).doesNotContain("# changed");
    }

    // Harm: a file nobody recorded is used under the revision and the keys of the one before it.
    @Test
    void a_copy_that_cannot_be_put_back_is_used_no_more_until_it_is_taken_again() throws Exception {
        taking().taken("demo");
        commit("michael", FILE + "# changed\n");
        final Path clone = context.paths().projects().organizationClone("demo");
        final ProjectTaking taking = taking();
        taking.recording =
                placed -> {
                    Files.writeString(clone.resolve(".git/index.lock"), "");
                    throw new IOException("no room");
                };

        assertThatThrownBy(() -> taking.taken("demo")).isInstanceOf(ProjectTaking.Refused.class);

        assertThat(ProjectSource.resolve(context, "demo").file()).isNull();
        Files.delete(clone.resolve(".git/index.lock"));
        taking().taken("demo");
        assertThat(ProjectSource.resolve(context, "demo").file()).isNotNull();
    }

    // Harm: a name typed letter by letter reads the organization anew at every letter.
    @Test
    void a_name_the_organization_does_not_know_is_asked_once_for_all_keys_typed() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger opened =
                new java.util.concurrent.atomic.AtomicInteger();
        final IdentityOrganization.Opener opener = organization.opener();

        for (int key = 0; key < 3; key++) {
            new ProjectTaking(
                            context,
                            (machine, named) -> {
                                opened.incrementAndGet();
                                return opener.open(machine, named);
                            },
                            FetchAccess.NONE,
                            new OrganizationProjects(
                                    context.paths().projects().organizationProjects(), hostFiles))
                    .takenToAsk("nobody");
        }

        assertThat(opened).hasValue(1);
        assertThat(ProjectSource.resolve(context, "nobody").file()).isNull();
    }

    private List<Map<String, Object>> applied() throws IOException {
        return EventLog.of(context).entries(null).stream()
                .filter(each -> EventLog.PROJECT_APPLIED.equals(each.get("kind")))
                .toList();
    }

    @Test
    void a_file_signed_by_nobody_it_may_be_is_refused_and_nothing_is_placed() throws Exception {
        commit("alice", FILE + "# nobody may\n");

        refused(65, "refused-state");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isNotEqualTo(ProjectSource.Outcome.ORGANIZATION);
    }

    @Test
    void the_repository_out_of_reach_starts_nothing_though_a_clone_is_here() throws Exception {
        taking().taken("demo");
        Files.move(repository, dir.resolve("away"));

        refused(69, "cannot-say");
    }

    @Test
    void a_stale_organization_reading_decides_nothing_with_the_repository_in_reach()
            throws Exception {
        taking().taken("demo");
        organization.outOfReach();

        refused(69, "cannot-say");
    }

    @Test
    void a_stale_reading_that_names_no_such_project_leaves_a_local_project_alone()
            throws Exception {
        taking().taken("demo");
        organization.outOfReach();

        taking().taken("mine");

        assertThat(ProjectSource.resolve(context, "mine").outcome())
                .isEqualTo(ProjectSource.Outcome.UNKNOWN);
    }

    @Test
    void a_file_naming_another_project_is_refused_and_reaches_none_of_its_tasks() throws Exception {
        commit("michael", FILE.replace("\"demo\"", "\"other\""));

        assertThatThrownBy(() -> taking().taken("demo"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(65);
                            assertThat(ex.getMessage()).contains("names another project");
                        });
        assertThat(ProjectSource.resolve(context, "demo").file()).isNull();
    }

    private static final String WITH_SNIPPET = FILE + "  run_file: \"Containerfile\"\n";

    private void snippet(final String signer, final String lines) throws IOException {
        Files.writeString(repository.resolve("Containerfile"), lines);
        commit(signer, WITH_SNIPPET);
    }

    @Test
    void a_snippet_file_an_admin_signed_is_read_from_the_repository() throws Exception {
        snippet("michael", "RUN true\n");

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").file()).hasContent(WITH_SNIPPET);
    }

    @Test
    void a_snippet_file_is_not_judged_as_decided() throws Exception {
        snippet("michael", "RUN true\n");
        snippet("alice", "RUN another\n");

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").file().resolveSibling("Containerfile"))
                .hasContent("RUN another\n");
    }

    @Test
    void the_repositorys_attributes_turn_nothing_the_file_judged() throws Exception {
        Files.writeString(repository.resolve(".gitattributes"), "project.yml ident\n");
        final String text = FILE + "# $Id$\n";
        commit("michael", text);

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").file()).hasContent(text);
    }

    @Test
    void a_walk_the_identity_source_stopped_decides_nothing() throws Exception {
        taking().taken("demo");
        // A machine reading afresh, whose source no longer says who founded it.
        machine.forge.owners.remove("michael");
        org.fuin.porelo.wire.Directories.create(context.paths().xdg().state());
        try (var state = Files.walk(context.paths().xdg().state().resolve("organization"))) {
            state.sorted(java.util.Comparator.reverseOrder())
                    .forEach(path -> path.toFile().delete());
        }

        refused(69, "cannot-say");
    }

    @Test
    void a_start_judged_older_does_not_place_over_a_newer_one() throws Exception {
        final List<String> newer = new ArrayList<>();
        final List<Thread> second = new ArrayList<>();
        final PoreloContext racing =
                new PoreloContext(
                        new OpeningRunner(
                                context.runner(),
                                command -> {
                                    final CommandResult result = context.runner().run(command);
                                    if (second.isEmpty() && command.arguments().contains("fetch")) {
                                        // This start has read; another reads something newer and
                                        // ends
                                        // first.
                                        final Thread other =
                                                new Thread(
                                                        () -> {
                                                            try {
                                                                taking().taken("demo");
                                                            } catch (final Exception ex) {
                                                                throw new IllegalStateException(ex);
                                                            }
                                                        });
                                        second.add(other);
                                        try {
                                            newer.add(commit("michael", FILE + "# newer\n"));
                                            other.start();
                                            other.join(5000);
                                        } catch (final IOException | InterruptedException ex) {
                                            throw new IllegalStateException(ex);
                                        }
                                    }
                                    return result;
                                }),
                        context.paths(),
                        args -> 0,
                        machine.environment());

        new ProjectTaking(
                        racing,
                        organization.opener(),
                        FetchAccess.NONE,
                        new OrganizationProjects(
                                context.paths().projects().organizationProjects(), hostFiles))
                .taken("demo");
        second.getFirst().join();

        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(newer.getFirst());
    }

    /** As if the project had been placed this long ago. */
    private void placedBefore(final java.time.Duration age) throws IOException {
        Files.setLastModifiedTime(
                context.paths().projects().organizationProjects().resolve("demo.json"),
                java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(age)));
    }

    @Test
    void a_question_reads_nothing_about_a_project_taken_a_moment_ago() throws Exception {
        taking().taken("demo");
        organization.outOfReach();

        // An interface asks at every key typed: a fetch here would make a forge token each time.
        taking().takenToAsk("demo");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.ORGANIZATION);
    }

    @Test
    void a_question_takes_the_file_signed_since_with_no_start_between() throws Exception {
        taking().taken("demo");
        final String newer = commit("michael", FILE + "# changed\n");
        placedBefore(java.time.Duration.ofMinutes(1));

        taking().takenToAsk("demo");

        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(newer);
    }

    @Test
    void a_question_on_a_host_leaves_the_persons_forge_token_alone_for_longer() throws Exception {
        hostFile("", null);
        taking().taken("demo");
        final String older = ProjectSource.resolve(context, "demo").commit();
        final String newer = commit("michael", FILE + "# changed\n");

        placedBefore(java.time.Duration.ofMinutes(4));
        taking().takenToAsk("demo");
        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(older);

        placedBefore(java.time.Duration.ofMinutes(6));
        taking().takenToAsk("demo");
        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(newer);
    }

    @Test
    void a_question_about_an_unsigned_change_names_the_revision_that_still_counts()
            throws Exception {
        taking().taken("demo");
        final String signed = ProjectSource.resolve(context, "demo").commit();
        commit("alice", FILE + "# changed\n");
        placedBefore(java.time.Duration.ofMinutes(1));

        assertThatThrownBy(() -> taking().takenToAsk("demo"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo("refused-state"))
                .hasMessageEndingWith("; Porelo still judges demo by revision " + signed);
        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(signed);
    }

    @Test
    void a_refusal_answers_the_next_key_typed_with_no_further_token() throws Exception {
        hostFile("", "", gate(SECRET));
        helperGivesToken(SECRET);
        taking().taken("demo");
        commit("alice", FILE + "# changed\n");
        git("update-server-info");
        placedBefore(java.time.Duration.ofMinutes(6));
        helperGivesToken(SECRET);

        for (int key = 0; key < 3; key++) {
            assertThatThrownBy(() -> taking().takenToAsk("demo"))
                    .isInstanceOf(ProjectTaking.Refused.class)
                    .hasMessageContaining("Porelo still judges demo by revision");
        }

        assertThat(asked).as("one for the start, one for all three questions").hasSize(2);
    }

    @Test
    void a_project_never_taken_and_refused_asks_for_one_token_too() throws Exception {
        commit("alice", FILE + "# nobody may\n");
        hostFile("", "", gate(SECRET));
        helperGivesToken(SECRET);

        for (int key = 0; key < 3; key++) {
            assertThatThrownBy(() -> taking().takenToAsk("demo"))
                    .isInstanceOf(ProjectTaking.Refused.class);
        }

        assertThat(asked).hasSize(1);
    }

    @Test
    void a_file_placed_after_a_refusal_ends_it_at_once() throws Exception {
        taking().taken("demo");
        commit("alice", FILE + "# changed\n");
        placedBefore(java.time.Duration.ofMinutes(1));
        assertThatThrownBy(() -> taking().takenToAsk("demo"))
                .isInstanceOf(ProjectTaking.Refused.class);
        final String anew = commit("michael", FILE + "# changed\n# signed\n");

        taking().takenAgain("demo");
        taking().takenToAsk("demo");

        assertThat(ProjectSource.resolve(context, "demo").commit()).isEqualTo(anew);
    }

    @Test
    void a_question_with_the_forge_out_of_reach_says_so_and_what_still_counts() throws Exception {
        taking().taken("demo");
        final String judged = ProjectSource.resolve(context, "demo").commit();
        placedBefore(java.time.Duration.ofMinutes(1));
        organization.outOfReach();

        assertThatThrownBy(() -> taking().takenToAsk("demo"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo("cannot-say"))
                .hasMessageEndingWith("; Porelo still judges demo by revision " + judged);
    }

    @Test
    void taking_again_leaves_a_project_never_placed_here_to_its_first_start() throws Exception {
        taking().takenAgain("demo");

        assertThat(ProjectSource.resolve(context, "demo").file()).isNull();
    }

    @Test
    void a_question_about_a_project_not_here_yet_takes_it() throws Exception {
        taking().takenToAsk("demo");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.ORGANIZATION);
    }

    @Test
    void a_project_with_no_address_is_not_opened() throws Exception {
        organization
                .writes()
                .addProject(
                        organization.change("michael", "michael", "add-other"), "other", "michael");

        assertThatThrownBy(() -> taking().taken("other"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(66);
                            assertThat(ex.reason()).isEqualTo("not-opened");
                        });
    }

    @Test
    void a_project_the_organization_no_longer_names_is_this_machines_no_more() throws Exception {
        taking().taken("demo");
        organization
                .writes()
                .removeProject(organization.change("michael", "michael", "drop-demo"), "demo");

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.UNKNOWN);
    }

    @Test
    void the_organization_wins_over_a_local_file_of_the_same_name() throws Exception {
        final Path written = context.paths().projects().defaultProjectFile("demo");
        Files.createDirectories(written.getParent());
        Files.writeString(written, "project:\n  name: \"demo\"\n");

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.ORGANIZATION);
    }

    @Test
    void on_a_host_its_file_gives_the_keys_and_the_forge_without_the_organization()
            throws Exception {
        hostFile("unix:/run/porelo-chat/client.sock", "#demo:chat.example.org");
        organization.outOfReach();

        taking().taken("demo");

        final OrganizationProjects.Placed placed =
                new OrganizationProjects(
                                context.paths().projects().organizationProjects(), hostFiles)
                        .find("demo");
        // An older host file still names a transport: it is read without refusal, and ignored.
        assertThat(placed.address()).isEqualTo("git@forge.example.org:acme/demo.git");
    }

    @Test
    void a_room_with_no_homeserver_from_either_place_starts_with_no_conversation()
            throws Exception {
        commit(
                "michael",
                FILE + "mail:\n  peers:\n    people: {address: \"chat:\", trust: \"external\"}\n");

        taking().taken("demo");

        assertThatThrownBy(
                        () ->
                                ProjectMembers.settings(
                                        context, GateSupport.byName(context, "demo"), "chat"))
                .isInstanceOf(ProjectMembers.NoConversation.class);
    }

    @Test
    void a_project_a_host_places_without_a_recorded_transport_gets_a_conversation()
            throws Exception {
        // The transport's own setup makes the room on this machine's homeserver: the host records
        // no transport for it.
        hostFile("", "");
        organization.outOfReach();
        taking().taken("demo");
        final Path placedByTheHost =
                Files.createDirectories(
                                context.paths().hostDirectory().resolve("organization/projects"))
                        .resolve("demo.json");
        Files.copy(hostFiles.resolve("demo.json"), placedByTheHost);

        assertThat(ProjectMembers.settings(context, GateSupport.byName(context, "demo"), "chat"))
                .as("the transport answers on this machine's own homeserver")
                .isEmpty();
    }

    @Test
    void a_hosts_key_admits_without_a_recorded_transport() throws Exception {
        hostFile("", "");
        organization.outOfReach();
        taking().taken("demo");

        assertThat(
                        ProjectMembers.admittedOnTheHost(
                                new OrganizationProjects(
                                        context.paths().projects().organizationProjects(),
                                        hostFiles),
                                GateSupport.byName(context, "demo"),
                                "chat"))
                .as("the host's placement and its keys admit, with no transport recorded")
                .containsExactly("michael");
    }

    @Test
    void an_empty_chat_transport_with_no_homeserver_starts_with_no_conversation() throws Exception {
        commit("michael", FILE + "mail:\n  transports:\n    chat: {}\n");

        taking().taken("demo");
    }

    @Test
    void a_project_file_that_declares_transport_settings_is_refused_never_given_no_admission()
            throws Exception {
        hostFile("unix:/run/porelo-chat/client.sock", "#demo:chat.example.org");
        commit(
                "michael",
                FILE
                        + "mail:\n  transports:\n    chat: {homeserver: \"https://own.example.org\"}\n");

        assertThatThrownBy(() -> taking().taken("demo"))
                .isInstanceOfSatisfying(
                        ProjectTaking.Refused.class,
                        ex -> {
                            assertThat(ex.code()).isEqualTo(78);
                            assertThat(ex.getMessage())
                                    .contains("mail.transports.chat")
                                    .contains("this machine's");
                        });
        final Path declared =
                Files.createTempDirectory(hostFiles.getParent(), "declared").resolve("project.yml");
        Files.writeString(
                declared,
                FILE
                        + "mail:\n  transports:\n    chat: {homeserver: \"https://own.example.org\"}\n");
        final var project = context.projectReader().read(declared);
        assertThatThrownBy(() -> ProjectMembers.settings(context, project, "chat"))
                .isInstanceOf(ProjectMembers.Withheld.class)
                .isNotInstanceOf(ProjectMembers.NoConversation.class)
                .hasMessageContaining("mail.transports.chat");
        assertThatThrownBy(
                        () ->
                                ProjectMembers.admittedOnTheHost(
                                        new OrganizationProjects(
                                                context.paths().projects().organizationProjects(),
                                                hostFiles),
                                        project,
                                        "chat"))
                .isInstanceOf(ProjectMembers.Withheld.class)
                .hasMessageContaining("mail.transports.chat");
    }

    /** Red until the store answers only a trusted card's key; the fix is at the source. */
    private void aliceAdministersAndSigns() throws Exception {
        machine.forge.keys.put("alice", new ArrayList<>(List.of(machine.key("alice"))));
        organization.filed("alice");
        organization.git("config", "user.name", "Organization");
        organization
                .writes()
                .changeProjectAdmin(
                        organization.change("michael", "michael", "admin-alice"), "demo", "alice");
        commit("alice", FILE + "# alice signs\n");
    }

    @Test
    void a_trusted_cards_key_judges_a_file() throws Exception {
        aliceAdministersAndSigns();

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").file()).content().contains("alice signs");
    }

    @Test
    void only_a_trusted_cards_key_judges_a_file() throws Exception {
        aliceAdministersAndSigns();
        // The identity source says nothing of this login: the card is first seen, not refused.
        machine.forge.keys.remove("alice");

        refused(65, "refused-state");
    }

    @Test
    void a_start_on_a_host_fetches_through_its_gate_with_the_persons_token() throws Exception {
        hostFile("", "", gate(SECRET));
        helperGivesToken(SECRET);

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.ORGANIZATION);
        assertThat(asked)
                .as("one token for the one fetch of the project repository")
                .containsExactly(
                        List.of(
                                HostForgeLending.SUDO.toString(),
                                "-n",
                                context.paths().hostProgram().toString(),
                                "forge",
                                "lend-token"));
        assertThat(
                        Files.readString(
                                context.paths()
                                        .projects()
                                        .organizationClone("demo")
                                        .resolve(".git/config")))
                .as("what the clone keeps")
                .doesNotContain(SECRET);
    }

    @Test
    void a_fetch_the_gate_refused_is_tried_once_more_with_a_fresh_token() throws Exception {
        hostFile("", "", gate(SECRET));
        helperGivesToken("taken-back-by-a-push");
        helperGivesToken(SECRET);

        taking().taken("demo");

        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.ORGANIZATION);
        assertThat(asked).as("one fresh token for each of the two fetch attempts").hasSize(2);
    }

    @Test
    void a_gate_that_goes_on_refusing_is_cannot_say_after_one_more_and_names_no_token()
            throws Exception {
        hostFile("", "", gate("another"));
        helperGivesToken(SECRET);
        helperGivesToken(SECRET);

        refusedHoldingNoToken(69, "cannot-say");

        assertThat(asked).as("one more, not more").hasSize(2);
    }

    // Harm: a start waits for one silent host twice, holding the project's lock meanwhile.
    @Test
    void a_gate_that_stays_silent_is_not_asked_once_more() throws Exception {
        silentAddress = gate(SECRET);
        hostFile("", "", silentAddress);
        helperGivesToken(SECRET);
        helperGivesToken(SECRET);

        refusedHoldingNoToken(69, "cannot-say");

        assertThat(waited).as("how often the silent host was waited for").isEqualTo(1);
    }

    @Test
    void a_locked_person_is_refused_and_a_helper_that_cannot_say_is_cannot_say() throws Exception {
        hostFile("", "", gate(SECRET));
        helperFails(65);
        refusedHoldingNoToken(65, "refused-state");
        helperFails(69);
        refusedHoldingNoToken(69, "cannot-say");
        helperFails(1);
        refusedHoldingNoToken(69, "cannot-say");

        assertThat(asked).as("a refusal is not tried again").hasSize(3);
    }

    @Test
    void a_gate_address_the_host_file_does_not_name_as_fetch_from_never_asks() throws Exception {
        final String gate = gate(SECRET);
        hostFile("", "", "file://" + repository);
        Files.writeString(
                hostFiles.resolve("demo.json"),
                Files.readString(hostFiles.resolve("demo.json"))
                        .replace("git@forge.example.org:acme/demo.git", gate));

        taking().taken("demo");

        assertThat(asked).isEmpty();
    }

    @Test
    void a_host_file_root_took_the_read_off_reads_as_no_host_file() throws Exception {
        hostFile("unix:/run/porelo-chat/client.sock", "#demo:chat.example.org");
        final Path file = hostFiles.resolve("demo.json");
        Files.setPosixFilePermissions(file, Set.of());
        assumeThat(Files.isReadable(file)).as("nobody here reads past the mode").isFalse();

        taking().taken("demo");

        assertThat(
                        new OrganizationProjects(
                                        context.paths().projects().organizationProjects(),
                                        hostFiles)
                                .find("demo")
                                .address())
                .as("what the organization answered, not the host")
                .isEqualTo(ADDRESS);
    }

    // Harm: a window closed while a project is placed leaves a clone no record names.
    @Test
    void a_question_nobody_waits_for_ends_with_no_answer_once_the_project_is_placed()
            throws Exception {
        final Thread asking = Thread.currentThread();
        final ProjectTaking taking = taking();
        final ProjectTaking.Recording real = taking.recording;
        final var reached = new java.util.concurrent.atomic.AtomicBoolean(true);
        taking.recording =
                placed -> {
                    asking.interrupt();
                    reached.set(Thread.currentThread().isInterrupted());
                    real.keep(placed);
                };
        try {
            assertThatThrownBy(() -> taking.takenToAsk("demo"))
                    .isInstanceOf(org.fuin.porelo.core.process.CalledOff.class);
        } finally {
            Thread.interrupted();
        }

        assertThat(reached).as("the interrupt reached what is placed").isFalse();
        assertThat(ProjectSource.resolve(context, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.ORGANIZATION);
    }
}
