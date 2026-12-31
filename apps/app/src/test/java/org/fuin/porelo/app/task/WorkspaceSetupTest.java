package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Tests what a task that reads its whole project is given, over two stand-in upstreams. */
class WorkspaceSetupTest {

    @TempDir Path dir;

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    /** Takes every command of the context that is not git, tar or sh: podman among them. */
    private final org.fuin.porelo.testing.FakeCommandRunner other =
            new org.fuin.porelo.testing.FakeCommandRunner();

    /** Runs before each git command of the context, as another writer would meanwhile. */
    private java.util.function.Consumer<Command> beforeGit = command -> {};

    /** What the start is told while its repositories are fetched, in order. */
    private final List<String> told = new ArrayList<>();

    private final WorkspaceSetup.RepositoryCount counts =
            new WorkspaceSetup.RepositoryCount() {
                @Override
                public void reading(final List<String> names) {
                    told.add("reading " + String.join(" ", names));
                }

                @Override
                public void counted(
                        final int done,
                        final int of,
                        final org.fuin.porelo.app.model.StartSteps.Fetched last) {
                    told.add(done + "/" + of);
                }
            };

    /** Upstreams whose host does not answer git from now on. */
    private final java.util.Set<String> silent = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** What git reads a tree's secrets with fails, as one that could not start. */
    private boolean scanFails;

    /** A host ssh refuses, as one this machine never met. */
    private static final String UNMET = "unmet.example.org";

    /** Without the machine's own configuration, as every git a test runs. */
    private static final Map<String, String> GIT =
            Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1");

    private PoreloContext context() {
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
        return new PoreloContext(
                        command ->
                                command.arguments().stream().anyMatch(each -> each.contains(UNMET))
                                        ? new org.fuin.porelo.core.process.CommandResult(
                                                command,
                                                128,
                                                "",
                                                "Host key verification failed.\nfatal: Could not read"
                                                        + " from remote repository.")
                                        : command.arguments().stream().anyMatch(silent::contains)
                                                ? new org.fuin.porelo.core.process.CommandResult(
                                                        command,
                                                        128,
                                                        "",
                                                        "ssh: connect to host forge.example.org port 22:"
                                                                + " Connection timed out")
                                                : scanFails && command.arguments().contains("grep")
                                                        ? new org.fuin.porelo.core.process
                                                                .CommandResult(
                                                                command, 2, "", "out of memory")
                                                        : org.fuin.porelo.testing.GitCalls.isGit(
                                                                                command)
                                                                        || List.of("tar", "sh")
                                                                                .contains(
                                                                                        org.fuin
                                                                                                .porelo
                                                                                                .testing
                                                                                                .GitCalls
                                                                                                .programOf(
                                                                                                        command))
                                                                ? gitRun(command)
                                                                : other.run(command),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private org.fuin.porelo.core.process.CommandResult gitRun(final Command command) {
        beforeGit.accept(command);
        return runner.run(command.withEnvironment(GIT));
    }

    private String git(Path in, String... args) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.com",
                                "-C",
                                in.toString()));
        all.addAll(List.of(args));
        return runner.runOrFail(new Command(all, in, GIT, null)).standardOutput().strip();
    }

    /** An upstream holding one file on main. */
    private Path upstream(String name, String file) throws Exception {
        final Path upstream = Files.createDirectories(dir.resolve("upstreams").resolve(name));
        git(upstream, "init", "-q", "-b", "main");
        Files.writeString(upstream.resolve(file), name + "\n");
        git(upstream, "add", ".");
        git(upstream, "commit", "-q", "-m", "initial");
        return upstream;
    }

    private Project project(Path front, Path back) {
        return ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: shop
                                  security_class: guarded
                                image:
                                  from: ubuntu:24.04
                                """),
                        "test")
                .withRepositories(
                        List.of(
                                new Repository("front", front.toString()),
                                new Repository("back", back.toString())));
    }

    private static List<String> tree(Path root) throws Exception {
        try (Stream<Path> each = Files.walk(root)) {
            return each.map(path -> root.relativize(path).toString()).sorted().toList();
        }
    }

    @Test
    void everyRepositoryIsItsMainAndNothingATaskPushed() throws Exception {
        final Path front = upstream("front", "index.html");
        final Path back = upstream("back", "server.go");
        final PoreloContext context = context();
        final Project project = project(front, back);
        // Work a task pushed to the front's gate, waiting for review: never what a reader is given.
        final Repository frontRow = project.repository("front");
        final Path mirror =
                GateSupport.mirror(context, project, java.util.Objects.requireNonNull(frontRow));
        GateSupport.gate(context, project, frontRow, null, null).initialize();
        final Path work = dir.resolve("agent-work");
        git(dir, "clone", "-q", front.toString(), work.toString());
        Files.writeString(work.resolve("unreviewed.txt"), "not approved\n");
        git(work, "add", ".");
        git(work, "commit", "-q", "-m", "pushed by a task");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/porelo/incoming/other-task");
        // And main moved on at the upstream after the mirror was made: the reader gets that too.
        Files.writeString(front.resolve("approved.txt"), "approved\n");
        git(front, "add", ".");
        git(front, "commit", "-q", "-m", "approved since");

        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        final StringWriter err = new StringWriter();
        final List<String> read =
                new WorkspaceSetup(context, "all", null)
                        .readAll(
                                project,
                                into,
                                new SecretCheck(
                                        context,
                                        project,
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter())),
                                counts,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(read).as("both repositories are read").containsExactly("front", "back");
        assertThat(tree(into.resolve("front")))
                .as("the front's main as it stands at its upstream, and nothing a task pushed")
                .containsExactly("", "approved.txt", "index.html");
        assertThat(tree(into.resolve("back"))).containsExactly("", "server.go");
        assertThat(tree(into))
                .as("a reading copy, never a repository the host might run git in")
                .noneMatch(path -> path.endsWith(".git") || path.contains(".git/"))
                .noneMatch(path -> path.endsWith(".tar"));
        assertThat(err.toString())
                .as("the project's own repository has nothing yet, and is named as not read")
                .contains("repository 'shop' is not read");
        assertThat(into.resolve("shop")).doesNotExist();
        assertThat(told)
                .as("counted before the first and after each one, the one left out too")
                .containsExactly("reading shop front back", "0/3", "1/3", "2/3", "3/3");
        // Written as the person, root in the container; the agent there is another uid. Whatever
        // umask the daemon runs with, every directory is entered and every file read by it.
        try (var each = Files.walk(into)) {
            for (final Path path : each.toList()) {
                assertThat(
                                java.nio.file.attribute.PosixFilePermissions.toString(
                                                Files.getPosixFilePermissions(path))
                                        .substring(6))
                        .as("%s for the agent's uid", path)
                        .isEqualTo(Files.isDirectory(path) ? "r-x" : "r--");
            }
        }
    }

    @Test
    void aRepositoryAtAHostThisMachineNeverMetIsNamedWithHowToTrustIt() throws Exception {
        // Every other repository is read; only this one is left out, and the way on is said for
        // it as a task on it alone says it.
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project =
                project(front, front)
                        .withRepositories(
                                List.of(
                                        new Repository("front", front.toString()),
                                        new Repository("back", "git@" + UNMET + ":shop/back.git")));
        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        final StringWriter err = new StringWriter();

        final List<String> read =
                new WorkspaceSetup(context, "all", null)
                        .readAll(
                                project,
                                into,
                                new SecretCheck(
                                        context,
                                        project,
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter())),
                                counts,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(read).containsExactly("front");
        assertThat(err.toString())
                .contains("repository 'back' is not read")
                .contains(
                        "this machine has never met "
                                + UNMET
                                + ", so it stopped rather than deciding for you")
                .contains("'porelo credentials trust-host " + UNMET + "'");
    }

    @Test
    void aRepositoryTheHostDoesNotCarryIsNamedOnceAndNeverCloned() throws Exception {
        // A host carrying two of the project's three: the third has no copy on its forge, and a
        // clone of it would only put a git failure into the agent's output.
        final Path host = dir.resolve("host");
        final org.fuin.porelo.testing.FakeCommandRunner commands =
                new org.fuin.porelo.testing.FakeCommandRunner();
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
        final PoreloContext context =
                new PoreloContext(
                                commands,
                                new PoreloPaths(
                                        xdg,
                                        dir.resolve("bin"),
                                        dir.resolve("hooks"),
                                        dir.resolve("agents"),
                                        host.resolve("porelo-host"),
                                        host),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        Files.createDirectories(host.resolve("organization/projects"));
        Files.writeString(
                host.resolve("organization/projects/shop.json"),
                """
                {"project":"shop","revision":"r","address":"git@central.example:acme/shop.git",
                 "signing_keys":[],"host":"build","repositories":["front","back"]}
                """);
        final Project project =
                project(dir.resolve("unused"), dir.resolve("unused"))
                        .withRepositories(
                                List.of(central("front"), central("back"), central("core")));
        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();

        new WorkspaceSetup(context, "all", null)
                .readAll(
                        project,
                        into,
                        new SecretCheck(
                                context,
                                project,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter())),
                        counts,
                        new PrintWriter(out),
                        new PrintWriter(err));

        assertThat(err.toString())
                .as("no error line for a repository this machine does not carry")
                .doesNotContain("'core'");
        assertThat(out.toString())
                .as("the one left out is named once, in one line")
                .containsOnlyOnce("not on this machine: core" + System.lineSeparator());
        assertThat(commands.lines())
                .as("nothing is run for it")
                .noneMatch(line -> line.contains("acme/core"));
        assertThat(told)
                .as("what this machine does not carry is no part of the count")
                .containsExactly("reading shop front back", "0/3", "1/3", "2/3", "3/3");
        assertThat(into.resolve("core")).doesNotExist();
    }

    /** A repository a host takes from its central address. */
    private static Repository central(String name) {
        final String central = "git@central.example:acme/" + name + ".git";
        return new Repository(
                name, central, "", null, null, null, Repository.REVIEW_REQUIRED, central);
    }

    @Test
    void aProjectWithNothingToReadReadsNothing() throws Exception {
        final PoreloContext context = context();
        final Project project = project(dir.resolve("missing-front"), dir.resolve("missing-back"));
        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        final StringWriter err = new StringWriter();

        final List<String> read =
                new WorkspaceSetup(context, "all", null)
                        .readAll(
                                project,
                                into,
                                new SecretCheck(
                                        context,
                                        project,
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter())),
                                counts,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(read).as("no repository could be read").isEmpty();
        assertThat(err.toString())
                .contains("repository 'front' is not read")
                .contains("repository 'back' is not read")
                .contains("repository 'shop' is not read");
        assertThat(tree(into)).as("nothing half written is left").containsExactly("");
    }

    private List<String> readAll(
            final PoreloContext context,
            final WorkspaceSetup setup,
            final Project project,
            final Path into,
            final StringWriter out,
            final StringWriter err)
            throws Exception {
        return setup.readAll(
                project,
                into,
                new SecretCheck(context, project, new PrintWriter(out), new PrintWriter(err)),
                counts,
                new PrintWriter(out),
                new PrintWriter(err));
    }

    // Harm: a task judges code by a state its repository left behind, and nobody can tell.
    @Test
    void aRepositoryWhoseHostDoesNotAnswerIsLeftOutThoughAnOlderCopyIsKept() throws Exception {
        final Path front = upstream("front", "index.html");
        final Path back = upstream("back", "server.go");
        final PoreloContext context = context();
        final Project project = project(front, back);
        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        final WorkspaceSetup setup = new WorkspaceSetup(context, "all", null);
        assertThat(readAll(context, setup, project, into, new StringWriter(), new StringWriter()))
                .as("both copies are kept now")
                .containsExactly("front", "back");
        assertThat(setup.unanswered()).isFalse();
        told.clear();
        silent.add(front.toString());
        final StringWriter err = new StringWriter();

        final List<String> read = readAll(context, setup, project, into, new StringWriter(), err);

        assertThat(read).as("the others are read").containsExactly("back");
        assertThat(into.resolve("front")).as("nothing of the older copy").doesNotExist();
        assertThat(told).last().as("the count ends at the full number").isEqualTo("3/3");
        assertThat(err.toString())
                .contains("repository 'front' is not read")
                .contains("did not answer");

        final Project broken =
                project.withRepositories(
                        List.of(
                                new Repository("front", front.toString()),
                                new Repository("gone", dir.resolve("no-repository").toString())));
        assertThat(readAll(context, setup, broken, into, new StringWriter(), new StringWriter()))
                .as("one host is silent, the other says there is no such repository")
                .isEmpty();
        assertThat(setup.unanswered()).as("so not the network alone is missing").isFalse();

        silent.add(back.toString());
        assertThat(readAll(context, setup, project, into, new StringWriter(), new StringWriter()))
                .as("without a network nothing is read")
                .isEmpty();
        assertThat(setup.unanswered())
                .as("the start may go on, though the project's own has no address")
                .isTrue();
    }

    // Harm: one silent host keeps every repository this machine has no copy of yet from being
    // copied, and several of them add up.
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void aSilentHostOfAFirstCopyKeepsNoOtherFirstCopyWaiting() throws Exception {
        final String unanswered = "https://silent.invalid/acme/front.git";
        final java.util.concurrent.CountDownLatch copied =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean meanwhile =
                new java.util.concurrent.atomic.AtomicBoolean();
        beforeGit =
                command -> {
                    if (command.arguments().contains(unanswered)) {
                        try {
                            // Silent until the other copy is made, or longer than it may keep it.
                            meanwhile.set(copied.await(10, java.util.concurrent.TimeUnit.SECONDS));
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        throw org.fuin.porelo.core.process.CommandException.timedOut(
                                command, java.time.Duration.ofSeconds(30), "");
                    }
                    if (command.arguments().contains("clone")) {
                        copied.countDown();
                    }
                };
        final PoreloContext context = context();
        final Project project =
                project(upstream("front", "index.html"), upstream("back", "server.go"))
                        .withRepositories(
                                List.of(
                                        new Repository("front", unanswered),
                                        new Repository(
                                                "back", dir.resolve("upstreams/back").toString())));
        final StringWriter err = new StringWriter();

        final List<String> read =
                readAll(
                        context,
                        new WorkspaceSetup(context, "all", null),
                        project,
                        dir.resolve("state").resolve("all"),
                        new StringWriter(),
                        err);

        assertThat(meanwhile).as("the other copy was made meanwhile").isTrue();
        assertThat(read).containsExactly("back");
        assertThat(err.toString())
                .contains("repository 'front' is not read")
                .contains("silent.invalid did not answer");
    }

    // Harm: the task is given files no secret check has seen.
    @Test
    void filesOfAnEarlierStartThatCannotBeRemovedRefuseTheStart() throws Exception {
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, front);
        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        final Path kept = Files.createDirectories(into.resolve("front"));
        Files.writeString(kept.resolve("stale.txt"), "left behind\n");
        Files.setPosixFilePermissions(
                kept, java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    readAll(
                                            context,
                                            new WorkspaceSetup(context, "all", null),
                                            project,
                                            into,
                                            new StringWriter(),
                                            new StringWriter()))
                    .isInstanceOf(java.io.IOException.class)
                    .hasMessageContaining(into.toString());
        } finally {
            Files.setPosixFilePermissions(
                    kept, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    // Harm: where the project refuses secrets, a tree nobody could scan reaches the agent.
    @Test
    void aScanThatCannotRunRefusesTheStartWhereTheProjectRefusesSecrets() throws Exception {
        final Path front = upstream("front", "index.html");
        final Path back = upstream("back", "server.go");
        final PoreloContext context = context();
        final Project project =
                ProjectReader.read(
                                new StringReader(
                                        """
                                        project:
                                          name: shop
                                          security_class: guarded
                                          secrets: refuse
                                        image:
                                          from: ubuntu:24.04
                                        """),
                                "test")
                        .withRepositories(
                                List.of(
                                        new Repository("front", front.toString()),
                                        new Repository("back", back.toString())));
        scanFails = true;
        final StringWriter err = new StringWriter();
        final SecretCheck secrets =
                new SecretCheck(
                        context,
                        project,
                        new PrintWriter(new StringWriter()),
                        new PrintWriter(err));

        final List<String> read =
                new WorkspaceSetup(context, "all", null)
                        .readAll(
                                project,
                                dir.resolve("state").resolve("all"),
                                secrets,
                                counts,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(err));

        assertThat(secrets.refused()).as("the start ends").isTrue();
        assertThat(read).as("none after the one that could not be scanned").containsOnly("front");
        assertThat(err.toString()).contains("could not be scanned for credentials");
    }

    // Harm: six threads ask a person for the same passphrase at the same moment.
    @Test
    void aShutVaultIsAskedForOnceHoweverManyRepositoriesNeedIt() throws Exception {
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        final PoreloContext context =
                context()
                        .asking(
                                prompt -> {
                                    asked.incrementAndGet();
                                    return null;
                                });
        context.vault()
                .write(
                        Map.of("other", org.fuin.porelo.vault.VaultEntry.of("marker")),
                        "a passphrase".toCharArray());
        org.fuin.porelo.app.model.CredentialSeams.recordOnly(
                new org.fuin.porelo.app.model.CredentialDeclarations(context),
                new org.fuin.porelo.core.credential.Credential(
                        "forge",
                        org.fuin.porelo.core.credential.Credential.Instance.at(
                                "git", "https://forge.invalid"),
                        null,
                        org.fuin.porelo.app.account.NeedCredentials.PERSON,
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false));
        final List<Repository> three =
                Stream.of("a", "b", "c")
                        .map(name -> new Repository(name, "https://forge.invalid/" + name + ".git"))
                        .toList();
        three.forEach(each -> silent.add(String.valueOf(each.upstream())));
        final Project project = project(dir, dir).withRepositories(three);

        readAll(
                context,
                new WorkspaceSetup(context, "all", null),
                project,
                dir.resolve("state").resolve("all"),
                new StringWriter(),
                new StringWriter());

        assertThat(asked.get()).as("questions for the passphrase").isEqualTo(1);
    }

    // Harm: a start of one repository shows a count of one, or a doubled name a count never
    // reached.
    @Test
    void oneRepositoryIsNotCountedHoweverOftenItIsNamed() throws Exception {
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, front);
        final Repository row = java.util.Objects.requireNonNull(project.repository("front"));

        final List<String> read =
                new WorkspaceSetup(context, "one", null)
                        .readAll(
                                project,
                                List.of(row, row),
                                dir.resolve("state").resolve("one"),
                                new SecretCheck(
                                        context,
                                        project,
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter())),
                                counts,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(read).containsExactly("front");
        assertThat(told).as("no count for a single repository").isEmpty();
    }

    @Test
    void whatAnEarlierStartOfTheSameNameLeftIsReadAnew() throws Exception {
        // The trees are kept with the account's state; one a killed task never had removed must
        // not make every repository "already exist" for the next start of its name.
        final Path front = upstream("front", "index.html");
        final Path back = upstream("back", "server.go");
        final PoreloContext context = context();
        final Project project = project(front, back);
        final Path into = dir.resolve("state").resolve("repositories").resolve("porelo-shop-all");
        Files.createDirectories(into.resolve("front"));
        Files.writeString(into.resolve("front").resolve("stale.txt"), "left behind\n");

        final List<String> read =
                new WorkspaceSetup(context, "all", null)
                        .readAll(
                                project,
                                into,
                                new SecretCheck(
                                        context,
                                        project,
                                        new PrintWriter(new StringWriter()),
                                        new PrintWriter(new StringWriter())),
                                counts,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(read).containsExactly("front", "back");
        assertThat(tree(into.resolve("front"))).containsExactly("", "index.html");
    }

    @Test
    void aStartInAShallowCloneIsRefusedAndWorksOnceTheCloneIsWhole() throws Exception {
        final Path whole = upstream("shop", "index.html");
        Files.writeString(
                whole.resolve("project.yml"),
                "project:\n  name: shop\n  security_class: guarded\nimage:\n  from: ubuntu:24.04\n");
        git(whole, "add", ".");
        git(whole, "commit", "-q", "-m", "second");
        final Path shallow = dir.resolve("shallow");
        git(dir, "clone", "-q", "--depth", "1", "file://" + whole, shallow.toString());
        final PoreloContext context = context();
        new org.fuin.porelo.app.account.ProjectRegistry(
                        context.paths().projects().projectRegistry())
                .remember("shop", shallow.resolve("project.yml"));
        final Project project = ProjectReader.plain().read(shallow.resolve("project.yml"));
        final WorkspaceSetup setup = new WorkspaceSetup(context, "t", null);

        final TaskWorkspace refused =
                setup.openWorkspace(
                        project,
                        true,
                        new PrintWriter(new StringWriter()),
                        new PrintWriter(new StringWriter()));

        assertThat(refused).isNull();
        assertThat(setup.refusal())
                .as("a start without its workspace would go on with nothing to work on")
                .startsWith("'t' cannot start: ")
                .contains("fetch --unshallow");

        git(shallow, "fetch", "-q", "--unshallow");

        assertThat(
                        setup.openWorkspace(
                                project,
                                true,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter())))
                .isNotNull();
        assertThat(setup.refusal()).isNull();
    }

    @Test
    void aNewTaskInAGuardedProjectInheritsNoLandedWorkOfAnEarlierTaskOfItsName() throws Exception {
        // Its row and a reader naming it would hand on a removed task's work as the new one's.
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, upstream("back", "server.go"));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        final String commit = git(front, "rev-parse", "HEAD");
        gate.recordLanded("foo-1", "porelo/foo-1", commit);
        gate.recordLanded("foo-10", "porelo/foo-10", commit);
        final Path mirror = GateSupport.mirror(context, project, frontRow);

        final TaskWorkspace workspace =
                new WorkspaceSetup(context, "foo-1", null, "front")
                        .openWorkspace(
                                project,
                                true,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(workspace).as("the new task starts").isNotNull();
        assertThat(org.fuin.porelo.gate.GitGate.landedIn(mirror, "foo-1"))
                .as("the new task of the name has landed nothing")
                .isEmpty();
        assertThat(org.fuin.porelo.gate.GitGate.landedIn(mirror, "foo-10"))
                .as("another task's work stays where it landed")
                .containsExactly(new org.fuin.porelo.gate.GitGate.Landed("porelo/foo-10", commit));
    }

    @Test
    void aGuardedStartRefusedForEarlierWorkKeepsThatWorkAndWhereItsNameLanded() throws Exception {
        // In a guarded project the earlier task's ref may hold work nobody reviewed yet.
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, upstream("back", "server.go"));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        final String commit = git(front, "rev-parse", "HEAD");
        gate.recordLanded("foo-1", "porelo/foo-1", commit);
        final Path mirror = GateSupport.mirror(context, project, frontRow);
        final Path work = dir.resolve("agent-work");
        git(dir, "clone", "-q", front.toString(), work.toString());
        git(work, "commit", "--allow-empty", "-q", "-m", "unreviewed");
        git(work, "push", "-q", mirror.toString(), "HEAD:refs/porelo/incoming/foo-1");
        final String unreviewed = git(work, "rev-parse", "HEAD");

        final WorkspaceSetup setup = new WorkspaceSetup(context, "foo-1", null, "front");
        final TaskWorkspace workspace =
                setup.openWorkspace(
                        project,
                        true,
                        new PrintWriter(new StringWriter()),
                        new PrintWriter(new StringWriter()));

        assertThat(workspace).as("refused for the earlier work").isNull();
        assertThat(setup.refusal()).isNotNull();
        assertThat(git(mirror, "rev-parse", "refs/porelo/incoming/foo-1"))
                .as("the earlier task's unreviewed work is never lost")
                .isEqualTo(unreviewed);
        assertThat(org.fuin.porelo.gate.GitGate.landedIn(mirror, "foo-1"))
                .as("a start that does not happen changes nothing")
                .containsExactly(new org.fuin.porelo.gate.GitGate.Landed("porelo/foo-1", commit));
    }

    @Test
    void anOnlineTasksLandedWorkIsABaseAfterItsRemovalUntilANewTaskTakesItsName() throws Exception {
        // The task named in fromLanded is usually removed by the time the next one starts.
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project =
                ProjectReader.read(
                                new StringReader(
                                        """
                                        project:
                                          name: shop
                                          security_class: online
                                          central: "https://central.example.org"
                                        image:
                                          from: ubuntu:24.04
                                        """),
                                "test")
                        .withRepositories(List.of(new Repository("front", front.toString())));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        final String commit = git(front, "rev-parse", "HEAD");
        gate.recordLanded("a", "porelo/a", commit);
        gate.forget("a");
        gate.releaseBase("a");

        assertThat(
                        org.fuin.porelo.gate.GitGate.landedBase(gate.mirror(), "b", "a", null, null)
                                .commit())
                .isEqualTo(commit);
        gate.keepBase("b", commit);
        assertThat(
                        org.fuin.porelo.gate.GitGate.landedBase(
                                        gate.mirror(), "c", "a", null, commit)
                                .commit())
                .isEqualTo(commit);

        final TaskWorkspace again =
                new WorkspaceSetup(context, "a", null, "front")
                        .openWorkspace(
                                project,
                                true,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter()));

        assertThat(again).as("a new task of the name starts").isNotNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                org.fuin.porelo.gate.GitGate.landedBase(
                                        gate.mirror(), "d", "a", null, null))
                .as("the earlier task's landed work is gone")
                .isInstanceOf(org.fuin.porelo.gate.LandedBaseRefused.class);
        assertThat(gate.baseRef("b")).as("what started on it keeps its base").isNotNull();
    }

    @Test
    void aNewTaskIsNotGivenTheBaseOfAnEarlierOneOfItsName() throws Exception {
        // Its signature check would otherwise leave out commits it never started from.
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, upstream("back", "server.go"));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        gate.keepBase("b", git(front, "rev-parse", "HEAD"));

        new WorkspaceSetup(context, "b", null, "front")
                .openWorkspace(
                        project,
                        true,
                        new PrintWriter(new StringWriter()),
                        new PrintWriter(new StringWriter()));

        assertThat(gate.baseRef("b")).isNull();
    }

    @Test
    void aStartIsRefusedWhileRescuedWorkWaitsThatIsReviewedAgainstAnEarlierBase() throws Exception {
        // Harm: the rescue would be reviewed against the new task's base, not the one it is from.
        final Rescued rescued = rescued(true);

        final WorkspaceSetup setup = new WorkspaceSetup(rescued.context(), "b", null, "front");

        assertThat(opened(setup, rescued)).as("refused for the rescued work").isNull();
        assertThat(setup.refusal())
                .contains("b-rescued waits at the gate")
                .contains(rescued.commit())
                .contains("porelo gate reject");
        assertThat(setup.freeName()).isEqualTo("b-2");
        assertThat(git(rescued.gate().mirror(), "rev-parse", "refs/porelo/base/b"))
                .as("the earlier base, unchanged")
                .isEqualTo(rescued.base());
    }

    @Test
    void aStartOnLandedWorkIsRefusedWhileRescuedWorkOfItsNameWaits() throws Exception {
        final Rescued rescued = rescued(false);
        final WorkspaceSetup setup = new WorkspaceSetup(rescued.context(), "b", null, "front");
        setup.onLandedWork(new LandedBase("a", null, null));

        assertThat(opened(setup, rescued)).isNull();
        assertThat(setup.refusal()).contains("b-rescued waits at the gate");
        assertThat(rescued.gate().baseRef("b")).as("no base is made").isNull();
    }

    @Test
    void aStartIsRefusedWhileRescuedWorkOfItsNameWaitsThatHadNoBase() throws Exception {
        // Harm: the new task's gate showed it the earlier task's rescued work, which nobody had
        // judged, and let it replace or delete that work.
        final Rescued rescued = rescued(false);
        final WorkspaceSetup setup = new WorkspaceSetup(rescued.context(), "b", null, "front");

        assertThat(opened(setup, rescued)).as("refused for the rescued work").isNull();
        assertThat(setup.refusal()).contains("b-rescued waits at the gate");
        assertThat(setup.freeName()).isEqualTo("b-2");
        assertThat(git(rescued.gate().mirror(), "rev-parse", "refs/porelo/rescued/b"))
                .as("the rescued work still waits")
                .isEqualTo(rescued.commit());
    }

    @ParameterizedTest
    @CsvSource({"b,", "a,0123456789012345678901234567890123456789", "nobody,"})
    void aStartItsLandedWorkRefusesForgetsNothingOfTheEarlierTaskOfItsName(
            final String from, final String commit) throws Exception {
        // Harm: a refused start that made nothing takes the only record of work that landed.
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, upstream("back", "server.go"));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        final String landed = git(front, "rev-parse", "HEAD");
        gate.recordLanded("a", "porelo/a", landed);
        gate.recordLanded("b", "porelo/b", landed);
        gate.keepBase("b", landed);
        final WorkspaceSetup setup = new WorkspaceSetup(context, "b", null, "front");
        setup.onLandedWork(new LandedBase(from, null, commit));

        setup.openWorkspace(
                project,
                true,
                new PrintWriter(new StringWriter()),
                new PrintWriter(new StringWriter()));

        assertThat(
                        org.fuin.porelo.gate.GitGate.landedBase(gate.mirror(), "c", "b", null, null)
                                .commit())
                .as("what the earlier task landed")
                .isEqualTo(landed);
        assertThat(gate.baseRef("b")).as("the earlier task's base").isNotNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> setup.keepLandedWork(gate))
                .as("the start is refused where it keeps its base")
                .isInstanceOf(org.fuin.porelo.gate.LandedBaseRefused.class);
    }

    @Test
    void onlyAnOnlineStartThatGoesOnInAPullRequestOpensOnABranchTheUpstreamHolds()
            throws Exception {
        final Rescued online = onlineWithAnEarlierTask();
        final WorkspaceSetup own = new WorkspaceSetup(online.context(), "n", null, "front");
        own.forgeBranch("porelo/held");
        assertThat(opened(own, online)).as("a branch of its own").isNull();

        final WorkspaceSetup goingOn = new WorkspaceSetup(online.context(), "n", null, "front");
        goingOn.forgeBranch("porelo/held");
        goingOn.goingOn(true);
        assertThat(opened(goingOn, online)).as("the pull request's branch").isNotNull();
    }

    /** An online project whose earlier task {@code b} left its last push and where it landed. */
    private Rescued onlineWithAnEarlierTask() throws Exception {
        final Path front = upstream("front", "index.html");
        git(front, "branch", "porelo/held");
        final PoreloContext context = context();
        final Project project =
                ProjectReader.read(
                                new StringReader(
                                        """
                                        project:
                                          name: shop
                                          security_class: online
                                          central: "https://central.example.org"
                                        image:
                                          from: ubuntu:24.04
                                        """),
                                "test")
                        .withRepositories(List.of(new Repository("front", front.toString())));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        final String base = git(front, "rev-parse", "HEAD");
        final Path work = dir.resolve("agent-work");
        git(dir, "clone", "-q", front.toString(), work.toString());
        git(work, "commit", "--allow-empty", "-q", "-m", "nobody accepted it");
        git(work, "push", "-q", gate.mirror().toString(), "HEAD:refs/porelo/incoming/b");
        final String commit = git(work, "rev-parse", "HEAD");
        gate.recordLanded("a", "porelo/a", commit);
        gate.recordLanded("b", "porelo/b", commit);
        return new Rescued(context, project, gate, base, commit);
    }

    @ParameterizedTest
    @CsvSource({"nobody,porelo/new", "a,porelo/held"})
    void anOnlineStartThatIsRefusedForgetsNothingOfTheEarlierTaskOfItsName(
            final String from, final String forge) throws Exception {
        // Harm: the record of the earlier task's last push goes, and nothing started.
        final Rescued online = onlineWithAnEarlierTask();
        final WorkspaceSetup setup = new WorkspaceSetup(online.context(), "b", null, "front");
        setup.onLandedWork(new LandedBase(from, null, null));
        setup.forgeBranch(forge);

        opened(setup, online);

        assertThat(online.gate().resolves("refs/porelo/incoming/b")).as("its last push").isTrue();
        assertThat(online.gate().landed("b")).as("where it landed").hasSize(1);
    }

    @Test
    void anOnlineStartIsRefusedNamingAPushThatArrivedWhileTheEarlierTaskWasForgotten()
            throws Exception {
        // Harm: the push was deleted unseen, or the start went on without its workspace.
        final Rescued online = onlineWithAnEarlierTask();
        final Path work = dir.resolve("agent-work");
        final String[] newer = {null};
        beforeGit =
                command -> {
                    if (newer[0] == null
                            && command.arguments().contains("update-ref")
                            && command.arguments().contains("-d")
                            && command.arguments().contains("refs/porelo/incoming/b")) {
                        git(work, "commit", "--allow-empty", "-q", "-m", "pushed meanwhile");
                        git(
                                work,
                                "push",
                                "-q",
                                online.gate().mirror().toString(),
                                "HEAD:refs/porelo/incoming/b");
                        newer[0] = git(work, "rev-parse", "HEAD");
                    }
                };
        final WorkspaceSetup setup = new WorkspaceSetup(online.context(), "b", null, "front");
        final int before = other.invocations().size();

        assertThat(opened(setup, online)).as("no workspace").isNull();

        assertThat(newer[0]).as("the newer push really arrived").isNotNull();
        assertThat(setup.refusal())
                .as("refused, naming the push that waits")
                .contains("'b' cannot start")
                .contains(newer[0]);
        assertThat(git(online.gate().mirror(), "rev-parse", "refs/porelo/incoming/b"))
                .as("the newer push waits")
                .isEqualTo(newer[0]);
        assertThat(online.gate().landed("b")).as("nothing of the task was forgotten").hasSize(1);
        assertThat(
                        online.context()
                                .paths()
                                .tasks()
                                .identity(
                                        org.fuin.porelo.core.project.ContainerName.of(
                                                online.project(), "b")))
                .as("no claim")
                .doesNotExist();
        assertThat(other.invocations().subList(before, other.invocations().size()))
                .as("no container, nor any command but git")
                .isEmpty();
    }

    @Test
    void aTaskStartedOnUnacceptedWorkHasNoPushOfItsNameBeforeItsFirst() throws Exception {
        // Harm: what the name's ref held before a push is not judged, so it would stand for the
        // base nobody accepted.
        final Rescued online = onlineWithAnEarlierTask();
        assertThat(online.gate().accepted(online.commit())).isFalse();
        final WorkspaceSetup setup = new WorkspaceSetup(online.context(), "b", null, "front");
        setup.onLandedWork(new LandedBase("a", null, null));
        setup.forgeBranch("porelo/new");
        assertThat(opened(setup, online)).isNotNull();
        setup.keepLandedWork(online.gate());
        assertThat(online.gate().resolves("refs/porelo/base/b")).isTrue();
        assertThat(online.gate().resolves("refs/porelo/incoming/b")).as("online").isFalse();

        final Project guarded = project(dir.resolve("upstreams/front"), upstream("back", "b.go"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(
                        online.context(),
                        guarded,
                        java.util.Objects.requireNonNull(guarded.repository("front")),
                        null,
                        null);
        final WorkspaceSetup next = new WorkspaceSetup(online.context(), "n", null, "front");
        next.onLandedWork(new LandedBase("a", null, null));
        assertThat(
                        next.openWorkspace(
                                guarded,
                                true,
                                new PrintWriter(new StringWriter()),
                                new PrintWriter(new StringWriter())))
                .isNotNull();
        next.keepLandedWork(gate);
        assertThat(gate.resolves("refs/porelo/base/n")).isTrue();
        assertThat(gate.resolves("refs/porelo/incoming/n")).as("guarded").isFalse();
    }

    @Test
    void theCommitThatWasCheckedIsTheBaseHoweverItsSourceMovesAfter() throws Exception {
        // Harm: a start refused, or on other work, after the earlier task's records are gone.
        final Rescued rescued = rescued(false);
        rescued.gate().recordLanded("a", "porelo/a", rescued.base());
        final WorkspaceSetup setup = new WorkspaceSetup(rescued.context(), "n", null, "front");
        setup.onLandedWork(new LandedBase("a", null, rescued.base()));
        assertThat(opened(setup, rescued)).isNotNull();
        rescued.gate().recordLanded("a", "porelo/a", rescued.commit());

        assertThat(setup.keepLandedWork(rescued.gate()).commit()).isEqualTo(rescued.base());
        assertThat(git(rescued.gate().mirror(), "rev-parse", "refs/porelo/base/n"))
                .isEqualTo(rescued.base());
    }

    /** A gate where work rescued from an earlier task {@code b} waits. */
    private record Rescued(
            PoreloContext context,
            Project project,
            org.fuin.porelo.gate.GitGate gate,
            String base,
            String commit) {}

    private Rescued rescued(final boolean onBase) throws Exception {
        final Path front = upstream("front", "index.html");
        final PoreloContext context = context();
        final Project project = project(front, upstream("back", "server.go"));
        final Repository frontRow = java.util.Objects.requireNonNull(project.repository("front"));
        final org.fuin.porelo.gate.GitGate gate =
                GateSupport.gate(context, project, frontRow, null, null);
        gate.initialize();
        final String base = git(front, "rev-parse", "HEAD");
        if (onBase) {
            gate.keepBase("b", base);
        }
        final Path work = dir.resolve("agent-work");
        git(dir, "clone", "-q", front.toString(), work.toString());
        git(work, "commit", "--allow-empty", "-q", "-m", "rescued");
        git(work, "push", "-q", gate.mirror().toString(), "HEAD:refs/porelo/rescued/b");
        return new Rescued(context, project, gate, base, git(work, "rev-parse", "HEAD"));
    }

    private static @org.jspecify.annotations.Nullable TaskWorkspace opened(
            final WorkspaceSetup setup, final Rescued rescued) {
        return setup.openWorkspace(
                rescued.project(),
                true,
                new PrintWriter(new StringWriter()),
                new PrintWriter(new StringWriter()));
    }
}
