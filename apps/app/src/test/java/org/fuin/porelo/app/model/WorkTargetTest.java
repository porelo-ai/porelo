package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.GitGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Where approved work goes: settled once at the start, and kept with the waiting work. */
class WorkTargetTest {

    private static final String FORGE = "https://forge.example/you/app.git";

    @TempDir Path dir;

    private PoreloContext context;

    private Path checkout;

    private Path mirror;

    @BeforeEach
    void aCheckoutAndAnAddressInDefault() throws Exception {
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
        checkout = Files.createDirectories(dir.resolve("app"));
        final DefaultProject entries = new DefaultProject(context);
        entries.add(checkout.toString(), "app", checkout.toString(), FORGE);
        entries.add(FORGE, "remote", "");
        entries.file();
        mirror = GateSupport.mirror(context, project(), project().repository("app"));
    }

    private Project project() {
        return GateSupport.byName(context, DefaultProject.NAME);
    }

    private WorkTarget waiting(final String push) {
        return WorkTarget.ofWaiting(context, project(), project().repository("app"), push);
    }

    @Test
    void aStartInACheckoutGoesBackIntoItAndOneOnAnAddressToItsForge() {
        assertThat(
                        WorkTarget.ofStart(
                                context, project(), project().repository("app"), "porelo/t", false))
                .as("the checkout, though its origin is a forge's")
                .isEqualTo(
                        new WorkTarget(WorkTarget.Kind.CHECKOUT, checkout.toString(), "porelo/t"));
        assertThat(
                        WorkTarget.ofStart(
                                context,
                                project(),
                                project().repository("remote"),
                                "porelo/t",
                                false))
                .isEqualTo(new WorkTarget(WorkTarget.Kind.FORGE, FORGE, "porelo/t"));
        assertThat(
                        WorkTarget.ofStart(
                                        context, project(), project().repository("app"), "", true)
                                .kind())
                .as("the start that makes the checkout from its sources")
                .isEqualTo(WorkTarget.Kind.SOURCES);
    }

    @Test
    void theRecordHoldsWhateverTheEntrySaysLaterAndARescueHasItsTasks() {
        final WorkTarget kept = new WorkTarget(WorkTarget.Kind.FORGE, FORGE, "feature/x");
        kept.writeForGate(mirror, "writer");

        assertThat(waiting("writer")).isEqualTo(kept);
        assertThat(waiting("writer" + GitGate.RESCUED)).isEqualTo(kept);
        assertThat(waiting("other"))
                .as("work without a record")
                .isEqualTo(new WorkTarget(WorkTarget.Kind.CHECKOUT, checkout.toString(), ""));
    }

    // Harm: a start that did not happen leaves its place to the next task of the name.
    @Test
    void whatARefusedStartKeptIsTakenBack() {
        new WorkTarget(WorkTarget.Kind.FORGE, FORGE, "feature/x").writeForGate(mirror, "writer");

        WorkTarget.takeBackForGate(mirror, "writer");

        assertThat(WorkTarget.waiting(mirror, "writer")).isNull();
    }

    // Harm: a class that is missing or does not read lets guarded work leave unreviewed.
    @Test
    void aRecordWithoutAClassIsGuardedAndOneThatDoesNotReadIsRefused() throws Exception {
        final WorkTarget online =
                new WorkTarget(
                        WorkTarget.Kind.FORGE,
                        FORGE,
                        "porelo/writer",
                        org.fuin.porelo.core.project.SecurityClass.ONLINE);
        online.writeForGate(mirror, "writer");
        assertThat(WorkTarget.waiting(mirror, "writer")).isEqualTo(online);
        final Path file;
        try (var files = Files.walk(mirror.getParent())) {
            file = files.filter(each -> each.endsWith(WorkTarget.FILE)).findFirst().orElseThrow();
        }
        final String record =
                "{\"kind\":\"FORGE\",\"address\":\"" + FORGE + "\",\"branch\":\"b\"%s}";

        Files.writeString(file, record.formatted(""));
        assertThat(WorkTarget.waiting(mirror, "writer"))
                .as("its target kept")
                .isEqualTo(new WorkTarget(WorkTarget.Kind.FORGE, FORGE, "b"));
        for (final String broken :
                new String[] {"\"ONLINE \"", "\"offline\"", "\"\"", "null", "1"}) {
            Files.writeString(file, record.formatted(",\"class\":" + broken));
            assertThatThrownBy(() -> WorkTarget.waiting(mirror, "writer"))
                    .as(broken)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("cannot be read");
        }
        Files.writeString(
                file,
                "{\"kind\":\"CHECKOUT\",\"address\":\"/x\",\"branch\":\"\",\"class\":\"online\"}");
        assertThatThrownBy(() -> WorkTarget.waiting(mirror, "writer"))
                .as("a checkout takes guarded work alone")
                .isInstanceOf(ProjectException.class);
    }

    // Harm: a caller that has to know the class takes a record that names none for guarded.
    @Test
    void theClassATaskRecordedIsOnlyWhatItsRecordNames() throws Exception {
        final String task = "porelo-default_writer";
        assertThat(WorkTarget.recordedClass(context, task)).as("no record").isNull();
        final Path saved = Files.createDirectories(context.paths().tasks().taskRecord(task));
        new WorkTarget(
                        WorkTarget.Kind.FORGE,
                        FORGE,
                        "",
                        org.fuin.porelo.core.project.SecurityClass.ONLINE)
                .writeTo(saved);
        assertThat(WorkTarget.recordedClass(context, task))
                .as("kept only in its durable record")
                .isEqualTo(org.fuin.porelo.core.project.SecurityClass.ONLINE);

        final Path live = Files.createDirectories(context.paths().tasks().containerState(task));
        new WorkTarget(WorkTarget.Kind.FORGE, FORGE, "").writeTo(live);
        assertThat(WorkTarget.recordedClass(context, task))
                .as("its live state first")
                .isEqualTo(org.fuin.porelo.core.project.SecurityClass.GUARDED);

        final String record =
                "{\"kind\":\"FORGE\",\"address\":\"" + FORGE + "\",\"branch\":\"b\"%s}";
        Files.writeString(live.resolve(WorkTarget.FILE), record.formatted(""));
        assertThat(WorkTarget.recordedClass(context, task)).as("a record without one").isNull();
        Files.writeString(live.resolve(WorkTarget.FILE), record.formatted(",\"class\":\"\""));
        assertThatThrownBy(() -> WorkTarget.recordedClass(context, task))
                .isInstanceOf(ProjectException.class);
    }

    // Harm: work whose record is damaged goes to another place instead.
    @Test
    void aRecordThatDoesNotReadIsRefused() throws Exception {
        new WorkTarget(WorkTarget.Kind.FORGE, FORGE, "").writeForGate(mirror, "writer");
        final Path file;
        try (var files = Files.walk(mirror.getParent())) {
            file = files.filter(each -> each.endsWith(WorkTarget.FILE)).findFirst().orElseThrow();
        }
        for (final String broken :
                new String[] {
                    "", "{}", "{\"kind\":\"ELSEWHERE\",\"address\":\"a\",\"branch\":\"\"}"
                }) {
            Files.writeString(file, broken);

            assertThatThrownBy(() -> waiting("writer"))
                    .as(broken)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageContaining("cannot be read");
        }
    }

    // Harm: the approval names no pull request, or a record nobody can read counts as one.
    @Test
    void thePullRequestIsKeptWithTheWorkAndMayLackWhatTheForgeDoesNotSay(
            @org.junit.jupiter.api.io.TempDir final Path folder) throws Exception {
        final WorkTarget plain = new WorkTarget(WorkTarget.Kind.CHECKOUT, "/shop", "porelo/fix");
        plain.writeTo(folder);
        assertThat(WorkTarget.readFrom(folder)).isEqualTo(plain);

        final String url = "https://forge.example/uc/shop/pull/7";
        for (final WorkTarget.PullRequest at :
                java.util.List.of(
                        new WorkTarget.PullRequest(url, "someone", "fix/login"),
                        new WorkTarget.PullRequest(url, null, null))) {
            plain.meantFor(at).writeTo(folder);
            assertThat(WorkTarget.readFrom(folder)).isEqualTo(plain.meantFor(at));
        }

        Files.writeString(
                folder.resolve(WorkTarget.FILE),
                "{\"kind\":\"CHECKOUT\",\"address\":\"/shop\",\"branch\":\"b\","
                        + "\"pullRequest\":{\"url\":7}}");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> WorkTarget.readFrom(folder))
                .hasMessageContaining("cannot be read");
    }
}
