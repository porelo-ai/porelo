package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.TestPrograms;

/** A caller of its own process, for {@link HostProgramsTest} to kill while its program runs. */
public final class TokenProgramCaller {
    /** What {@link ProjectForgePort#credential} gives for a token that is none. */
    static final Map<String, String> ENVIRONMENT =
            ProjectForgePort.credential("porelo-admin", "not-a-token".toCharArray());

    private TokenProgramCaller() {}

    /**
     * Binds as porelo-host does, in the namespace given.
     *
     * @param namespace What {@code unshare} makes; nothing leaves the program's helpers unbound,
     *     and works where no namespace can be made.
     */
    static CallerBound bound(List<String> namespace) {
        return new CallerBound(namespace, TestPrograms::find);
    }

    /**
     * What a process namespace takes for the account the tests run under. A plain one needs a user
     * namespace beside it, and no mapping, which AppArmor refuses it.
     */
    static List<String> processNamespace() throws IOException {
        return (int) Files.getAttribute(Path.of("/proc/self"), "unix:uid") == 0
                ? List.of("--pid")
                : List.of("--user", "--pid");
    }

    static HostPrograms.Result run(
            List<String> namespace, Duration timeout, byte[] input, String... argv)
            throws IOException {
        return new HostPrograms(timeout, 65536, TestPrograms::find)
                .run(bound(namespace).command(List.of(argv), ENVIRONMENT), input, ENVIRONMENT);
    }

    /** Runs a shell with a helper of its own, both of which would outlive this process. */
    public static void main(String[] args) throws Exception {
        final List<String> namespace = List.of(args).subList(1, args.length);
        run(namespace, Duration.ZERO, new byte[0], "sh", "-c", "sleep " + args[0] + " & wait");
    }
}
