package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The pictures a task showed are kept in one directory per name, numbered once and for good. */
class TaskShownTest {
    private static final String TASK = "porelo-uc-work";

    /** The container id of the task, as its start recorded it. */
    private static final String ID = "a".repeat(64);

    private static final ShownPicture.Read READ = new ShownPicture.Read("png", 1, 1);

    /** A PNG's header stating 1 x 1, padded past it. */
    private static final byte[] BYTES = png();

    private static byte[] png() {
        final byte[] png = new byte[45];
        final byte[] head = {
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 'I', 'H', 'D', 'R'
        };
        System.arraycopy(head, 0, png, 0, head.length);
        ByteBuffer.wrap(png, 16, 8).putInt(1).putInt(1);
        return png;
    }

    @TempDir Path dir;

    private PoreloPaths paths() {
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
        return new PoreloPaths(xdg, dir.resolve("bin"));
    }

    private TaskShown store() {
        return new TaskShown(paths());
    }

    private Path directory() {
        return paths().tasks().workRecords().resolve(TASK + TaskShown.SUFFIX);
    }

    private static TaskShown.Draft keep(final TaskShown store, final int most) throws IOException {
        return store.keep(TASK, ID, TaskShown.check(READ, BYTES), "a.png", most);
    }

    private List<String> files() throws IOException {
        try (var listed = Files.list(directory())) {
            return listed.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    /** Each change as {@code +N} for a kept picture and {@code -N} for one pushed out. */
    private static List<String> said(final List<TaskShown.Draft> changes) {
        return changes.stream().map(each -> (each.dropped() ? "-" : "+") + each.number()).toList();
    }

    @Test
    void anOrphanPictureLeftInTheStoreDoesNotStopTheNextKeep() throws Exception {
        final TaskShown store = store();
        assertThat(keep(store, 5).number()).as("the first").isEqualTo(1);
        // A keep that broke off after its file and before its line, and one in the middle of it.
        Files.writeString(directory().resolve("2.png"), "left over");
        Files.writeString(directory().resolve("3.png.part"), "cut short");

        final TaskShown.Draft draft = keep(store, 5);

        assertThat(draft.number()).as("the number never told is given").isEqualTo(2);
        assertThat(store.content(TASK, 2, 0))
                .as("the new picture's bytes, not the orphan's")
                .isNotNull()
                .satisfies(part -> assertThat(part.data()).isEqualTo(BYTES));
        assertThat(files()).as("the orphans are gone").containsExactly("1.png", "2.png", "index");
    }

    @Test
    void manyShowsKeepTheIndexSmallAndTheNumbersGoOnPastEachCompaction() throws Exception {
        final TaskShown store = store();
        for (int number = 1; number <= 50; number++) {
            assertThat(keep(store, 2).number()).as("numbered in turn").isEqualTo(number);
        }

        assertThat(Files.readAllLines(directory().resolve("index")))
                .as("at most the kept lines and the pushed-out ones of a few times the bound")
                .hasSizeLessThanOrEqualTo(2 * (TaskShown.COMPACT_AFTER * 2 + 1) + 2);
        assertThat(store.drafts(TASK))
                .as("the newest two")
                .extracting(TaskShown.Draft::number)
                .containsExactly(49L, 50L);
        assertThat(files()).as("their files alone").containsExactly("49.png", "50.png", "index");
        assertThat(keep(store(), 2).number()).as("on past the compaction").isEqualTo(51);
    }

    @Test
    void aCompactionKeepsTheHighestNumberGivenWhenItsPictureIsNoLongerKept() throws Exception {
        final TaskShown store = store();
        for (int number = 1; number <= 6; number++) {
            keep(store, 1);
        }
        // An index whose highest number says only that it was pushed out, as one mended by hand.
        final TaskShown.Draft seventh =
                new TaskShown.Draft(
                        7, "2026-01-01T00:00:00Z", "png", 3, "0".repeat(64), 1, 1, "x", true);
        Files.writeString(
                directory().resolve("index"),
                Json.write(seventh.asMap()) + "\n",
                StandardOpenOption.APPEND);

        assertThat(keep(store, 1).number())
                .as("never a number given before, though the compaction drops pushed-out lines")
                .isEqualTo(8);
        assertThat(keep(store, 1).number()).as("and on").isEqualTo(9);
    }

    @Test
    void aWatchAcrossCompactionsIsSentEachChangeOnce() throws Exception {
        final TaskShown store = store();
        keep(store, 1);
        final TaskShown.Watch watch = store.watch(TASK);
        assertThat(said(watch.first())).as("first what is kept").containsExactly("+1");

        for (int number = 2; number <= 30; number++) {
            keep(store, 1);
            assertThat(said(watch.next()))
                    .as("read after each keep, compactions among them")
                    .containsExactly("+" + number, "-" + (number - 1));
        }

        for (int number = 31; number <= 45; number++) {
            keep(store, 1);
        }
        final List<String> after = said(watch.next());
        assertThat(after)
                .as("read once after many keeps and compactions")
                .doesNotHaveDuplicates()
                .contains("-30", "+45")
                .doesNotContain("-45");
        for (final String change : after) {
            if (change.startsWith("+") && !"+45".equals(change)) {
                assertThat(after)
                        .as("each picture sent is sent pushed out too")
                        .contains("-" + change.substring(1));
            }
        }
        assertThat(watch.next()).as("nothing twice").isEmpty();
        keep(store, 1);
        assertThat(said(watch.next())).as("and on").containsExactly("+46", "-45");
    }

    @Test
    void aWatchStartedFromOneReadIsNotSentAKeptPictureAgain() throws Exception {
        final TaskShown store = store();
        keep(store, 3);
        keep(store, 3);
        final TaskShown.Watch watch = store.watch(TASK);
        assertThat(said(watch.first())).as("first").containsExactly("+1", "+2");
        assertThat(watch.next()).as("no change, nothing sent").isEmpty();
        keep(store, 3);
        assertThat(said(watch.next())).as("the new one alone").containsExactly("+3");
    }

    @Test
    void aLineThatCannotBeReadIsLeftOutForReadersAndKeepsNothingMore() throws Exception {
        final TaskShown store = store();
        keep(store, 5);
        keep(store, 5);
        Files.writeString(
                directory().resolve("index"),
                "no picture's line\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.APPEND);

        assertThat(store.drafts(TASK))
                .as("the lines that can be read")
                .extracting(TaskShown.Draft::number)
                .containsExactly(1L, 2L);
        assertThatThrownBy(() -> keep(store, 5))
                .as("the line may hold a number given, so none is given")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("cannot be read");
    }

    @Test
    void aPictureWhoseFileIsGoneAnswersNoPart() throws Exception {
        final TaskShown store = store();
        keep(store, 5);
        Files.delete(directory().resolve("1.png"));

        assertThat(store.content(TASK, 1, 0)).as("no longer kept").isNull();
    }

    @Test
    void aPicturePushedOutIsGoneWithItsLineWrittenFirst() throws Exception {
        final TaskShown store = store();
        keep(store, 1);
        keep(store, 1);

        final List<String> lines =
                new ArrayList<>(Files.readAllLines(directory().resolve("index")));
        assertThat(lines).as("kept, kept, pushed out").hasSize(3);
        assertThat(lines.getLast()).as("the last line pushes out 1").contains("\"dropped\":true");
        assertThat(files()).as("its file gone").containsExactly("2.png", "index");
    }
}
