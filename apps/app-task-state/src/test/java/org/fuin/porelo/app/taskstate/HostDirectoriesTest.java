package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused;
import org.fuin.porelo.app.taskstate.HostDirectories.HostDirectoryRefused.Reason;
import org.fuin.porelo.app.taskstate.HostDirectories.Known;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.hardening.AccessList;
import org.fuin.porelo.core.hardening.AccessList.Tag;
import org.fuin.porelo.core.hardening.ClosedDirectories;
import org.fuin.porelo.core.hardening.DirectoryAccess;
import org.fuin.porelo.core.hardening.LinuxReadDescriptor;
import org.fuin.porelo.wire.ProcessStart;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Harm: a task works in another directory than the person named, or rights outlive the task. */
class HostDirectoriesTest {

    private static final long AGENT = 101000;

    private static final Instant ACCEPTED = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir Path temp;

    private Path dir;

    private Path shared;

    private Path closed;

    /** What happens between the look at the directory's path and the judging of it. */
    private Runnable meanwhile = () -> {};

    private final Lists lists = new Lists();

    /** The containers the runtime confirms to be no more. */
    private final Set<String> gone = new HashSet<>();

    /** Keeps the lists by what the directory is, as the system does, and never by its path. */
    private final class Lists implements DirectoryAccess {

        private final Map<String, AccessList> held = new HashMap<>();

        private boolean unsupported;

        private boolean refusing;

        /** Where two that read a list wait for each other, though not for long. */
        private @Nullable CountDownLatch meeting;

        /** Before which change from now on the process ends; below zero, before none. */
        private int endsBefore = -1;

        private void change() {
            if (endsBefore == 0) {
                endsBefore = -1;
                throw new ProcessEnded();
            }
            endsBefore--;
        }

        /** Whether a record of the change stood whenever a list was changed. */
        private boolean recordedFirst = true;

        private String key(final LinuxReadDescriptor directory, final Kind kind)
                throws IOException {
            return Files.getAttribute(directory.path(), "unix:ino") + " " + kind;
        }

        @Override
        public @Nullable AccessList read(final LinuxReadDescriptor directory, final Kind kind)
                throws IOException {
            if (unsupported) {
                throw new Unsupported();
            }
            if (meeting != null) {
                meeting.countDown();
                try {
                    meeting.await(300, TimeUnit.MILLISECONDS);
                } catch (final InterruptedException ex) {
                    throw new IOException(ex);
                }
            }
            return held.get(key(directory, kind));
        }

        @Override
        public void write(
                final LinuxReadDescriptor directory, final Kind kind, final AccessList list)
                throws IOException {
            recordedFirst &= !files("changes").isEmpty() && !files("uses").isEmpty();
            if (refusing) {
                throw new IOException("Operation not permitted");
            }
            change();
            held.put(key(directory, kind), list);
        }

        @Override
        public void removeInherited(final LinuxReadDescriptor directory) throws IOException {
            change();
            held.remove(key(directory, Kind.INHERITED));
        }

        private boolean named(final Path directory, final long account) throws IOException {
            final String inode = String.valueOf(Files.getAttribute(directory, "unix:ino"));
            return held.entrySet().stream()
                    .filter(each -> each.getKey().startsWith(inode + " "))
                    .anyMatch(each -> each.getValue().entry(Tag.USER, account) != null);
        }
    }

    /** The process ends: no error of the kind a start or a removal cleans up after. */
    private static final class ProcessEnded extends Error {

        private static final long serialVersionUID = 1L;
    }

    /** Where a process can end while a use is taken or let go. */
    private enum Step {
        START_BEFORE_THE_USE_IS_ON_RECORD,
        START_BEFORE_THE_CHANGE_IS_ON_RECORD,
        START_BEFORE_THE_FIRST_LIST,
        START_BETWEEN_THE_LISTS,
        START_BEFORE_THE_CONTAINER_IS_ON_RECORD,
        START_BEFORE_THE_UNFINISHED_USE_IS_FORGOTTEN,
        REMOVAL_BEFORE_THE_FIRST_LIST,
        REMOVAL_BETWEEN_THE_LISTS,
        REMOVAL_BEFORE_THE_CHANGE_IS_FORGOTTEN,
        REMOVAL_BEFORE_THE_USE_IS_FORGOTTEN
    }

    private void endsAt(final Step step) throws IOException {
        gone.add("aaaa");
        switch (step) {
            case START_BEFORE_THE_USE_IS_ON_RECORD ->
                    Files.createDirectories(tasks().hostDirectories().resolve("starting"));
            case START_BEFORE_THE_CHANGE_IS_ON_RECORD -> {
                startEndsBefore(0);
                for (final Path change : files("changes")) {
                    Files.delete(change);
                }
            }
            case START_BEFORE_THE_FIRST_LIST -> startEndsBefore(0);
            case START_BETWEEN_THE_LISTS -> startEndsBefore(1);
            case START_BEFORE_THE_CONTAINER_IS_ON_RECORD -> {
                try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
                    pinned.take(AGENT, "porelo-shop-one", ACCEPTED);
                }
            }
            case START_BEFORE_THE_UNFINISHED_USE_IS_FORGOTTEN -> {
                try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
                    final HostDirectories.Taken use =
                            pinned.take(AGENT, "porelo-shop-one", ACCEPTED);
                    final Map<Path, String> unfinished = contents("uses");
                    use.made("aaaa");
                    restore(unfinished);
                }
            }
            case REMOVAL_BEFORE_THE_FIRST_LIST -> removalEndsBefore(0);
            case REMOVAL_BETWEEN_THE_LISTS -> removalEndsBefore(1);
            case REMOVAL_BEFORE_THE_CHANGE_IS_FORGOTTEN -> {
                made("aaaa");
                final Map<Path, String> uses = contents("uses");
                final Map<Path, String> changes = contents("changes");
                directories().settle();
                restore(uses);
                restore(changes);
            }
            case REMOVAL_BEFORE_THE_USE_IS_FORGOTTEN -> {
                made("aaaa");
                final Map<Path, String> uses = contents("uses");
                directories().settle();
                restore(uses);
            }
        }
        // Asked and not assumed: on some machines the first process starts at the first tick.
        final String ended = "1 " + (ProcessStart.ticks(1).orElse(0L) + 1);
        Files.createDirectories(tasks().hostDirectories().resolve("starting"));
        for (final Path process : files("starting")) {
            Files.writeString(process, ended);
        }
        Files.writeString(tasks().hostDirectories().resolve("starting/start-stray.pid"), ended);
    }

    private void startEndsBefore(final int change) throws IOException {
        lists.endsBefore = change;
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            assertThatThrownBy(() -> pinned.take(AGENT, "porelo-shop-one", ACCEPTED))
                    .isInstanceOf(ProcessEnded.class);
        }
    }

    private void removalEndsBefore(final int change) throws IOException {
        made("aaaa");
        lists.endsBefore = change;
        assertThatThrownBy(() -> directories().settle()).isInstanceOf(ProcessEnded.class);
    }

    private Map<Path, String> contents(final String kind) throws IOException {
        final Map<Path, String> contents = new HashMap<>();
        for (final Path file : files(kind)) {
            contents.put(file, Files.readString(file));
        }
        return contents;
    }

    private static void restore(final Map<Path, String> contents) throws IOException {
        for (final Map.Entry<Path, String> each : contents.entrySet()) {
            Files.writeString(each.getKey(), each.getValue());
        }
    }

    // Harm: rights nobody has a record of stay in a person's directory, or the person's own go.
    @ParameterizedTest
    @EnumSource(Step.class)
    void whatAProcessThatEndedLeftIsUndoneByTheNextRemovalOrStart(final Step step)
            throws IOException {
        try (LinuxReadDescriptor open = LinuxReadDescriptor.open(shared, true)) {
            lists.held.put(
                    lists.key(open, DirectoryAccess.Kind.ACCESS),
                    AccessList.of(Files.getPosixFilePermissions(shared))
                            .with(new AccessList.Entry(Tag.USER, 4242, 5))
                            .with(new AccessList.Entry(Tag.MASK, 0, 5)));
        }
        final Map<String, AccessList> before = Map.copyOf(lists.held);

        endsAt(step);
        assertThat(directories().settle()).as("the next removal").isEmpty();
        nothingIsLeft(before);

        endsAt(step);
        made("bbbb");
        assertThat(lists.named(shared, AGENT)).as("the next start has its rights").isTrue();
        assertThat(files("uses")).as("and is the one use").hasSize(1);
        gone.add("bbbb");
        directories().settle();
        nothingIsLeft(before);
        gone.clear();
    }

    private void nothingIsLeft(final Map<String, AccessList> before) throws IOException {
        assertThat(lists.held).as("the lists the person had").isEqualTo(before);
        for (final String kind : List.of("uses", "changes", "starting")) {
            assertThat(files(kind)).as(kind).isEmpty();
        }
    }

    @Test
    void aStartThatEndedLeavesTheRightsOfATaskThatGoesOn() throws IOException {
        endsAt(Step.START_BEFORE_THE_UNFINISHED_USE_IS_FORGOTTEN);
        gone.clear();

        directories().settle();

        assertThat(lists.named(shared, AGENT)).as("its container is there").isTrue();
        assertThat(files("uses")).as("on record by its id alone").hasSize(1);
        assertThat(directories().held("aaaa")).isPresent();
    }

    @BeforeEach
    void aDirectoryToShareAndOneThatIsClosed() throws IOException {
        dir = temp.toRealPath();
        shared = Files.createDirectory(dir.resolve("shared"));
        closed = Files.createDirectory(dir.resolve("closed"));
    }

    private TaskPaths tasks() {
        return new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin"))
                .tasks();
    }

    private HostDirectories directories() {
        return directories(gone::contains);
    }

    private HostDirectories directories(final Predicate<String> confirmedGone) {
        return new HostDirectories(
                tasks().hostDirectories(),
                () -> {
                    meanwhile.run();
                    return new ClosedDirectories(List.of(closed), Path.of("/dev/null"));
                },
                lists,
                1000,
                confirmedGone);
    }

    /** Makes a task that has the shared directory, as a start that went through does. */
    private void made(final String id) throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            pinned.take(AGENT, "porelo-shop-" + id, ACCEPTED).made(id);
        }
    }

    private HostDirectories.Held held(final String id) throws IOException {
        return directories().held(id).orElseThrow();
    }

    private static Reason refusalOf(
            final org.assertj.core.api.ThrowableAssert.ThrowingCallable run) {
        return Objects.requireNonNull(
                        catchThrowableOfType(run, HostDirectoryRefused.class), "refused")
                .reason();
    }

    private List<Path> files(final String kind) throws IOException {
        final Path folder = tasks().hostDirectories().resolve(kind);
        if (!Files.exists(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    private Reason refusal(final Path asked) {
        return Objects.requireNonNull(
                        catchThrowableOfType(
                                () -> directories().open(asked.toString()).close(),
                                HostDirectoryRefused.class),
                        "refused")
                .reason();
    }

    @Test
    void eachRefusalSaysItsReasonAndChangesNothing() throws IOException {
        final Path file = Files.writeString(dir.resolve("file"), "marker");

        assertThat(refusal(dir.resolve("gone"))).as("nothing there").isEqualTo(Reason.NOT_THERE);
        assertThat(refusal(file)).as("a file").isEqualTo(Reason.NO_FOLDER);
        assertThat(refusal(closed)).as("a closed one").isEqualTo(Reason.KEPT_CLOSED);
        lists.unsupported = true;
        assertThat(refusal(shared)).as("no access lists").isEqualTo(Reason.NO_ACCESS_LISTS);
        assertThat(tasks().hostDirectories()).as("nothing is kept").doesNotExist();
    }

    @Test
    void aClosedDirectoryIsClosedByWhateverLinkItIsNamed() throws IOException {
        final Path inside = Files.createDirectory(closed.resolve("inside"));
        final Path link = Files.createSymbolicLink(dir.resolve("link"), closed);
        final Path deeper = Files.createSymbolicLink(dir.resolve("deeper"), inside);

        assertThat(refusal(link)).as("a link to it").isEqualTo(Reason.KEPT_CLOSED);
        assertThat(refusal(link.resolve("inside"))).as("through it").isEqualTo(Reason.KEPT_CLOSED);
        assertThat(refusal(deeper)).as("a link into it").isEqualTo(Reason.KEPT_CLOSED);
    }

    @Test
    void whatALinkLedToWhenJudgedIsMountedThoughTheLinkMovesOn() throws IOException {
        final Path link = Files.createSymbolicLink(dir.resolve("link"), shared);
        try (HostDirectories.Pinned pinned = directories().open(link.toString())) {
            Files.delete(link);
            Files.createSymbolicLink(link, closed);

            pinned.take(AGENT, "porelo-shop-one", ACCEPTED);

            assertThat(pinned.path()).as("what is mounted").isEqualTo(shared);
            assertThat(lists.named(shared, AGENT)).as("what was judged").isTrue();
            assertThat(lists.named(closed, AGENT)).as("where the link leads now").isFalse();
        }
    }

    @Test
    void openingADirectoryChangesAndKeepsNothing() throws IOException {
        directories().open(shared.toString()).close();

        assertThat(lists.held).as("its lists").isEmpty();
        assertThat(tasks().hostDirectories()).as("nothing is kept").doesNotExist();
    }

    @Test
    void anotherDirectoryAtThePathIsRefusedAndNeitherChangedNorOpened() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            Files.move(shared, dir.resolve("moved"));
            Files.createDirectory(shared);

            assertThatThrownBy(() -> pinned.take(AGENT, "porelo-shop-one", ACCEPTED))
                    .isInstanceOfSatisfying(
                            HostDirectoryRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .as("why")
                                            .isEqualTo(Reason.REPLACED));
            assertThat(lists.held).as("no list of either").isEmpty();
        }
    }

    @Test
    void theUndoReachesTheDirectoryThatWasChangedAndNeverItsReplacement() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            final HostDirectories.Taken use = pinned.take(AGENT, "porelo-shop-one", ACCEPTED);
            final Path moved = Files.move(shared, dir.resolve("moved"));
            Files.createDirectory(shared);

            use.release();

            assertThat(lists.named(moved, AGENT)).as("the one that was changed").isFalse();
            assertThat(lists.named(shared, AGENT)).as("the replacement").isFalse();
        }
    }

    @Test
    void theChangeIsOnRecordBeforeItIsMade() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            pinned.take(AGENT, "porelo-shop-one", ACCEPTED);
        }

        assertThat(lists.held).as("the lists were changed").isNotEmpty();
        assertThat(lists.recordedFirst).as("a crash in between can be undone").isTrue();
    }

    @Test
    void aChangeTheSystemRefusesLeavesNoUse() throws IOException {
        lists.refusing = true;
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            assertThatThrownBy(() -> pinned.take(AGENT, "porelo-shop-one", ACCEPTED))
                    .isInstanceOf(IOException.class);
        }

        assertThat(files("uses")).as("a use that never was").isEmpty();
        assertThat(files("changes")).as("a change that never was").isEmpty();
    }

    @Test
    void theRightsStayWhileAnotherTaskUsesTheDirectoryAndGoWithTheLast() throws IOException {
        final HostDirectories directories = directories();
        try (HostDirectories.Pinned first = directories.open(shared.toString());
                HostDirectories.Pinned second = directories.open(shared.toString())) {
            final HostDirectories.Taken one = first.take(AGENT, "porelo-shop-one", ACCEPTED);
            final HostDirectories.Taken two = second.take(AGENT, "porelo-shop-two", ACCEPTED);
            one.made("aaaa");

            one.release();
            assertThat(lists.named(shared, AGENT)).as("an unfinished start still uses it").isTrue();

            two.release();
            assertThat(lists.named(shared, AGENT)).as("nobody uses it").isFalse();
            assertThat(files("changes")).as("nothing is left to undo").isEmpty();
        }
    }

    @Test
    void anUnreadableRecordOfAnotherUseStopsTheUndo() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            final HostDirectories.Taken use = pinned.take(AGENT, "porelo-shop-one", ACCEPTED);
            Files.writeString(tasks().hostDirectories().resolve("uses/bbbb.json"), "{");

            assertThatThrownBy(use::release).isInstanceOf(IOException.class);

            assertThat(lists.named(shared, AGENT)).as("it may be in use").isTrue();
        }
    }

    @Test
    void aContainersDirectoryIsToldApartFromNoneAndFromNotKnown() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            pinned.take(AGENT, "porelo-shop-one", ACCEPTED).made("aaaa");
        }
        Files.writeString(tasks().hostDirectories().resolve("uses/bbbb.json"), "{");

        assertThat(HostDirectories.known(tasks(), "aaaa"))
                .as("one that has it")
                .isEqualTo(new Known.Mounted(shared.toString(), ACCEPTED));
        assertThat(HostDirectories.known(tasks(), "cccc"))
                .as("one without")
                .isEqualTo(new Known.None());
        assertThat(HostDirectories.known(tasks(), "bbbb"))
                .as("a record that does not read")
                .isEqualTo(new Known.Unknown());
        assertThat(HostDirectories.known(tasks(), null))
                .as("a container without an id")
                .isEqualTo(new Known.Unknown());
    }

    @Test
    void aTaskStartsAgainWithItsDirectoryAndGetsBackTheRightsItLost() throws IOException {
        made("aaaa");
        lists.held.clear();

        held("aaaa").refuseChanged();
        assertThat(lists.held).as("judging it changes nothing").isEmpty();

        held("aaaa").renew();
        assertThat(lists.named(shared, AGENT)).as("the task can work in it").isTrue();
        gone.add("aaaa");
        assertThat(directories().settle()).as("undone in full").isEmpty();
        assertThat(lists.named(shared, AGENT)).as("after its removal").isFalse();
    }

    // Harm: a task comes back with another directory of the host than the accepted one.
    @Test
    void aTaskDoesNotStartAgainOnceItsDirectoryIsGoneReplacedLinkedOrClosed() throws IOException {
        made("aaaa");
        final HostDirectories.Held held = held("aaaa");
        final Map<String, AccessList> before = Map.copyOf(lists.held);

        final Path moved = Files.move(shared, dir.resolve("moved"));
        assertThat(refusalOf(held::refuseChanged)).as("gone").isEqualTo(Reason.NOT_THERE);
        assertThat(refusalOf(held::renew)).as("gone").isEqualTo(Reason.NOT_THERE);

        Files.createSymbolicLink(shared, moved);
        assertThat(refusalOf(held::renew)).as("a link to it").isEqualTo(Reason.REPLACED);

        Files.delete(shared);
        Files.createDirectory(shared);
        assertThat(refusalOf(held::refuseChanged)).as("another").isEqualTo(Reason.REPLACED);
        assertThat(refusalOf(held::renew)).as("another").isEqualTo(Reason.REPLACED);
        assertThat(lists.held).as("no list changed").isEqualTo(before);

        Files.delete(shared);
        Files.move(moved, shared);
        closed = shared;
        assertThat(refusalOf(held::renew)).as("closed since").isEqualTo(Reason.KEPT_CLOSED);
    }

    @Test
    void theDirectoryInsideTheContainerIsComparedWithTheOneItWasMadeWith() throws IOException {
        made("aaaa");
        final long device = ((Number) Files.getAttribute(shared, "unix:dev")).longValue();
        final long inode = ((Number) Files.getAttribute(shared, "unix:ino")).longValue();

        held("aaaa").refuseOther(device, inode);

        assertThat(refusalOf(() -> held("aaaa").refuseOther(device, inode + 1)))
                .isEqualTo(Reason.REPLACED);
    }

    // Harm: the rights go to a closed directory while an open one is judged at its path.
    @Test
    void theOpenDirectoryIsJudgedAndNotWhatStandsAtItsPath() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            final Path inside = closed.resolve("inside");
            meanwhile =
                    () -> {
                        try {
                            Files.move(shared, inside);
                            Files.createDirectory(shared);
                        } catch (final IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    };

            assertThat(refusalOf(() -> pinned.take(AGENT, "porelo-shop-1", ACCEPTED)))
                    .isEqualTo(Reason.KEPT_CLOSED);
            assertThat(lists.held).as("no list changed").isEmpty();
        }
    }

    private static HostDirectories.Look lookingIn(final Path inside) {
        return name -> Files.exists(inside.resolve(name));
    }

    // Harm: under a runtime with numbers of its own, another directory passes for the one meant,
    // or the one meant is refused.
    @Test
    void whatIsMadeInTheDirectoryIsSeenInTheContainerThatHasIt() throws IOException {
        made("aaaa");
        final Path other = Files.createDirectory(dir.resolve("other"));
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            for (final HostDirectories.Mounted each : List.of(pinned, held("aaaa"))) {
                each.refuseUnseen(lookingIn(shared));

                assertThat(refusalOf(() -> each.refuseUnseen(lookingIn(other))))
                        .isEqualTo(Reason.REPLACED);
                assertThatThrownBy(
                                () ->
                                        each.refuseUnseen(
                                                name -> {
                                                    Files.delete(shared.resolve(name));
                                                    return false;
                                                }))
                        .as("somebody took it away")
                        .isExactlyInstanceOf(IOException.class);
                assertThatThrownBy(
                                () ->
                                        each.refuseUnseen(
                                                name -> {
                                                    throw new IOException("marker");
                                                }))
                        .hasMessage("marker");
            }
        }
        try (Stream<Path> left = Files.list(shared)) {
            assertThat(left).as("nothing stays in the person's directory").isEmpty();
        }
    }

    @Test
    void aRecordThatDoesNotReadIsNeverTakenForNoDirectory() throws IOException {
        made("aaaa");
        Files.writeString(tasks().hostDirectories().resolve("uses/aaaa.json"), "{");

        assertThatThrownBy(() -> directories().held("aaaa")).isInstanceOf(IOException.class);
        assertThat(directories().held("cccc")).as("a task without one").isEmpty();
    }

    // Harm: the agent's rights outlive the task, or a person's own entry or file goes with them.
    @Test
    void aRemovalTakesBackTheTasksRightsAndLeavesTheFiles() throws IOException {
        final Path file = Files.writeString(shared.resolve("notes"), "marker");
        made("aaaa");

        assertThat(directories().settle()).isEmpty();
        assertThat(lists.named(shared, AGENT)).as("its container is still there").isTrue();

        gone.add("aaaa");
        directories().settle();

        assertThat(lists.named(shared, AGENT)).as("the rights").isFalse();
        assertThat(files("uses")).as("the use").isEmpty();
        assertThat(files("changes")).as("the change").isEmpty();
        assertThat(file).as("the file").hasContent("marker");
    }

    // Harm: the task that goes on loses the directory with the other one's removal.
    @Test
    void twoTasksOnOneDirectoryKeepItUntilTheLastIsRemovedInEitherOrder() throws IOException {
        for (final List<String> order : List.of(List.of("aaaa", "bbbb"), List.of("bbbb", "aaaa"))) {
            gone.clear();
            made("aaaa");
            made("bbbb");

            gone.add(order.getFirst());
            directories().settle();
            assertThat(lists.named(shared, AGENT)).as("%s goes on", order.getLast()).isTrue();

            gone.add(order.getLast());
            directories().settle();
            assertThat(lists.named(shared, AGENT)).as("both are removed").isFalse();
            assertThat(files("changes")).as("nothing is left to undo").isEmpty();
        }
    }

    // Harm: each of two removals at the same time takes the other task for one that goes on.
    @Test
    void twoTasksRemovedAtTheSameTimeLeaveNoRights() throws Exception {
        made("aaaa");
        made("bbbb");
        // Each knows only of its own container that it is gone, and has read who else has the
        // directory when the other one does, unless the lock lets one of them go first.
        lists.meeting = new CountDownLatch(2);

        try (var both = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            final var one = both.submit(() -> directories("aaaa"::equals).settle());
            final var two = both.submit(() -> directories("bbbb"::equals).settle());
            assertThat(one.get()).isEmpty();
            assertThat(two.get()).isEmpty();
        }

        assertThat(lists.named(shared, AGENT)).isFalse();
        assertThat(files("uses")).isEmpty();
    }

    @Test
    void aReplacementIsNeverTouchedAndTheRightsGoOnceTheDirectoryIsBack() throws IOException {
        made("aaaa");
        gone.add("aaaa");
        final Path moved = Files.move(shared, dir.resolve("moved"));
        Files.createDirectory(shared);

        assertThat(directories().settle()).as("said").containsExactly(shared.toString());
        assertThat(lists.named(moved, AGENT)).as("not looked for").isTrue();
        assertThat(files("uses")).as("still on record").hasSize(1);

        Files.delete(shared);
        Files.move(moved, shared);
        assertThat(directories().settle()).isEmpty();
        assertThat(lists.named(shared, AGENT)).as("back at its place").isFalse();
    }

    @Test
    void aStartGoingOnInThisProcessIsNoUseThatEnded() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            final HostDirectories.Taken use = pinned.take(AGENT, "porelo-shop-one", ACCEPTED);

            directories().settle();

            assertThat(lists.named(shared, AGENT)).as("its container is being made").isTrue();
            use.release();
        }
    }

    @Test
    void theRecordsAreThePersonsAlone() throws IOException {
        try (HostDirectories.Pinned pinned = directories().open(shared.toString())) {
            pinned.take(AGENT, "porelo-shop-one", ACCEPTED);
        }

        assertThat(files("uses"))
                .hasSize(1)
                .allSatisfy(
                        file ->
                                assertThat(
                                                PosixFilePermissions.toString(
                                                        Files.getPosixFilePermissions(file)))
                                        .isEqualTo("rw-------"));
    }
}
