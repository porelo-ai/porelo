package org.fuin.porelo.hooks;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongFunction;
import org.fuin.porelo.wire.EgressInterfaces;
import org.fuin.porelo.wire.OwnAddresses;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.SystemProgram;

/**
 * Loads the generated nftables ruleset into the container's network namespace.
 *
 * <p><strong>Fail-closed.</strong> If anything here goes wrong the container must not start: a task
 * container that comes up without its egress policy is exactly the situation Porelo exists to
 * prevent, and it would look completely normal to the operator.
 *
 * <p>Runs at {@code createRuntime}, where the runtime has created the namespaces but has not yet
 * pivoted into the container's root filesystem. The ruleset was generated on the host before the
 * container was created, so this hook makes no policy decision of its own. It adds one fact that
 * exists only now: the names of the interfaces the container has, on every one of which but the
 * loopback the rules stand. It records them beside the ruleset, for the comparison of what is
 * loaded; a container with no such interface, or one whose name a ruleset may not carry, is
 * refused. The network's own addresses are recorded too, for the probe of the block.
 */
public class NftHook extends Hook {

    /**
     * How long loading the ruleset may take: below the 30 seconds the runtime gives the hook, so
     * this limit is the one that holds and the hook log says why the container was refused.
     */
    static final Duration LIMIT = Duration.ofSeconds(20);

    /** Where the kernel shows its processes. */
    private static final Path PROC = Path.of("/proc");

    private final LongFunction<List<String>> program;

    private final Duration limit;

    private final Table interfaces;

    private final Table addresses;

    /** Reads one of the kernel's tables of a process's network. */
    interface Table {

        /**
         * Reads it.
         *
         * @param pid The process.
         * @return The text of the kernel's table.
         * @throws IOException If it cannot be read.
         */
        String of(long pid) throws IOException;
    }

    /** Constructor. */
    public NftHook() {
        // nsenter is used rather than a Java thread entering the namespace: setns() is per-thread
        // and the JVM offers no control over which thread anything runs on. A child process is the
        // only way to be sure the ruleset lands in the container's namespace and not the host's.
        //
        // The ruleset goes in on stdin rather than as a path. Under SELinux, running nft
        // transitions into a confined domain that cannot open the operator's runtime files, and the
        // denial is dontaudit'ed - so a path fails as "Permission denied" with nothing in the audit
        // log.
        this(NftHook::command, LIMIT, NftHook::table, pid -> OwnAddresses.table(PROC, pid));
    }

    static List<String> command(long pid, Function<String, Path> lookup) {
        return List.of(
                lookup.apply("nsenter").toString(),
                "--target",
                String.valueOf(pid),
                "--net",
                lookup.apply("nft").toString(),
                "--file",
                "-");
    }

    private static List<String> command(long pid) {
        return command(pid, SystemProgram::find);
    }

    /**
     * Constructor for tests.
     *
     * @param program The command that loads the ruleset read on its stdin into the namespace of the
     *     given process.
     * @param limit How long it may take.
     * @param interfaces Reads the interfaces of the given process's namespace.
     * @param addresses Reads its routes, which name its own addresses.
     */
    NftHook(LongFunction<List<String>> program, Duration limit, Table interfaces, Table addresses) {
        super("nft", true);
        this.program = program;
        this.limit = limit;
        this.interfaces = interfaces;
        this.addresses = addresses;
    }

    static String table(long pid) throws IOException {
        return EgressInterfaces.table(PROC, pid);
    }

    /**
     * Records the network's own addresses, which only now stand in the kernel's table whatever the
     * runtime. Without the record nothing counts as the task's own, so it refuses no container.
     */
    private void recordAddresses(final Path state, final long pid) throws IOException {
        // An earlier run's addresses say nothing about this one's.
        OwnAddresses.forget(state);
        try {
            OwnAddresses.write(state, OwnAddresses.of(addresses.of(pid)));
        } catch (IOException ex) {
            OwnAddresses.forget(state);
        }
    }

    @Override
    protected void run(String stage, OciState state, Sidecar sidecar) throws Exception {

        if ("poststop".equals(stage)) {
            // At poststop the namespace is already gone; there is nothing to unload.
            return;
        }
        if (!"createRuntime".equals(stage)) {
            // Answered as a success, any other stage - or none - started the container with no
            // ruleset.
            throw new IOException(
                    "The ruleset is loaded at createRuntime, and this hook was run at '"
                            + stage
                            + "'; the container is refused rather than started without its firewall");
        }

        final Path ruleset = Path.of(sidecar.rulesetFile());
        if (!Files.isRegularFile(ruleset)) {
            throw new IOException("No ruleset at " + ruleset);
        }
        if (state.pid() <= 0) {
            throw new IOException("The runtime reported no container process");
        }

        final List<String> names = EgressInterfaces.of(interfaces.of(state.pid()));
        final byte[] rules =
                EgressInterfaces.filled(Files.readString(ruleset, StandardCharsets.UTF_8), names)
                        .getBytes(StandardCharsets.UTF_8);
        // Before the rules: loaded with no record beside them, nothing could compare them.
        EgressInterfaces.write(Path.of(sidecar.stateDirectory()), names);
        recordAddresses(Path.of(sidecar.stateDirectory()), state.pid());
        final Process process =
                new ProcessBuilder(program.apply(state.pid())).redirectErrorStream(true).start();

        // Written and read beside the wait, not before it: reading the output first waited until
        // nft closed it, so a hung nft was never timed out here and the runtime killed the hook
        // with no line in its log.
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final AtomicBoolean written = new AtomicBoolean();
        final Thread writer =
                Thread.ofPlatform()
                        .daemon()
                        .start(
                                () -> {
                                    try (OutputStream in = process.getOutputStream()) {
                                        in.write(rules);
                                        in.flush();
                                        written.set(true);
                                    } catch (IOException ex) {
                                        // An nft that exits early closes its stdin; its exit code
                                        // says why, and without one the rules count as not loaded.
                                    }
                                });
        final Thread reader =
                Thread.ofPlatform()
                        .daemon()
                        .start(
                                () -> {
                                    try (InputStream out = process.getInputStream()) {
                                        out.transferTo(output);
                                    } catch (IOException ex) {
                                        // A destroyed process closes its output; what was read is
                                        // kept.
                                    }
                                });

        if (!process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            throw new IOException(
                    "Loading the ruleset timed out after "
                            + limit.toSeconds()
                            + " s; the container is refused rather than started without its firewall");
        }
        writer.join(limit.toMillis());
        reader.join(limit.toMillis());
        final String said = output.toString(StandardCharsets.UTF_8);
        if (process.exitValue() != 0) {
            throw new IOException(
                    "nft failed with exit code "
                            + process.exitValue()
                            + (said.isBlank() ? "" : ": " + said.strip()));
        }
        if (!written.get()) {
            // What nft read of them it took for all of them.
            throw new IOException(
                    "The ruleset could not be written to nft whole; the container is refused rather"
                            + " than started without its firewall");
        }
    }

    /**
     * Entry point of the {@code porelo-hook-nft} binary.
     *
     * @param args Command line arguments; the first is the stage name.
     */
    public static void main(String[] args) {
        System.exit(new NftHook().execute(args, System.in, System.err));
    }
}
