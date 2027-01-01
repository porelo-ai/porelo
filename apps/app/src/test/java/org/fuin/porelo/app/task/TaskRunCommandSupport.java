package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.AgentChoiceTest;
import org.fuin.porelo.app.EcosystemFixture;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.PortStandIn;
import org.fuin.porelo.app.ProviderRecords;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.HostKinds;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.app.model.DefaultNamed;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RepositoryAllowance;
import org.fuin.porelo.app.model.RepositoryOwnSettings;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.SecretsKnown;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.task.TaskRunCommandTest.PreviewAgent;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.app.testsupport.TestSshAgent;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.AfterEach;
import picocli.CommandLine;

/** Shared fixtures for the split command tests. */
abstract class TaskRunCommandSupport {

    /** The program named in place of podman before the test, or {@code null} for none. */
    private final @org.jspecify.annotations.Nullable String podmanBefore =
            System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);

    /** Else the next class of this process starts a program in a folder that is gone. */
    @AfterEach
    void podmanIsNamedAsBefore() {
        if (podmanBefore == null) {
            System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
        } else {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podmanBefore);
        }
    }

    /**
     * The container's process as the runtime answers it: a live one, since a helper enters only a
     * process that still has the start instant it was found with.
     */
    static final String RUNNING = String.valueOf(ProcessHandle.current().pid());

    /** Plants the host's helper in the context, as root's package installs it. */
    static PoreloContext plantedHelper(final PoreloContext context) throws IOException {
        final Path program = context.paths().hostProgram();
        Files.createDirectories(program.getParent());
        Files.writeString(program, "#!/bin/sh\nexit 0\n");
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return context;
    }

    /** A context whose installation records a host, with its helper planted, read as root's. */
    PoreloContext recordedHost(final PoreloContext context) throws IOException {
        plantedHelper(context);
        HostKinds.record(context.paths().hostDirectory(), "host");
        hostPeople = machine -> HostKinds.reading(machine, machine.paths().hostProgram());
        return context;
    }

    /** The host's helper every start of a test is given; this machine's unless a test says. */
    java.util.function.Function<PoreloContext, HostPerson> hostPeople = HostPerson::new;

    /** Makes the context a host; the fake runner answers what it is asked. */
    PoreloContext hostInTestMode(Path dir, String switches) throws IOException {
        final PoreloContext context = recordedHost(context(dir, true));
        runner.answering("test-switches --json", switches);
        return context;
    }

    static final String TEST_MODE = "{\"switches\":[\"start-uncertified\"]}\n";

    static final String WARNING =
            "this host is in test mode, so the task starts WITHOUT a certificate";

    static final String MINIMAL =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            """;

    /** What the attached session exits with. A shell reports its last command's status. */
    int execExit;

    /** Whether the attached session ends without returning, as it does when it is signalled. */
    boolean execDies;

    final StringWriter out = new StringWriter();

    /** Why the start of each command refused itself, in order, as a value. */
    final List<org.fuin.porelo.app.task.StartRefusal> refusedWith = new ArrayList<>();

    final StringWriter err = new StringWriter();

    /** What a test does to the machine before each command the start runs; nothing by default. */
    java.util.function.Consumer<org.fuin.porelo.core.process.Command> beforeEachCommand =
            command -> {};

    /**
     * What a session started with no terminal exits with, answered ahead of the runner, whose
     * answer to the session's script would be its {@code has-session}'s; unset, the runner answers.
     */
    @org.jspecify.annotations.Nullable Integer detachedStartExit;

    /** Each session started with no terminal, as its arguments. */
    final List<List<String>> detachedStarts = new ArrayList<>();

    org.fuin.porelo.core.process.CommandResult beforeEach(
            final org.fuin.porelo.core.process.Command command) {
        beforeEachCommand.accept(command);
        if (command.describe().contains("new-session -d -A")) {
            detachedStarts.add(command.arguments());
            if (detachedStartExit != null) {
                return new org.fuin.porelo.core.process.CommandResult(
                        command, detachedStartExit, "", "");
            }
        }
        return runner.run(command);
    }

    /**
     * podman gives back the id of what it created, which Porelo records as what makes it its task.
     */
    final FakeCommandRunner runner =
            new StoppingCommandRunner()
                    .answering("{{.State.Status}}", "")
                    .answering("stty -g", "saved-settings\n")
                    .answering(" create ", "0123456789abcdef");

    final List<List<String>> execCalls = new ArrayList<>();

    /** What a test looks at as the session is entered. */
    Runnable entering = () -> {};

    Path root;

    static org.fuin.porelo.agent.api.ContainerFile placed(String path) {
        return new org.fuin.porelo.agent.api.ContainerFile(path, "{}", false);
    }

    void previewAgent(PoreloContext context, String name) throws IOException {
        previewAgent(context, name, "");
    }

    void previewAgent(PoreloContext context, String name, String declared) throws IOException {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition = agents.resolve(name + ".yaml");
        Files.writeString(
                definition,
                """
                name: %s
                binary: preview
                git_identity: { name: Preview, email: preview@example.com }
                headless: { prompt_flag: "-p" }
                allowed_domains: [agent.example.com]
                refused_domains: [raw.githubusercontent.com]
                provider:
                  dialect: preview
                  default: preview
                  endpoint: url
                  base_url_env: PREVIEW_BASE_URL
                """
                                .formatted(name)
                        + declared);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, name);
        Files.writeString(
                executable,
                "#!/bin/sh\nexec "
                        + shellArgument(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString())
                        + " -Xmx256m -cp "
                        + shellArgument(System.getProperty("java.class.path"))
                        + " "
                        + shellArgument(PreviewAgent.class.getName())
                        + " "
                        + shellArgument(definition.toString())
                        + " \"$@\"\n");
        Files.setPosixFilePermissions(
                executable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("preview.yaml"),
                """
                name: preview
                upstream: https://provider.example.com
                dialects: { preview: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """);
    }

    static String shellArgument(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    PoreloContext previewContext(Path dir) throws IOException {
        return previewContext(dir, false);
    }

    PoreloContext previewContext(Path dir, boolean hooksInstalled) throws IOException {
        final PoreloContext context = context(dir, hooksInstalled);
        final XdgPaths xdg = context.paths().xdg();
        // The shorter way to the sockets, so they fit the Unix limit wherever the checkout lies.
        final XdgPaths shortSockets =
                new XdgPaths(
                        xdg.config(),
                        xdg.data(),
                        xdg.state(),
                        SocketPaths.shortest(xdg.runtime()),
                        xdg.home());
        return new PoreloContext(
                        context.runner(),
                        new PoreloPaths(shortSockets, dir.resolve("bin")),
                        context.exec(),
                        context.environment())
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    PoreloContext refusingProviderContext(Path dir, boolean stored) throws IOException {
        final PoreloContext context =
                previewContext(dir).asking(shown -> "test-passphrase".toCharArray());
        previewAgent(context, "preview");
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                """
                token_env: { _default: PREVIEW_TOKEN }
                unbrokerable:
                  api-key: "This provider takes a sign-in; use the key provider for an API key"
                """,
                java.nio.file.StandardOpenOption.APPEND);
        hookBinaries(dir);
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        ProviderRecords.write(
                context,
                stored
                        ? java.util.Map.of(
                                "preview",
                                new org.fuin.porelo.vault.VaultEntry("test-key", "api-key"))
                        : java.util.Map.of(),
                "test-passphrase".toCharArray());
        assertThat(context.openerAsking(false, new PrintWriter(err)))
                .as("the fixture opens its own vault without depending on the machine's keyring")
                .isPresent();
        return context;
    }

    int unattendedStart(PoreloContext context, Path dir, String... options) throws IOException {
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "-p",
                                projectFile(dir, MINIMAL),
                                "--agent",
                                "preview",
                                "--prompt",
                                "do the work",
                                "--no-gate"));
        args.addAll(List.of(options));
        return startAt(context, false, args.toArray(String[]::new));
    }

    void refusesBeforeCreatingATask(int code) {
        assertThat(code)
                .as("an unauthenticated unattended start is refused: %s", err)
                .isEqualTo(69);
        assertThat(runner.lines())
                .as("a credential refusal must leave no image or container")
                .noneMatch(line -> line.contains("podman build") || line.contains("podman create"));
        assertThat(execCalls).as("a refused start must not enter a task").isEmpty();
    }

    /** The paths of the machine the test made last, where an existing task's record lies. */
    @org.jspecify.annotations.Nullable PoreloPaths made;

    /**
     * Answers podman's list of tasks with rows, each an existing task that recorded the parts a
     * start naming none gets, in its durable record, as every task made by this Porelo has: a task
     * that recorded none is never brought back or gone into.
     */
    void existing(final String rows) throws IOException {
        final PoreloPaths paths = java.util.Objects.requireNonNull(made, "a machine first");
        for (final String row : rows.split("\n")) {
            if (!row.isBlank()) {
                RunPlace.recordParts(
                        Files.createDirectories(paths.tasks().taskRecord(row.split("\t")[0])),
                        TaskParts.ownWork());
            }
        }
        runner.answering("ps", rows);
    }

    /** Answers the question which container a task's name stands for with this id. */
    void found(final String id) {
        runner.answering("{{.Id}}", id);
    }

    PoreloContext context(Path dir, boolean hooksInstalled) throws IOException {
        return context(dir, hooksInstalled, name -> null);
    }

    PoreloContext context(
            Path dir, boolean hooksInstalled, java.util.function.UnaryOperator<String> environment)
            throws IOException {
        root = dir;
        // A machine Porelo will run on. Without this the fake answers nothing to 'podman version',
        // which is indistinguishable from a podman too old to support - and every run refuses.
        runner.answering("podman version", "5.8.1");
        // No session here ever writes the marker, so the question "did the shell end" has to answer
        // yes for the teardown to run at all. Without this the fake answers every command with
        // success anyway - which happens to be the right answer here, and is pinned rather than
        // relied on.
        runner.answering("test -f", "");
        // And no window of the session lives on, or tmux would veto the end the marker says.
        runner.failing("has-session", 1, "can't find session: porelo");
        // An image built as an adapter must build it: the preview agent's binary root-owned, so
        // its start goes ahead; a test of the refusal answers otherwise.
        runner.answering(
                org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview",
                "run\t/usr/local/bin/preview\n");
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
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
        if (hooksInstalled) {
            Files.createDirectories(dir.resolve("bin"));
            for (final String name :
                    List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
                final Path binary = dir.resolve("bin").resolve(name);
                Files.writeString(binary, "#!/bin/sh\n");
                binary.toFile().setExecutable(true);
            }
            // Binaries alone are not an installation: podman has to be told to run them, which is
            // what 'porelo setup' writes and what a task run now insists on.
            new org.fuin.porelo.runtime.HookInstaller(
                            paths.hooksDirectory(), paths.binaryDirectory())
                    .install();
        }
        // Workspace execution succeeds unless a test supplies a specific failure; other direct
        // podman calls still see no container. The checkout script itself has real-git tests.
        final Path workspacePodman = dir.resolve("workspace-podman");
        Files.writeString(
                workspacePodman,
                "#!/bin/sh\ncase \"$*\" in *'git fetch -q --multiple porelo origin'*) exit 0 ;; esac\nexit 125\n");
        workspacePodman.toFile().setExecutable(true);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, workspacePodman.toString());
        final var git = new org.fuin.porelo.core.process.ProcessCommandRunner();
        made = paths;
        // The mirror is a real repository, so the real git answers for it, named either way: a
        // scripted one would have the signatures of its porelo.yml judged against nothing.
        final String mirrors = paths.xdg().data().resolve("mirrors") + "/";
        return new PoreloContext(
                        new org.fuin.porelo.testing.OpeningRunner(
                                git,
                                command ->
                                        org.fuin.porelo.testing.GitCalls.isGit(command)
                                                        && command.arguments().stream()
                                                                .anyMatch(
                                                                        argument ->
                                                                                argument.startsWith(
                                                                                                mirrors)
                                                                                        || argument
                                                                                                .startsWith(
                                                                                                        "--git-dir="
                                                                                                                + mirrors))
                                                ? git.run(
                                                        command.withEnvironment(
                                                                java.util.Map.of(
                                                                        "GIT_CONFIG_GLOBAL",
                                                                        "/dev/null",
                                                                        "GIT_CONFIG_NOSYSTEM",
                                                                        "1")))
                                                : beforeEach(command)),
                        paths,
                        arguments -> {
                            execCalls.add(arguments);
                            entering.run();
                            if (execDies) {
                                // Stands in for the session dying under the command. A signal
                                // cannot be
                                // sent in a unit test, but it lands on the same branch: the line
                                // recording
                                // a clean exit is never reached, so the teardown runs with the
                                // value it was
                                // armed with.
                                throw new IllegalStateException("the session died");
                            }
                            return execExit;
                        },
                        environment)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    /** The hook binaries without the descriptors: what 'apt install' leaves behind. */
    void hookBinaries(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
    }

    List<String> startWithBuilds(
            Path dir, String securityClass, boolean onHost, boolean hostBuilds, String ownBuilds)
            throws Exception {
        return startWithBuilds(
                dir,
                securityClass,
                onHost,
                hostBuilds,
                ownBuilds,
                java.util.Map.of(
                        "host-builds",
                        new org.fuin.porelo.vault.VaultEntry("fixture-forge-value", "api-key")));
    }

    List<String> startWithBuilds(
            Path dir,
            String securityClass,
            boolean onHost,
            boolean hostBuilds,
            String ownBuilds,
            java.util.Map<String, org.fuin.porelo.vault.VaultEntry> stored)
            throws Exception {
        return startWithBuilds(dir, securityClass, onHost, hostBuilds, ownBuilds, stored, false);
    }

    List<String> startWithBuilds(
            Path dir,
            String securityClass,
            boolean onHost,
            boolean hostBuilds,
            String ownBuilds,
            java.util.Map<String, org.fuin.porelo.vault.VaultEntry> stored,
            boolean noGate)
            throws Exception {
        final PoreloContext context =
                context(dir, true).asking(shown -> "test-passphrase".toCharArray());
        // The container runs once started: the builds helper follows that run by its mark.
        runner.answering("{{.State.Pid}}", RUNNING + " 0123456789abcdef");
        final var held = new java.util.LinkedHashMap<String, org.fuin.porelo.vault.VaultEntry>();
        for (final var each : stored.entrySet()) {
            if (each.getKey().equals("host-builds")) {
                // The host's builds credential is the person's token at the forge's instance.
                final var record =
                        new org.fuin.porelo.core.credential.Credential(
                                "host-builds",
                                org.fuin.porelo.core.credential.Credential.Instance.at(
                                        "host-forge", "https://forge.example/"),
                                null,
                                NeedCredentials.PERSON,
                                null,
                                "token",
                                java.util.Map.of(),
                                java.util.Map.of(),
                                org.fuin.porelo.core.credential.Credential.Source.VAULT,
                                null,
                                null,
                                false);
                CredentialSeams.recordOnly(new CredentialDeclarations(context), record);
                held.put(record.vaultName(), CredentialSecrets.bind(record, "fixture-forge-value"));
            } else held.put(each.getKey(), each.getValue());
        }
        ProviderRecords.write(context, held, "test-passphrase".toCharArray());
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", "--initial-branch=main", upstream.toString());
        final Path seed = Files.createDirectory(dir.resolve("seed"));
        git(seed, "init", "-q");
        git(seed, "commit", "-q", "--allow-empty", "-m", "initial");
        git(seed, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final String file =
                """
                project:
                  name: uc
                  security_class: %s
                  upstream: "file://%s"
                image:
                  from: ubuntu:24.04
                """
                                .formatted(securityClass, upstream)
                        + ownBuilds;
        final Path person = dir.resolve("person");
        final Process keygen =
                new ProcessBuilder(
                                "ssh-keygen",
                                "-q",
                                "-t",
                                "ed25519",
                                "-N",
                                "",
                                "-f",
                                person.toString())
                        .start();
        assertThat(keygen.waitFor()).as("the fixture creates its own certifier's key").isZero();
        final String[] key = Files.readString(dir.resolve("person.pub")).strip().split(" ");
        final Path projectFile =
                PlacedFixture.place(
                        context, "uc", file, PlacedFixture.key("alice", key[0] + " " + key[1]));
        final Path hostFiles = Files.createDirectory(dir.resolve("hosted"));
        final OrganizationProjects projects =
                new OrganizationProjects(
                        context.paths().projects().organizationProjects(), hostFiles);
        final var document = new java.util.LinkedHashMap<String, Object>();
        document.put("project", "uc");
        document.put("revision", "host-revision");
        document.put("address", "https://forge.example/uc.git");
        document.put(
                "signing_keys",
                List.of(
                        java.util.Map.of(
                                "login", "alice",
                                "role", "member",
                                "key", key[0] + " " + key[1],
                                "valid_from", "2000-01-01",
                                "valid_until", "2999-01-01")));
        document.put("host", "build");
        if (hostBuilds) {
            document.put(
                    "builds",
                    java.util.Map.of(
                            "adapter", "host-forge",
                            "address", "https://forge.example/",
                            "credential", "host-builds",
                            "api", "https://forge.example/api/v1",
                            "logs", "all"));
        }
        Files.writeString(
                hostFiles.resolve("uc.json"), org.fuin.porelo.contracts.base.Json.write(document));
        final Path hostHelper = dir.resolve("host-person");
        if (onHost) {
            Files.writeString(hostHelper, "");
            HostKinds.record(context.paths().hostDirectory(), "host");
        }
        final Path readers =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        for (final String forge : List.of("host-forge", "project-forge")) {
            final Path reader =
                    Files.writeString(
                            org.fuin.porelo.testing.Adapters.file(readers, forge),
                            "#!/bin/sh\nexit 0\n");
            reader.toFile().setExecutable(true);
        }
        final Path called = dir.resolve("builds-called");
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        final Path recorder = dir.resolve("recording-porelo");
        Files.writeString(
                recorder,
                """
                #!/bin/sh
                if [ "$1" = task ] && [ "$2" = watch-builds ]; then
                  called=%s
                  printf '%%s\\n' "$@" > "$called.staged"
                  mv -- "$called.staged" "$called"
                  exit 0
                fi
                exec %s "$@"
                """
                        .formatted(shellArgument(called.toString()), shellArgument(ownPorelo)));
        recorder.toFile().setExecutable(true);
        final Path socket = dir.resolve("person.sock");
        try (TestSshAgent agents = new TestSshAgent()) {
            agents.start(socket);
            final ProcessBuilder add = new ProcessBuilder("ssh-add", "-q", person.toString());
            add.environment().put("SSH_AUTH_SOCK", socket.toString());
            assertThat(add.start().waitFor())
                    .as("the fixture's agent holds its certifier")
                    .isZero();
            assertThat(context.openerAsking(false, new PrintWriter(err)))
                    .as("the fixture unlocks only its own vault")
                    .isPresent();
            System.setProperty(PoreloBinary.NAMED, recorder.toString());
            final java.util.concurrent.atomic.AtomicBoolean started =
                    new java.util.concurrent.atomic.AtomicBoolean();
            final LaunchRequest launchRequest =
                    LaunchRequest.builder()
                            .task("shell")
                            .projectFile(projectFile)
                            .agentName(null)
                            .providerName(null)
                            .credentialType(null)
                            .tokenHours(8)
                            .upstream(null)
                            .noGate(noGate)
                            .dryRun(false)
                            .clearance("deny")
                            .keep(true)
                            .minutes(60)
                            .repository("uc")
                            .build();
            final int code =
                    new TaskLaunch(
                                    context,
                                    launchRequest,
                                    new StartSteps(step -> {}),
                                    HostKinds.reading(context, hostHelper),
                                    socket,
                                    projects,
                                    context::agents,
                                    LaunchOptions.builder(launchRequest).centralUpToDate().build())
                            .launch(
                                    new PrintedNotices(
                                            new PrintWriter(out, true), new PrintWriter(err, true)),
                                    running -> {
                                        started.set(true);
                                        return 0;
                                    })
                            .exitCode();
            assertThat(code).as("the task must reach its helpers: %s", err).isZero();
            assertThat(started)
                    .as("missing build information must not prevent the task from starting")
                    .isTrue();
            // The launch records each helper it started before it returns; only then is the
            // helper's own record of its arguments worth waiting for.
            final boolean watching =
                    TaskHelpers.readFrom(shellState(context)).helpers().stream()
                            .anyMatch(helper -> helper.command().contains("watch-builds"));
            for (int attempt = 0; watching && attempt < 250 && !Files.exists(called); attempt++) {
                Thread.sleep(20);
            }
            return watching ? Files.readAllLines(called) : List.of();
        } finally {
            TaskLifecycle.stopHelpers(shellState(context));
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
        }
    }

    /**
     * Runs the CLI, naming the repository for a task start that did not name one itself.
     *
     * <p>Every project here is the one-repository project called {@code uc}, and starting a task
     * always names a repository - there is no default, not even then. Added by the helper rather
     * than by thirty call sites, each of which is about something else; the requirement itself is
     * measured by {@link #startingATaskWithoutNamingARepositoryIsRefused}.
     */
    /** Supplies the id and sidecar a real start left for the old abbreviated runtime rows. */
    void recordedTasks(PoreloContext context) {
        final String rows = ((StoppingCommandRunner) runner).listedTasks();
        if (rows.isBlank()) return;
        final List<String> complete = new ArrayList<>();
        for (String row : rows.lines().toList()) {
            final String[] original = row.split("\t", -1);
            if (!org.fuin.porelo.core.project.ContainerName.isTask(original[0])) {
                complete.add(row);
                continue;
            }
            final String[] fields = java.util.Arrays.copyOf(original, Math.max(9, original.length));
            java.util.Arrays.fill(fields, original.length, fields.length, "");
            if (fields[8].isEmpty())
                fields[8] =
                        java.util.Objects.requireNonNullElse(
                                context.recordedId(fields[0]), "0123456789abcdef");
            if (!fields[4].isEmpty()
                    && !Files.exists(
                            context.paths()
                                    .tasks()
                                    .taskRecord(fields[0])
                                    .resolve("sidecar.json"))) {
                try {
                    LegacyTaskFixture.record(context, fields[0], fields[4], fields[8]);
                } catch (IOException ex) {
                    throw new java.io.UncheckedIOException(ex);
                }
            }
            if (!fields[4].isEmpty()) {
                served(context, fields[0]);
            }
            if (fields[1].startsWith("Exited")) {
                // Brought back, it has a process again.
                runner.answeringOtherwise("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
            }
            complete.add(String.join("\t", fields));
        }
        runner.answering("ps", String.join("\n", complete) + "\n");
    }

    /** Records the resolver and proxy every start gives a task, where its record names none. */
    static void served(final PoreloContext context, final String container) {
        final Path state = context.paths().tasks().containerState(container);
        final Path durable = context.paths().tasks().taskRecord(container);
        try {
            for (final Path record : List.of(durable, state)) {
                if (Files.isDirectory(record)
                        && TaskHelpers.readFrom(record).helpers().stream()
                                .noneMatch(helper -> "egress".equals(helper.name()))) {
                    LegacyTaskFixture.resolverAndProxy(state, record);
                }
            }
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** What a test sets on the start command before it runs; nothing by default. */
    java.util.function.Consumer<TaskRunCommand> startSet = start -> {};

    /** What the message filter says of a given file, where a test sets it; accepts everything. */
    GivenScreen.Filter givenFilter = (peer, text) -> java.util.Optional.empty();

    int execute(PoreloContext context, String... args) {
        if (args.length > 1 && args[0].equals("task") && args[1].equals("start"))
            recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        ((TaskRunCommand)
                        cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand())
                .refusingTo(refusedWith::add)
                .screeningGivenBy(givenFilter);
        ((TaskRunCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("start")
                                        .getCommand())
                        .hosts =
                hostPeople;
        startSet.accept(
                (TaskRunCommand)
                        cmd.getSubcommands()
                                .get("task")
                                .getSubcommands()
                                .get("start")
                                .getCommand());
        final RunPlace checked = checkedPlace;
        if (checked != null) {
            // The forge's reading of a place is measured by the check's own tests.
            ((TaskRunCommand)
                            cmd.getSubcommands()
                                    .get("task")
                                    .getSubcommands()
                                    .get("start")
                                    .getCommand())
                    .placedBy(
                            (c,
                                    file,
                                    task,
                                    repository,
                                    asked,
                                    credentials,
                                    clearance,
                                    place,
                                    branch,
                                    recorded) -> new StartParts(asked, checked.parts(), checked));
        }
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new java.util.ArrayList<>(List.of(args));
        if (all.size() > 1
                && "task".equals(all.get(0))
                && "start".equals(all.get(1))
                && !all.contains("--repository")
                && !all.contains("-r")
                // A task that reads every repository names none.
                && !all.contains("--all-repositories")) {
            all.add("--repository");
            all.add("uc");
        }
        // Named 'shell' unless a test names it: an unnamed start takes its repository's name, which
        // is measured on its own below, and every other test here is about something else.
        if (all.size() > 1
                && "task".equals(all.get(0))
                && "start".equals(all.get(1))
                && (all.size() == 2 || all.get(2).startsWith("-"))) {
            all.add(2, "shell");
        }
        return cmd.execute(all.toArray(new String[0]));
    }

    /**
     * Runs {@code task start} on the task {@code shell} of {@code uc}, as a person at a terminal or
     * as a script, which the test says since it has no terminal.
     */
    int startAt(PoreloContext context, boolean terminal, String... args) {
        recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final TaskRunCommand start =
                (TaskRunCommand)
                        cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand();
        start.terminal = () -> terminal;
        start.uncertifiedAsker = uncertifiedAnswer;
        start.hosts = hostPeople;
        final List<String> all =
                new ArrayList<>(List.of("task", "start", "shell", "--repository", "uc"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    /** What the person answers about a start without a certificate on a host in test mode. */
    Offer.Asker uncertifiedAnswer = Offer.Asker.NOBODY;

    boolean firstStartDetected;

    /** The checkout's origin, or {@code null} for a checkout that has none. */
    @org.jspecify.annotations.Nullable StartPlaces firstStartPlaces;

    @org.jspecify.annotations.Nullable
    String firstStartOrigin = "https://forge.example/acme/shop.git";

    final List<String> firstStartAsked = new ArrayList<>();

    /** What the start asked about proposing a repository's tools, and what the person answers. */
    final List<String> proposalAsked = new ArrayList<>();

    @org.jspecify.annotations.Nullable String proposalAnswer;

    /** What the start asked about a task already there, and what the person answers. */
    final List<String> taskAsked = new ArrayList<>();

    @org.jspecify.annotations.Nullable String taskAnswer;

    /** The proxy settings each lookup a first start made was given. */
    final List<java.util.Map<String, String>> firstStartLookedUp = new ArrayList<>();

    static final String PROXY = "http://someone:not-a-real-one@proxy.example:3128";

    /** Runs {@code task start} with no project named, standing in a checkout with a plugin. */
    int firstStartAt(
            PoreloContext context, Path checkout, boolean terminal, String answer, String... args)
            throws IOException {
        recordedTasks(context);
        runner.answering("--show-toplevel", checkout.toString());
        if (firstStartOrigin == null) {
            runner.failing("get-url origin", 2, "error: No such remote 'origin'");
        } else {
            runner.answering("get-url origin", firstStartOrigin);
        }
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.writeString(
                plugin, "#!/bin/sh\nprintf '" + EcosystemFixture.describe("maven") + "'\n");
        plugin.toFile().setExecutable(true);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final TaskRunCommand start =
                (TaskRunCommand)
                        cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand();
        start.terminal = () -> terminal;
        start.standing = checkout;
        if (firstStartPlaces != null) {
            start.placedBy(firstStartPlaces);
        }
        start.firstStartAsker =
                question -> {
                    firstStartAsked.add(question);
                    return answer;
                };
        start.taskAsker =
                question -> {
                    taskAsked.add(question);
                    return taskAnswer;
                };
        start.proposalAsker =
                question -> {
                    proposalAsked.add(question);
                    return proposalAnswer;
                };
        start.detector =
                new EcosystemDetector() {
                    @Override
                    public org.fuin.porelo.ecosystem.api.Detection detect(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    described,
                            final Path directory,
                            final Path home) {
                        firstStartDetected = true;
                        return new org.fuin.porelo.ecosystem.api.Detection(
                                new org.fuin.porelo.ecosystem.api.ProjectKind("test", "Test"),
                                List.of(
                                        new org.fuin.porelo.ecosystem.api.Finding(
                                                org.fuin.porelo.ecosystem.api.Finding.Part.TOOLS,
                                                "package.maven",
                                                "",
                                                "pom.xml",
                                                1,
                                                org.fuin.porelo.ecosystem.api.Finding.Origin
                                                        .CHECKOUT,
                                                false,
                                                "")),
                                List.of(),
                                List.of());
                    }

                    @Override
                    public java.util.Optional<org.fuin.porelo.ecosystem.api.Resolution> resolve(
                            final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description
                                    described,
                            final Path directory,
                            final Path home,
                            final List<org.fuin.porelo.ecosystem.api.Finding> detected,
                            final List<org.fuin.porelo.ecosystem.api.Tool> tools,
                            final java.util.Map<String, String> proxies) {
                        firstStartLookedUp.add(proxies);
                        return java.util.Optional.of(
                                new org.fuin.porelo.ecosystem.api.Resolution(
                                        List.of(
                                                new org.fuin.porelo.ecosystem.api.Finding(
                                                        org.fuin.porelo.ecosystem.api.Finding.Part
                                                                .TOOLS,
                                                        "run.maven",
                                                        "RUN echo fetched-maven",
                                                        "pom.xml",
                                                        1,
                                                        org.fuin.porelo.ecosystem.api.Finding.Origin
                                                                .CHECKOUT,
                                                        false,
                                                        ""),
                                                new org.fuin.porelo.ecosystem.api.Finding(
                                                        org.fuin.porelo.ecosystem.api.Finding.Part
                                                                .RULES,
                                                        "host.repo.example.org",
                                                        "yes",
                                                        "pom.xml",
                                                        1,
                                                        org.fuin.porelo.ecosystem.api.Finding.Origin
                                                                .YOURS,
                                                        false,
                                                        "")),
                                        List.of()));
                    }
                };
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    /** A row of 'podman ps' for a task of 'default' a current start made, named as it names it. */
    static String encodedShopTask(final String task, final String status) {
        return "porelo-default_"
                + task
                + "\t"
                + status
                + "\t1700000000\t1700000100\tdefault\tguarded\t"
                + task
                + "\t\t0123456789abcdef\t"
                + task
                + "\n";
    }

    static final String PASSWORD_MARK = "marker-not-a-secret";

    /** Fails when the mark is in a file, a name, a command, its environment or what was said. */
    void nowhereTheMark(final Path dir) throws IOException {
        assertThat(out.toString() + err).as("what was said").doesNotContain(PASSWORD_MARK);
        for (final org.fuin.porelo.core.process.Command each : runner.invocations()) {
            assertThat(each.arguments() + " " + each.environment())
                    .as("a command")
                    .doesNotContain(PASSWORD_MARK);
        }
        try (var files = Files.walk(dir)) {
            for (final Path file : files.toList()) {
                assertThat(file.toString()).as("a name").doesNotContain(PASSWORD_MARK);
                if (Files.isRegularFile(file)) {
                    assertThat(
                                    new String(
                                            Files.readAllBytes(file),
                                            java.nio.charset.StandardCharsets.ISO_8859_1))
                            .as("%s", file)
                            .doesNotContain(PASSWORD_MARK);
                }
            }
        }
    }

    /** The task a first start in 'shop' made, as podman lists it. */
    static final String SHOP_TASK =
            "porelo-default-shop\tExited (0)\t1700000000\t1700000100\tdefault\tguarded"
                    + "\tshop\t\t0123456789abcdef\n";

    /** Adds the checkout to 'default' as 'shop', its proposal never answered. */
    DefaultProject.Entry shopInDefault(final Path dir, final Path checkout) throws Exception {
        return new DefaultProject(context(dir, true))
                .add(
                        checkout.toString(),
                        "shop",
                        checkout.toString(),
                        String.valueOf(firstStartOrigin));
    }

    DefaultProject.Proposal shopsProposal(final Path dir) throws IOException {
        final DefaultProject defaults = new DefaultProject(context(dir, true));
        return DefaultNamed.proposal(
                context(dir, true),
                defaults.entries().stream()
                        .filter(each -> each.name().equals("shop"))
                        .findFirst()
                        .orElseThrow());
    }

    /**
     * Starts in 'default' on 'shop', a checkout whose origin the organization's 'acme' names as
     * 'storefront'; 'notes' is in 'default' too and named by nobody.
     */
    PoreloContext startInDefaultNamedByTheOrganization(
            final Path dir, final boolean terminal, final String answer) throws IOException {
        final PoreloContext context = context(dir, true);
        final Path checkout = Files.createDirectories(dir.resolve("shop")).toRealPath();
        PlacedFixture.place(
                context,
                "acme",
                "project:\n  name: acme\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\n"
                        + "repositories:\n  storefront:\n    upstream: \""
                        + firstStartOrigin
                        + "\"\n");
        final DefaultProject fallback = new DefaultProject(context);
        try {
            fallback.add(
                    checkout.toString(),
                    "shop",
                    checkout.toString(),
                    java.util.Objects.requireNonNull(firstStartOrigin));
            fallback.add("https://forge.example/someone/notes.git", "notes", "");
        } catch (DefaultProject.Refused ex) {
            throw new IllegalStateException(ex);
        }
        firstStartAt(
                context,
                checkout,
                terminal,
                answer,
                "-p",
                "default",
                "-r",
                "shop",
                "--attach",
                "shell",
                "--detach");
        return context;
    }

    @org.junit.jupiter.api.extension.RegisterExtension
    final TestSshAgent personsAgent = new TestSshAgent();

    static List<String> inDefault(final PoreloContext context) {
        return new DefaultProject(context)
                .entries().stream().map(DefaultProject.Entry::name).toList();
    }

    static final String APPROVED =
            """
            project:
              name: "strangers"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            egress:
              domains:
                - "approved.example"
            repositories:
              shop:
                upstream: "https://forge.example/acme/shop.git"
            """;

    static final String RUNNING_SHELL =
            "porelo-uc-shell\tUp 4 minutes\t1700000000\t0\tuc\tguarded\tuc\t\n";

    static final String SESSIONS =
            """
            session:
              supports_resume: true
              resume_flag: "--resume"
              session_id:
                record: { stub: session }
                key: id
                directory: ".porelo-stub-sessions"
                suffix: ".session"
            """;

    static final String MCP_MINUTES =
            """
            mcp:
              methods: ["Start"]
              agents:
                other:
              minutes: 45
            """;

    /** Starts the up task's agent again in a project whose file holds mcp, with these options. */
    String runAgainWithMcpFile(Path dir, String... options) throws IOException {
        final PoreloContext context = endedRunContext(dir, true);
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL + MCP_MINUTES);
        final java.util.List<String> args =
                new java.util.ArrayList<>(java.util.List.of("-p", project, "--detach"));
        args.addAll(java.util.List.of(options));

        final int code =
                withEchoingPodman(dir, () -> startAt(context, false, args.toArray(String[]::new)));

        assertThat(code).as("said: %s", err).isZero();
        return out.toString();
    }

    static boolean calledOff(final PoreloContext context) {
        try {
            return new TaskReservations(context)
                    .callOffStart("porelo-uc-shell")
                    .orElseThrow()
                    .calledOff();
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * Has another start bring the stopped task up and run its agent, once this one reserved it.
     *
     * @return One element once that happened.
     */
    List<String> broughtUpMeanwhile(final PoreloContext context) {
        return broughtUpMeanwhile(context, command -> command.startsWith("ssh -V"));
    }

    List<String> broughtUpMeanwhile(
            final PoreloContext context, final java.util.function.Predicate<String> when) {
        final List<String> listed = new ArrayList<>();
        beforeEachCommand =
                command -> {
                    // Asked once the task is reserved: the other start let go of it before.
                    if (listed.isEmpty() && when.test(command.describe())) {
                        listed.add(command.describe());
                        try {
                            existing(RUNNING_SHELL);
                            recordedTasks(context);
                            waitedOn(shellState(context));
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                        runner.answering(
                                " top ", NO_AGENT_RUNS + "/usr/local/bin/preview -p the first\n");
                    }
                };
        return listed;
    }

    /** Leaves a file the task's last run hands back in its box, not taken yet. */
    static Path handedBack(final PoreloContext context) throws IOException {
        final var result = new org.fuin.porelo.app.taskstate.TaskResult(context.paths());
        result.prepare("porelo-uc-shell", "out.txt");
        final Path box = result.box("porelo-uc-shell");
        Files.writeString(box.resolve("out.txt"), "the last run's answer");
        return box;
    }

    /** Makes keeping the task's file fail, as a full disk does: its copy cannot be written. */
    static void keepingFails(final Path box) throws IOException {
        Files.createDirectories(box.resolveSibling("taken.new").resolve("in-the-way"));
    }

    /** Records a run of the task that a live process waits on. */
    static void waitedOn(final Path state) throws IOException {
        final ProcessHandle parent =
                ProcessHandle.current()
                        .parent()
                        .orElseThrow(() -> new IllegalStateException("a parent"));
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new RunLimit.Waiter(
                        parent.pid(),
                        org.fuin.porelo.wire.ProcessStart.ticks(parent.pid()).orElse(null)));
    }

    /** What a person who gets no agent is told while the task's file is not kept. */
    static final String ONLY_A_SHELL =
            "The result of the last run of porelo-uc-shell could not be saved, so this is only a"
                    + " shell: ";

    /** Where a shell finds that file, and what to do. */
    static final String FETCH_IT =
            ". The file is /run/porelo/result/out.txt. Fix that, then leave and attach again.";

    static void unsettled(final PoreloContext context) throws IOException {
        new TaskRunRecords(context)
                .started(
                        "porelo-uc-shell",
                        "uc",
                        null,
                        java.util.Map.of(),
                        "preview",
                        null,
                        "default");
        RunLimit.started(
                context.paths().tasks().containerState("porelo-uc-shell"),
                30,
                java.time.Instant.now().minusSeconds(60),
                GONE_WAITER,
                new RunLimit.Run("aaaa", MachineBoot.current(), true));
    }

    /** A start of the task with a prompt, as the command line or the daemon makes one. */
    static TaskLaunch rerunLaunch(PoreloContext context, Path dir) {
        return rerunLaunch(context, dir, "go on");
    }

    static TaskLaunch rerunLaunch(
            PoreloContext context, Path dir, @org.jspecify.annotations.Nullable String prompt) {
        return new TaskLaunch(context, rerunRequest(dir, prompt));
    }

    static LaunchRequest rerunRequest(Path dir, @org.jspecify.annotations.Nullable String prompt) {
        return LaunchRequest.builder()
                .task("shell")
                .projectFile(dir.resolve("project.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(true)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                .prompt(prompt)
                .minutes(1)
                .repository("uc")
                .build();
    }

    /**
     * A machine with the preview agent and its unattended task, whose log ends with its agent's end
     * line, quiet for two minutes or written just now.
     */
    PoreloContext endedRunContext(Path dir, boolean quiet) throws IOException {
        return endedRunContext(dir, quiet, "");
    }

    PoreloContext endedRunContext(Path dir, boolean quiet, String declared) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview", declared);
        recordSubagents(context, "preview", 0);
        final Path log =
                Files.writeString(
                        context.paths()
                                .tasks()
                                .containerState("porelo-uc-shell")
                                .resolve("task.log"),
                        "ended\n");
        if (quiet) {
            Files.setLastModifiedTime(
                    log,
                    java.nio.file.attribute.FileTime.from(
                            java.time.Instant.now().minusSeconds(120)));
        }
        runner.answering(" top ", NO_AGENT_RUNS);
        return context;
    }

    /** The processes of a task's container in which no agent runs, as podman's table lists them. */
    static final String NO_AGENT_RUNS =
            "COMMAND\n"
                    + "/run/podman-init -- sleep infinity\n"
                    + "sleep infinity\n"
                    + "tmux new-session -A -s porelo\n"
                    + "/bin/bash\n";

    static java.util.Map<String, Object> workRecord(PoreloContext context) throws IOException {
        return new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst();
    }

    /** Runs the up task's agent again, with a client that ends at once. */
    int runAgain(PoreloContext context, Path dir) throws IOException {
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);
        return withEchoingPodman(
                dir, () -> startAt(context, false, "-p", project, "--detach", "--prompt", "go on"));
    }

    /** A waiter that is gone: no process has this pid. */
    static final RunLimit.Waiter GONE_WAITER = new RunLimit.Waiter(Integer.MAX_VALUE, 1L);

    /** Starts the up task with a prompt and finds it refused as running, with nothing run. */
    void assertRefusedAsRunning(PoreloContext context, Path dir, String log) throws IOException {
        assertThat(RunEndedReading.works(context, "porelo-uc-shell"))
                .as("a window is told what the start would say")
                .isTrue();
        existing(RUNNING_SHELL);
        final String project = projectFile(dir, MINIMAL);

        final int code =
                withEchoingPodman(
                        dir,
                        () ->
                                startAt(
                                        context,
                                        false,
                                        "-p",
                                        project,
                                        "--detach",
                                        "--prompt",
                                        "read the refusal"));

        assertThat(code).as("said: %s", err).isEqualTo(65);
        assertThat(err.toString()).contains("porelo-uc-shell is already running");
        assertThat(taskLog(context)).as("nothing was run").isEqualTo(log);
    }

    /** Runs a start with a podman that writes what it was asked to run into the task's log. */
    static int withEchoingPodman(Path dir, java.util.function.IntSupplier start)
            throws IOException {
        return withPodman(dir, "echo \"$@\"", start);
    }

    static int withPodman(Path dir, String script, java.util.function.IntSupplier start)
            throws IOException {
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\n" + script + "\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return start.getAsInt();
        } finally {
            if (standIn == null) {
                System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            } else {
                System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            }
        }
    }

    PoreloContext twoAgentsOneSignedIn(Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.provider(context, "beta", "spoken");
        AgentChoiceTest.installed(context, "first", AgentChoiceTest.NOT_SIGNED_IN);
        AgentChoiceTest.installed(context, "second", AgentChoiceTest.SIGNED_IN_BETA);
        return context;
    }

    /**
     * Writes a project file and records where it is, then answers its NAME.
     *
     * <p>Commands take a project name now, and a name resolves through what this machine knows: the
     * judged clone of a placed project, then where a task last read one. A fixture that only wrote
     * a file into a temporary directory would be a project this machine has never heard of - which
     * is exactly what the refusal is for, and not what these tests are about.
     */
    String projectFile(Path dir, String content) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, content);
        // Read out of the text rather than through the reader: one of these fixtures is a file the
        // reader refuses on purpose, and it still has to be a project this machine can name.
        final java.util.regex.Matcher named =
                java.util.regex.Pattern.compile("(?m)^\\s+name:\\s*\"?([a-z0-9-]+)\"?")
                        .matcher(content);
        final String name = named.find() ? named.group(1) : "uc";
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(name), file.toAbsolutePath() + "\n");
        return name;
    }

    static final String WITH_PARAMETERS =
            MINIMAL
                    + """
                    parameters:
                      type:
                        values: [feature, bugfix]
                        default: feature
                      ticket:
                        pattern: "[A-Z]+-[0-9]+"
                        env: "TASK_TICKET"
                      label:
                        required: false
                    """;

    static final String WITH_LIST =
            MINIMAL
                    + """
                    parameters:
                      CUSTOMER:
                        list: true
                    """;

    static final String WITH_BRANCH =
            WITH_PARAMETERS
                    + """
                    branch:
                      template: "{type}/porelo/{task}"
                      pattern: "^(feature|bugfix)/porelo/[a-z0-9-]+$"
                    """;

    void recordWhenSettled(final PoreloContext context, final String recorded) throws IOException {
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState("porelo-uc-shell"));
        Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":11,\"agent\":\"preview\",\"mode\":\"agent\",\"whenSettled\":\""
                        + recorded
                        + "\"}");
    }

    void recordSubagents(PoreloContext context, String agent, int subagents) throws IOException {
        recordSubagents(
                context.paths().tasks().containerState("porelo-uc-shell"), agent, subagents);
    }

    static void recordSubagents(Path directory, String agent, int subagents) throws IOException {
        recordSubagents(directory, agent, subagents, org.fuin.porelo.wire.TaskMode.UNATTENDED);
    }

    static void recordSubagents(
            Path directory, String agent, int subagents, org.fuin.porelo.wire.TaskMode mode)
            throws IOException {
        final Path state = Files.createDirectories(directory);
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        agent,
                        mode,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        subagents)
                .writeTo(state);
    }

    /**
     * A machine with the preview agent installed, taking no brokered credential and able to bound
     * its subagents, and its hooks registered.
     */
    PoreloContext countingContext(Path dir) throws IOException {
        return countingContext(dir, "");
    }

    PoreloContext countingContext(Path dir, String more) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview", "subagents: count\n" + more);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        final String declared = Files.readString(definition);
        Files.writeString(
                definition,
                declared.substring(0, declared.indexOf("provider:"))
                        + declared.substring(declared.indexOf("subagents:")));
        hookBinaries(dir);
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        return context;
    }

    /** An image of one digest, as a project's line copies from it. */
    static final String COPIED_IMAGE = "registry.test/tool@sha256:" + "0123456789abcdef".repeat(4);

    /** A start at a pull request, its run's start told through the hook given. */
    int launchAtPullRequest(
            final PoreloContext context,
            final Path dir,
            final TaskLaunch.RunStarts starts,
            final List<String> order)
            throws IOException {
        return launchAtPullRequest(context, dir, TaskParts.ownWork(), starts, order, () -> {});
    }

    /**
     * A start in a role at a pull request, its run's start told through the hook given and its
     * agent's run through the other.
     */
    int launchAtPullRequest(
            final PoreloContext context,
            final Path dir,
            final TaskParts role,
            final TaskLaunch.RunStarts starts,
            final List<String> order,
            final Runnable agentRuns)
            throws IOException {
        projectFile(dir, MINIMAL);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            final LaunchRequest launchRequest =
                    LaunchRequest.builder()
                            .task("shell")
                            .projectFile(dir.resolve("project.yml"))
                            .agentName("preview")
                            .providerName(null)
                            .credentialType(null)
                            .tokenHours(8)
                            .upstream(null)
                            .noGate(false)
                            .dryRun(false)
                            .clearance("deny")
                            .keep(false)
                            .minutes(60)
                            .repository("uc")
                            .build();
            return new TaskLaunch(
                            context,
                            launchRequest,
                            new StartSteps(step -> {}),
                            LaunchOptions.builder(launchRequest)
                                    .at(
                                            new StartParts(
                                                    TaskParts.Asked.nothing(),
                                                    role,
                                                    RunPlace.atPullRequest(
                                                            role,
                                                            "shell",
                                                            "https://review.stub.invalid/uc/uc/pull/7")))
                                    .startingRuns(starts)
                                    .build())
                    .launch(
                            new PrintedNotices(
                                    new PrintWriter(out, true), new PrintWriter(err, true)),
                            running -> {
                                order.add("agent");
                                agentRuns.run();
                                return running.cleanUp().applyAsInt(0);
                            })
                    .exitCode();
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    /**
     * {@link #MINIMAL} as an offline project: nothing connects out for it, so a start that names an
     * upstream opens no gate.
     */
    static final String OFFLINE =
            """
            project:
              name: "uc"
              security_class: "offline"
            image:
              from: "ubuntu:24.04"
            """;

    /** A start straight through the launch, handed over to {@code after} once it is up. */
    int launchHandingOver(
            final PoreloContext context,
            final Path dir,
            final String project,
            final @org.jspecify.annotations.Nullable String upstream,
            final boolean noGate,
            final org.fuin.porelo.wire.TaskMode mode,
            final TaskLaunch.AfterStart after)
            throws IOException {
        return launchEnded(context, dir, project, upstream, noGate, mode, after).exitCode();
    }

    /** A start straight through the launch, and how it ended as a value. */
    StartResult launchEnded(
            final PoreloContext context,
            final Path dir,
            final String project,
            final @org.jspecify.annotations.Nullable String upstream,
            final boolean noGate,
            final org.fuin.porelo.wire.TaskMode mode,
            final TaskLaunch.AfterStart after)
            throws IOException {
        projectFile(dir, project);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            return new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(dir.resolve("project.yml"))
                                    .agentName("preview")
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(upstream)
                                    .noGate(noGate)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(false)
                                    .mode(mode)
                                    .minutes(60)
                                    .repository("uc")
                                    .build())
                    .launch(
                            new PrintedNotices(
                                    new PrintWriter(out, true), new PrintWriter(err, true)),
                            after);
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    /** What a shell start of the counting context says on its output once its container is up. */
    static final String SHELL_STARTED =
            """
            agent preview, named with --agent
            task           shell
            project        uc
            repository     uc (the project's own)
            security class guarded
            base image     ubuntu:24.04  (from the project's image (uc))
            task image     porelo/uc
            subagents      none
            agent     preview\s
            reachable      agent.example.com          agent preview
                           raw.githubusercontent.com  refused on purpose by agent preview
                           ports 80 and 443; everything else is NXDOMAIN
            policy    <dir>/run/porelo/porelo-uc_shell/ruleset.nft
            resolver  <dir>/run/porelo/porelo-uc_shell/resolver.log (1 domains)
            sidecar   <dir>/run/porelo/porelo-uc_shell/sidecar.json
            image     porelo/uc
            limits    8g memory, 4 cpus, 2048 processes, files handed in up to 64 MiB
            container porelo-uc_shell
            started   yes

            """;

    /**
     * Agents whose {@code close} fails once the hand-over has returned, over the agent directories
     * given.
     */
    static java.util.function.Supplier<org.fuin.porelo.agent.api.InstalledAgents>
            agentsFailingToCloseAfter(
                    final PoreloContext context,
                    final java.util.List<Path> directories,
                    final java.util.concurrent.atomic.AtomicBoolean handedOver) {
        return () ->
                new org.fuin.porelo.agent.api.InstalledAgents(
                        new org.fuin.porelo.agent.api.AgentDirectory(directories),
                        context.paths().xdg().runtime(),
                        context.limits()) {
                    @Override
                    public void close() {
                        super.close();
                        if (handedOver.get()) {
                            throw new IllegalStateException("marker close");
                        }
                    }
                };
    }

    /** A shell start through the launch whose agents come from {@code agents}, on one stream. */
    String saidOnOneStream(
            final PoreloContext context,
            final Path dir,
            final TaskLaunch.AfterStart after,
            final java.util.function.Supplier<org.fuin.porelo.agent.api.InstalledAgents> agents)
            throws IOException {
        final StringWriter both = new StringWriter();
        final PrintWriter writer = new PrintWriter(both, true);
        final StartResult result = shellStart(context, dir, after, agents, writer, writer);
        return (both + "exit " + result.exitCode() + "\n").replace(dir.toString(), "<dir>");
    }

    /** A shell start through the launch, its agents from {@code agents}, and how it ended. */
    StartResult shellStart(
            final PoreloContext context,
            final Path dir,
            final TaskLaunch.AfterStart after,
            final java.util.function.Supplier<org.fuin.porelo.agent.api.InstalledAgents> agents,
            final PrintWriter outWriter,
            final PrintWriter errWriter)
            throws IOException {
        projectFile(dir, MINIMAL);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        try {
            return new TaskLaunch(
                            context,
                            LaunchRequest.builder()
                                    .task("shell")
                                    .projectFile(dir.resolve("project.yml"))
                                    .agentName("preview")
                                    .providerName(null)
                                    .credentialType(null)
                                    .tokenHours(8)
                                    .upstream(null)
                                    .noGate(true)
                                    .dryRun(false)
                                    .clearance("deny")
                                    .keep(false)
                                    .mode(org.fuin.porelo.wire.TaskMode.SHELL)
                                    .minutes(60)
                                    .repository("uc")
                                    .build(),
                            new StartSteps(step -> {}),
                            new HostPerson(context),
                            null,
                            OrganizationProjects.of(context),
                            agents)
                    .launch(new PrintedNotices(outWriter, errWriter), after);
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    /** What a start says on one stream when its hand-over fails with {@code failure}. */
    String saidWhenHandOverFailsWith(final Path dir, final RuntimeException failure)
            throws IOException {
        final PoreloContext context = countingContext(dir);
        // Asked first: the answer below is no process id, and an answer that names none is none.
        runner.answering("{{.State.Pid}}", "0 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        final String said =
                saidOnOneStream(
                        context,
                        dir,
                        running -> {
                            throw failure;
                        });
        return said.substring(said.indexOf("porelo: ", said.indexOf("started   yes")));
    }

    /**
     * Starts a shell task through the launch with its output and its error stream on one writer,
     * and answers what it said there, with the exit code on a last line and the test's folder
     * named.
     */
    String saidOnOneStream(
            final PoreloContext context, final Path dir, final TaskLaunch.AfterStart after)
            throws IOException {
        projectFile(dir, MINIMAL);
        final Path helpers = helperStandIns(dir);
        final String ownPorelo = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, helpers.toString());
        final StringWriter both = new StringWriter();
        final PrintWriter writer = new PrintWriter(both, true);
        try {
            final int code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName("preview")
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(false)
                                            .mode(org.fuin.porelo.wire.TaskMode.SHELL)
                                            .minutes(60)
                                            .repository("uc")
                                            .build())
                            .launch(new PrintedNotices(writer, writer), after)
                            .exitCode();
            return (both + "exit " + code + "\n").replace(dir.toString(), "<dir>");
        } finally {
            System.setProperty(PoreloBinary.NAMED, ownPorelo);
            HelperStandIn.stop(helpers.getParent());
        }
    }

    /** An upstream on this machine, never reached: an offline project's gate refuses any. */
    static String nowhere(final Path dir) {
        return dir.resolve("nowhere.git").toString();
    }

    /**
     * Asserts that why the offline project's gate did not open is said first, and then the line the
     * start stops with: the second points at the first as what to fix.
     */
    void assertGateRefusedThenStartStopped(final String stopped) {
        final List<String> said = err.toString().lines().toList();
        final int notOpened = indexOf(said, "porelo: 'uc' is offline, so it takes no --upstream");
        assertThat(notOpened).as("why the gate did not open: %s", err).isNotNegative();
        assertThat(said).as("why the start stops: %s", err).contains(stopped);
        assertThat(said.indexOf(stopped))
                .as("said after why the gate did not open: %s", err)
                .isGreaterThan(notOpened);
    }

    /**
     * The move of a reviewer's workspace to its pinned head, as the stand-in runtime is told it.
     */
    static final String TO_PINNED = "-B pinned porelo/pinned";

    /**
     * Writes a stand-in runtime that keeps, one line each, what it is asked to run in a container,
     * and refuses the move to a pinned head when told to.
     */
    static Path loggingPodman(final Path dir, final boolean refusingPinned) throws IOException {
        final Path podman = dir.resolve("logging-podman");
        Files.writeString(
                podman,
                "#!/bin/sh\nprintf '%s\\n' \"$*\" >> "
                        + shellArgument(dir.resolve("podman.said").toString())
                        + "\n"
                        + (refusingPinned
                                ? "case \"$*\" in *'" + TO_PINNED + "'*) exit 1;; esac\n"
                                : ""));
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return podman;
    }

    /** What the stand-in runtime was asked to run in a container so far. */
    static List<String> said(final Path dir) {
        try {
            final Path said = dir.resolve("podman.said");
            return Files.isRegularFile(said) ? Files.readAllLines(said) : List.of();
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** Runs a start with the given stand-in runtime in place of the usual one. */
    static <T> T withPodman(final Path podman, final java.util.concurrent.Callable<T> start)
            throws Exception {
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return start.call();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
    }

    /** Whether one line moves the workspace to its pinned head, its fetch first. */
    static boolean fetchesThenStandsAtPinned(final String line) {
        final int fetch = line.indexOf("git fetch -q porelo");
        return fetch >= 0
                && line.contains(TaskWorkspace.MOUNT)
                && line.indexOf("git checkout -q " + TO_PINNED) > fetch;
    }

    /** The command line a task's gate was started with, as its start recorded it. */
    List<String> gateStartedFor(final Path dir, final TaskParts parts) throws Exception {
        final PoreloContext context = countingContext(dir);
        final Path podman = loggingPodman(dir, false);
        final List<String> gate = new ArrayList<>();

        final int code =
                withPodman(
                        podman,
                        () ->
                                launchAtPullRequest(
                                        context,
                                        dir,
                                        parts,
                                        (container, place) -> {},
                                        new ArrayList<>(),
                                        () ->
                                                gate.addAll(
                                                        TaskHelpers.readFrom(
                                                                        context.paths()
                                                                                .tasks()
                                                                                .containerState(
                                                                                        "porelo-uc_shell"))
                                                                .helpers()
                                                                .stream()
                                                                .filter(
                                                                        helper ->
                                                                                helper.name()
                                                                                        .equals(
                                                                                                "gate"))
                                                                .findFirst()
                                                                .orElseThrow()
                                                                .command())));

        assertThat(code).as("started: %s", err).isZero();
        return gate;
    }

    /** A reviewer recorded at a pull request, brought back without a place, resumable here. */
    @org.jspecify.annotations.Nullable
    LaunchExisting reviewerResumed(
            final PoreloContext context,
            final Path dir,
            final Path podman,
            final List<String> order)
            throws Exception {
        final Path state = Files.createDirectories(context.paths().tasks().containerState(RESUMED));
        RunPlace.atPullRequest(
                        org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                java.util.List.of(
                                        org.fuin.porelo.gate.review.Right.REPLY,
                                        org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT)
                .writeTo(state);
        runner.answering("{{.Id}}", "e".repeat(64));
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        return withPodman(
                podman,
                () -> resumedWithoutAPlace(context, dir, (container, place) -> order.add("run")));
    }

    /** The paths under a directory that a start's words name. */
    static List<Path> pathsNamed(final Path dir, final String said) {
        return java.util.regex.Pattern.compile(
                        java.util.regex.Pattern.quote(dir.toString()) + "[^\\s'\",;)]*")
                .matcher(said)
                .results()
                .map(named -> Path.of(named.group()))
                .toList();
    }

    /** Records the credential {@code corp-nexus} beside the agent's own, both in the vault. */
    static void recordsNexus(final PoreloContext context) throws IOException {
        // The credential recorded at the repository's address, its secret bound to the record.
        final var nexus =
                new org.fuin.porelo.core.credential.Credential(
                        "corp-nexus",
                        org.fuin.porelo.core.credential.Credential.Instance.at(
                                "packages", "https://repo.example.org/"),
                        null,
                        NeedCredentials.PERSON,
                        new org.fuin.porelo.core.credential.Credential.Account(null, "builder"),
                        "basic",
                        java.util.Map.of(),
                        java.util.Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), nexus);
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        "preview",
                        new org.fuin.porelo.vault.VaultEntry("test-key", "api-key"),
                        nexus.vaultName(),
                        CredentialSecrets.bind(nexus, PlantedLog.STORED)),
                "test-passphrase".toCharArray());
    }

    /** The token the stand-in for the repository broker gives: no secret, but of its shape. */
    static final String REPOSITORY_TOKEN = "porelo_pt_" + "FAKE".repeat(8);

    /** The container of the task {@code shell} of {@code uc}. */
    static final String MADE = "porelo-uc_shell";

    static final String READ_WITH_A_CREDENTIAL =
            MINIMAL
                    + """
                    tool_repositories:
                      - ecosystem: maven
                        name: corp
                        url: "https://repo.example.org/maven/"
                        credential: corp-nexus
                    """;

    /** An adapter that notes the address of each question and answers what {@code answer} does. */
    static EcosystemDetector notingAddresses(
            final List<String> asked, final java.util.function.UnaryOperator<String> answer) {
        return new EcosystemDetector() {
            @Override
            public org.fuin.porelo.ecosystem.api.Detection detect(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final Path checkout,
                    final Path home) {
                throw new AssertionError("a start with a project file detects nothing");
            }

            @Override
            public List<org.fuin.porelo.ecosystem.api.File> configure(
                    final org.fuin.porelo.ecosystem.api.InstalledEcosystems.Description plugin,
                    final List<org.fuin.porelo.ecosystem.api.Repository> repositories,
                    final org.fuin.porelo.ecosystem.api.Extension extension,
                    final org.fuin.porelo.wire.LimitFactors limits) {
                final String address = repositories.getFirst().url();
                asked.add(address);
                return List.of(
                        new org.fuin.porelo.ecosystem.api.File(
                                ".m2/settings.xml", answer.apply(address), true));
            }
        };
    }

    static void forgetsTheOpenedVault(final PoreloContext context) {
        if (org.fuin.porelo.vault.KernelKeyring.available()) {
            new org.fuin.porelo.vault.KernelKeyring(context.paths().vault().vaultKeyringKey())
                    .forget();
        }
    }

    /** Asserts that nothing holds the port any more, once what held it had its time to end. */
    static void letGo(final int port) throws InterruptedException {
        final long until = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        while (true) {
            try (java.net.ServerSocket free =
                    new java.net.ServerSocket(
                            port, 1, java.net.InetAddress.ofLiteral("127.0.0.1"))) {
                assertThat(free.isBound()).isTrue();
                return;
            } catch (final IOException ex) {
                assertThat(System.nanoTime()).as("port %s is still held", port).isLessThan(until);
                Thread.sleep(50);
            }
        }
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in that comes up, as {@link #broker(Path,
     * boolean, String)} makes it, and whose {@code vault repositories} listens at its port, gives a
     * token and records its pid only when {@code recordsItsPid}; everything else is this build's.
     */
    static Path repositoryBroker(Path helpers, String ownPorelo, boolean recordsItsPid)
            throws IOException {
        final Path program = helpers.resolve("repository-porelo");
        Files.writeString(
                program,
                """
                #!/bin/sh
                if [ "$1" = vault ] && [ "$2" = serve ]; then
                  previous=
                  for argument; do
                    case "$previous" in
                      --token-file) echo stand-in-token > "$argument" ;;
                    esac
                    previous=$argument
                  done
                %4$s
                %1$s
                fi
                if [ "$1" = vault ] && [ "$2" = repositories ]; then
                  previous=
                  for argument; do
                    [ "$previous" = --token-file ] && echo '%5$s' > "$argument"
                    previous=$argument
                  done
                %4$s
                %2$s
                fi
                exec %3$s "$@"
                """
                        .formatted(
                                HelperStandIn.lines(HelperStandIn.registry(helpers), true),
                                HelperStandIn.lines(HelperStandIn.registry(helpers), recordsItsPid),
                                shellArgument(ownPorelo),
                                PortStandIn.lines(),
                                REPOSITORY_TOKEN));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return program;
    }

    /** A context whose preview agent is brokered, its credential in a vault the start opens. */
    PoreloContext brokeredContext(Path dir) throws IOException {
        final PoreloContext context =
                previewContext(dir, true).asking(shown -> "test-passphrase".toCharArray());
        previewAgent(context, "preview");
        Files.writeString(
                context.paths().xdg().data().resolve("providers/preview.yaml"),
                "token_env: { _default: PREVIEW_TOKEN }\n",
                java.nio.file.StandardOpenOption.APPEND);
        ProviderRecords.write(
                context,
                java.util.Map.of(
                        "preview", new org.fuin.porelo.vault.VaultEntry("test-key", "api-key")),
                "test-passphrase".toCharArray());
        return context;
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in that listens at its port, records its pid
     * and blocks, writing its token only when asked to; everything else is this build's.
     */
    static Path broker(Path helpers, boolean givesToken, String ownPorelo) throws IOException {
        return broker(helpers, givesToken, ownPorelo, false);
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in, as {@link #broker(Path, boolean, String)}
     * makes it, that ignores {@code SIGTERM} when {@code stubborn}.
     */
    static Path broker(Path helpers, boolean givesToken, String ownPorelo, boolean stubborn)
            throws IOException {
        return broker(helpers, givesToken, ownPorelo, stubborn, true);
    }

    /**
     * A porelo whose {@code vault serve} is a stand-in, as {@link #broker(Path, boolean, String,
     * boolean)} makes it, that writes its {@code --pid-file} only when {@code recordsItsPid}.
     */
    static Path broker(
            Path helpers,
            boolean givesToken,
            String ownPorelo,
            boolean stubborn,
            boolean recordsItsPid)
            throws IOException {
        final Path program = helpers.resolve("brokering-porelo");
        Files.writeString(
                program,
                """
                #!/bin/sh
                if [ "$1" = vault ] && [ "$2" = serve ]; then
                  previous=
                  for argument; do
                    case "$previous" in
                      --token-file) %s ;;
                    esac
                    previous=$argument
                  done
                %s
                %s
                %s
                fi
                exec %s "$@"
                """
                        .formatted(
                                givesToken ? "echo stand-in-token > \"$argument\"" : ":",
                                PortStandIn.lines(),
                                stubborn ? "trap '' TERM" : "",
                                HelperStandIn.lines(HelperStandIn.registry(helpers), recordsItsPid),
                                shellArgument(ownPorelo)));
        Files.setPosixFilePermissions(
                program, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return program;
    }

    /**
     * Writes a {@code porelo} whose helpers are stand-ins: a watcher that makes its socket, and
     * every helper one that records its pid and blocks until the test stops it.
     */
    static Path helperStandIns(Path dir) throws IOException {
        final Path directory = Files.createDirectories(dir.resolve("helpers"));
        final Path helpers = directory.resolve("porelo");
        Files.writeString(
                helpers,
                "#!/bin/sh\n"
                        + OwnPorelo.watcher(HelperStandIn.registry(directory), true)
                        + HelperStandIn.lines(HelperStandIn.registry(directory), true));
        Files.setPosixFilePermissions(
                helpers, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return helpers;
    }

    static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    /** The place the start's check takes, standing in for this machine's forges; none: theirs. */
    @org.jspecify.annotations.Nullable RunPlace checkedPlace;

    static final String BROUGHT_BACK_AT = "https://forge.example/uc/uc/pull/7";

    /**
     * A stopped task brought back at a place, its own work naming no right and another task's work
     * naming the rights a reader there holds, as the scenario brings back its author.
     */
    int broughtBackAt(final PoreloContext context, final Path dir, final String role)
            throws IOException {
        checkedPlace =
                RunPlace.atPullRequest(
                        "author".equals(role)
                                ? TaskParts.ownWork()
                                : org.fuin.porelo.gate.review.TaskParts.anothersWork(
                                        java.util.List.of(
                                                org.fuin.porelo.gate.review.Right.REPLY,
                                                org.fuin.porelo.gate.review.Right.OPEN_THREADS)),
                        "shell",
                        BROUGHT_BACK_AT);
        runner.answering(
                "ps",
                "porelo-uc-shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        final List<String> arguments =
                new ArrayList<>(List.of("task", "start", "shell", "-p", projectFile(dir, MINIMAL)));
        if (!"author".equals(role)) {
            arguments.addAll(List.of("--right", "reply", "--right", "openThreads"));
        }
        arguments.addAll(List.of("--place", BROUGHT_BACK_AT, "--detach"));
        return execute(context, arguments.toArray(String[]::new));
    }

    /**
     * The container a launch of task shell in project uc names, which a direct launch looks for.
     */
    static final String RESUMED = "porelo-uc_shell";

    /** A stopped task brought back by a start that names no role and no place. */
    @org.jspecify.annotations.Nullable
    LaunchExisting resumedWithoutAPlace(
            final PoreloContext context, final Path dir, final TaskLaunch.RunStarts starts)
            throws IOException {
        return resumedWithoutAPlace(context, dir, MINIMAL, starts);
    }

    @org.jspecify.annotations.Nullable
    LaunchExisting resumedWithoutAPlace(
            final PoreloContext context,
            final Path dir,
            final String project,
            final TaskLaunch.RunStarts starts)
            throws IOException {
        final String id = "e".repeat(64);
        TaskIdentityFixture.running(context.paths(), RESUMED, "uc", "shell", id);
        served(context, RESUMED);
        runner.answering(
                "ps",
                RESUMED
                        + "\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\t"
                        + id
                        + "\tshell\n");
        projectFile(dir, project);
        final LaunchRequest launchRequest =
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(false)
                        .mode(org.fuin.porelo.wire.TaskMode.AGENT)
                        .minutes(60)
                        .build();
        return new TaskLaunch(
                        context,
                        launchRequest,
                        new StartSteps(step -> {}),
                        LaunchOptions.builder(launchRequest).startingRuns(starts).build())
                .startExisting(
                        new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true)),
                        false);
    }

    /** A project file whose conversation is a room on a transport that shows a task's name. */
    String roomProject(final PoreloContext context, final Path dir) throws IOException {
        final char[] passphrase = "test-passphrase".toCharArray();
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, java.util.Map.of(), passphrase.clone());
        context.openerAsking(false, new PrintWriter(new StringWriter()));
        final Path adapters =
                TransportDirectory.of(context.paths().messaging()).locations().getFirst();
        Files.createDirectories(adapters);
        final Path adapter = org.fuin.porelo.testing.Adapters.file(adapters, "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        adapter.toFile().setExecutable(true);
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"display\":true,"
                        + "\"conversations\":true,\"lifecycle\":[\"setup\",\"enroll\",\"retire\"]}");
        runner.answering(
                " setup ", "{\"conversation\":\"!room\",\"reaches\":[\"127.0.0.1:18008\"]}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        runner.answering(" retire ", "{}");
        return projectFile(
                dir,
                MINIMAL
                        + "mail:\n  transports:\n    room: {}\n"
                        + "  peers:\n    reviewer: { address: 'room:', trust: vouched }\n");
    }

    /** Records an unattended task whose start named the conversation plan-1. */
    static void recordInConversation(final Path directory, final String agent) throws IOException {
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        agent,
                        org.fuin.porelo.wire.TaskMode.UNATTENDED,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        "plan-1")
                .writeTo(Files.createDirectories(directory));
    }

    /** Asserts the task was enrolled once, under the given name in the room. */
    void enrolledAs(final String display) {
        assertThat(runner.invocations())
                .as("enrolled in the project's room: %s", err)
                .filteredOn(command -> command.arguments().contains("enroll"))
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.arguments())
                                        .as("under the task's own name")
                                        .containsSubsequence("--display", display));
    }

    static int indexContaining(List<String> lines, String text) {
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).contains(text)) {
                return index;
            }
        }
        return -1;
    }

    /** Runs a start of the stopped task with no prompt, its podman echoing what it is asked. */
    String startedWithoutAPromptThatEchoes(final Path dir, final org.fuin.porelo.wire.TaskMode mode)
            throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        final String id = "c".repeat(64);
        existing(
                RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago").stripTrailing()
                        + "\t"
                        + id
                        + "\n");
        runner.answering("{{.Id}}", id);
        runner.answering("{{.State.Pid}}", RUNNING + " a1b2c3d4e5f6");
        runner.answering("container inspect", id + "\n");
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord("porelo-uc-shell"), id);
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().containerState("porelo-uc-shell"), id);
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        mode,
                        "do the work",
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            final int code =
                    execute(
                            context,
                            "task",
                            "start",
                            "shell",
                            "-p",
                            projectFile(dir, MINIMAL),
                            "--detach");
            assertThat(code).as("said: %s", err).isZero();
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
        final Path log =
                context.paths().tasks().containerState("porelo-uc-shell").resolve("task.log");
        return Files.exists(log) ? Files.readString(log) : "";
    }

    /** A running attended task of the preview agent, its session gone. */
    PoreloContext agentTaskWithoutSession(Path dir) throws IOException {
        final PoreloContext context = countingContext(dir);
        existing(RUNNING_SHELL);
        runner.answering("{{.Id}}", "a1b2c3d4e5f6");
        runner.failing("has-session", 1, "");
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        null,
                        null,
                        "2026-11-14T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0)
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));
        return context;
    }

    void refuseThePreviewBinary() {
        runner.failing(
                org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview",
                3,
                "changeable\t/home/agent/.local/bin/preview\n",
                "");
    }

    record PinnedRun(int code, String log) {}

    /** Runs a prompt in an existing task with a podman that writes what it was asked to run. */
    PinnedRun runPinned(Path dir, java.util.function.Consumer<String> check) throws IOException {
        final PoreloContext context = previewContext(dir);
        previewAgent(context, "preview");
        recordSubagents(context, "preview", 0);
        check.accept(org.fuin.porelo.runtime.PinnedBinary.CHECKED_BY + " preview");
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final int code;
        try {
            code =
                    new TaskLaunch(
                                    context,
                                    LaunchRequest.builder()
                                            .task("shell")
                                            .projectFile(dir.resolve("project.yml"))
                                            .agentName(null)
                                            .providerName(null)
                                            .credentialType(null)
                                            .tokenHours(8)
                                            .upstream(null)
                                            .noGate(true)
                                            .dryRun(false)
                                            .clearance("deny")
                                            .keep(true)
                                            .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                            .prompt("go on")
                                            .minutes(1)
                                            .repository("uc")
                                            .build())
                            .runAgentInExisting(
                                    "porelo-uc-shell",
                                    null,
                                    new PrintedNotices(new PrintWriter(out), new PrintWriter(err)))
                            .exitCode();
        } finally {
            if (standIn == null) {
                System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            } else {
                System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
            }
        }
        final Path log =
                context.paths().tasks().containerState("porelo-uc-shell").resolve("task.log");
        return new PinnedRun(code, Files.exists(log) ? Files.readString(log) : "");
    }

    static TaskLaunch unattended(final PoreloContext context, final Path dir) {
        return new TaskLaunch(
                context,
                LaunchRequest.builder()
                        .task("shell")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(true)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                        .prompt("go on")
                        .minutes(1)
                        .repository("uc")
                        .build());
    }

    /** The minimal project, naming the model its preview provider's tasks run on. */
    static final String WITH_MODEL =
            MINIMAL + "providers:\n  preview:\n    model: \"model-a\"\n    label: \"Model A\"\n";

    /**
     * A machine with the preview agent brokered to the preview provider, which needs no credential,
     * taking a model by its flag or declaring none, and its hooks registered.
     */
    PoreloContext modelContext(Path dir, boolean takesAModel) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview");
        if (takesAModel) {
            final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
            Files.writeString(
                    definition,
                    Files.readString(definition)
                            .replace(
                                    "headless: { prompt_flag: \"-p\" }",
                                    "headless: { prompt_flag: \"-p\", model_flag: \"--model\" }"));
        }
        return context;
    }

    /**
     * Runs a start whose agent's run writes the command it was asked to run into the task's log.
     */
    int echoingStart(PoreloContext context, Path dir, String project, String... options)
            throws IOException {
        final Path podman = dir.resolve("echoing-podman");
        Files.writeString(podman, "#!/bin/sh\necho \"$@\"\n");
        Files.setPosixFilePermissions(
                podman, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "-p",
                                projectFile(dir, project),
                                "--agent",
                                "preview",
                                "--prompt",
                                "do the work",
                                "--no-gate"));
        args.addAll(List.of(options));
        final String standIn = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        try {
            return execute(context, args.toArray(String[]::new));
        } finally {
            System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, standIn);
        }
    }

    /**
     * The shell task's runtime state, under the name it was made with: the new name for a task this
     * test started, the old one for a task a fixture lists as made before.
     */
    static Path shellState(PoreloContext context) {
        final Path made = context.paths().tasks().containerState("porelo-uc_shell");
        return Files.isDirectory(made)
                ? made
                : context.paths().tasks().containerState("porelo-uc-shell");
    }

    static String taskLog(PoreloContext context) throws IOException {
        return Files.readString(shellState(context).resolve("task.log"));
    }

    static org.fuin.porelo.wire.TaskProfile recorded(PoreloContext context) {
        return java.util.Objects.requireNonNull(
                org.fuin.porelo.wire.TaskProfile.readFrom(shellState(context)),
                "the start records its task");
    }

    /** How the effort-taking agent of these tests takes an effort, and which. */
    static final String EFFORTS =
            "effort:\n"
                    + "  arguments: [\"-c\", \"model_reasoning_effort={effort}\"]\n"
                    + "  values: [low, medium, high]\n";

    /** A machine with the preview agent declaring how it takes an effort, and its hooks. */
    PoreloContext effortContext(Path dir) throws IOException {
        final PoreloContext context = previewContext(dir, true);
        previewAgent(context, "preview", EFFORTS);
        return context;
    }

    StartCheck.Result canStart(PoreloContext context, Path dir, String effort) {
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(dir.resolve("project.yml"))
                        .taskName("shell")
                        .agentName("preview")
                        .providerName(null)
                        .credentialType(null)
                        .repository("uc")
                        .effort(effort)
                        .build());
    }

    /** The preview agent, updated to take only a low effort, and its attended task started high. */
    PoreloContext taskWhoseEffortItsAgentNoLongerTakes(Path dir, String state) throws IOException {
        final PoreloContext context = countingContext(dir);
        final Path definition = context.paths().xdg().data().resolve("adapters/preview.yaml");
        Files.writeString(
                definition,
                Files.readString(definition)
                        + "effort:\n  arguments: [\"--effort\", \"{effort}\"]\n  values: [low]\n");
        existing(state);
        runner.failing("has-session", 1, "");
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        "do the work",
                        null,
                        "2026-11-14T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        "high")
                .writeTo(
                        Files.createDirectories(
                                context.paths().tasks().containerState("porelo-uc-shell")));
        return context;
    }

    int startedThroughAnEndpoint(PoreloContext context, Path dir, String project)
            throws IOException {
        projectFile(dir, project);
        final PrintWriter said = new PrintWriter(err, true);
        return new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("shell")
                                .projectFile(dir.resolve("project.yml"))
                                .agentName("preview")
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(true)
                                .dryRun(false)
                                .clearance("prompt")
                                .keep(true)
                                .minutes(60)
                                .parent("porelo-uc-lead")
                                .build(),
                        new StartSteps(step -> {}, said))
                .launch(new PrintedNotices(new PrintWriter(out, true), said), running -> 0)
                .exitCode();
    }

    StartCheck.Result canStart(PoreloContext context, Path dir) {
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(dir.resolve("project.yml"))
                        .taskName("shell")
                        .agentName("preview")
                        .providerName(null)
                        .credentialType(null)
                        .repository("uc")
                        .build());
    }

    /**
     * The host key a person confirmed: without it a start over ssh stops before anything is
     * created.
     */
    static void trustForge(final PoreloContext context) throws IOException {
        final Path known = HostKeys.knownHostsFile(context.paths().xdg());
        Files.createDirectories(known.getParent());
        Files.writeString(known, "forge.example ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExample\n");
    }

    /** Runs git, or fails the test with what it said. */
    static String git(final Path in, final String... arguments) throws IOException {
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                "git",
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.org",
                                "-c",
                                "init.defaultBranch=main"));
        command.addAll(java.util.List.of(arguments));
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(in.toFile()).redirectErrorStream(true);
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        final Process process = builder.start();
        final String said = new String(process.getInputStream().readAllBytes()).strip();
        try {
            assertThat(process.waitFor()).as(said).isZero();
        } catch (InterruptedException ex) {
            throw new IOException(ex);
        }
        return said;
    }

    /** Keeps an earlier file in the mirror while the upstream has moved on. */
    String changedRepositoryImage(Path dir, String before, String after) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q");
        Files.writeString(upstream.resolve("porelo.yml"), before);
        git(upstream, "add", "porelo.yml");
        git(upstream, "commit", "-q", "-m", "before");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
        Files.writeString(upstream.resolve("porelo.yml"), after);
        git(upstream, "commit", "-q", "-am", "after");
        final String file =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));
        // These starts are about what the files say, not about this machine's yes to their lines.
        final PoreloContext context = context(dir, true);
        allowRepositoryImage(
                context, ProjectSource.resolve(context, file).file(), "uc", before, after);
        return file;
    }

    /** A hand-written project whose repository's file, in its mirror, nobody allowed yet. */
    String unallowedRepositoryImage(final Path dir, final String text) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q");
        Files.writeString(upstream.resolve("porelo.yml"), text);
        git(upstream, "add", "porelo.yml");
        git(upstream, "commit", "-q", "-m", "upstream");
        final Path mirror = dir.resolve("data/porelo/mirrors/uc.git");
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
        return projectFile(
                dir,
                MINIMAL.replace(
                        "  security_class: \"guarded\"",
                        "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                .formatted(upstream)));
    }

    /** Allows the image lines each text gives the project's repository, as a person's yes does. */
    static void allowRepositoryImage(
            final PoreloContext context,
            final Path projectFile,
            final String repository,
            final String... texts) {
        final var project = ProjectReader.plain().read(projectFile);
        final List<org.fuin.porelo.core.project.file.RepositorySettings.Asked> asked =
                new ArrayList<>();
        for (final String text : texts) {
            try {
                asked.addAll(
                        RepositoryOwnSettings.image(
                                project,
                                null,
                                List.of(
                                        org.fuin.porelo.core.project.file.RepositoryImageReader
                                                .read(
                                                        text,
                                                        "porelo.yml",
                                                        org.fuin.porelo.core.project.SnippetFiles
                                                                .beside(projectFile))),
                                new java.util.LinkedHashMap<>()));
            } catch (org.fuin.porelo.core.project.ProjectException ex) {
                // A file the start refuses is refused before anything is allowed.
            }
        }
        new RepositoryAllowance(context, project.name()).allow(repository, asked);
    }

    /** Uses real local git for image reads and the fake runtime for containers. */
    PoreloContext repositoryImageContext(Path dir) throws IOException {
        return context(dir, true);
    }

    String changedSignedSettings(PoreloContext context, Path dir) throws Exception {
        final Path key = dir.resolve("settings-key");
        final Process generated =
                new ProcessBuilder(
                                "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString())
                        .start();
        assertThat(generated.waitFor()).as("a signing key for this fixture only").isZero();
        final String[] named =
                Files.readString(key.resolveSibling("settings-key.pub")).strip().split(" ");
        // As a card holds it, which takes no comment.
        final String publicKey = named[0] + " " + named[1];
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "uc",
                                "0".repeat(40),
                                "https://repo.example.org/uc/settings",
                                null,
                                List.of(
                                        new OrganizationProjects.Key(
                                                "developer",
                                                "developer",
                                                publicKey,
                                                java.time.LocalDate.of(2000, 1, 1),
                                                java.time.LocalDate.of(2999, 1, 1),
                                                null)),
                                null));
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q");
        Files.writeString(
                upstream.resolve("porelo.yml"), "egress:\n  domains: [before.example.org]\n");
        git(upstream, "add", "porelo.yml");
        git(
                upstream,
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + key,
                "commit",
                "-q",
                "-S",
                "-m",
                "before");
        final Path mirror = GateSupport.mirror(context, "uc", "uc");
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
        Files.writeString(
                upstream.resolve("porelo.yml"), "egress:\n  domains: [after.example.org]\n");
        git(
                upstream,
                "-c",
                "gpg.format=ssh",
                "-c",
                "user.signingkey=" + key,
                "commit",
                "-q",
                "-S",
                "-am",
                "after");
        final String name =
                projectFile(
                        dir,
                        MINIMAL.replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  upstream: \"file://%s\""
                                        .formatted(upstream)));
        final Path placed = context.paths().projects().organizationClone("uc");
        Files.createDirectories(placed);
        Files.copy(dir.resolve("project.yml"), placed.resolve("project.yml"));
        return name;
    }

    /**
     * A project of the given class on a repository of this machine, whose gate holds what a removed
     * 'second' left.
     */
    String leftByARemovedTask(final Path dir, final String securityClass) throws IOException {
        final Path upstream = dir.resolve("upstream.git");
        git(dir, "init", "-q", "--bare", upstream.toString());
        final Path seed = java.nio.file.Files.createDirectories(dir.resolve("seed"));
        git(seed, "init", "-q");
        git(seed, "commit", "-q", "--allow-empty", "-m", "first");
        git(seed, "push", "-q", upstream.toString(), "HEAD:refs/heads/main");
        final String file =
                projectFile(
                        dir,
                        """
                project:
                  name: "uc"
                  security_class: "%s"
                  upstream: "file://%s"
                image:
                  from: "ubuntu:24.04"
                """
                                .formatted(securityClass, upstream));
        // A first task makes the gate, and a task called 'second' worked there before it was
        // removed.
        assertThat(execute(context(dir, true), "task", "start", "--attach", "shell", "-p", file))
                .as("the start said:%n%s%n%s", out, err)
                .isZero();
        git(seed, "commit", "-q", "--allow-empty", "-m", "the removed task's work");
        git(
                seed,
                "push",
                "-q",
                root.resolve("data/porelo/mirrors/uc.git").toString(),
                "HEAD:refs/porelo/incoming/second");
        return file;
    }

    /**
     * Reserves the task's name for an attempt whose holder has ended: helpers written before the
     * start stand for ones its own reservation launched, never for another's leftovers.
     */
    static void anEarlierAttemptOfTheTask(PoreloContext context) throws IOException {
        try (var earlier = new TaskReservations(context).start("uc", "shell", "porelo-uc_shell")) {
            assertThat(earlier.attempt()).isNotBlank();
        }
    }

    String containerName() {
        // One container per project and task, with nothing unique appended. It used to carry the
        // launching process's pid, which is why a task could never be found again by its name.
        // A new task joins project and task with an underscore, which no project or task holds.
        return "porelo-uc_shell";
    }

    org.fuin.porelo.runtime.ImageSettings recordedFor(
            final PoreloContext context, final String image) throws IOException {
        assertThat(context.paths().tasks().buildContext(image).resolve("Containerfile"))
                .as("what the start said: %s", err)
                .exists();
        final String line =
                Files.readAllLines(
                                context.paths()
                                        .tasks()
                                        .buildContext(image)
                                        .resolve("Containerfile"))
                        .stream()
                        .filter(each -> each.startsWith("LABEL org.fuin.porelo.settings="))
                        .findFirst()
                        .orElseThrow(
                                () -> new AssertionError("no record in what was built: " + err));
        return org.fuin.porelo.runtime.ImageSettings.parse(
                        line.substring(line.indexOf('"') + 1, line.length() - 1)
                                .replaceAll("\\\\(.)", "$1"))
                .orElseThrow();
    }

    /** The one JSON object a start answered on standard output, failing when there is more. */
    java.util.Map<?, ?> jsonAnswer() {
        final String answered = out.toString();
        assertThat(answered.lines().toList())
                .as("one line alone on standard output; error: %s", err)
                .hasSize(1);
        return (java.util.Map<?, ?>)
                org.fuin.porelo.contracts.base.Json.parseExact(answered.strip());
    }

    /** Checks a refusal object: its name, its exit code and its first line without the prefix. */
    void refusalAnswered(
            final StartRefusal reason, final int code, final int exit, final String firstLine) {
        assertThat(code).as("the exit code without --json: %s", err).isEqualTo(exit);
        final java.util.Map<?, ?> answer = jsonAnswer();
        assertThat(answer.get("refused")).as("refused").isEqualTo(reason.name());
        assertThat(answer.get("exit")).as("exit").isEqualTo((long) exit);
        assertThat(answer.get("detail")).as("detail").isInstanceOf(List.class);
        final List<?> detail = (List<?>) answer.get("detail");
        assertThat(detail).as("detail").isNotEmpty();
        assertThat(String.valueOf(detail.getFirst()))
                .as("detail, without the prefix")
                .startsWith(firstLine);
        assertThat(err.toString())
                .as("the person still reads the refusal")
                .contains("porelo: " + firstLine);
    }

    /** A start on a host under --json, with an agent named, as the person's own machine has. */
    int onAHostAnswering(Path dir, String... args) throws IOException {
        final PoreloContext context =
                context(
                        dir,
                        false,
                        name ->
                                "SSH_AUTH_SOCK".equals(name)
                                        ? dir.resolve("agent.sock").toString()
                                        : null);
        final CommandLine cmd = PoreloCli.commandLine(context);
        startSet.accept(
                (TaskRunCommand)
                        cmd.getSubcommands()
                                .get("task")
                                .getSubcommands()
                                .get("start")
                                .getCommand());
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    /** The start command of a command line parsed with the arguments given. */
    TaskRunCommand parsedStart(Path dir, String... args) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, true));
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        cmd.parseArgs(all.toArray(new String[0]));
        return (TaskRunCommand)
                cmd.getSubcommands().get("task").getSubcommands().get("start").getCommand();
    }

    /** A project with a second repository, whose main a read-only task on it is given. */
    static final String WITH_BACKEND = MINIMAL + "repositories:\n  backend:\n";

    /** Gives the repository {@code backend} a mirror whose main holds one file. */
    static void backendMain(PoreloContext context, Path dir) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("backend-upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve("Backend.java"), "class Backend {}\n");
        git(upstream, "add", "Backend.java");
        git(upstream, "commit", "-q", "-m", "initial");
        final var project = ProjectReader.plain().read(dir.resolve("project.yml"));
        final Path mirror =
                GateSupport.mirror(context, project, GateSupport.repository(project, "backend"));
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
    }

    int startGiving(final Path dir, final String... more) throws Exception {
        final PoreloContext context = context(dir, true);
        final String project = projectFile(dir, WITH_BACKEND);
        backendMain(context, dir);
        final Path file = Files.writeString(dir.resolve("note.md"), "echo marker\n");
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6\n");
        runner.answering("container inspect", "c0ffee\n");
        runner.answering("exec", "1 2\n");
        final java.util.List<String> all =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                "task",
                                "start",
                                "analysis",
                                "--read-only",
                                "--repository",
                                "backend",
                                "--given",
                                "note.md=" + file,
                                "--attach",
                                "shell",
                                "-p",
                                project));
        all.addAll(java.util.List.of(more));
        return execute(context, all.toArray(new String[0]));
    }

    /** Gives the project's own repository a mirror whose main a reading task is given. */
    static void ownMain(PoreloContext context, Path dir) throws IOException {
        final Path upstream = Files.createDirectories(dir.resolve("upstream"));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve("README.md"), "the project\n");
        git(upstream, "add", "README.md");
        git(
                upstream,
                "-c",
                "user.name=T",
                "-c",
                "user.email=t@example.com",
                "commit",
                "-q",
                "-m",
                "initial");
        final var project = ProjectReader.plain().read(dir.resolve("project.yml"));
        final Path mirror = GateSupport.mirror(context, project, project.ownRepository());
        Files.createDirectories(mirror.getParent());
        git(dir, "clone", "-q", "--bare", upstream.toString(), mirror.toString());
    }

    /** Starts at a terminal or not, naming no repository, as a person brings a task back. */
    int startNamingNoRepository(PoreloContext context, boolean terminal, String... args) {
        recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        ((TaskRunCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("start")
                                        .getCommand())
                        .terminal =
                () -> terminal;
        final List<String> all = new ArrayList<>(List.of("task", "start", "shell"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0]));
    }

    static final String STOPPED_SHELL =
            RUNNING_SHELL.replace("Up 4 minutes", "Exited (0) 4 minutes ago");

    /**
     * A project with a second repository, so a label can be wrong in a visible way.
     *
     * <p><strong>No upstream on it, deliberately.</strong> The gate is built with a real command
     * runner even here, so a repository that named one would have this test cloning from that
     * address - and an unreachable host does not fail, it waits. Measured: the run hung until it
     * was killed. A repository with no upstream is a legitimate one whose work stays on this
     * machine, and it exercises the label exactly as well.
     */
    static final String TWO_REPOSITORIES =
            MINIMAL
                    + """
            repositories:
              backend:
            """;

    /** The opening an attended task asked for its session at once keeps. */
    static final String OPENING = "Let us discuss the idea.";

    /** A new attended task of the preview agent, its opening kept, its session not yet there. */
    PoreloContext attendedTask(
            final Path dir,
            final String container,
            final @org.jspecify.annotations.Nullable String effort)
            throws IOException {
        final PoreloContext context = previewContext(dir);
        // Its session takes an opening text after a flag of its own.
        previewAgent(context, "preview", "session:\n  opening_flag: \"--open\"\n");
        LegacyTaskFixture.record(context, container, "uc", "0123456789abcdef");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "preview",
                        org.fuin.porelo.wire.TaskMode.AGENT,
                        OPENING,
                        null,
                        "",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        org.fuin.porelo.wire.TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        effort,
                        false,
                        false)
                .writeTo(state);
        new TaskSession(context).open(container, OPENING);
        return context;
    }

    /** Keeps what a start says, and how it ended. */
    static final class Said implements StartNotices {
        final List<String> lines = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            lines.add(notice.text());
        }

        @Override
        public void ended(final StartResult result) {
            lines.add(String.valueOf(result));
        }
    }

    /** What a start with these arguments would have the host run. */
    List<String> hostArguments(Path dir, String... args) throws IOException {
        return hostArguments(dir, false, args);
    }

    /** The same, where the person accepted the reminder of a directory here. */
    List<String> hostArguments(Path dir, boolean reminded, String... args) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, false));
        cmd.parseArgs(args);
        return TaskRunCommand.hostArguments(
                cmd.getSubcommands().get("task").getSubcommands().get("start").getCommandSpec(),
                reminded);
    }

    /** What a start on a host with these arguments answers, with its exit code first. */
    String onAHost(Path dir, String... args) throws IOException {
        final CommandLine cmd = PoreloCli.commandLine(context(dir, false));
        cmd.setOut(new PrintWriter(out));
        final StringWriter said = new StringWriter();
        cmd.setErr(new PrintWriter(said));
        final List<String> all = new ArrayList<>(List.of("task", "start"));
        all.addAll(List.of(args));
        return cmd.execute(all.toArray(new String[0])) + " " + said.toString().strip();
    }

    /** A project whose build tool reaches one repository, kept for its adapter as written. */
    static final String WITH_TOOL_REPOSITORY =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            egress:
              domains: ["repo.example.org"]
            tool_repositories:
              - ecosystem: maven
                name: corp
                url: "https://repo.example.org/maven/"
            extensions:
              maven:
                mirrorOf:
                  corp: "*"
            """;

    /** Installs an adapter that describes itself, which the detector given answers for. */
    static void installedAdapter(final PoreloContext context, final String name)
            throws IOException {
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), name);
        Files.writeString(
                adapter, "#!/bin/sh\nprintf \'" + EcosystemFixture.describe(name) + "'\n");
        adapter.toFile().setExecutable(true);
    }

    /** Starts the task {@code shell} of {@code uc} with the build-tool adapters answered so. */
    int startWithAdapters(
            final PoreloContext context, final EcosystemDetector adapters, final String... args) {
        recordedTasks(context);
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        ((TaskRunCommand)
                                cmd.getSubcommands()
                                        .get("task")
                                        .getSubcommands()
                                        .get("start")
                                        .getCommand())
                        .detector =
                adapters;
        final List<String> all = new ArrayList<>(List.of("task", "start", "shell"));
        all.addAll(List.of(args));
        all.addAll(List.of("--repository", "uc"));
        return cmd.execute(all.toArray(new String[0]));
    }

    /** A private key's header, built here so this file is no finding of any scanner. */
    static final String KEY_HEADER = "-----BEGIN " + "OPENSSH PRIVATE KEY-----";

    /** The digest the scan keeps for the key at deploy/key:1: its file's blob and the match. */
    static String keyDigest(Path dir) throws IOException {
        final String blob = git(dir.resolve("upstream"), "rev-parse", "HEAD:deploy/key").strip();
        return org.fuin.porelo.gate.SecretScan.digest(blob + "\0" + KEY_HEADER);
    }

    /**
     * Starts the shell of a project whose mirror's tree holds a private key at deploy/key:1, under
     * the project's {@code secrets}.
     */
    int startWithAKeyInTheTree(Path dir, String secrets, boolean acknowledged) throws IOException {
        final String file =
                changedRepositoryImage(
                        dir,
                        "image:\n  from: ubuntu:24.04\n",
                        "image:\n  from: ubuntu:24.04\n  run: RUN true\n");
        final PoreloContext context = repositoryImageContext(dir);
        final Path projectFile = ProjectSource.resolve(context, file).file();
        Files.writeString(
                projectFile,
                Files.readString(projectFile)
                        .replace(
                                "  security_class: \"guarded\"",
                                "  security_class: \"guarded\"\n  secrets: \"" + secrets + "\""));
        // Committed at the upstream: the start's fetch brings it into the mirror the task reads.
        final Path upstream = dir.resolve("upstream");
        Files.createDirectories(upstream.resolve("deploy"));
        Files.writeString(upstream.resolve("deploy/key"), KEY_HEADER + "\nb3BlbnNzaC1rZXkt\n");
        git(upstream, "add", "deploy/key");
        git(upstream, "commit", "-q", "-m", "a key");
        if (acknowledged) {
            SecretsKnown.of(context, "uc")
                    .add(
                            "uc",
                            new org.fuin.porelo.gate.SecretScan.Finding(
                                    "deploy/key", 1, "private key", keyDigest(dir)));
        }
        return execute(context, "task", "start", "--attach", "shell", "--detach", "-p", file);
    }

    StartRefusal goingOn(
            final PoreloContext context,
            final Path projectFile,
            final String head,
            final String branch) {
        err.getBuffer().setLength(0);
        out.getBuffer().setLength(0);
        final LaunchRequest asked =
                LaunchRequest.builder()
                        .task("next")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(false)
                        .minutes(60)
                        .repository("uc")
                        .goesOnIn("https://forge.example/uc/uc/pull/7")
                        .build();
        final StartResult ended =
                new TaskLaunch(
                                context,
                                asked,
                                new StartSteps(step -> {}),
                                LaunchOptions.builder(asked)
                                        .readingPullRequests(
                                                (of, at, address) ->
                                                        new org.fuin.porelo.app.model.GoesOnIn(
                                                                branch, head))
                                        .build())
                        .launch(
                                new PrintedNotices(
                                        new PrintWriter(out, true), new PrintWriter(err, true)),
                                running -> {
                                    throw new AssertionError("a refused launch must never start");
                                });
        return ((StartResult.Refused) ended).reason();
    }

    static final String PULL_REQUEST = "https://forge.example.org/uc/web/pull/7";

    /** Makes the task {@code shell} and leaves it stopped, as the runtime lists it. */
    void stoppedTask(PoreloContext context, String project) {
        execute(context, "task", "start", "--attach", "shell", "--detach", "-p", project);
        runner.answering(
                "ps",
                "porelo-uc_shell\tExited (0) 4 minutes ago\t1700000000\t1700000100\tuc\tguarded\tuc\t\n");
        recordedTasks(context);
        runner.answering("{{.Id}}", String.valueOf(context.recordedId("porelo-uc_shell")));
        err.getBuffer().setLength(0);
    }

    /** Starts the stopped task {@code shell} at its own pull request, naming {@code more}. */
    int startAtOwnPullRequest(PoreloContext context, String project, String... more) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "task",
                                "start",
                                "shell",
                                "--project",
                                project,
                                "--place",
                                "own",
                                "--detach",
                                "--prompt",
                                "x"));
        arguments.addAll(List.of(more));
        return cmd.execute(arguments.toArray(String[]::new));
    }

    /** The exit code, then what the error stream and the output said, the test's folder named. */
    String saidBy(final Path dir, final int code) {
        return ("exit " + code + "\nerr:\n" + err + "out:\n" + out)
                .replace(dir.toString(), "<dir>")
                .replaceAll("\\b[0-9a-f]{12,40}\\b", "<commit>");
    }

    /** The reason a start was refused for. */
    static StartRefusal reasonOf(final StartResult ended) {
        return ((StartResult.Refused) ended).reason();
    }

    /** Records {@code branch} as the forge branch of the task {@code container} already holds. */
    static void holdingBranch(
            final PoreloContext context, final String container, final String branch)
            throws IOException {
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        null,
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        null,
                        null,
                        "2026-10-31T00:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        branch,
                        0,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false)
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(container)));
    }
}
