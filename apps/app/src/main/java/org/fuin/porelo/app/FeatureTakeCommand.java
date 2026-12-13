package org.fuin.porelo.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.fuin.porelo.core.feature.Processes;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Takes a feature's lock exclusively for a removal whose steps run in several processes, and keeps
 * it in a detached process of its own until the removal's process ends.
 */
@Command(
        name = "take",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = {
            "Takes a feature for its removal, keeping its lock until a process ends.",
            "As root: takes the feature's lock exclusively without waiting and hands it to a"
                    + " detached process that keeps it until the process --until-pid names ends."
                    + " Exit 0 when taken; 64 for a wrong name or a pid that names no running"
                    + " process; 69 when the lock cannot be checked, the feature has no lock file"
                    + " or the caller is not root; 75 when the feature is held, every holder"
                    + " printed."
        })
public class FeatureTakeCommand implements Callable<Integer> {

    @Parameters(index = "0", paramLabel = "<feature>", description = "The feature to take out.")
    private String feature = "";

    @Option(
            names = "--until-pid",
            required = true,
            paramLabel = "<pid>",
            description = "The removal's process; the lock is kept until it ends.")
    private long pid;

    @Option(
            names = "--at-most",
            paramLabel = "<seconds>",
            defaultValue = "900",
            description = "The longest the lock is kept, 1 to 86400 seconds; 900 when not given.")
    private long atMost;

    @Spec private CommandSpec spec;

    private final FeatureLocks locks;

    private final Keeper keeper;

    private final java.util.function.BooleanSupplier root;

    /** Starts the detached process that takes and keeps the lock, and reads its first line. */
    @FunctionalInterface
    interface Keeper {
        /**
         * @return The keeper's first line: {@code 0}, {@code 75 <holders>} or {@code 69 <reason>}.
         */
        String start(String feature, long pid, long start, long atMost) throws IOException;
    }

    /** For the command line: the machine's locks and a detached {@code porelo feature keep}. */
    public FeatureTakeCommand() {
        this(FeatureLocks.system(), FeatureTakeCommand::detached, Processes::root);
    }

    FeatureTakeCommand(FeatureLocks locks, Keeper keeper, java.util.function.BooleanSupplier root) {
        this.locks = locks;
        this.keeper = keeper;
        this.root = root;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (!Features.NAME.matcher(feature).matches())
            return say(err, "no feature is named " + feature, 64);
        if (atMost < 1 || atMost > 86400) return say(err, "--at-most takes 1 to 86400 seconds", 64);
        final Optional<Long> start = pid > 0 ? FeatureKeepCommand.startOf(pid) : Optional.empty();
        if (start.isEmpty()) return say(err, "no running process has the pid " + pid, 64);
        if (!root.getAsBoolean())
            return say(err, "only root takes a feature out", Features.CANNOT_CHECK);
        if (!locks.installed(feature))
            return say(
                    err,
                    "cannot check " + feature + ": " + locks.lockFile(feature) + " does not exist",
                    Features.CANNOT_CHECK);
        final String answer;
        try {
            answer = keeper.start(feature, pid, start.get(), atMost);
        } catch (IOException ex) {
            return say(
                    err, "cannot check " + feature + ": " + ex.getMessage(), Features.CANNOT_CHECK);
        }
        if ("0".equals(answer)) return 0;
        if (answer.startsWith(Features.HELD + "\t")) {
            out.println(feature + " is held; nothing was taken out:");
            for (final String line : answer.substring(3).split("\t")) out.println("  " + line);
            out.flush();
            return Features.HELD;
        }
        final String reason =
                answer.startsWith(Features.CANNOT_CHECK + "\t") ? answer.substring(3) : answer;
        return say(err, "cannot check " + feature + ": " + reason, Features.CANNOT_CHECK);
    }

    /**
     * Starts {@code porelo feature keep} in a session of its own, its input and error on {@code
     * /dev/null}, and reads the one line it answers on its output; it keeps no other tie to this
     * process, so neither a package manager nor its terminal waits for it.
     */
    static String detached(String feature, long pid, long start, long atMost) throws IOException {
        final String self =
                ProcessHandle.current()
                        .info()
                        .command()
                        .orElseThrow(() -> new IOException("cannot tell which program this is"));
        final List<String> command = new ArrayList<>();
        // A session of its own, so no signal to the caller's terminal or process group reaches it.
        if (!Files.isExecutable(Path.of("/usr/bin/setsid")))
            throw new IOException("/usr/bin/setsid is missing, so the lock cannot be kept apart");
        command.add("/usr/bin/setsid");
        command.addAll(
                List.of(
                        self,
                        "feature",
                        "keep",
                        feature,
                        "--until-pid",
                        Long.toString(pid),
                        "--until-start",
                        Long.toString(start),
                        "--at-most",
                        Long.toString(atMost)));
        final Process keeper =
                new ProcessBuilder(command)
                        .redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        try (BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(keeper.getInputStream(), StandardCharsets.UTF_8))) {
            final @Nullable String line = reader.readLine();
            if (line == null) throw new IOException("the keeping process ended without an answer");
            return line;
        }
    }

    private static int say(PrintWriter err, String text, int code) {
        err.println("porelo: " + text);
        err.flush();
        return code;
    }
}
