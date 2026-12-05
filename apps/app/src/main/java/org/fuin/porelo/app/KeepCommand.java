package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.task.TaskPanic;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Copies the tasks' usage and work records into a directory it is given, and puts them back on a
 * new machine, so the history a planner works from outlives the machine it was written on. Taking
 * the copy elsewhere, and when, is for whoever calls it.
 */
@Command(
        name = "keep",
        mixinStandardHelpOptions = true,
        description =
                "Copies the usage and work records into a directory, or puts them back from one.")
public class KeepCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The directory beneath the one given that holds the copies. */
    private static final String USAGE = "usage";

    /** The directory beneath the one given that holds the copies of the work records. */
    private static final String WORK = "work";

    @Parameters(index = "0", paramLabel = "<dir>", description = "Where the copies are.")
    private Path directory = Path.of("");

    @Option(names = "--restore", description = "Puts the records back from the directory.")
    private boolean restore;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    private final Keeping keeping = Keeping.of();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Path machine = context.paths().tasks().usageRecords();
        final Path kept = directory.resolve(USAGE);
        final Path machineWork = context.paths().tasks().workRecords();
        final Path keptWork = directory.resolve(WORK);
        final int code;
        if (restore) {
            final String refused = whyATaskForbidsIt();
            if (refused != null) {
                err.println("porelo: " + refused);
                err.flush();
                return 69;
            }
            final boolean usage = Files.isDirectory(kept, LinkOption.NOFOLLOW_LINKS);
            final boolean work = Files.isDirectory(keptWork, LinkOption.NOFOLLOW_LINKS);
            if (!usage && !work) {
                err.println("porelo: no usage or work records were kept in " + directory);
                err.flush();
                return 70;
            }
            // A directory kept before the work records were holds none of them.
            final int usageCode = usage ? restore(kept, machine) : 0;
            final int workCode = work ? restoreWork(keptWork, machineWork) : 0;
            code = Math.max(usageCode, workCode);
        } else {
            code = Math.max(keep(machine, kept), keepWork(machineWork, keptWork));
        }
        out.flush();
        err.flush();
        return code;
    }

    /**
     * Says what forbids writing records now.
     *
     * @return The reason, or {@code null} when no task runs.
     */
    private @Nullable String whyATaskForbidsIt() {
        final List<String> running;
        try {
            running = new TaskPanic(context).candidates();
        } catch (RuntimeException ex) {
            // Not knowing is not the same as nothing running, and a broker may be appending.
            return "cannot tell whether a task is running: " + ex.getMessage();
        }
        return running.isEmpty()
                ? null
                : "a task is running, and its broker may be appending to its record: "
                        + String.join(", ", running)
                        + "; stop it first";
    }

    /**
     * Copies a machine's work records out, under the lock their writers hold: a removed task's
     * first, so the copy kept under its live name can be retired.
     */
    private int keepWork(Path machine, Path kept) {
        final PrintWriter err = spec.commandLine().getErr();
        if (!prepared(kept)) {
            return 70;
        }
        final Tally tally = new Tally();
        try {
            keeping.lockedIfThere(
                    machine,
                    () -> {
                        // Listed under the lock: a removal renames a record meanwhile.
                        final List<Path> records = workRecords(machine);
                        final List<Path> removed =
                                records.stream().filter(Keeping::isRemovedWork).toList();
                        final List<Path> live =
                                records.stream()
                                        .filter(path -> !Keeping.isRemovedWork(path))
                                        .toList();
                        copyEach(
                                removed,
                                machine,
                                kept,
                                tally,
                                (from, to) -> {
                                    final Keeping.Outcome outcome = copyWorkOut(from, to);
                                    if (outcome == Keeping.Outcome.COPIED
                                            || outcome == Keeping.Outcome.UNCHANGED
                                            || outcome == Keeping.Outcome.NEWER_LEFT) {
                                        retireWork(kept, String.valueOf(from.getFileName()), tally);
                                    }
                                    return outcome;
                                });
                        copyEach(live, machine, kept, tally, this::copyWorkOut);
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            err.println("porelo: cannot read " + machine + ": " + ex.getMessage());
            return 70;
        }
        return finishedWork(tally, kept);
    }

    /** Puts kept work records back on a machine, keeping the later update of the same task. */
    private int restoreWork(Path kept, Path machine) {
        final PrintWriter err = spec.commandLine().getErr();
        final List<Path> records;
        try {
            records = workRecords(kept);
        } catch (IOException ex) {
            err.println("porelo: cannot read " + kept + ": " + ex.getMessage());
            return 70;
        }
        if (!prepared(machine)) {
            return 70;
        }
        final Tally tally = new Tally();
        try {
            keeping.lockedIfThere(
                    machine,
                    () -> {
                        copyEach(records, kept, machine, tally, this::copyWorkIn);
                        return Boolean.TRUE;
                    });
        } catch (IOException ex) {
            err.println("porelo: cannot lock " + machine + ": " + ex.getMessage());
            return 70;
        }
        return finishedWork(tally, machine);
    }

    /** Copies a machine's work record out, preferring the machine's when both are legacy. */
    private Keeping.Outcome copyWorkOut(Path from, Path to) throws IOException {
        return keeping.copyWork(from, to, true);
    }

    /** Copies a kept work record back, preferring the machine's when both are legacy. */
    private Keeping.Outcome copyWorkIn(Path from, Path to) throws IOException {
        return keeping.copyWork(from, to, false);
    }

    private int finishedWork(Tally tally, Path to) {
        spec.commandLine().getOut().println(tally.held + " work records in " + to);
        return tally.failed == 0 ? 0 : 70;
    }

    /**
     * Lists the work records of a directory: a lock, a staged write or a temporary file is none.
     */
    private static List<Path> workRecords(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not a directory");
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.filter(KeepCommand::isWorkRecord).sorted().toList();
        }
    }

    private static boolean isWorkRecord(Path path) {
        final String name = String.valueOf(path.getFileName());
        return name.endsWith(".json") && !name.startsWith(".");
    }

    /** Copies a machine's records out: a removed task's first, so its old copy can be retired. */
    private int keep(Path machine, Path kept) {
        final PrintWriter err = spec.commandLine().getErr();
        final List<Path> records;
        try {
            records = records(machine);
        } catch (IOException ex) {
            err.println("porelo: cannot read " + machine + ": " + ex.getMessage());
            return 70;
        }
        if (!prepared(kept)) {
            return 70;
        }
        final List<Path> removed = records.stream().filter(Keeping::isRemovedLog).toList();
        final List<Path> live =
                records.stream().filter(path -> !Keeping.isRemovedLog(path)).toList();
        final Tally tally = new Tally();
        copyEach(removed, machine, kept, tally);
        for (final Path record : removed) {
            retireLog(kept, String.valueOf(record.getFileName()), tally);
        }
        copyEach(live, machine, kept, tally);
        return finished(tally, kept);
    }

    /** Puts kept records back on a machine. */
    private int restore(Path kept, Path machine) {
        final List<Path> records;
        try {
            records = records(kept);
        } catch (IOException ex) {
            spec.commandLine()
                    .getErr()
                    .println("porelo: cannot read " + kept + ": " + ex.getMessage());
            return 70;
        }
        if (!prepared(machine)) {
            return 70;
        }
        final Tally tally = new Tally();
        copyEach(records, kept, machine, tally);
        return finished(tally, machine);
    }

    private Keeping.Outcome copyLogOut(Path from, Path to) throws IOException {
        return keeping.copyLog(from, to);
    }

    private void retireWork(Path kept, String removedName, Tally tally) {
        try {
            keeping.retireWork(kept, removedName);
        } catch (IOException ex) {
            tally.failed++;
            spec.commandLine().getErr().println("porelo: " + ex.getMessage());
        }
    }

    private void retireLog(Path kept, String removedName, Tally tally) {
        try {
            keeping.retireLog(kept, removedName);
        } catch (IOException ex) {
            tally.failed++;
            spec.commandLine().getErr().println("porelo: " + ex.getMessage());
        }
    }

    private boolean prepared(Path to) {
        try {
            createPrivately(to);
            return true;
        } catch (IOException ex) {
            spec.commandLine()
                    .getErr()
                    .println("porelo: cannot use " + to + ": " + ex.getMessage());
            return false;
        }
    }

    private int finished(Tally tally, Path to) {
        spec.commandLine().getOut().println(tally.held + " records in " + to);
        return tally.failed == 0 ? 0 : 70;
    }

    /** How one record is copied over another. */
    @FunctionalInterface
    private interface Copier {
        Keeping.Outcome copy(Path from, Path to) throws IOException;
    }

    /** Copies each record, going on past one that fails: what can be saved is saved. */
    private void copyEach(List<Path> records, Path from, Path to, Tally tally) {
        copyEach(records, from, to, tally, this::copyLogOut);
    }

    private void copyEach(List<Path> records, Path from, Path to, Tally tally, Copier copier) {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        for (final Path record : records) {
            final String name = String.valueOf(record.getFileName());
            try {
                final Keeping.Outcome outcome = copier.copy(record, to.resolve(name));
                switch (outcome) {
                    case NOTHING_COMPLETE -> {}
                    case NOT_COPIED ->
                            err.println(
                                    "porelo: "
                                            + record
                                            + " is not a readable plain file; not copied");
                    case DIVERGED -> {
                        tally.failed++;
                        err.println(
                                "porelo: "
                                        + name
                                        + " differs in "
                                        + from
                                        + " and "
                                        + to
                                        + "; both are left as they are");
                    }
                    case COPIED -> {
                        tally.held++;
                        out.println("copied    " + name);
                    }
                    case UNCHANGED -> {
                        tally.held++;
                        out.println("unchanged " + name);
                    }
                    case LONGER_LEFT -> {
                        tally.held++;
                        out.println("longer    " + name);
                    }
                    case NEWER_LEFT -> {
                        tally.held++;
                        out.println("newer     " + name);
                    }
                }
            } catch (IOException ex) {
                tally.failed++;
                err.println("porelo: cannot copy " + name + ": " + ex.getMessage());
            }
        }
    }

    /** Lists the records of a directory: a temporary file of an interrupted copy is none. */
    private static List<Path> records(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not a directory");
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.filter(KeepCommand::isRecord).sorted().toList();
        }
    }

    private static boolean isRecord(Path path) {
        final String name = String.valueOf(path.getFileName());
        return name.endsWith(".jsonl") && !name.startsWith(".");
    }

    private static void createPrivately(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(
                    directory,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not a directory");
        }
    }

    /** Counts over the records of one run. */
    private static final class Tally {
        private int held;
        private int failed;
    }
}
