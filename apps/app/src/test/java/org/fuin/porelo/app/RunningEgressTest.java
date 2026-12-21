package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.egress.RunningEgress;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.shield.DnsPolicy;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link RunningEgress}: giving a task that is already running somewhere new to reach,
 * instead of throwing away an hour of work to change a line in a file.
 */
class RunningEgressTest {

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path root;

    private PoreloContext context(Path dir) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** The process recorded as the task's resolver: this one. */
    private static final long RESOLVER = ProcessHandle.current().pid();

    /** A running task with the two files a live widening touches. */
    private Path task(String container, String securityClass) throws IOException {
        runner.answering("ps", container + "\tUp 4 minutes\t1788500000\t0\n");
        // As podman answers for a running container: its id, and its process, a live one here.
        runner.answering("{{.Id}}", ID + "\n");
        runner.answering("{{.State.Pid}}", RESOLVER + " " + ID + "\n");
        final Path state = root.resolve("run/porelo").resolve(container);
        Files.createDirectories(state);
        new Sidecar(
                        Sidecar.VERSION,
                        "uc",
                        securityClass,
                        state.resolve("r.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        Files.writeString(
                state.resolve(DnsPolicy.SERVERS_FILE),
                "# written by porelo\nserver=/declared.test/192.0.2.53\n",
                StandardCharsets.UTF_8);
        // A live process stands in for the resolver: the record is verified before it is signalled.
        org.fuin.porelo.wire.HelperPid.record(state.resolve("dnsmasq.pid"));
        return state;
    }

    private RunningEgress.Effect widen(PoreloContext context, String... names) {
        return new RunningEgress(context)
                .widen("porelo-uc-shell-1", List.of(names), RunningEgress.Scope.RUN, false);
    }

    @Test
    void tellsTheResolverAndRecordsTheGrant(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        assertThat(widen(context, "docs.example.test").outcome())
                .isEqualTo(RunningEgress.Outcome.WIDENED);

        // Appended to the file dnsmasq re-reads, with the upstream this task already forwards to.
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .contains("server=/docs.example.test/192.0.2.53");
        // And signalled rather than restarted: a restart is a window in which nothing resolves.
        assertThat(runner.lines()).anyMatch(line -> line.equals("kill -HUP " + RESOLVER));
        // The watcher reads this and lets the first connection through without asking.
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    @Test
    void takesTheUpstreamThisTaskAlreadyUses(@TempDir Path dir) throws IOException {

        // Not the host's resolvers as they are now: a task keeps the upstreams it was started with,
        // and the host's may have changed since.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        widen(context, "docs.example.test");

        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE))).contains("/192.0.2.53");
    }

    @Test
    void refusesATaskThatIsNotRunning(@TempDir Path dir) {

        // Nothing can be changed in a container that is gone, and saying so beats writing files
        // nobody will read.
        final PoreloContext context = context(dir);

        assertThat(
                        new RunningEgress(context)
                                .widen(
                                        "porelo-uc-shell-1",
                                        List.of("docs.example.test"),
                                        RunningEgress.Scope.RUN,
                                        false)
                                .outcome())
                .isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
    }

    @Test
    void refusesAnOfflineProjectAndChangesNothing(@TempDir Path dir) throws IOException {

        // The class is the project's promise that its tasks reach nothing. A run that could step
        // around it at will would make the promise worth nothing.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "offline");

        final RunningEgress.Effect effect = widen(context, "docs.example.test");

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.REFUSED_BY_CLASS);
        assertThat(effect.detail()).contains("offline");
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .doesNotContain("docs.example.test");
        assertThat(GrantedNames.all(state)).isEmpty();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("kill"));
    }

    @Test
    void aPreviewChangesNothingAtAll(@TempDir Path dir) throws IOException {

        // The most consequential edit in the product, and more so against a task that is running
        // than against a file.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "porelo-uc-shell-1",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN,
                                true);

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.PREVIEWED);
        assertThat(effect.opens()).containsExactly("docs.example.test");
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .doesNotContain("docs.example.test");
        assertThat(GrantedNames.all(state)).isEmpty();
    }

    @Test
    void sayingWhatIsAlreadyGrantedChangesNothing(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        task("porelo-uc-shell-1", "guarded");
        widen(context, "docs.example.test");
        final long signalsAfterTheFirst =
                runner.lines().stream().filter(line -> line.startsWith("kill")).count();

        assertThat(widen(context, "docs.example.test").outcome())
                .isEqualTo(RunningEgress.Outcome.NO_CHANGE);
        // The resolver is not signalled a second time for something it was already told.
        assertThat(runner.lines().stream().filter(line -> line.startsWith("kill")).count())
                .isEqualTo(signalsAfterTheFirst);
    }

    @Test
    void changesNoProjectFileAndSaysTheSectionToWriteWhenAskedTo(@TempDir Path dir)
            throws IOException {

        final PoreloContext context = context(dir);
        task("porelo-uc-shell-1", "guarded");
        final Path projectFile = project(dir);
        final String before = Files.readString(projectFile);

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "porelo-uc-shell-1",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN_AND_PROJECT,
                                false);

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.WIDENED);
        assertThat(effect.persisted()).isFalse();
        assertThat(Files.readString(projectFile)).as("the file is the person's").isEqualTo(before);
        assertThat(effect.detail())
                .contains("Porelo does not change " + projectFile)
                .endsWith("egress:\n  domains:\n    - docs.example.test");
        // What the command prints: with --task nobody named the project, so the file comes from
        // here.
        assertThat(effect.file()).as("the file to write into").isNotNull();
        assertThat(Path.of(effect.file())).isEqualTo(projectFile);
    }

    @Test
    void saysTheRunWasWidenedEvenWhenTheFileCouldNotBe(@TempDir Path dir) throws IOException {

        // The lie in the more dangerous direction would be reporting a failure: somebody would
        // believe nothing had changed, while the running task can now reach the host.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "porelo-uc-shell-1",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN_AND_PROJECT,
                                false);

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.NO_PROJECT_FILE);
        assertThat(effect.persisted()).isFalse();
        assertThat(effect.detail()).contains("the run was widened");
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    /** A project file, and the registry entry that lets the daemon find it by project name. */
    private Path project(Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """,
                StandardCharsets.UTF_8);
        final Path entry = dir.resolve("data/porelo/projects/uc");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, file + "\n", StandardCharsets.UTF_8);
        return file;
    }

    private RunningEgress.Withdrawal narrow(PoreloContext context, String... names) {
        return new RunningEgress(context)
                .narrow("porelo-uc-shell-1", List.of(names), RunningEgress.Scope.RUN, false);
    }

    @Test
    void takesTheNameOutOfTheResolverAndTheGrant(@TempDir Path dir) throws IOException {

        // Appending cannot remove a line, so the servers file is rewritten and the resolver
        // signalled. A line still in it is a name dnsmasq still answers.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");

        final RunningEgress.Withdrawal taken = narrow(context, "example.test");

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(taken.closes()).containsExactly("example.test");
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .doesNotContain("server=/example.test/")
                .as("a name nobody withdrew is untouched")
                .contains("server=/declared.test/");
        assertThat(org.fuin.porelo.wire.GrantedNames.all(state)).doesNotContain("example.test");
        assertThat(runner.lines()).anyMatch(line -> line.contains("kill -HUP " + RESOLVER));
    }

    @Test
    void removesTheAddressesThatWereRecordedWhenTheGrantWasApplied(@TempDir Path dir)
            throws IOException {

        // The load-bearing claim. Resolving the name again here was rejected: a CDN, GeoDNS or
        // round-robin answers Porelo and the container differently, and the addresses that differ
        // are exactly the ones a withdrawal would leave open. So what comes out of the firewall is
        // what went in, recorded at the moment it did.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");
        org.fuin.porelo.wire.GrantedAddresses.add(state, "example.test", "203.0.113.7");
        org.fuin.porelo.wire.GrantedAddresses.add(state, "example.test", "203.0.113.8");
        org.fuin.porelo.wire.GrantedAddresses.add(state, "other.test", "198.51.100.1");
        // A live process: the firewall is changed only while the task's process is the one found.
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        runner.answering("inspect", ProcessHandle.current().pid() + "\n");

        final RunningEgress.Withdrawal taken = narrow(context, "example.test");

        assertThat(taken.addresses()).isEqualTo(2);
        assertThat(runner.lines())
                .anyMatch(line -> line.contains("delete element") && line.contains("203.0.113.7"));
        assertThat(runner.lines())
                .anyMatch(line -> line.contains("delete element") && line.contains("203.0.113.8"));
        assertThat(runner.lines()).noneMatch(line -> line.contains("198.51.100.1"));
    }

    @Test
    void withdrawingAParentKeepsTheAddressesAndRecordsOfASubdomainGrantedOnItsOwn(@TempDir Path dir)
            throws IOException {

        // The withdrawal covers the parent's subdomain addresses, but a subdomain granted on its
        // own stays granted: its address stays open and recorded, so a later withdrawal of it
        // still finds it.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        // The subdomain FIRST. The other order is not a scenario at all: once example.test is
        // granted, GrantedNames.covers answers for api.example.test and widening it is a no-op -
        // which this test discovered by failing on correct code.
        widen(context, "api.example.test");
        new RunningEgress(context)
                .widen(
                        "porelo-uc-shell-1",
                        List.of("example.test"),
                        RunningEgress.Scope.RUN,
                        false);
        org.fuin.porelo.wire.GrantedAddresses.add(state, "example.test", "203.0.113.7");
        org.fuin.porelo.wire.GrantedAddresses.add(state, "api.example.test", "203.0.113.9");
        // A live process: the firewall is changed only while the task's process is the one found.
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        runner.answering("inspect", ProcessHandle.current().pid() + "\n");

        final RunningEgress.Withdrawal taken = narrow(context, "example.test");

        assertThat(taken.addresses()).as("the parent's only").isEqualTo(1);
        assertThat(runner.lines())
                .anyMatch(line -> line.contains("delete element") && line.contains("203.0.113.7"));
        assertThat(runner.lines())
                .as("the still granted subdomain's address stays open")
                .noneMatch(line -> line.contains("delete element") && line.contains("203.0.113.9"));
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(state, "example.test")).isEmpty();
        assertThat(org.fuin.porelo.wire.GrantedAddresses.forName(state, "api.example.test"))
                .as("and stays recorded")
                .containsExactly("203.0.113.9");
        assertThat(org.fuin.porelo.wire.GrantedNames.all(state))
                .as("and the subdomain is still granted")
                .containsExactly("api.example.test");
    }

    @Test
    void aNameNobodyGrantedIsNotAnError(@TempDir Path dir) throws IOException {

        // Asking to close what was never open is the outcome asked for. Two withdrawals of the same
        // name land here as well.
        final PoreloContext context = context(dir);
        task("porelo-uc-shell-1", "guarded");

        final RunningEgress.Withdrawal taken = narrow(context, "never-granted.test");

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NO_CHANGE);
        assertThat(taken.addresses()).isZero();
    }

    @Test
    void aPreviewOfNarrowingChangesNothingAtAll(@TempDir Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");
        org.fuin.porelo.wire.GrantedAddresses.add(state, "example.test", "203.0.113.7");

        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow(
                                "porelo-uc-shell-1",
                                List.of("example.test"),
                                RunningEgress.Scope.RUN,
                                true);

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.PREVIEWED);
        assertThat(taken.closes()).containsExactly("example.test");
        assertThat(taken.addresses()).as("what it would remove").isEqualTo(1);
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .as("still resolving")
                .contains("server=/example.test/");
        assertThat(org.fuin.porelo.wire.GrantedNames.all(state)).contains("example.test");
        assertThat(runner.lines()).noneMatch(line -> line.contains("delete element"));
    }

    @Test
    void narrowingOverARuntimeWithoutTheProcessRoleFailsBeforeItsLockAndChangesNothing(
            @TempDir Path dir) throws IOException {

        // Harm: the grants lock is made for a block that cannot be entered, and a preview promises
        // a withdrawal that could never be applied.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");
        org.fuin.porelo.wire.GrantedAddresses.add(state, "example.test", "203.0.113.7");
        // The widening's own lock, so that one made by the narrowing shows.
        Files.deleteIfExists(state.resolve(GrantedNames.LOCK));
        final org.fuin.porelo.runtime.recording.LackingRuntime lacking =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final org.fuin.porelo.runtime.recording.RecordingRuntime.Task running =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(
                        "porelo-uc-shell-1", ID);
        running.running = true;
        lacking.state().tasks.put("porelo-uc-shell-1", running);
        final PoreloContext without = context.withRuntimes(settings -> lacking);
        final java.util.Map<Path, String> before = files(state);
        final int ran = runner.lines().size();

        for (final boolean dryRun : List.of(false, true)) {
            final RunningEgress.Withdrawal taken =
                    new RunningEgress(without)
                            .narrow(
                                    "porelo-uc-shell-1",
                                    List.of("example.test"),
                                    RunningEgress.Scope.RUN,
                                    dryRun);

            assertThat(taken.outcome())
                    .as("dry run %s", dryRun)
                    .isEqualTo(RunningEgress.Outcome.FAILED);
            assertThat(taken.detail()).as("dry run %s", dryRun).contains("process role");
            assertThat(state.resolve(GrantedNames.LOCK))
                    .as("no grants lock, dry run %s", dryRun)
                    .doesNotExist();
            assertThat(files(state))
                    .as("its state files as they were, dry run %s", dryRun)
                    .isEqualTo(before);
        }
        assertThat(runner.lines().subList(ran, runner.lines().size()))
                .as("nothing signalled or run")
                .isEmpty();
    }

    /** Every file under a directory, by its path, with its content. */
    private static java.util.Map<Path, String> files(final Path directory) throws IOException {
        final java.util.Map<Path, String> files = new java.util.TreeMap<>();
        try (var walk = Files.walk(directory)) {
            for (final Path file : walk.toList()) {
                files.put(
                        directory.relativize(file),
                        Files.isDirectory(file)
                                ? "directory"
                                : java.util.Base64.getEncoder()
                                        .encodeToString(Files.readAllBytes(file)));
            }
        }
        return files;
    }

    @Test
    void narrowingRefusesATaskThatIsNotRunning(@TempDir Path dir) {

        assertThat(narrow(context(dir), "example.test").outcome())
                .isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
    }

    @Test
    void aGrantedNameWithNoRecordedAddressIsStillClosed(@TempDir Path dir) throws IOException {

        // A real state, not an edge case: the name was granted and the container never reached it,
        // so nothing was ever put in the firewall. The name must still stop resolving, and
        // 'addresses: 0' beside a non-empty 'closes' is the honest report of that.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        widen(context, "example.test");

        final RunningEgress.Withdrawal taken = narrow(context, "example.test");

        assertThat(taken.outcome()).isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(taken.addresses()).isZero();
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .doesNotContain("server=/example.test/");
    }

    @Test
    void aNameThatIsNoHostNameWritesNothingTheResolverReads(@TempDir Path dir) throws IOException {
        // Written into the servers file as it came, 'example.test/#' became
        // 'server=/example.test/#/...', and dnsmasq forwards every name under '#': one widening
        // took away the task's whole list. A line break wrote a line of its own.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        final String servers = Files.readString(state.resolve(DnsPolicy.SERVERS_FILE));

        for (final String name :
                List.of("example.test/#", "#", "example.test\naddress=/#/192.0.2.1")) {
            final RunningEgress.Effect effect = widen(context, name);

            assertThat(effect.outcome()).as(name).isEqualTo(RunningEgress.Outcome.REFUSED_NAME);
            assertThat(effect.detail()).as(name).contains("is not a host name");
        }
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE))).isEqualTo(servers);
        assertThat(GrantedNames.all(state)).isEmpty();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("kill"));
    }

    @Test
    void doesNotWidenANameTheTaskRefusesNorOneUnderIt(@TempDir Path dir) throws IOException {
        // Measured on dnsmasq: a refusal in the configuration wins over a widening appended to the
        // servers file, so a success reported here would be one the resolver does not honour.
        final PoreloContext context = context(dir);
        final Path state = task("porelo-uc-shell-1", "guarded");
        Files.writeString(
                state.resolve("dns.conf"),
                "address=/#/\naddress=/telemetry.example/\n",
                StandardCharsets.UTF_8);
        final String servers = Files.readString(state.resolve(DnsPolicy.SERVERS_FILE));

        final RunningEgress.Effect effect = widen(context, "eu.telemetry.example");

        assertThat(effect.outcome()).isEqualTo(RunningEgress.Outcome.REFUSED_NAME);
        assertThat(effect.detail())
                .contains("eu.telemetry.example is refused for this task, under telemetry.example");
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE))).isEqualTo(servers);
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("kill"));
    }

    /** The id podman and the task's record agree on, which is what lets a task be found by name. */
    private static final String ID = "a".repeat(64);

    /**
     * A running task as {@code porelo task start} leaves one today: a container spelled from its
     * project and its name, labelled and recorded so that the name the task list shows finds it.
     */
    private Path listedTask(String container, String project, String name) throws IOException {
        final Path state = task(container, "guarded");
        runner.answering(
                "ps",
                container
                        + "\tUp 4 minutes\t1788500000\t0\t"
                        + project
                        + "\tguarded\t\t\t"
                        + ID
                        + "\t"
                        + name
                        + "\n");
        new Sidecar(
                        Sidecar.VERSION,
                        project,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString(),
                        name,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .writeTo(state.resolve("sidecar.json"));
        Sidecar.recordId(state, ID);
        return state;
    }

    @Test
    void widensATaskByTheNameTheTaskListShows(@TempDir Path dir) throws IOException {
        // Filed from a VM run: 'task status cnt-2' found the task, '--task cnt-2' answered that no
        // running task had that name, and only the container's name worked.
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                "cnt-2",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN,
                                false);

        assertThat(effect.outcome())
                .as("%s", effect.detail())
                .isEqualTo(RunningEgress.Outcome.WIDENED);
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .contains("server=/docs.example.test/192.0.2.53");
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
        assertThat(runner.lines()).anyMatch(line -> line.equals("kill -HUP " + RESOLVER));
    }

    @Test
    void widensATaskByItsContainersNameAsBefore(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");

        assertThat(
                        new RunningEgress(context)
                                .widen(
                                        "porelo-uc_cnt-2",
                                        List.of("docs.example.test"),
                                        RunningEgress.Scope.RUN,
                                        false)
                                .outcome())
                .isEqualTo(RunningEgress.Outcome.WIDENED);
        assertThat(GrantedNames.all(state)).containsExactly("docs.example.test");
    }

    @Test
    void narrowsATaskByTheNameTheTaskListShows(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");
        new RunningEgress(context)
                .widen("porelo-uc_cnt-2", List.of("example.test"), RunningEgress.Scope.RUN, false);

        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow("cnt-2", List.of("example.test"), RunningEgress.Scope.RUN, false);

        assertThat(taken.outcome())
                .as("%s", taken.detail())
                .isEqualTo(RunningEgress.Outcome.NARROWED);
        assertThat(taken.closes()).containsExactly("example.test");
        assertThat(Files.readString(state.resolve(DnsPolicy.SERVERS_FILE)))
                .doesNotContain("server=/example.test/");
        assertThat(GrantedNames.all(state)).doesNotContain("example.test");
    }

    @Test
    void aNameNoRunningTaskHasIsRefusedEitherWay(@TempDir Path dir) throws IOException {
        // Found by name or not at all: a name no task has must not reach some other task's files.
        final PoreloContext context = context(dir);
        final Path state = listedTask("porelo-uc_cnt-2", "uc", "cnt-2");

        final RunningEgress.Effect widened =
                new RunningEgress(context)
                        .widen(
                                "cnt-3",
                                List.of("docs.example.test"),
                                RunningEgress.Scope.RUN,
                                false);
        final RunningEgress.Withdrawal narrowed =
                new RunningEgress(context)
                        .narrow("cnt-3", List.of("declared.test"), RunningEgress.Scope.RUN, false);

        assertThat(widened.outcome()).isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(widened.detail()).isEqualTo("no running task called cnt-3");
        assertThat(narrowed.outcome()).isEqualTo(RunningEgress.Outcome.NOT_RUNNING);
        assertThat(narrowed.detail()).isEqualTo("no running task called cnt-3");
        assertThat(GrantedNames.all(state)).isEmpty();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("kill"));
    }
}
