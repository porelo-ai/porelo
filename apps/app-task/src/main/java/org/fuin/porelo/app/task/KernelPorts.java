package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The ports this host's kernel hands out by itself: to every outgoing connection, and to every
 * listener that names none.
 *
 * @param first The lowest of them.
 * @param last The highest of them.
 */
record KernelPorts(int first, int last) {

    private static final Path RANGE = Path.of("/proc/sys/net/ipv4/ip_local_port_range");

    private static final Pattern TWO = Pattern.compile("(\\d{1,5})\\s+(\\d{1,5})");

    /** The lowest port a program without rights of its own may bind. */
    private static final int LOWEST = 1024;

    private static final int HIGHEST = 65_535;

    /**
     * Returns this host's.
     *
     * @return Them.
     * @throws IOException When the kernel does not say: a guess could be the very ports to avoid.
     */
    static KernelPorts current() throws IOException {
        return read(RANGE);
    }

    /** As above, from the file given, for a test. */
    static KernelPorts read(final Path file) throws IOException {
        // A stream: the kernel answers only the first read, which Files.readString makes one byte.
        try (InputStream range = Files.newInputStream(file)) {
            final Matcher two =
                    TWO.matcher(
                            new String(range.readAllBytes(), StandardCharsets.US_ASCII).strip());
            if (!two.matches()) {
                throw new IOException(
                        "the ports this host's kernel hands to any program could not be read from "
                                + file);
            }
            return new KernelPorts(Integer.parseInt(two.group(1)), Integer.parseInt(two.group(2)));
        }
    }

    /**
     * Returns every port a task may be recorded with. Those above the kernel's come first, since
     * known services listen below; in no order otherwise, so that two accounts, which do not see
     * each other's stopped tasks, seldom choose the same.
     *
     * @return Them.
     */
    List<Integer> outside() {
        final List<Integer> ports = mixed(Math.max(last + 1, LOWEST), HIGHEST);
        ports.addAll(mixed(LOWEST, Math.min(first - 1, HIGHEST)));
        return ports;
    }

    private static List<Integer> mixed(final int from, final int to) {
        final List<Integer> ports =
                new ArrayList<>(IntStream.rangeClosed(from, to).boxed().toList());
        Collections.shuffle(ports, ThreadLocalRandom.current());
        return ports;
    }
}
