package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.fuin.porelo.wire.AppArmorProfile;

/**
 * The protections a task does not have, as its last start recorded them beside its state, and the
 * reading of the one that depends on the machine: whether a security label, SELinux's or
 * AppArmor's, confines the processes of a standard task.
 */
public final class TaskLacks {

    /** The record in a task's state directory: a word a line, empty when it lacks nothing. */
    public static final String FILE = "lacks";

    /** The word for a security label that confines the task's processes. */
    public static final String SECURITY_LABEL = "security_label";

    /** Reads 1 while the kernel enforces SELinux; absent where it does not run. */
    static final Path ENFORCE = Path.of("/sys/fs/selinux/enforce");

    private TaskLacks() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says whether a security label confines a standard task started here now.
     *
     * @param facts The container runtime's facts.
     * @return {@code true} only where one is in force.
     */
    public static boolean labelled(final RuntimeFacts facts) {
        return labelled(facts, ENFORCE, AppArmorProfile.real().state());
    }

    static boolean labelled(
            final RuntimeFacts facts, final Path enforce, final AppArmorProfile.State profile) {
        return profile == AppArmorProfile.State.INSTALLED
                || (enforcing(enforce) && facts.selinuxLabels());
    }

    private static boolean enforcing(final Path enforce) {
        try {
            return "1".equals(Files.readString(enforce).strip());
        } catch (final IOException ex) {
            return false;
        }
    }

    /**
     * Records what a task lacks, before its container starts.
     *
     * @param state The task's state directory.
     * @param runtime What its container runs under.
     * @param facts The container runtime's facts.
     * @throws IOException It could not be recorded; an earlier start's record is gone then too.
     */
    public static void record(final Path state, final TaskRuntime runtime, final RuntimeFacts facts)
            throws IOException {
        final Path file = state.resolve(FILE);
        Files.deleteIfExists(file);
        // gVisor's kernel has no AppArmor, and it refuses a container with an SELinux label.
        final boolean labelled = runtime == TaskRuntime.STANDARD && labelled(facts);
        // Moved into place whole: an empty file says that the task lacks nothing.
        final Path written = state.resolve(FILE + ".new");
        Files.writeString(written, labelled ? "" : SECURITY_LABEL + "\n", StandardCharsets.UTF_8);
        Files.move(
                written, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Reads what a task's last start recorded.
     *
     * @param state The task's state directory, or its saved copy.
     * @return The words, empty when it lacks nothing; no answer when nothing is known.
     */
    public static Optional<List<String>> read(final Path state) {
        try {
            return Optional.of(
                    Files.readAllLines(state.resolve(FILE)).stream()
                            .filter(line -> !line.isBlank())
                            .toList());
        } catch (final IOException ex) {
            return Optional.empty();
        }
    }
}
