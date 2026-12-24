package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Weighs one more task against the files the kernel keeps of a person's slice. Harm where it is
 * wrong: a person's tasks take each other down at the bound, or a start is refused that fits.
 */
class PersonMemoryTest {

    private static final long MIB = 1024L * 1024;

    private static final long BOUND = 8192 * MIB;

    private static final long NO_LIMIT = Long.MAX_VALUE;

    @TempDir Path slice;

    @BeforeEach
    void aSliceWithAlmostNothingInUse() throws IOException {
        bound(Long.toString(BOUND));
        inUse(100 * MIB, 0, 0, 0);
    }

    @Test
    void aSliceWithoutABoundWeighsNothing() throws IOException {
        inUse(BOUND, 0, 0, 0);
        bound("max");
        assertThat(refusal(NO_LIMIT)).as("a person's own computer").isNull();

        Files.delete(slice.resolve("memory.max"));
        assertThat(refusal(NO_LIMIT)).as("a machine without the file").isNull();
        assertThat(new PersonMemory(slice.resolve("absent")).refusal(NO_LIMIT))
                .as("a machine without the slice")
                .isNull();
    }

    // Harm: a git may take all of what the person has, and the kernel ends one of their tasks.
    @Test
    void theBoundIsTheSlicesOwnAndUnknownWhereThereIsNone() throws IOException {
        assertThat(new PersonMemory(slice).bound()).hasValue(BOUND);

        bound("max");
        assertThat(new PersonMemory(slice).bound()).as("a person's own computer").isEmpty();

        Files.delete(slice.resolve("memory.max"));
        assertThat(new PersonMemory(slice).bound()).as("a machine without the file").isEmpty();
    }

    @Test
    void lessFreeThanATaskAtRestTakesIsRefusedNamingBoundUseAndFree() throws IOException {
        inUse(BOUND - PersonMemory.AT_REST, 0, 0, 0);
        assertThat(refusal(NO_LIMIT)).as("exactly enough").isNull();

        inUse(BOUND - PersonMemory.AT_REST + MIB, 0, 0, 0);
        assertThat(refusal(NO_LIMIT))
                .contains("8.0 GiB of memory", "7.5 GiB are in use", "511 MiB are free")
                .contains("512 MiB to start", "stop a task");
    }

    @Test
    void aTaskHeldToLessNeedsNoMoreThanItsOwnLimit() throws IOException {
        inUse(BOUND - 300 * MIB, 0, 0, 0);

        assertThat(refusal(256 * MIB)).as("held to 256 MiB, 300 free").isNull();
        assertThat(refusal(400 * MIB)).as("held to 400 MiB, 300 free").contains("400 MiB to start");
    }

    @Test
    void aBoundBelowTheTasksOwnLimitRefusesNothingWhileEnoughIsFree() {
        assertThat(refusal(2 * BOUND)).isNull();
    }

    @Test
    void whatTheKernelGivesBackByItselfIsNotInUse() throws IOException {
        inUse(BOUND, BOUND - 1000 * MIB, 0, 0);
        assertThat(refusal(NO_LIMIT)).as("most of the bound is file cache").isNull();

        inUse(BOUND, 0, 0, 1000 * MIB);
        assertThat(refusal(NO_LIMIT)).as("reclaimable kernel memory").isNull();
    }

    @Test
    void sharedMemoryIsInUseThoughTheKernelCountsItAsFileCache() throws IOException {
        inUse(BOUND, 1000 * MIB, 1000 * MIB, 0);

        assertThat(refusal(NO_LIMIT)).contains("0 MiB are free");
    }

    @Test
    void aBoundThatCannotBeReadRefusesAndSaysWhichFile() throws IOException {
        // A folder in the file's place fails for root too, which an access right would not.
        Files.delete(slice.resolve("memory.max"));
        Files.createDirectory(slice.resolve("memory.max"));

        assertThat(refusal(NO_LIMIT)).contains("cannot be read", slice + "/memory.max");
    }

    @Test
    void aUseThatCannotBeReadUnderABoundRefusesAndSaysWhy() throws IOException {
        Files.writeString(slice.resolve("memory.stat"), "file 1\n");
        assertThat(refusal(NO_LIMIT)).contains("memory.stat has no line 'shmem'");

        Files.writeString(slice.resolve("memory.current"), "many\n");
        assertThat(refusal(NO_LIMIT)).contains("memory.current holds no number");

        Files.delete(slice.resolve("memory.current"));
        assertThat(refusal(NO_LIMIT)).contains("cannot be read", "memory.current");
    }

    private String refusal(final long limit) {
        return new PersonMemory(slice).refusal(limit);
    }

    private void bound(final String value) throws IOException {
        Files.writeString(slice.resolve("memory.max"), value + "\n");
    }

    private void inUse(
            final long current, final long file, final long shmem, final long reclaimable)
            throws IOException {
        Files.writeString(slice.resolve("memory.current"), current + "\n");
        // The neighbors' names begin or end alike, as in the kernel's own file.
        Files.writeString(
                slice.resolve("memory.stat"),
                "anon 1\nfile "
                        + file
                        + "\nshmem "
                        + shmem
                        + "\nfile_mapped 7\nslab_reclaimable "
                        + reclaimable
                        + "\nslab 9\n");
    }
}
