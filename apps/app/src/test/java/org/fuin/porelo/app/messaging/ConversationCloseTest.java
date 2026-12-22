package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.TransportFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.testsupport.TransportLogin;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a conversation is closed when its last task is removed, and that its name is refused
 * from then on.
 */
@org.junit.jupiter.api.extension.ExtendWith(TransportLogin.class)
class ConversationCloseTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final Chat PLAN = new Chat("uc", "plan-1");

    /** One empty vault for the class, sealed once with the production cost; each test copies it. */
    private static Path sealedVault;

    @BeforeAll
    static void sealVault(@TempDir final Path shared) {
        sealedVault = shared.resolve("vault");
        new VaultFile(sealedVault).write(Map.of(), PASSPHRASE);
    }

    @TempDir Path dir;

    /** Set to hold a close until {@link #release} counts down, telling {@link #closing}. */
    private volatile boolean holdClose;

    private final CountDownLatch closing = new CountDownLatch(1);

    private final CountDownLatch release = new CountDownLatch(1);

    /** Run while a setup's transport runs, before it answers, as a removal racing it would. */
    private volatile @org.jspecify.annotations.Nullable Runnable duringSetup;

    /** Run once a close's transport answered, before Porelo goes on. */
    private volatile @org.jspecify.annotations.Nullable Runnable afterClose;

    private final TransportTestRunner runner =
            new TransportTestRunner() {
                @Override
                public CommandResult run(final Command command) {
                    if (holdClose && command.describe().contains(" close ")) {
                        closing.countDown();
                        try {
                            release.await(60, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    final Runnable racing = duringSetup;
                    if (racing != null && command.describe().contains(" setup ")) {
                        duringSetup = null;
                        racing.run();
                    }
                    final CommandResult result;
                    synchronized (this) {
                        result = super.run(command);
                    }
                    final Runnable after = afterClose;
                    if (after != null && command.describe().contains(" close ")) {
                        afterClose = null;
                        after.run();
                    }
                    return result;
                }
            };

    @Test
    void theLastRemovalRetiresEachTaskThenClosesWithTheAccountsSecretsAlone() throws Exception {
        // Harm: a relay or a task's secret handed to close reaches a verb that needs neither.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        enroll(conversations, "porelo-uc-b");
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);
        conversations.retire(project(), "porelo-uc-b", new PrintWriter(err), true);

        assertThat(err.toString()).as("nothing failed").isEmpty();
        assertThat(verbs())
                .as("each task retired, then the conversation closed")
                .containsExactly("setup", "enroll", "setup", "enroll", "retire", "retire", "close");
        final Command close = runner.only(" close ");
        assertThat(
                        close.arguments()
                                .subList(
                                        close.arguments().indexOf("close"),
                                        close.arguments().size()))
                .as("closed under the login whose setup made it")
                .containsExactly(
                        "close",
                        "--project",
                        "uc",
                        "--conversation",
                        "plan-1",
                        "--login",
                        "porelo-test");
        assertThat(close.environment())
                .as("the account's secrets alone")
                .containsEntry("ADMIN", "a-1")
                .doesNotContainKeys("POLLER", "TASK");
        assertThat(lifecycle(context).secrets("room", PLAN.scope()))
                .as("the conversation's relay secrets go")
                .isEmpty();
        assertThat(lifecycle(context).secrets("room", "account"))
                .as("the account's stay")
                .containsEntry("ADMIN", "a-1");
        assertThat(retired(context)).as("its name is recorded").contains("plan-1");
    }

    @Test
    void aRemovalThatLeavesATaskInTheConversationDoesNotCloseIt() throws Exception {
        // Harm: the room ends under a task that still works in it.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        enroll(conversations, "porelo-uc-b");

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(new StringWriter()), true);

        assertThat(verbs()).as("no close").doesNotContain("close");
        assertThat(retired(context)).as("nothing recorded").isEmpty();
    }

    @Test
    void aCloseTheTransportCannotDoNowLeavesTheNameFreeAndIsDoneAtTheNextRemoval()
            throws Exception {
        // Harm: a name recorded as closed whose room is still open, or a close never tried again.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        runner.failing(" close ", 75, "the homeserver is busy");
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);

        assertThat(err.toString())
                .as("said, with when it is tried again")
                .contains("plan-1", "is not closed", "the homeserver is busy", "tried again");
        assertThat(retired(context)).as("not recorded yet").isEmpty();
        assertThat(lifecycle(context).secrets("room", PLAN.scope()))
                .as("the relay's secrets stay")
                .containsEntry("POLLER", "p-1");

        runner.answering(" close ", "{\"closed\":\"#plan-1\"}");
        conversations.retire(project(), "porelo-uc-other", new PrintWriter(err), true);

        assertThat(verbs()).as("closed again at the next removal").endsWith("close", "close");
        assertThat(retired(context)).as("recorded then").containsExactly("plan-1");
        assertThat(lifecycle(context).closing("room", "uc")).as("no longer due").isEmpty();
    }

    @Test
    void aCloseTheTransportRefusesIsSaidAndRecordsNothing() throws Exception {
        // Harm: a refused close is taken for a closed room, and its secrets go with nothing ended.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        runner.failing(" close ", 78, "the room still has a task in it");
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);

        assertThat(err.toString())
                .as("said loudly")
                .contains("porelo-uc-a is removed", "plan-1", "is not closed", "still has a task");
        assertThat(retired(context)).as("nothing recorded").isEmpty();
        assertThat(lifecycle(context).closing("room", "uc")).as("not tried again").isEmpty();
        assertThat(lifecycle(context).secrets("room", PLAN.scope()))
                .as("the relay's secrets stay")
                .containsEntry("POLLER", "p-1");
    }

    @Test
    void aTransportThatOffersNoCloseIsSaidAtTheLastRemovalAndNothingIsRecorded() throws Exception {
        // Harm: a room nobody closed is recorded as closed, or its end passes unsaid.
        final PoreloContext context = context(false);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);

        assertThat(err.toString())
                .as("said as a refused retire is")
                .contains("porelo: porelo-uc-a is removed", "plan-1", "does not offer close");
        assertThat(verbs()).doesNotContain("close");
        assertThat(retired(context)).as("nothing recorded").isEmpty();
    }

    @Test
    void aFailedFirstStartClosesNothing() throws Exception {
        // Harm: a start that failed ends the conversation its plan's other tasks are to join.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(new StringWriter()));

        assertThat(verbs()).as("retired, never closed").endsWith("retire").doesNotContain("close");
        assertThat(retired(context)).isEmpty();
    }

    @Test
    void aClosedNameIsRefusedAtTheNextStartAfterARestartAndAfterTheProjectIsCleared()
            throws Exception {
        // Harm: a task lands in a read-only room, or a cleared project hands the name out again.
        final PoreloContext context = context(true);
        enroll(new TaskConversations(context), "porelo-uc-a");
        new TaskConversations(context)
                .retire(project(), "porelo-uc-a", new PrintWriter(new StringWriter()), true);
        final int ran = runner.invocations().size();

        // A new instance reads what the first kept, as a new process would.
        final String refused =
                new TaskConversations(context)
                        .enroll(
                                project(),
                                "porelo-uc-b",
                                PLAN,
                                null,
                                new StartSteps(step -> {}),
                                false);
        lifecycle(context).clear("room", "uc", Map.of());
        final String again =
                new TaskConversations(context)
                        .enroll(
                                project(),
                                "porelo-uc-c",
                                PLAN,
                                null,
                                new StartSteps(step -> {}),
                                false);

        assertThat(refused)
                .as("refused at the start, naming the conversation")
                .contains("plan-1", "has ended", "name another conversation");
        assertThat(again).as("still refused once the project is cleared").contains("has ended");
        assertThat(runner.invocations().subList(ran, runner.invocations().size()))
                .extracting(Command::describe)
                .as("no setup and no enroll ran")
                .noneMatch(line -> line.contains(" setup ") || line.contains(" enroll "));
        assertThat(
                        new TaskConversations(context)
                                .enroll(
                                        project(),
                                        "porelo-uc-d",
                                        new Chat("uc", "plan-2"),
                                        null,
                                        new StartSteps(step -> {}),
                                        false))
                .as("another name is taken as before")
                .isNull();
    }

    @Test
    void aClosedNameIsRefusedByEnrollAndSetupThemselves() throws Exception {
        // Harm: a path that enrolls or sets up without the start's checks reaches a closed room.
        final PoreloContext context = context(true);
        enroll(new TaskConversations(context), "porelo-uc-a");
        new TaskConversations(context)
                .retire(project(), "porelo-uc-a", new PrintWriter(new StringWriter()), true);
        final TransportLifecycle lifecycle = lifecycle(context);

        assertThatThrownBy(() -> lifecycle.enroll("room", PLAN, "porelo-uc-b", Map.of()))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("has ended");
        assertThatThrownBy(() -> lifecycle.setup("room", PLAN, Map.of()))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("has ended");
        assertThat(verbs()).as("neither ran").endsWith("retire", "close");
    }

    @Test
    void aStartRacingTheLastRemovalNeverLandsInTheClosedRoom() throws Exception {
        // Harm: a task enrolled while the close runs sits in a read-only room no one reads.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        holdClose = true;
        final Thread removal =
                Thread.ofPlatform()
                        .start(
                                () ->
                                        conversations.retire(
                                                project(),
                                                "porelo-uc-a",
                                                new PrintWriter(new StringWriter()),
                                                true));
        assertThat(closing.await(60, TimeUnit.SECONDS)).as("the close runs").isTrue();
        final TransportLifecycle lifecycle = lifecycle(context);
        final Throwable[] enrolled = new Throwable[1];
        final Thread start =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        lifecycle.enroll("room", PLAN, "porelo-uc-late", Map.of());
                                    } catch (Throwable ex) {
                                        enrolled[0] = ex;
                                    }
                                });
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (start.getState() != Thread.State.WAITING
                && start.isAlive()
                && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        assertThat(start.getState())
                .as("the start waits for the close")
                .isEqualTo(Thread.State.WAITING);
        release.countDown();
        removal.join(TimeUnit.SECONDS.toMillis(60));
        start.join(TimeUnit.SECONDS.toMillis(60));

        assertThat(retired(context)).as("closed").containsExactly("plan-1");
        assertThat(enrolled[0])
                .as("the start is refused")
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("has ended");
        assertThat(runner.lines())
                .as("its enroll never ran")
                .noneMatch(line -> line.contains(" enroll ") && line.contains("porelo-uc-late"));
    }

    @Test
    void aStoppedTaskThatLeftTheRoomKeepsItOpenUntilItIsRemovedToo() throws Exception {
        // Harm: the room is closed under a stopped task that holds no name but comes back.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        recorded(context, "porelo-uc-b", "b");
        enroll(conversations, "porelo-uc-b");
        // Its stop on a transport that leaves takes it out of the room and frees its name.
        lifecycle(context).retire("room", PLAN, "porelo-uc-b", Map.of());
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);

        assertThat(verbs()).as("not closed while the stopped task exists").doesNotContain("close");
        assertThat(retired(context)).as("nothing recorded").isEmpty();

        conversations.retire(project(), "porelo-uc-b", new PrintWriter(err), true);

        assertThat(err.toString()).as("nothing failed").isEmpty();
        assertThat(verbs()).as("closed at its removal").endsWith("retire", "retire", "close");
        assertThat(retired(context)).containsExactly("plan-1");
    }

    @Test
    void aPrunedLastTaskClosesItsConversation() throws Exception {
        // Harm: a task whose leftovers prune takes away leaves its room open with no task in it.
        final PoreloContext context = context(true);
        enroll(new TaskConversations(context), "porelo-uc-a");
        final Path file = dir.resolve("uc.yml");
        Files.writeString(
                file,
                Files.readString(file) + "repositories:\n  backend:\n    agent: \"worker\"\n");
        Files.createDirectories(context.paths().projects().projectRegistry());
        Files.writeString(context.paths().projects().projectRegistry().resolve("uc"), file + "\n");
        org.fuin.porelo.app.TaskIdentityFixture.record(
                context.paths(), "porelo-uc-a", "uc", "a", "a".repeat(64));
        new TaskReservations(context).mutate("porelo-uc-a", () -> Boolean.TRUE);
        new TaskReservations(context).retire("porelo-uc-a");
        final java.nio.file.attribute.FileTime then =
                java.nio.file.attribute.FileTime.from(
                        java.time.Instant.now().minus(java.time.Duration.ofDays(1)));
        try (var tree = Files.walk(context.paths().tasks().taskRecord("porelo-uc-a"))) {
            for (final Path path : tree.toList()) {
                Files.setLastModifiedTime(path, then);
            }
        }

        final org.fuin.porelo.app.project.Prune.Result result =
                new org.fuin.porelo.app.project.Prune(context).run(true, false);

        assertThat(result.removes())
                .as(result.toString())
                .extracting(org.fuin.porelo.app.project.Prune.Item::name)
                .contains("porelo-uc-a");
        assertThat(verbs()).as("retired, then closed").endsWith("retire", "close");
        assertThat(retired(context)).containsExactly("plan-1");
    }

    @Test
    void aSetupThatRacedTheCloseKeepsNothingOfTheClosedConversation() throws Exception {
        // Harm: a setup running while the room is closed puts its relay's secrets back, and the
        // daemon polls a room that has ended.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        final TransportLifecycle lifecycle = lifecycle(context);
        duringSetup =
                () -> {
                    final Thread removal =
                            Thread.ofPlatform()
                                    .start(
                                            () ->
                                                    conversations.retire(
                                                            project(),
                                                            "porelo-uc-a",
                                                            new PrintWriter(new StringWriter()),
                                                            true));
                    try {
                        removal.join(TimeUnit.SECONDS.toMillis(60));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                };

        assertThatThrownBy(() -> lifecycle.setup("room", PLAN, Map.of()))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("has ended")
                .satisfies(
                        ex -> assertThat(((TransportLifecycle.Refused) ex).code()).isEqualTo(78));
        assertThat(retired(context)).as("closed meanwhile").containsExactly("plan-1");
        assertThat(lifecycle.secrets("room", PLAN.scope()))
                .as("the relay's secrets the setup kept are gone again")
                .isEmpty();
        assertThat(context.paths().xdg().state().resolve("transport/room/chats/uc/plan-1.json"))
                .as("and what it said of the conversation")
                .doesNotExist();
    }

    @Test
    void aCloseWhoseSecretsCouldNotBeForgottenStillRefusesTheNameAndIsFinishedLater()
            throws Exception {
        // Harm: a room the transport closed is taken again because its record was not finished.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        final Path vault = context.vault().path();
        final Path aside = vault.resolveSibling("vault.aside");
        afterClose =
                () -> {
                    try {
                        Files.move(vault, aside);
                        Files.createDirectory(vault);
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);
        Files.delete(vault);
        Files.move(aside, vault);

        assertThat(err.toString()).as("said").contains("plan-1", "is not closed");
        assertThat(retired(context)).as("not recorded as closed yet").isEmpty();
        assertThatThrownBy(() -> lifecycle(context).enroll("room", PLAN, "porelo-uc-b", Map.of()))
                .isInstanceOf(TransportLifecycle.Refused.class)
                .hasMessageContaining("has ended");

        conversations.retire(project(), "porelo-uc-other", new PrintWriter(err), true);

        assertThat(verbs()).as("the transport is not asked again").containsOnlyOnce("close");
        assertThat(retired(context)).as("finished at the next removal").containsExactly("plan-1");
        assertThat(lifecycle(context).secrets("room", PLAN.scope())).isEmpty();
        assertThat(lifecycle(context).closing("room", "uc")).as("nothing left to do").isEmpty();
    }

    @Test
    void anUnreadableRecordOfClosedNamesRefusesTheStart() throws Exception {
        // Harm: a record that cannot be read lets a closed name be taken again.
        final PoreloContext context = context(true);
        final Path file = context.paths().xdg().state().resolve("transport/room/retired/uc.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not a list");

        final String refused =
                new TaskConversations(context)
                        .enroll(
                                project(),
                                "porelo-uc-a",
                                PLAN,
                                null,
                                new StartSteps(step -> {}),
                                false);

        assertThat(refused).as("refused").contains("cannot be read");
        assertThat(verbs()).as("no setup ran").doesNotContain("setup", "enroll");
    }

    @Test
    void anUnreadableRecordOfPendingClosesIsSaidAtTheRemovalNamingItsFile() throws Exception {
        // Harm: a close still to be done is dropped without a word.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        enroll(conversations, "porelo-uc-b");
        final Path file = context.paths().xdg().state().resolve("transport/room/closing/uc.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not a list");
        final StringWriter err = new StringWriter();

        conversations.retire(project(), "porelo-uc-a", new PrintWriter(err), true);

        assertThat(err.toString())
                .as("said loudly, naming the record")
                .contains("still to be closed are not known", file.toString());
    }

    /** A context whose conversation {@link #PLAN} was closed at its last task's removal. */
    private PoreloContext closedPlan() throws Exception {
        final PoreloContext context = context(true);
        enroll(new TaskConversations(context), "porelo-uc-a");
        new TaskConversations(context)
                .retire(project(), "porelo-uc-a", new PrintWriter(new StringWriter()), true);
        assertThat(retired(context)).as("closed").containsExactly("plan-1");
        return context;
    }

    /** Runs a command as {@code porelo} does, and answers what it printed. */
    private static String porelo(final PoreloContext context, final String... arguments) {
        final StringWriter out = new StringWriter();
        final picocli.CommandLine command = org.fuin.porelo.app.PoreloCli.commandLine(context);
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(new StringWriter(), true));
        command.execute(arguments);
        return out.toString();
    }

    /** Answers what a start into {@link #PLAN} says, with an open vault again. */
    private String startInto(final PoreloContext context) throws Exception {
        if (!context.vault().exists()) {
            Files.copy(sealedVault, context.vault().path());
            assertThat(context.openerAsking(false, new PrintWriter(java.io.Writer.nullWriter())))
                    .as("a new vault opens")
                    .isPresent();
        }
        return new TaskConversations(context)
                .enroll(project(), "porelo-uc-b", PLAN, null, new StartSteps(step -> {}), false);
    }

    private static final String KEPT_ROOM =
            "stays       room  #plan-1:chat.example on the room transport - closed;"
                    + " it stays readable on the homeserver";

    @Test
    void clearingTheAccountKeepsAClosedNameRefusedAndNamesItsRoom() throws Exception {
        // Harm: once the account is cleared, a start takes a closed conversation's name again.
        final PoreloContext context = closedPlan();

        final String said = porelo(context, "clear", "--yes");

        assertThat(said).as("the room is named: %s", said).contains(KEPT_ROOM);
        assertThat(retired(context)).as("the closed name stays").containsExactly("plan-1");
        assertThat(startInto(context)).as("still refused").contains("plan-1", "has ended");
    }

    @Test
    void clearingTheVaultKeepsAClosedNameRefusedAndNamesItsRoom() throws Exception {
        // Harm: once the vault is cleared, a start takes a closed conversation's name again.
        final PoreloContext context = closedPlan();

        final String said = porelo(context, "vault", "clear", "--yes");

        assertThat(said).as("the room is named: %s", said).contains(KEPT_ROOM);
        assertThat(context.vault().path()).as("the vault went").doesNotExist();
        assertThat(retired(context)).as("the closed name stays").containsExactly("plan-1");
        assertThat(startInto(context)).as("still refused").contains("plan-1", "has ended");
    }

    @Test
    void aSecondVaultClearStillNamesTheKeptRoom() throws Exception {
        // Harm: a person who clears again is told nothing stays, though the room does.
        final PoreloContext context = closedPlan();
        porelo(context, "vault", "clear", "--yes");

        final String again = porelo(context, "vault", "clear", "--yes");

        assertThat(again)
                .as("named by its conversation, its address gone with the first: %s", again)
                .contains(
                        "stays       room  of conversation plan-1 on the room transport - closed;"
                                + " it stays readable on the homeserver");
    }

    @Test
    void aProjectClearTheTransportRefusesStillNamesTheKeptRoom() throws Exception {
        // Harm: the clear failed, and the person takes the closed room for gone with it.
        final PoreloContext context = closedPlan();
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), dir.resolve("uc.yml") + "\n");
        runner.failing(" clear ", 69, "the homeserver is down");

        final String said = porelo(context, "project", "clear", "uc", "--yes");

        assertThat(said)
                .as("the failure is said, and the room named: %s", said)
                .contains("not removed ", "the homeserver is down", KEPT_ROOM);
    }

    @Test
    void clearingTheVaultForAProgramListsTheKeptRoomsUnderOneKey() throws Exception {
        // Harm: a program reading the answer never learns that a room stays.
        final PoreloContext context = closedPlan();

        final Object answer =
                org.fuin.porelo.contracts.base.Json.parse(
                        porelo(context, "vault", "clear", "--yes", "--json"));

        assertThat(answer).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) answer).get("rooms"))
                .as("one entry for the closed room: %s", answer)
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "transport", "room",
                                        "project", "uc",
                                        "conversation", "plan-1",
                                        "room", "#plan-1:chat.example",
                                        "why", "")));
    }

    @Test
    void clearingTheProjectTakesItsPendingClosesAndKeepsItsClosedNames() throws Exception {
        // Harm: a cleared project's next conversation of the name is closed by a stale record.
        final PoreloContext context = context(true);
        final TaskConversations conversations = new TaskConversations(context);
        enroll(conversations, "porelo-uc-a");
        runner.failing(" close ", 75, "the homeserver is busy");
        conversations.retire(project(), "porelo-uc-a", new PrintWriter(new StringWriter()), true);
        final Path pending =
                context.paths().xdg().state().resolve("transport/room/closing/uc.json");
        assertThat(lifecycle(context).closing("room", "uc")).as("due").isNotEmpty();
        final Path closed = context.paths().xdg().state().resolve("transport/room/retired/uc.json");
        Files.createDirectories(closed.getParent());
        Files.writeString(closed, "[\"plan-0\"]");

        lifecycle(context).clear("room", "uc", Map.of());

        assertThat(pending).as("the pending close goes").doesNotExist();
        assertThat(retired(context)).as("the closed names stay").containsExactly("plan-0");
    }

    /** Records a task of {@link #PLAN} as a start does, claimed and named in its record. */
    private static void recorded(
            final PoreloContext context, final String container, final String task)
            throws Exception {
        try (var claim = new TaskReservations(context).reserve("uc", task, container, "first")) {
            org.fuin.porelo.app.TaskIdentityFixture.running(
                    context.paths(), container, "uc", task, "b".repeat(64));
            claim.created("b".repeat(64));
        }
        Files.writeString(
                context.paths().tasks().taskRecord(container).resolve("task.json"),
                "{\"version\":1,\"conversation\":\"plan-1\"}");
    }

    /** Enrolls a task into {@link #PLAN} as a start does. */
    private void enroll(final TaskConversations conversations, final String container)
            throws Exception {
        assertThat(
                        conversations.enroll(
                                project(),
                                container,
                                PLAN,
                                null,
                                new StartSteps(step -> {}),
                                false))
                .as("enrolled")
                .isNull();
    }

    /** The transport verbs run so far, in order, describe and settings left out. */
    private List<String> verbs() {
        return runner.invocations().stream()
                .map(Command::arguments)
                .flatMap(
                        arguments ->
                                arguments.stream()
                                        .filter(
                                                List.of(
                                                                "setup", "enroll", "retire",
                                                                "close", "clear")
                                                        ::contains)
                                        .limit(1))
                .toList();
    }

    private java.util.Set<String> retired(final PoreloContext context) throws Exception {
        final Path file = context.paths().xdg().state().resolve("transport/room/retired/uc.json");
        if (!Files.exists(file)) {
            return java.util.Set.of();
        }
        return ((List<?>) org.fuin.porelo.contracts.base.Json.parse(Files.readString(file)))
                .stream().map(String::valueOf).collect(java.util.stream.Collectors.toSet());
    }

    private static TransportLifecycle lifecycle(final PoreloContext context) {
        return TransportLifecycle.of(
                TransportLifecycle.Parts.of(context),
                TransportDirectory.of(context.paths().messaging()));
    }

    private Project project() {
        try {
            final Path file = dir.resolve("uc.yml");
            Files.writeString(
                    file,
                    """
                    project:
                      name: "uc"
                      security_class: "guarded"
                    image:
                      from: "ubuntu:24.04"
                    mail:
                      transports:
                        room: {}
                      peers:
                        reviewer:
                          address: "room:"
                          trust: "vouched"
                    """);
            return ProjectReader.plain().read(file);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** A context whose vault is open and whose transport keeps rooms, closing them or not. */
    private PoreloContext context(final boolean closes) throws Exception {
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
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(dir.resolve("data/porelo/adapters"), "room");
        Files.writeString(adapter, TransportFixture.standIn(adapter) + "");
        assertThat(adapter.toFile().setExecutable(true)).as("the transport runs").isTrue();
        runner.answering(
                "describe",
                "{"
                        + TransportFixture.SERVICES
                        + "\"scheme\":\"room\",\"conversations\":true,\"takes\":[\"login\"],"
                        + "\"lifecycle\":[\"setup\",\"enroll\",\"retire\",\"clear\""
                        + (closes ? ",\"close\"" : "")
                        + "]}");
        runner.answering(
                " setup ",
                "{\"account\":{\"ADMIN\":\"a-1\"},\"secrets\":{\"POLLER\":\"p-1\"},"
                        + "\"conversation\":\"!room-uc\",\"reaches\":[\"127.0.0.1\"],"
                        + "\"room\":\"#plan-1:chat.example\"}");
        runner.answering(" enroll ", "{\"secrets\":{\"TASK\":\"t-1\"}}");
        runner.answering(" retire ", "{}");
        runner.answering(" close ", "{\"closed\":\"#plan-1\"}");
        runner.answering(" clear ", "{\"removed\":[]}");
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> PASSPHRASE.clone());
        Files.createDirectories(context.vault().path().getParent());
        Files.copy(sealedVault, context.vault().path());
        assertThat(context.openerAsking(false, new PrintWriter(java.io.Writer.nullWriter())))
                .as("the fixture opens its vault without a kernel keyring")
                .isPresent();
        return context;
    }
}
