package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.HoldingRule;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A guarded and an online task of one checkout: each keeps the class and target of its start. */
class OnlineStartTest {

    @TempDir Path dir;

    private PoreloContext context;

    private Path checkout;

    private Path forge;

    @BeforeEach
    void aCheckoutClonedFromAForge() throws IOException {
        context =
                new PoreloContext(
                        new ProcessCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir.resolve("home")),
                                dir.resolve("bin")),
                        arguments -> 0);
        final Path root = dir.toRealPath();
        forge = root.resolve("forge/shop.git");
        checkout = root.resolve("shop");
        git(root, "init", "-q", "--bare", "-b", "main", forge.toString());
        git(root, "init", "-q", "-b", "main", checkout.toString());
        commit("one");
        git(checkout, "remote", "add", "origin", forge.toString());
        git(checkout, "push", "-q", "origin", "main");
    }

    private String git(final Path in, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-C",
                                in.toString(),
                                "-c",
                                "user.name=t",
                                "-c",
                                "user.email=t@example.org",
                                "-c",
                                "commit.gpgsign=false"));
        all.addAll(List.of(arguments));
        final var result = context.runner().run(Command.of(all.toArray(String[]::new)));
        assertThat(result.successful()).as(result.standardError()).isTrue();
        return result.standardOutput().strip();
    }

    private void commit(final String subject) {
        git(checkout, "commit", "-q", "--allow-empty", "-m", subject);
    }

    private Project project() {
        return GateSupport.byName(context, DefaultProject.NAME);
    }

    private static Path containerState(final PoreloContext context, final String container)
            throws IOException {
        return Files.createDirectories(context.paths().tasks().containerState(container));
    }

    /** As a start records it and its agent pushes, in the class the machine it starts on reads. */
    private GitGate pushed(final PoreloContext machine, final String repository, final String task)
            throws IOException {
        final Project settled = GateSupport.byName(machine, DefaultProject.NAME);
        final Repository row = GateSupport.repository(settled, repository);
        final GitGate gate = GateSupport.gate(machine, settled, row, null, null);
        gate.initialize();
        final WorkTarget target =
                WorkTarget.ofStart(machine, settled, row, "porelo/" + task, false);
        target.writeForGate(gate.mirror(), task);
        target.writeTo(containerState(context, "porelo-default-" + task));
        git(checkout, "push", "-q", gate.mirror().toString(), "HEAD:" + GitGate.INCOMING + task);
        return gate;
    }

    // Harm: the gate reads the class from default's file, so an online task's push is held and its
    // comment too, or a guarded task's work leaves unreviewed once one beside it is online.
    @Test
    void aGuardedAndAnOnlineTaskOfOneCheckoutStandSideBySide() throws IOException {
        final String own = WorkOrigin.fromCheckout(context, checkout).repository();
        pushed(context, own, "held");
        final OnlineStart online = OnlineStart.ofCheckout(context, checkout);
        assertThat(online.said(true)).contains(forge.toString());
        final OnlineStart.Made made = online.made();
        pushed(made.context(), made.repository(), "sent");

        final Project project = project();
        assertThat(project.securityClass())
                .as("default's own file stays guarded")
                .isEqualTo(SecurityClass.GUARDED);
        final GitGate sent =
                GateSupport.gateOf(
                        context, project, project.repository(made.repository()), "sent", null);
        final GitGate held =
                GateSupport.gateOf(context, project, project.repository(own), "held", null);
        assertThat(sent.mode()).as("the online task's gate").isEqualTo(GateMode.ONLINE);
        assertThat(held.mode()).as("the guarded task's gate").isEqualTo(GateMode.GATEKEEPING);
        assertThat(made.repository()).as("an entry of its own").isNotEqualTo(own);
        assertThat(sent.mirror()).isNotEqualTo(held.mirror());
        final String work = git(checkout, "rev-parse", "HEAD");
        assertThat(held.passOn("held", "porelo/held", work)).contains("waits for approval");
        assertThat(sent.passOn("sent", "porelo/sent", work)).isNull();
        assertThat(
                        git(
                                forge,
                                "for-each-ref",
                                "--format=%(refname) %(objectname)",
                                "refs/heads/porelo"))
                .as("what reached the forge")
                .isEqualTo("refs/heads/porelo/sent " + work);

        assertThat(
                        GateSupport.gate(context, project, project.repository(own), null, null)
                                .pending())
                .containsExactly("held");
        assertThat(
                        GateSupport.gate(
                                        context,
                                        project,
                                        project.repository(made.repository()),
                                        null,
                                        null)
                                .pending())
                .as("passed on as it came, it waits for nobody, asked without its task too")
                .isEmpty();

        final HoldingRule comments = HoldingRule.of(context);
        assertThat(comments.stillAtOnce("default", "porelo-default-sent")).isTrue();
        assertThat(comments.stillAtOnce("default", "porelo-default-held")).isFalse();
        assertThat(comments.stillAtOnce("default", "porelo-default-unknown"))
                .as("no record")
                .isFalse();

        assertThat(WorkTarget.waiting(held.mirror(), "held").address())
                .isEqualTo(checkout.toString());
        assertThat(WorkTarget.waiting(sent.mirror(), "sent").address()).isEqualTo(forge.toString());
        assertThat(OnlineStart.ofCheckout(context, checkout).made().repository())
                .as("the next online start takes the same entry")
                .isEqualTo(made.repository());
        assertThat(WorkOrigin.fromCheckout(context, checkout).repository())
                .as("and the next guarded one the checkout's")
                .isEqualTo(own);
    }

    // Harm: an online start forgets guarded work of an earlier task of its name, unread.
    @Test
    void inOneMirrorEachPushIsJudgedByItsOwnRecord() throws Exception {
        final String name = new DefaultProject(context).add(forge.toString(), null, "").name();
        pushed(context, name, "held");
        final OnlineStart.Made made = OnlineStart.of(context, DefaultProject.NAME, name).made();
        assertThat(made.repository()).as("one added by its address").isEqualTo(name);

        final GitGate online = pushed(made.context(), name, "sent");

        assertThat(online.mode()).isEqualTo(GateMode.ONLINE);
        assertThat(online.waitingWork("held")).as("still a person's to review").isNotNull();
        assertThat(online.waitingWork("sent")).isNull();
        assertThat(online.pending()).containsExactly("held");
    }

    @Test
    void theCentralItsFilesNameGoesBeforeOriginAndThePersonsFileBeforeTheRepositorys()
            throws IOException {
        Files.writeString(
                checkout.resolve("porelo.yml"),
                "project:\n  central: https://u:secret@forge.example/uc/shop.git\n");
        assertThat(OnlineStart.central(context.runner(), checkout))
                .as("without its credential")
                .isEqualTo("https://forge.example/uc/shop.git");
        Files.writeString(
                checkout.resolve(".porelo.yml"),
                "project:\n  central: https://forge.example/me/shop.git\n");
        assertThat(OnlineStart.ofCheckout(context, checkout).address())
                .isEqualTo("https://forge.example/me/shop.git");
    }

    // Harm: with no address, or one that does not read, the work goes to another place instead.
    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "~", "../shop.git", "\"--upload-pack=x\""})
    void aCentralThatIsNoAddressIsRefusedAndOriginNeverTakenInstead(final String central)
            throws IOException {
        Files.writeString(checkout.resolve("porelo.yml"), "project:\n  central: " + central + "\n");

        assertThatThrownBy(() -> OnlineStart.ofCheckout(context, checkout))
                .isInstanceOf(OnlineStart.Refused.class);
        assertThat(new DefaultProject(context).entries()).isEmpty();
    }

    @Test
    void aCheckoutWithoutAnOriginStartsGuardedAloneAndComesBackIntoItself() {
        git(checkout, "remote", "remove", "origin");

        assertThatThrownBy(() -> OnlineStart.ofCheckout(context, checkout))
                .isInstanceOf(OnlineStart.Refused.class)
                .hasMessageContaining("origin")
                .hasMessageContaining("central");
        assertThat(new DefaultProject(context).entries()).as("nothing made").isEmpty();

        final String own = WorkOrigin.fromCheckout(context, checkout).repository();
        assertThat(
                        WorkTarget.ofStart(
                                context, project(), project().repository(own), "porelo/t", false))
                .isEqualTo(
                        new WorkTarget(WorkTarget.Kind.CHECKOUT, checkout.toString(), "porelo/t"));
    }

    // Harm: a file of the repository, which an agent may have written, makes its tasks online.
    @ParameterizedTest
    @ValueSource(strings = {"online", "guarded", "offline"})
    void aClassInAFileIsRefusedBeforeAnythingIsMade(final String value) throws IOException {
        Files.writeString(
                checkout.resolve(".porelo.yml"), "project:\n  security_class: " + value + "\n");

        for (final Runnable start :
                List.<Runnable>of(
                        () -> WorkOrigin.fromCheckout(context, checkout),
                        () -> OnlineStart.ofCheckout(context, checkout))) {
            assertThatThrownBy(start::run)
                    .isInstanceOf(OnlineStart.Refused.class)
                    .hasMessageContaining(checkout.resolve(".porelo.yml").toString())
                    .hasMessageContaining("--online");
        }
        assertThat(new DefaultProject(context).entries()).isEmpty();
    }

    // Harm: a draft kept outside every checkout, once allowed, still makes tasks online.
    @Test
    void aClassInTheDraftOfARepositoryAddedByItsAddressIsRefusedToo() throws Exception {
        final String name = new DefaultProject(context).add(forge.toString(), null, "").name();
        final Path draft = ToolsDraft.remote(context, name);
        Files.createDirectories(draft.getParent());
        Files.writeString(draft, "project:\n  security_class: online\n");

        assertThatThrownBy(() -> OnlineStart.of(context, DefaultProject.NAME, name))
                .isInstanceOf(OnlineStart.Refused.class)
                .hasMessageContaining(draft.toString());
        final Path file = new DefaultProject(context).file();
        assertThatThrownBy(
                        () -> RepositoryOwnSettings.of(context, file, project().repository(name)))
                .as("before a saved allowance is read")
                .isInstanceOf(OnlineStart.Refused.class)
                .hasMessageContaining("--online");
    }

    // Harm: a commit that is only at 'origin' counts as published where 'central' is another place.
    @Test
    void whatCountsAsPublishedIsTheCentralAddressNeverOrigin() throws IOException {
        final Path central = dir.toRealPath().resolve("forge/central.git");
        git(dir, "clone", "-q", "--bare", forge.toString(), central.toString());
        Files.writeString(
                checkout.resolve(".porelo.yml"), "project:\n  central: " + central + "\n");
        commit("two");
        git(checkout, "push", "-q", "origin", "main");
        final OnlineStart.Made made = OnlineStart.ofCheckout(context, checkout).made();
        final Project project = GateSupport.byName(made.context(), DefaultProject.NAME);
        final Repository row = project.repository(made.repository());
        final GitGate gate = GateSupport.gate(made.context(), project, row, null, null);
        gate.initialize();
        gate.refresh();

        assertThat(OnlineStart.checkout(made.context(), project, row))
                .as("the checkout its starting branch is taken from")
                .isEqualTo(checkout);
        assertThatThrownBy(
                        () ->
                                OnlineStart.requirePublished(
                                        context, checkout, gate.mirror(), "main"))
                .isInstanceOf(ProjectException.class);
        git(checkout, "push", "-q", central.toString(), "main");
        gate.refresh();
        OnlineStart.requirePublished(context, checkout, gate.mirror(), "main");
    }

    @Test
    void askingAboutAnOnlineStartSeesItsEntryAndRecordsNone() throws IOException {
        Files.writeString(
                checkout.resolve("porelo.yml"),
                "project:\n  central: " + forge + "\n  description: mine\n");
        final OnlineStart online = OnlineStart.ofCheckout(context, checkout);

        final Project asked =
                online.asked(
                        (machine, name) -> {
                            final Path file = new DefaultProject(machine).file();
                            final Project read = machine.projectReader().read(file);
                            return RepositoryOwnSettings.of(machine, file, read.repository(name))
                                    .project();
                        });

        assertThat(asked.securityClass())
                .as("its own files merged, and still online")
                .isEqualTo(SecurityClass.ONLINE);
        assertThat(asked.upstream()).isEqualTo(forge.toString());
        assertThat(asked.description()).isEqualTo("mine");
        assertThat(new DefaultProject(context).entries()).isEmpty();
        assertThat(Files.readString(new DefaultProject(context).file()))
                .doesNotContain(forge.toString());
    }

    // Harm: a commit nobody published goes to the forge with the task's first push.
    @Test
    void aBranchTheCheckoutIsAheadOfIsRefused() throws IOException {
        final OnlineStart.Made made = OnlineStart.ofCheckout(context, checkout).made();
        final Project project = GateSupport.byName(made.context(), DefaultProject.NAME);
        final GitGate gate =
                GateSupport.gate(
                        made.context(), project, project.repository(made.repository()), null, null);
        gate.initialize();
        gate.refresh();
        OnlineStart.requirePublished(context, checkout, gate.mirror(), "main");

        commit("two");
        gate.followCheckout(checkout, "main");

        assertThatThrownBy(
                        () ->
                                OnlineStart.requirePublished(
                                        context, checkout, gate.mirror(), "main"))
                .isInstanceOf(ProjectException.class)
                .hasMessageContaining("publish it");
        final var own =
                context.runner()
                        .run(
                                Command.of(
                                        "git",
                                        "-C",
                                        gate.mirror().toString(),
                                        "cat-file",
                                        "-e",
                                        git(checkout, "rev-parse", "HEAD")));
        assertThat(own.successful()).as("nothing of the checkout is in the mirror").isFalse();
    }

    // Harm: a person starting an online review reads that it pushes, which it never does.
    @Test
    void theLineOfATaskThatMayNotPushSaysThatItsCommentsGoOutAndNoCodeChanges() {
        final OnlineStart online = OnlineStart.ofCheckout(context, checkout);

        assertThat(online.said(true)).contains("every push goes on to " + online.address());
        assertThat(online.said(false))
                .contains("comments go out at once", online.address(), "changes no code")
                .doesNotContain("push");
    }
}
