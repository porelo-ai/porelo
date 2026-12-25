package org.fuin.porelo.hooks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.wire.Sidecar;

/** Ends a task's helpers once its container is gone. */
public class SupervisorHook extends Hook {

    /** Constructor. */
    public SupervisorHook() {
        super("supervisor", false);
    }

    @Override
    protected void run(String stage, OciState state, Sidecar sidecar) throws Exception {
        if ("poststop".equals(stage)) {
            reap(Path.of(sidecar.stateDirectory()));
        }
    }

    /** Stops the task's helpers at poststop even when its sidecar was refused. */
    @Override
    protected void withoutSidecar(final String stage, final Path stateDirectory) {
        if ("poststop".equals(stage)) {
            reap(stateDirectory);
        }
    }

    /**
     * Stops every helper that left a pid file behind.
     *
     * <p>The reader hook starts one, and {@code task run} starts the others. Each writes a {@code
     * *.pid} file into the container's state directory, and this is the one place that runs when
     * the container is definitely gone. Reaping by convention rather than by a list means a helper
     * added later is cleaned up without anyone remembering to come back here.
     */
    private void reap(final Path stateDirectory) {
        try (var files = Files.list(stateDirectory)) {
            files.filter(path -> path.getFileName().toString().endsWith(".pid"))
                    .forEach(path -> reapOne(stateDirectory, path));
        } catch (IOException | RuntimeException ex) {
            // The container is already gone. Anything that outlives it is tidied when the runtime
            // directory is cleared at logout, and failing here helps nobody.
            log(stateDirectory, "poststop", "could not list the state directory: " + ex);
        }
    }

    private void reapOne(final Path stateDirectory, final Path pidFile) {
        final String name = pidFile.getFileName().toString().replace(".pid", "");
        try {
            // Verified against the recorded start time, not just parsed. An id is reused, and a
            // file that outlived its helper otherwise names whatever holds that id now.
            org.fuin.porelo.wire.HelperPid.verified(pidFile)
                    .ifPresentOrElse(
                            handle -> {
                                org.fuin.porelo.wire.HelperPid.stop(handle);
                                log(
                                        stateDirectory,
                                        "poststop",
                                        name + " " + handle.pid() + " stopped");
                            },
                            () ->
                                    log(
                                            stateDirectory,
                                            "poststop",
                                            name
                                                    + " was gone, or its record no longer names it; nothing was signalled"));
            Files.deleteIfExists(pidFile);
        } catch (IOException | RuntimeException ex) {
            log(stateDirectory, "poststop", "could not reap " + name + ": " + ex);
        }
    }

    /**
     * Entry point of the {@code porelo-hook-supervisor} binary.
     *
     * @param args Command line arguments; the first is the stage name.
     */
    public static void main(String[] args) {
        System.exit(new SupervisorHook().execute(args, System.in, System.err));
    }
}
