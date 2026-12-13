package org.fuin.porelo.app;

import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.fuin.porelo.core.feature.FeatureHolder;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.fuin.porelo.core.feature.Processes;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * The detached process {@code porelo feature take} starts: takes the feature's lock exclusively,
 * answers one line on its output, closes it, and keeps the lock until the named process ends.
 */
@Command(
        name = "keep",
        hidden = true,
        description = "Takes a feature's lock and keeps it until a process ends; started by take.")
public class FeatureKeepCommand implements Callable<Integer> {

    /** How often the named process is looked for. */
    static final Duration PAUSE = Duration.ofSeconds(1);

    @Parameters(index = "0", paramLabel = "<feature>")
    private String feature = "";

    @Option(names = "--until-pid", required = true)
    private long pid;

    @Option(names = "--until-start", required = true)
    private long start;

    @Option(names = "--at-most", required = true)
    private long atMost;

    private final FeatureLocks locks;

    private final PrintStream answer;

    private final java.util.function.BooleanSupplier root;

    /** For the command line: the machine's locks, answering on standard output. */
    public FeatureKeepCommand() {
        this(FeatureLocks.system(), System.out, Processes::root);
    }

    FeatureKeepCommand(
            FeatureLocks locks, PrintStream answer, java.util.function.BooleanSupplier root) {
        this.locks = locks;
        this.answer = answer;
        this.root = root;
    }

    @Override
    public Integer call() throws Exception {
        if (!root.getAsBoolean())
            return answer(Features.CANNOT_CHECK + "\tonly root takes a feature out");
        if (!Features.NAME.matcher(feature).matches())
            return answer(Features.CANNOT_CHECK + "\tno such feature");
        return switch (locks.take(feature)) {
            case FeatureLocks.CannotCheck refused ->
                    answer(
                            Features.CANNOT_CHECK
                                    + "\t"
                                    + refused.reason().replaceAll("\\p{Cntrl}", " "));
            case FeatureLocks.HeldBy held ->
                    answer(
                            Features.HELD
                                    + "\t"
                                    + held.holders().stream()
                                            .map(FeatureHolder::line)
                                            .map(line -> line.replaceAll("\\p{Cntrl}", " "))
                                            .collect(Collectors.joining("\t")));
            case FeatureLocks.Taken taken -> {
                final java.time.Instant end = java.time.Instant.now().plusSeconds(atMost);
                final Path giveBack = locks.giveBackFile(feature);
                try (AutoCloseable lock = taken.lock()) {
                    answer("0");
                    // Nothing else is written: the caller has gone, and so may its pipe.
                    answer.close();
                    // Kept until the removal's process ends, its lock file is gone or replaced (the
                    // removal finished), the time runs out, or root asks for it back.
                    while (running(pid, start)
                            && java.time.Instant.now().isBefore(end)
                            && locks.stillHolds(taken, feature)
                            && !java.nio.file.Files.exists(
                                    giveBack, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        Thread.sleep(PAUSE);
                } finally {
                    java.nio.file.Files.deleteIfExists(giveBack);
                }
                yield 0;
            }
        };
    }

    private int answer(String line) {
        answer.println(line);
        answer.flush();
        return 0;
    }

    /** Whether the process with that pid is still the one that started at that time. */
    static boolean running(long pid, long start) {
        return Processes.running(pid, start);
    }

    /** A running process's start time in clock ticks, or empty when it is gone. */
    static Optional<Long> startOf(long pid) {
        return Processes.start(Path.of("/proc"), pid);
    }
}
