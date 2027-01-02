package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.account.VaultEntries;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshSignature;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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

    // Harm: a task whose card lists nobody sends nothing to the other tasks of its conversation.
    @ParameterizedTest(name = "the pass knew the container: {0}, the card was there before: {1}")
    @CsvSource({"false, false", "true, false", "true, true"})
    void a_pass_that_began_before_a_start_wrote_its_card_leaves_that_card(
            final boolean known, final boolean before, @TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final String container = "porelo-plans_writer";
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        if (before) {
            // A task brought back: its start writes the card it had.
            startWritesItsCard(mailbox, container);
        }
        final MessageWatch.Parts parts = MessageWatch.Parts.of(context);
        final java.util.concurrent.atomic.AtomicInteger starts =
                new java.util.concurrent.atomic.AtomicInteger();
        // The pass asks for the task's own names after it read whom the task can reach: here the
        // start writes its card in between.
        final TransportLifecycle.Recipients startMeanwhile =
                (name, project) -> {
                    if (starts.getAndIncrement() == 0) {
                        startWritesItsCard(mailbox, container);
                    }
                    return parts.recipients().lookup(name, project);
                };

        final int moved =
                MessageWatch.of(
                                with(
                                        parts,
                                        known ? Map.of(container, "plans") : Map.of(),
                                        startMeanwhile),
                                Duration.ofSeconds(60))
                        .moveOnce();

        assertThat(moved).as("the pass moved the mailbox").isEqualTo(1);
        assertThat(starts.get()).as("the start came in between").isPositive();
        assertThat(mailbox.card())
                .as("the card the start wrote")
                .content()
                .contains("\"name\":\"reader\"", "\"room\":[\"Agent Writer\"]");
    }

    @Test
    void a_start_that_writes_its_card_while_a_pass_replaces_it_has_the_last_word(
            @TempDir final Path dir) throws IOException, InterruptedException {
        final String container = "porelo-plans_writer";
        final Mailbox mailbox = new Mailbox(context(dir).paths().messaging().mailbox(container));
        mailbox.create();
        final Thread start = new Thread(() -> startWritesItsCard(mailbox, container));

        MailboxGuide.write(
                mailbox,
                Mail.none(),
                new MailboxGuide.Self("writer", List.of(), container),
                () -> {
                    // The pass found the card as it was; the start comes before it is replaced.
                    start.start();
                    try {
                        start.join(500);
                    } catch (final InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                    return true;
                });
        start.join(10_000);
        assertThat(start.isAlive()).as("the start waits for good").isFalse();

        assertThat(mailbox.card())
                .as("the card the start wrote")
                .content()
                .contains("\"name\":\"reader\"");
    }

    @Test
    void a_pass_leaves_a_card_that_did_not_change_alone(@TempDir final Path dir)
            throws IOException {
        // Harm: every pass, each second at worst, would write into every task's box.
        final PoreloContext context = context(dir);
        final Mailbox mailbox =
                new Mailbox(context.paths().messaging().mailbox("porelo-plans_writer"));
        mailbox.create();
        final MessageWatch watch = new MessageWatch(context, Duration.ofSeconds(60));
        watch.moveOnce();
        final MailboxGuide.Held first = MailboxGuide.held(mailbox);

        watch.moveOnce();

        assertThat(first.file()).as("the pass wrote a card").isNotNull();
        assertThat(MailboxGuide.held(mailbox)).as("the same file").isEqualTo(first);
    }

    @Test
    void a_pass_replaces_a_card_nobody_wrote_since_it_began(@TempDir final Path dir)
            throws IOException {
        // Harm: a card kept for good names tasks that are gone.
        final PoreloContext context = context(dir);
        final String container = "porelo-plans_writer";
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        mailbox.create();
        startWritesItsCard(mailbox, container);

        assertThat(new MessageWatch(context, Duration.ofSeconds(60)).moveOnce()).isEqualTo(1);

        assertThat(mailbox.card()).as("the pass's own card").content().doesNotContain("reader");
    }

    private static void startWritesItsCard(final Mailbox mailbox, final String container) {
        try {
            MailboxGuide.write(
                    mailbox,
                    new Mail(List.of(new Mail.Peer("reader", "rooms:", Mail.Peer.VOUCHED))),
                    new MailboxGuide.Self("writer", List.of("Agent Writer"), container));
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static MessageWatch.Parts with(
            final MessageWatch.Parts parts,
            final Map<String, String> labels,
            final TransportLifecycle.Recipients recipients) {
        return new MessageWatch.Parts(
                parts.paths(),
                parts.runner(),
                parts.limits(),
                parts.lifecycle(),
                parts.conversations(),
                parts.vaultOpen(),
                parts.cache(),
                parts.projects(),
                () -> new ProjectNames.Read(labels, Map.of()),
                parts.tasks(),
                parts.candidates(),
                recipients,
                parts.reservations(),
                parts.moderation(),
                parts.signers(),
                parts.nobody(),
                parts.identities(),
                parts.members(),
                parts.reading(),
                parts.vaultWait(),
                parts.wake(),
                parts.forgeTokens(),
                parts.settings(),
                parts.projectReader());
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

    // Harm: a daemon's start reads every project again for each standing task, and the CPU it costs
    // grows with their number.
    @Test
    void startConversationsReadsProjectsOnceForAllMailboxes(@TempDir final Path dir)
            throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context = context(dir).withRuntimes(settings -> runtime);
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "p"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                mail:
                  transports:
                    room: {}
                """);
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("p", file);
        final Set<String> asked = new TreeSet<>();
        final MessageWatch.Parts real = MessageWatch.Parts.of(context);
        final AtomicInteger reads = new AtomicInteger();
        final Supplier<List<ProjectSummary>> counting =
                () -> {
                    reads.incrementAndGet();
                    return real.projects().get();
                };
        final MessageWatch.Parts parts =
                with(
                        MessageWatch.Parts.class,
                        real,
                        Map.of(
                                "projects",
                                counting,
                                "lifecycle",
                                accountsAsked(real.lifecycle().get(), dir, asked)));
        running(context, runtime, "porelo-p-a", "porelo-p-b", "porelo-p-c");

        try (MessageWatch watch = MessageWatch.of(parts, Duration.ofSeconds(60))) {
            watch.startConversations();

            assertThat(reads).as("reads of the projects for three mailboxes").hasValue(1);
            assertThat(asked)
                    .as("every task takes part in the conversation")
                    .containsExactly(
                            "transport/room/task/porelo-p-a",
                            "transport/room/task/porelo-p-b",
                            "transport/room/task/porelo-p-c");

            running(context, runtime, "porelo-p-d");
            watch.startConversations();

            assertThat(reads).as("a later preparation reads anew").hasValue(2);
            assertThat(asked).contains("transport/room/task/porelo-p-d");
        }
    }

    /** Running tasks of project p, each with its mailbox, in one conversation. */
    private static void running(
            final PoreloContext context, final RecordingRuntime runtime, final String... tasks)
            throws IOException {
        for (final String name : tasks) {
            final RecordingRuntime.Task task =
                    new RecordingRuntime.Task(
                            name, String.format("%064x", runtime.state().tasks.size() + 1));
            task.running = true;
            task.labels.put(Sidecar.PROJECT_LABEL, "p");
            task.labels.put(Sidecar.CLASS_LABEL, "guarded");
            runtime.state().tasks.put(name, task);
            LegacyTaskFixture.record(context, name, "p", task.id);
            LegacyTaskFixture.inConversation(context, name, "plan-1");
            new Mailbox(context.paths().messaging().mailbox(name)).create();
        }
    }

    /**
     * An open vault holding nothing, which notes each entry asked for: one per conversation member.
     */
    private static Supplier<TransportLifecycle.Parts> accountsAsked(
            final TransportLifecycle.Parts real, final Path dir, final Set<String> asked)
            throws Exception {
        final Path vault = Files.writeString(dir.resolve("vault.bin"), "");
        final Supplier<VaultFile> file = () -> new VaultFile(vault);
        final Supplier<Optional<VaultFile.Opener>> opener =
                () -> Optional.of(VaultFile.Opener.share(new byte[32]));
        final VaultEntries entries =
                new VaultEntries() {
                    @Override
                    public Map<String, VaultEntry> read(
                            final VaultFile read, final VaultFile.Opener by) {
                        return new HashMap<>() {
                            @Override
                            public VaultEntry get(final Object name) {
                                asked.add((String) name);
                                return null;
                            }
                        };
                    }

                    @Override
                    public void drop() {}

                    @Override
                    public void hold() {}

                    @Override
                    public String counted() {
                        return "";
                    }
                };
        final TransportLifecycle.Parts parts =
                with(
                        TransportLifecycle.Parts.class,
                        real,
                        Map.of("vault", file, "opener", opener, "cache", entries));
        return () -> parts;
    }

    /** A record with some of its components replaced, by their names. */
    private static <R extends Record> R with(
            final Class<R> type, final R parts, final Map<String, Object> replaced)
            throws ReflectiveOperationException {
        final RecordComponent[] components = type.getRecordComponents();
        final Object[] values = new Object[components.length];
        for (int i = 0; i < values.length; i++) {
            final String name = components[i].getName();
            values[i] =
                    replaced.containsKey(name)
                            ? replaced.get(name)
                            : components[i].getAccessor().invoke(parts);
        }
        return type.getDeclaredConstructor(
                        Stream.of(components).map(RecordComponent::getType).toArray(Class[]::new))
                .newInstance(values);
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
