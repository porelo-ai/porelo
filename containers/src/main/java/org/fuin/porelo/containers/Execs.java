package org.fuin.porelo.containers;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** The commands a build runs in this task's containers, each bound to its container. */
final class Execs {

    /** How many are kept; a build that polls with a command makes many. */
    static final int MOST = 1024;

    private final SecureRandom random = new SecureRandom();

    private final Map<String, Exec> execs = new LinkedHashMap<>();

    /** One command, run at most once. */
    static final class Exec {

        private final String id;

        private final String container;

        private final List<String> command;

        private final boolean raw;

        private boolean started;

        private @Nullable Integer exitCode;

        private Exec(
                final String id,
                final String container,
                final List<String> command,
                final boolean raw) {
            this.id = id;
            this.container = container;
            this.command = command;
            this.raw = raw;
        }

        String id() {
            return id;
        }

        String container() {
            return container;
        }

        List<String> command() {
            return command;
        }

        /** Whether output and errors come as one, as a build that asks for a terminal expects. */
        boolean raw() {
            return raw;
        }

        synchronized void begin() {
            if (started) {
                throw new Refused(409, "this exec was started already");
            }
            started = true;
        }

        synchronized void ended(final int code) {
            exitCode = code;
        }

        synchronized boolean running() {
            return started && exitCode == null;
        }

        synchronized @Nullable Integer exitCode() {
            return exitCode;
        }
    }

    synchronized Exec add(final String container, final List<String> command, final boolean raw) {
        final Iterator<Exec> oldest = execs.values().iterator();
        while (execs.size() >= MOST && oldest.hasNext()) {
            if (!oldest.next().running()) {
                oldest.remove();
            }
        }
        final byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        final Exec exec = new Exec(HexFormat.of().formatHex(bytes), container, command, raw);
        execs.put(exec.id(), exec);
        return exec;
    }

    synchronized Exec find(final String id) {
        final Exec exec = execs.get(id);
        if (exec == null) {
            throw new Refused(404, "No such exec instance: " + StrictObject.shown(id));
        }
        return exec;
    }

    synchronized void forget(final String container) {
        execs.values().removeIf(each -> each.container().equals(container));
    }
}
