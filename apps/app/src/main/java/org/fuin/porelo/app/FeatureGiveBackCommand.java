package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Callable;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;
import org.fuin.porelo.core.feature.Processes;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** {@code porelo feature give-back}: ends a lock {@code porelo feature take} keeps, at once. */
@Command(
        name = "give-back",
        description = {
            "Ends the lock 'porelo feature take' keeps for a feature, at once, as root: for a removal"
                    + " that failed after it took the feature.",
            "Exits 0 when no lock is kept any longer, whether one was or not; 64 for a wrong"
                    + " feature name; 69 when not root, or when the feature is still held"
                    + " exclusively after five seconds, by a removal that is no kept lock."
        })
public class FeatureGiveBackCommand implements Callable<Integer> {

    /** How long the kept lock is given to let go. */
    static final Duration WAIT = Duration.ofSeconds(5);

    @Parameters(index = "0", paramLabel = "<feature>", description = "The feature to give back.")
    private String feature = "";

    @Spec private CommandSpec spec;

    private final FeatureLocks locks;

    private final java.util.function.BooleanSupplier root;

    /** For the command line: the machine's locks. */
    public FeatureGiveBackCommand() {
        this(FeatureLocks.system(), Processes::root);
    }

    FeatureGiveBackCommand(FeatureLocks locks, java.util.function.BooleanSupplier root) {
        this.locks = locks;
        this.root = root;
    }

    @Override
    public Integer call() throws InterruptedException {
        final PrintWriter err = spec.commandLine().getErr();
        if (!Features.NAME.matcher(feature).matches())
            return say(err, "no feature is named " + feature, 64);
        if (!root.getAsBoolean())
            return say(err, "only root gives a feature back", Features.CANNOT_CHECK);
        final Path giveBack = locks.giveBackFile(feature);
        try {
            if (!locks.takenOut(feature)) return 0;
            try {
                Files.createFile(giveBack);
            } catch (FileAlreadyExistsException ex) {
                // Asked already; the keeper takes it away when it lets go.
            }
            final Instant end = Instant.now().plus(WAIT);
            while (locks.takenOut(feature)) {
                if (Instant.now().isAfter(end))
                    return say(
                            err,
                            feature
                                    + " is still held exclusively, by a removal that is no kept"
                                    + " lock",
                            Features.CANNOT_CHECK);
                Thread.sleep(100);
            }
            return 0;
        } catch (IOException ex) {
            return say(
                    err,
                    "cannot give " + feature + " back: " + String.valueOf(ex.getMessage()),
                    Features.CANNOT_CHECK);
        } finally {
            try {
                Files.deleteIfExists(giveBack);
            } catch (IOException ex) {
                err.println("porelo: " + giveBack + " could not be removed: " + ex.getMessage());
            }
        }
    }

    private static int say(PrintWriter err, String text, int code) {
        err.println("porelo: " + text);
        err.flush();
        return code;
    }
}
