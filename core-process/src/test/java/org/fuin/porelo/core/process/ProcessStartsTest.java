package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A claim kept on disk names the process that holds it. One taken for gone while it lives gives a
 * caller's key or a task's name to a second start.
 */
class ProcessStartsTest {

    private static final String BOOT = "11111111-2222-3333-4444-555555555555";

    private static final String LATER = "99999999-2222-3333-4444-555555555555";

    /** What each file holds; one that is absent does not exist, a null one cannot be read. */
    private final Map<String, String> files = new HashMap<>();

    private final ProcessStarts starts =
            new ProcessStarts(
                    path -> {
                        if (!files.containsKey(path.toString())) {
                            throw new NoSuchFileException(path.toString());
                        }
                        final String text = files.get(path.toString());
                        if (text == null) {
                            throw new IOException("too many open files");
                        }
                        return text;
                    });

    private final long pid = ProcessHandle.current().pid();

    ProcessStartsTest() {
        boot(BOOT);
        process("S", 4711);
    }

    @Test
    void aRunningProcessHoldsWhatItRecorded() throws IOException {
        assertThat(starts.of(pid)).isEqualTo(BOOT + "/4711");
        assertThat(starts.holds(pid, starts.of(pid))).isTrue();
    }

    @Test
    void aProcessThatIsGoneOrAnotherOfItsIdHoldsNothing() {
        assertThat(starts.holds(pid, BOOT + "/4712")).as("the id used again").isFalse();
        assertThat(starts.holds(pid, LATER + "/4711")).as("the same ticks, another boot").isFalse();
        assertThat(starts.holds(0, "")).as("nobody").isFalse();
        process("Z", 4711);
        assertThat(starts.holds(pid, BOOT + "/4711")).as("ended, not yet reaped").isFalse();
        files.remove("/proc/" + pid + "/stat");
        assertThat(starts.holds(pid, BOOT + "/4711")).as("no such process").isFalse();
    }

    /** It would be held for as long as anything has the id, by a process that never made it. */
    @Test
    void aStartWrittenInAnotherFormHoldsNothing() {
        assertThat(starts.holds(pid, "2026-01-02T03:04:05.670Z")).as("a time").isFalse();
        assertThat(starts.holds(pid, "1767323045670")).as("milliseconds").isFalse();
    }

    @Test
    void whatCannotBeReadCountsAsHeld() {
        assertThat(starts.holds(pid, "")).as("a record that names no start").isTrue();
        boot(null);
        assertThat(starts.holds(pid, BOOT + "/4711")).as("no boot id").isTrue();
        boot(BOOT);
        files.put("/proc/" + pid + "/stat", null);
        assertThat(starts.holds(pid, BOOT + "/4711")).as("no process file").isTrue();
    }

    @Test
    void aStartThatCannotBeReadIsNotRecorded() {
        boot(null);
        assertThatThrownBy(() -> starts.of(pid)).isInstanceOf(IOException.class);
    }

    private void boot(final String id) {
        files.put("/proc/sys/kernel/random/boot_id", id);
    }

    private void process(final String state, final long ticks) {
        files.put(
                "/proc/" + pid + "/stat",
                pid + " (a ) name) " + state + " 1".repeat(18) + " " + ticks + " 0 0\n");
    }
}
