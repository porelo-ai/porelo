package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link MessageWatch}. */
class MessageWatchTest {

    private PoreloContext context(final Path dir) {
        return context(dir, new TransportTestRunner());
    }

    private PoreloContext context(final Path dir, final TransportTestRunner runner) {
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
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void the_interval_is_a_minute_unless_somebody_says_otherwise() {
        assertThat(MessageWatch.interval(name -> null)).isEqualTo(Duration.ofSeconds(60));
        assertThat(MessageWatch.interval(Map.of(MessageWatch.INTERVAL_VARIABLE, "5")::get))
                .isEqualTo(Duration.ofSeconds(5));
        assertThat(MessageWatch.interval(Map.of(MessageWatch.INTERVAL_VARIABLE, "0")::get))
                .isEqualTo(Duration.ZERO);
    }

    /**
     * A misspelt value falls back rather than turning messages off: the failure that would be found
     * weeks later as "nothing ever arrives" is worse than one that ignores a typo.
     */
    @Test
    void a_value_nobody_can_read_falls_back_to_the_default() {
        assertThat(MessageWatch.interval(Map.of(MessageWatch.INTERVAL_VARIABLE, "often")::get))
                .isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void a_machine_with_no_mailboxes_does_nothing(@TempDir final Path dir) {
        assertThat(new MessageWatch(context(dir), Duration.ofSeconds(60)).passOnce()).isZero();
    }

    @Test
    void a_task_still_being_launched_is_named_by_its_short_name(@TempDir final Path dir)
            throws IOException {
        // At its launch a task is reserved, not yet recorded: its first card named it by its
        // container alone, and an agent reading it took a line to its short name for another's.
        final PoreloContext context = context(dir);
        try (var claim = new TaskReservations(context).start("web", "x", "porelo-web-x")) {
            final MailboxGuide.Self self =
                    new MessageWatch(context, Duration.ofSeconds(60)).self("porelo-web-x", "web");

            assertThat(self.task()).as("the short name its reservation holds").isEqualTo("x");
            assertThat(self.container()).as("and its container").isEqualTo("porelo-web-x");
        }
    }

    /**
     * The reason the mailbox is not in the runtime directory: a stopped task still receives, and
     * finds its post when it comes back.
     *
     * <p>Where in the mailbox it finds it depends on what the host can say about the sender. Here
     * there is no project, so the host cannot say the peer is one it vouches for - and an unvouched
     * peer's message is checked before an agent reads it. With no filter installed either, it waits
     * in {@code hold/}. What this test is about is that it arrived and was not lost.
     */
    @Test
    void a_stopped_task_still_has_its_post_delivered(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Mailbox mailbox =
                new Mailbox(context.paths().messaging().mailbox("porelo-demo-stopped"));
        mailbox.create();
        final SigningKey peer = SigningKey.generate("peer");
        final String json = "{\"messageId\":\"in-1\"}";
        Files.writeString(mailbox.inbound().resolve("in-1.json"), json);
        Files.writeString(
                mailbox.inbound().resolve("in-1.json.sig"),
                SshSignature.sign(
                        peer, json.getBytes(StandardCharsets.UTF_8), MessageIntake.NAMESPACE));

        final int moved = new MessageWatch(context, Duration.ofSeconds(60)).passOnce();

        assertThat(moved).isEqualTo(1);
        assertThat(mailbox.inbound().resolve("in-1.json")).as("it was taken in").doesNotExist();
        assertThat(mailbox.hold().resolve("in-1.json"))
                .as("waiting for the task to come back, its sender's key traced to no certificate")
                .exists();
    }

    /**
     * One mailbox's trouble is not another's. A keyring nobody can read stops every mailbox, by
     * design, but a project file that is gone stops only sending from that one.
     */
    @Test
    void a_mailbox_whose_project_is_gone_still_receives(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final Mailbox orphan =
                new Mailbox(context.paths().messaging().mailbox("porelo-nosuch-task"));
        orphan.create();
        Files.writeString(
                orphan.outboxNew().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}");

        assertThat(new MessageWatch(context, Duration.ofSeconds(60)).passOnce()).isEqualTo(1);
        assertThat(orphan.hold().resolve("m-1.json"))
                .as("held, not sent: without a vault the task has no key to sign it with")
                .exists();
        assertThat(orphan.outboxNew().resolve("m-1.json")).doesNotExist();
    }

    /**
     * A removed task's mailbox that outlived its removal is a leftover, not a task's: a pass that
     * wrote its guide there piled up a temp file a minute, and the next delete of it failed.
     */
    @Test
    void a_pass_writes_nothing_into_the_mailbox_of_a_removed_task(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final String container = "porelo-demo-gone";
        final TaskReservations reservations = new TaskReservations(context);
        try (var claim = reservations.reserve("demo", "gone", container, "first")) {}
        final Mailbox left = new Mailbox(context.paths().messaging().mailbox(container));
        left.create();
        final Path waiting = left.outboxNew().resolve("m-1.json");
        Files.writeString(waiting, "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}");
        reservations.retire(container);

        assertThat(new MessageWatch(context, Duration.ofSeconds(60)).passOnce())
                .as("no mailbox of a task moved")
                .isZero();
        assertThat(left.guide()).as("no guide for a removed task").doesNotExist();
        assertThat(left.card()).as("no card for a removed task").doesNotExist();
        assertThat(waiting).as("nothing taken from it").exists();
        try (var root = Files.list(left.root())) {
            assertThat(root.map(path -> path.getFileName().toString()))
                    .as("nothing staged in its root")
                    .noneMatch(name -> name.startsWith(".guide"));
        }
    }

    // Harm: each podman call costs a VM up to a second of CPU; asked again for every mailbox, an
    // idle pass over eight mailboxes took half a core and 28 s, and acts waiting on a pass timed
    // out.
    @Test
    void a_pass_asks_podman_as_often_for_eight_mailboxes_as_for_one(@TempDir final Path dir)
            throws IOException {
        assertThat(podmanCallsOfAPass(dir.resolve("eight"), 8))
                .as("podman calls of a pass over eight mailboxes, against one")
                .isEqualTo(podmanCallsOfAPass(dir.resolve("one"), 1));
    }

    private long podmanCallsOfAPass(final Path dir, final int mailboxes) throws IOException {
        final TransportTestRunner runner = new TransportTestRunner();
        final PoreloContext context = context(dir, runner);
        for (int i = 1; i <= mailboxes; i++) {
            new Mailbox(context.paths().messaging().mailbox("porelo-web-t" + i)).create();
        }

        assertThat(new MessageWatch(context, Duration.ofSeconds(60)).passOnce())
                .isEqualTo(mailboxes);

        final long calls =
                runner.invocations().stream()
                        .filter(command -> command.arguments().getFirst().endsWith("podman"))
                        .count();
        // One read each of the images, the labels, the tasks and the task candidates; the image
        // of each project is asked too, of which there are none here.
        assertThat(calls).as("a pass reads projects and tasks once").isBetween(1L, 5L);
        return calls;
    }
}
