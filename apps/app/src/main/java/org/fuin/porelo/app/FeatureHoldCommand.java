package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.core.feature.FeatureHold;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.FeatureRecord;
import org.fuin.porelo.core.feature.Features;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Holds a feature for as long as a command runs, as {@code systemd-inhibit} holds off a shutdown:
 * the way for a program with no {@code flock} code of its own.
 */
@Command(
        name = "hold",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = {
            "Holds a feature against its removal while a command runs.",
            "Takes the feature's lock, writes the record with the reason, runs the command and lets"
                    + " go when it ends. Exits with the command's status; 64 for a wrong name, a"
                    + " reason the record refuses or no command; 69 when the feature is not"
                    + " installed or its lock cannot be checked; 75 when it is being taken out,"
                    + " and the command did not run."
        })
public class FeatureHoldCommand implements Callable<Integer> {

    /** The holder's name in the record. */
    static final String HOLDER = "porelo";

    @Parameters(index = "0", paramLabel = "<feature>", description = "The feature to hold.")
    private String feature = "";

    @Option(
            names = "--why",
            required = true,
            paramLabel = "<text>",
            description =
                    "What needs the feature, at most 200 characters on one line; every account on"
                            + " the machine reads it, so it names no project, secret or path.")
    private String why = "";

    @Parameters(
            index = "1..*",
            arity = "1..*",
            paramLabel = "<command>",
            description = "The command to run, after --.")
    private List<String> command = new ArrayList<>();

    @Spec private CommandSpec spec;

    private final FeatureLocks locks;

    /** For the command line: the machine's feature locks. */
    public FeatureHoldCommand() {
        this(FeatureLocks.system());
    }

    FeatureHoldCommand(FeatureLocks locks) {
        this.locks = locks;
    }

    @Override
    public Integer call() {
        final PrintWriter err = spec.commandLine().getErr();
        try {
            Features.requireName(feature);
            FeatureRecord.requireWhy(why);
        } catch (IllegalArgumentException ex) {
            return say(err, String.valueOf(ex.getMessage()), 64);
        }
        final FeatureLocks.HoldOutcome outcome;
        try {
            outcome = locks.hold(feature, HOLDER, why);
        } catch (IOException ex) {
            return say(err, "cannot check the lock of " + feature + ": " + ex.getMessage(), 69);
        }
        return switch (outcome) {
            case FeatureLocks.NotInstalled ignored ->
                    say(
                            err,
                            feature
                                    + " is not installed; "
                                    + String.join(" ", command)
                                    + " did not run",
                            69);
            case FeatureLocks.BeingTakenOut ignored ->
                    say(
                            err,
                            feature
                                    + " is being taken out; "
                                    + String.join(" ", command)
                                    + " did not run",
                            75);
            case FeatureLocks.Held held -> run(held.hold(), err);
        };
    }

    private int run(FeatureHold hold, PrintWriter err) {
        try (hold) {
            // The lock's descriptor is opened with O_CLOEXEC, so the command never inherits it.
            final Process process = new ProcessBuilder(command).inheritIO().start();
            try {
                return process.waitFor();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroy();
                return say(err, "interrupted; " + feature + " is let go", 70);
            }
        } catch (IOException ex) {
            return say(err, "cannot run " + String.join(" ", command) + ": " + ex.getMessage(), 69);
        }
    }

    private static int say(PrintWriter err, String text, int code) {
        err.println("porelo: " + text);
        err.flush();
        return code;
    }
}
