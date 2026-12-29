package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link TaskRoomSweep}: when it sweeps, and that a shut vault asks nothing. */
class TaskRoomSweepTest {

    @TempDir Path dir;

    private final FakeCommandRunner runner = new TransportTestRunner();

    private final AtomicReference<Instant> now =
            new AtomicReference<>(Instant.parse("2026-11-13T09:00:00Z"));

    private final AtomicBoolean open = new AtomicBoolean();

    private final List<String> said = new ArrayList<>();

    private TaskRoomSweep sweep() {
        return new TaskRoomSweep(context(), Duration.ofMinutes(1), open::get, said::add, now::get);
    }

    private PoreloContext context() {
        return new PoreloContext(
                        runner,
                        new PoreloPaths(
                                org.fuin.porelo.core.config.XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_CONFIG_HOME" ->
                                                            dir.resolve("config").toString();
                                                    case "XDG_DATA_HOME" ->
                                                            dir.resolve("data").toString();
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void sweepsAtTheStartOnceAMinuteAndWhenTheVaultOpens() {
        // The start covers a machine that was off; the opening covers the sweeps a locked vault
        // could not do.
        final TaskRoomSweep sweep = sweep();

        assertThat(sweep.due()).as("at the start").isTrue();
        now.set(now.get().plusSeconds(10));
        assertThat(sweep.due()).as("ten seconds on").isFalse();
        open.set(true);
        assertThat(sweep.due()).as("the vault opened").isTrue();
        now.set(now.get().plusSeconds(30));
        assertThat(sweep.due()).as("open still, half a minute on").isFalse();
        now.set(now.get().plusSeconds(31));
        assertThat(sweep.due()).as("a minute after the last").isTrue();
    }

    @Test
    void aShutVaultAsksNoTransportAndNoContainerList() {
        assertThat(sweep().sweepOnce()).isEmpty();
        assertThat(runner.invocations()).as("nothing run").isEmpty();
        assertThat(said).isEmpty();
    }

    @Test
    void aRunningTaskWhoseRecordNamesAnotherIdIsHereAllTheSame() throws Exception {
        // Read through the verified list, a running task with a lost or stale record was taken for
        // ended and retired at every sweep.
        LegacyTaskFixture.record(context(), "porelo-p-unit", "p", "b".repeat(64));
        runner.answering(
                "podman ps",
                "porelo-p-unit\tUp 4 minutes\t1700000000\t0\tp\tguarded\tp\t\t"
                        + "a".repeat(64)
                        + "\tunit\n");

        // As the daemon's context does: a task only by the id Porelo recorded.
        final TaskRoomSweep sweep =
                new TaskRoomSweep(
                        context().recognizingTasks(),
                        Duration.ofMinutes(1),
                        open::get,
                        said::add,
                        now::get);

        assertThat(sweep.running()).containsExactly("porelo-p-unit");
    }

    @Test
    void aTaskTheChatServerRefusedForNowComesInAtALaterSweepAndIsForgottenOnceItStops()
            throws Exception {
        // Harm: a started task stays outside its chat for good, and its messages wait unseen.
        final PoreloContext context = inChat();
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.app.model.GateSupport.byName(context, "p");
        final Path note =
                context.paths()
                        .messaging()
                        .mailbox("porelo-p-unit")
                        .resolve("record")
                        .resolve(TaskConversations.OUTSIDE);
        runner.failing(" enroll ", 75, "429 too many sign-ins, wait 274 s");
        final TaskConversations conversations = new TaskConversations(context);

        assertThat(conversations.enroll(project, "porelo-p-unit"))
                .as("the start says why")
                .contains("429 too many sign-ins, wait 274 s");
        assertThat(conversations.comesInLater()).isTrue();
        assertThat(note).content().contains("429 too many sign-ins, wait 274 s");

        final TaskRoomSweep sweep =
                new TaskRoomSweep(context, Duration.ofMinutes(1), () -> true, said::add, now::get);
        sweep.sweepOnce();
        sweep.sweepOnce();
        assertThat(said)
                .as("said once while it lasts")
                .singleElement()
                .asString()
                .contains("porelo-p-unit is not in its chat yet", "wait 274 s");
        assertThat(note).exists();
        runner.failing(" enroll ", 77, "refused in between");
        sweep.sweepOnce();
        assertThat(note)
                .as("another refusal in between does not end the waiting")
                .content()
                .contains("refused in between");

        runner.answering(" enroll ", "{\"secrets\":{\"TASK_TOKEN\":\"t-12345678\"}}");
        sweep.sweepOnce();
        assertThat(said).last().asString().contains("porelo-p-unit is in its chat now");
        assertThat(note).doesNotExist();
        final int asked = runner.invocations().size();

        java.nio.file.Files.writeString(note, "429");
        runner.answering("podman ps", "");
        sweep.sweepOnce();
        assertThat(note).as("a task that ended waits for its next start").doesNotExist();
        assertThat(runner.invocations().subList(asked, runner.invocations().size()))
                .as("an ended task is not taken in")
                .noneMatch(each -> each.arguments().contains("enroll"));
    }

    @Test
    void removingATaskForgetsThatItWaited() throws Exception {
        final PoreloContext context = inChat();
        final Path record = context.paths().messaging().mailbox("porelo-p-unit").resolve("record");
        final Path note = record.resolve(TaskConversations.OUTSIDE);
        java.nio.file.Files.writeString(note, "429");

        new TaskConversations(context).retire(context, "porelo-p-unit", "p");
        assertThat(note).as("removed").doesNotExist();
    }

    /** An open vault, a project with a room, and its running task whose start named a chat. */
    private PoreloContext inChat() throws Exception {
        final char[] passphrase = "fixture passphrase".toCharArray();
        final PoreloContext context =
                context().recognizingTasks().asking(prompt -> passphrase.clone());
        java.nio.file.Files.createDirectories(context.vault().path().getParent());
        context.vault().write(java.util.Map.of(), passphrase);
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .isPresent();
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(dir.resolve("data/porelo/adapters"), "room");
        java.nio.file.Files.writeString(
                adapter, org.fuin.porelo.app.TransportFixture.standIn(adapter) + "");
        assertThat(adapter.toFile().setExecutable(true)).isTrue();
        runner.answering(
                "describe",
                "{"
                        + org.fuin.porelo.app.TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,"
                        + "\"lifecycle\":[\"setup\",\"enroll\"]}");
        runner.answering(" setup ", "{\"conversation\":\"room\",\"reaches\":[]}");
        final Path projects =
                java.nio.file.Files.createDirectories(context.paths().projects().projectRegistry());
        final Path file = dir.resolve("p.yml");
        java.nio.file.Files.writeString(
                file,
                """
                project:
                  name: "p"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                mail:
                  peers:
                    room:
                      address: "room:"
                """);
        java.nio.file.Files.writeString(projects.resolve("p"), file + "\n");
        LegacyTaskFixture.record(context, "porelo-p-unit", "p", "a".repeat(64));
        LegacyTaskFixture.inConversation(context, "porelo-p-unit", "plan-1");
        new org.fuin.porelo.app.mailbox.Mailbox(
                        context.paths().messaging().mailbox("porelo-p-unit"))
                .create();
        runner.answering(
                "podman ps",
                "porelo-p-unit\tUp 4 minutes\t1700000000\t0\tp\tguarded\tp\t\t"
                        + "a".repeat(64)
                        + "\tunit\n");
        return context;
    }
}
