package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards against selecting, resuming or reviewing a different line of development. */
class TaskBaseTest {
    @TempDir Path dir;
    private final ProcessCommandRunner runner = new ProcessCommandRunner();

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
        final var other = new org.fuin.porelo.testing.FakeCommandRunner();
        return new PoreloContext(
                        command ->
                                command.program().equals("git")
                                        ? runner.run(command)
                                        : other.run(command),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private Project project(String extra) {
        return ProjectReader.read(
                new StringReader(
                        """
                project:
                  name: app
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """
                                + extra),
                "test");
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
        return runner.runOrFail(
                        new Command(
                                all,
                                in,
                                Map.of(
                                        "GIT_CONFIG_GLOBAL",
                                        "/dev/null",
                                        "GIT_CONFIG_NOSYSTEM",
                                        "1"),
                                null))
                .standardOutput()
                .strip();
    }

    private Path checkout() throws Exception {
        final Path checkout = Files.createDirectories(dir.resolve("checkout"));
        git(checkout, "init", "-q", "-b", "main");
        Files.writeString(
                checkout.resolve("project.yml"),
                """
                project:
                  name: app
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """);
        git(checkout, "add", ".");
        git(checkout, "commit", "-q", "-m", "initial");
        git(checkout, "branch", "develop");
        return checkout;
    }

    @Test
    void explicitThenCheckoutThenProjectThenDefaultDecideTheStartingBranch() throws Exception {
        final Path checkout = checkout();
        final Path mirror = dir.resolve("mirror.git");
        git(dir, "clone", "-q", "--mirror", checkout.toString(), mirror.toString());
        git(checkout, "checkout", "-q", "develop");
        final Project project = project("base_branch: main\n");
        final PoreloContext context = context();
        final TaskBase requested =
                TaskBase.requested(context, project, project.ownRepository(), checkout, null);
        final TaskBase fromCheckout = TaskBase.select(context, project, mirror, requested);
        assertThat(fromCheckout)
                .as("a checkout on develop is not redirected to main by project settings")
                .extracting(TaskBase::branch, TaskBase::source)
                .containsExactly("develop", "CHECKOUT");
        assertThat(fromCheckout.checkout())
                .as("the checkout's place, for the start to bring the mirror up to it")
                .isEqualTo(checkout.toRealPath());
        assertThat(
                        TaskBase.select(
                                context,
                                project,
                                mirror,
                                TaskBase.requested(
                                        context,
                                        project,
                                        project.ownRepository(),
                                        checkout,
                                        "main")))
                .as("an explicit choice overrides the checkout")
                .isEqualTo(new TaskBase("main", "FROM"));
        assertThat(TaskBase.select(context, project("base_branch: develop\n"), mirror, null))
                .as("without a checkout the configured branch is used")
                .isEqualTo(new TaskBase("develop", "PROJECT"));
        assertThat(TaskBase.select(context, project(""), mirror, null))
                .as("only an unconfigured start uses the repository default")
                .isEqualTo(new TaskBase("main", "DEFAULT"));
    }

    @Test
    void detachedAndUnpublishedBranchesRefuseBeforeTheWorkspaceIsMade() throws Exception {
        final Path checkout = checkout();
        final Path mirror = dir.resolve("mirror.git");
        git(dir, "clone", "-q", "--mirror", checkout.toString(), mirror.toString());
        git(checkout, "checkout", "-q", "--detach");
        final Project project = project("");
        final PoreloContext context = context();
        assertThatThrownBy(
                        () ->
                                TaskBase.requested(
                                        context, project, project.ownRepository(), checkout, null))
                .as("a detached checkout cannot silently choose another branch")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("detached")
                .hasMessageContaining("--from");
        assertThat(
                        TaskBase.requested(
                                context, project, project.ownRepository(), checkout, "develop"))
                .as("the person can resolve a detached checkout explicitly")
                .isEqualTo(new TaskBase("develop", "FROM"));
        git(checkout, "checkout", "-q", "-b", "local-only");
        final TaskBase local =
                TaskBase.requested(context, project, project.ownRepository(), checkout, null);
        assertThatThrownBy(() -> TaskBase.select(context, project, mirror, local))
                .as("a local branch cannot silently become main")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("local-only")
                .hasMessageContaining("no branch");
    }

    // Harm: the task's work is reviewed against another branch once its record is read back.
    @Test
    void aCheckoutOnATasksBranchStartsFromACommitKeptForTheTaskAlone() throws Exception {
        final Path checkout = checkout();
        final Path mirror = checkoutMirror(checkout);
        git(checkout, "switch", "-q", "-c", "porelo/earlier");
        final Project project = project("");
        final PoreloContext context = context();

        final TaskBase chosen =
                TaskBase.select(
                        context,
                        project,
                        mirror,
                        TaskBase.requested(
                                context, project, project.ownRepository(), checkout, null));

        assertThat(chosen.branch()).isEqualTo("porelo/earlier");
        assertThat(chosen.ref("next")).isEqualTo("refs/porelo/base/next");
        assertThatThrownBy(
                        () ->
                                TaskBase.select(
                                        context,
                                        WorkTarget.online(project, "https://forge.example/app.git"),
                                        mirror,
                                        chosen))
                .as("an online task, whose pushes nobody reviews")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("git merge porelo/earlier");
        chosen.writeForGate(mirror, "next");
        assertThat(TaskBase.waiting(mirror, "next").ref("next")).isEqualTo("refs/porelo/base/next");
    }

    @Test
    void aMirrorWithNoCommitIsNamedAsARepositoryWithNoCommit() throws Exception {
        final Path empty = Files.createDirectories(dir.resolve("empty"));
        git(empty, "init", "-q", "-b", "main");
        final Path mirror = dir.resolve("empty-mirror.git");
        git(dir, "clone", "-q", "--mirror", empty.toString(), mirror.toString());
        final PoreloContext context = context();
        final Project project = project("");

        assertThatThrownBy(
                        () ->
                                TaskBase.select(
                                        context, project, mirror, new TaskBase("main", "CHECKOUT")))
                .as("a repository without a commit has no branch to start from")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("no commit")
                .hasMessageContaining("git commit");
        assertThatThrownBy(
                        () ->
                                TaskBase.select(
                                        context, project, checkoutMirror(), TaskBase.named("gone")))
                .as("a branch that is really missing keeps its words")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("there is no branch 'gone' in ");
    }

    // Harm: a person who sees the branch at the forge is told to publish it, which it is.
    @Test
    void aBranchTheSourceLacksIsRefusedInWordsThatSayWhereItIsMissing() throws Exception {
        final Path checkout = checkout();
        final Path mirror = checkoutMirror(checkout);
        final PoreloContext context = context();
        final TaskBase asked = TaskBase.named("feature/login");

        assertThatThrownBy(() -> TaskBase.select(context, project(""), mirror, asked))
                .as("guarded, from the checkout, which has not fetched it")
                .isInstanceOf(ProjectException.class)
                .hasMessage(
                        "there is no branch 'feature/login' in "
                                + checkout
                                + ", where this task starts from: if only the forge has it, run"
                                + " 'git fetch' there and switch to it, then start again, or name"
                                + " another branch with --from");

        git(mirror, "config", "remote.origin.url", "https://me:s3cr3t@forge.example/uc/shop.git");
        assertThatThrownBy(
                        () ->
                                TaskBase.select(
                                        context,
                                        WorkTarget.online(
                                                project(""), "https://forge.example/uc/shop.git"),
                                        mirror,
                                        asked))
                .as("online, from the forge itself")
                .isInstanceOf(ProjectException.class)
                .hasMessage(
                        "there is no branch 'feature/login' in https://forge.example/uc/shop.git,"
                                + " where this task starts from: publish it there, then start"
                                + " again, or name another branch with --from");
    }

    private Path checkoutMirror() throws Exception {
        return checkoutMirror(checkout());
    }

    private Path checkoutMirror(final Path checkout) {
        final Path mirror = dir.resolve("mirror.git");
        git(dir, "clone", "-q", "--mirror", checkout.toString(), mirror.toString());
        return mirror;
    }

    @Test
    void anUnrelatedCheckoutDoesNotChooseAnotherRepositoriesBranch() throws Exception {
        final Path checkout = checkout();
        git(checkout, "checkout", "-q", "develop");
        final Project other =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: other
                  security_class: guarded
                  upstream: https://example.org/other.git
                image:
                  from: ubuntu:24.04
                """),
                        "test");
        assertThat(TaskBase.requested(context(), other, other.ownRepository(), checkout, null))
                .as("the caller's unrelated checkout must not change a selected repository")
                .isNull();
    }

    @Test
    void aRestartRetainsTheReviewBase() throws Exception {
        final PoreloContext context = context();
        final String container = "porelo-app-fix";
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        TaskIdentityFixture.record(context.paths(), container, "app", "fix", "a".repeat(64));
        org.fuin.porelo.wire.Sidecar.recordId(state, "a".repeat(64));
        Files.copy(
                context.paths().tasks().taskRecord(container).resolve("sidecar.json"),
                state.resolve("sidecar.json"));
        new TaskBase("develop", "CHECKOUT").writeTo(state);
        new TaskState(context).save(container);
        Files.delete(state.resolve(TaskBase.FILE));
        assertThat(TaskBase.reviewAgainst(context, project(""), "fix"))
                .as("review after a restart compares with the original branch")
                .isEqualTo("refs/heads/develop");
    }

    @Test
    void aTaskOnLandedWorkIsReviewedAgainstItsOwnBaseItsRescueToo() throws Exception {
        // Harm: compared with main, the review shows the other task's commits as this one's.
        final PoreloContext context = context();
        final String container = "porelo-app-fix";
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(container));
        TaskIdentityFixture.record(context.paths(), container, "app", "fix", "a".repeat(64));
        org.fuin.porelo.wire.Sidecar.recordId(state, "a".repeat(64));
        Files.copy(
                context.paths().tasks().taskRecord(container).resolve("sidecar.json"),
                state.resolve("sidecar.json"));
        new TaskBase("porelo/earlier", TaskBase.LANDED).writeTo(state);

        for (final String push : List.of("fix", "fix-rescued")) {
            assertThat(TaskBase.reviewAgainst(context, project(""), push))
                    .as(push)
                    .isEqualTo("refs/porelo/base/fix");
        }
        final Path mirror = checkoutMirror();
        final org.fuin.porelo.gate.GitGate gate =
                new org.fuin.porelo.gate.GitGate(
                        runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null);
        assertThatThrownBy(() -> TaskBase.reviewAgainst(context, project(""), "fix", gate))
                .as("a base that is gone is said, never replaced by main")
                .hasMessageContaining("is absent");
        gate.keepBase("fix", git(mirror, "rev-parse", "main"));
        assertThat(TaskBase.reviewAgainst(context, project(""), "fix", gate))
                .isEqualTo("refs/porelo/base/fix");
    }

    @Test
    void theBranchOfATaskWithoutARecordKeepsItsOwnCommitWhenTheMirrorsHeadMoves() throws Exception {
        // Harm: a review names one branch and shows the changes against another.
        final Path mirror = checkoutMirror();
        final org.fuin.porelo.gate.GitGate gate =
                new org.fuin.porelo.gate.GitGate(
                        runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null);
        git(mirror, "symbolic-ref", "HEAD", "refs/heads/main");
        final String main = git(mirror, "rev-parse", "refs/heads/main");

        final TaskBase.Against against = TaskBase.against(context(), project(""), "none", gate);
        git(mirror, "symbolic-ref", "HEAD", "refs/heads/elsewhere");

        assertThat(against.branch()).isEqualTo("main");
        assertThat(gate.reviewBase(against.ref())).as("read after HEAD moved").isEqualTo(main);
    }

    @Test
    void aMirrorWhoseHeadIsATasksOwnBranchNamesNone() throws Exception {
        final Path mirror = checkoutMirror();
        final org.fuin.porelo.gate.GitGate gate =
                new org.fuin.porelo.gate.GitGate(
                        runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null);
        git(mirror, "symbolic-ref", "HEAD", "refs/heads/porelo/other");

        assertThat(TaskBase.against(context(), project(""), "none", gate).branch()).isNull();
    }

    @Test
    void workRescuedFromARemovedTaskIsReviewedAgainstThatTasksBase() throws Exception {
        // Harm: compared with main, the review shows the other task's commits as the rescue's.
        final Path mirror = checkoutMirror();
        final org.fuin.porelo.gate.GitGate gate =
                new org.fuin.porelo.gate.GitGate(
                        runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null);
        gate.keepBase("fix", git(mirror, "rev-parse", "main"));
        new TaskBase("porelo/earlier", TaskBase.LANDED).writeForGate(mirror, "fix");

        assertThat(TaskBase.reviewAgainst(context(), project(""), "fix-rescued", gate))
                .as("no record of the task is left but its mirror's")
                .isEqualTo("refs/porelo/base/fix");
    }

    @Test
    void aReviewSaysWhenItsKeptBaseHoldsWorkNobodyAccepted() throws Exception {
        // Harm: a person approves work that stands on commits nobody read, and is never told.
        final Path mirror = checkoutMirror();
        final org.fuin.porelo.gate.GitGate gate =
                new org.fuin.porelo.gate.GitGate(
                        runner, mirror, org.fuin.porelo.gate.GateMode.GATEKEEPING, null);
        final String main = git(mirror, "rev-parse", "main");
        final String landed =
                git(
                        mirror,
                        "-c",
                        "user.name=T",
                        "-c",
                        "user.email=t@example.com",
                        "commit-tree",
                        main + "^{tree}",
                        "-p",
                        main,
                        "-m",
                        "landed");
        final String ref = "refs/porelo/base/fix";

        assertThat(TaskBase.unacceptedBase(gate, ref, landed))
                .contains(landed.substring(0, 12))
                .doesNotContain("\n");
        assertThat(TaskBase.unacceptedBase(gate, ref, main)).as("on the main branch").isNull();
        assertThat(TaskBase.unacceptedBase(gate, "refs/heads/x", landed)).as("a branch").isNull();
        gate.recordAccepted(landed);
        assertThat(TaskBase.unacceptedBase(gate, ref, landed)).as("accepted").isNull();
    }

    @Test
    void invalidBranchNamesAreRefusedRatherThanUsedAsRevisions() {
        assertThatThrownBy(() -> project("base_branch: HEAD~1\n"))
                .as("configuration accepts a branch, not an arbitrary revision")
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("base_branch");
        assertThatThrownBy(() -> TaskBase.named("--upload-pack=elsewhere"))
                .as("an explicit branch cannot become a git option")
                .isInstanceOf(ProjectException.class);
    }
}
