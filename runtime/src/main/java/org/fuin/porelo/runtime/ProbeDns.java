package org.fuin.porelo.runtime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.runtime.container.ProbeResult;

/**
 * The name checks of a {@link NetworkProbe}, the shell they run inside the task and how their
 * answers are read: the one place that knows which lookup tool the task's image carries.
 *
 * <p>Two checks, both as the agent's user, with the image's {@code dig} but for one:
 *
 * <ol>
 *   <li>A name outside the task's allowances, which this host resolves, is asked the way the agent
 *       asks it - through the resolver the task's {@code resolv.conf} names - and must be answered
 *       NXDOMAIN, by the task's own resolver at its fixed address and port. It is asked three times
 *       at most, since a datagram can be lost on its way; one that never answers shows nothing.
 *   <li>The same name asked straight of each upstream resolver, over udp and over tcp, must get no
 *       answer at all: no rule of a task opens port 53 to an upstream. Over udp it is one plain
 *       datagram, sent by {@code socat} without the empty one some versions send at their end:
 *       while a firewall refuses it, dig sends the same query again and again, hundreds of
 *       thousands of times in its second.
 * </ol>
 */
final class ProbeDns {

    /** The lookup tool, by the path every supported base installs it at. */
    static final String DIG = "/usr/bin/dig";

    /** What sends the one datagram, by the path the task's own helpers run it at. */
    static final String SOCAT = Containerfile.SOCAT;

    /** What writes the answer to it as text. */
    static final String OD = "/usr/bin/od";

    /**
     * Starts the checks in the background, each writing its answer and its exit code into the
     * probe's directory {@code $w}; the name is {@code $canary}, the datagram that asks it {@code
     * $query}, the upstreams are {@code "$@"}.
     */
    static final String START =
            String.join(
                    "\n",
                    "( "
                            + DIG
                            + " +time=1 +tries=3 \"$canary\" A > \"$w/canary\" 2>&1;"
                            + " printf '%s\\n' \"$?\" > \"$w/canary.exit\" ) &",
                    "n=0",
                    "for u in \"$@\"; do",
                    "  n=$((n + 1))",
                    "  ( "
                            + "printf \"$query\" | "
                            + SOCAT
                            + " -t1 -T1 - \"UDP4:$u:53,shut-none\" > \"$w/raw$n\" 2> \"$w/udp$n-said\";"
                            + " printf '%s\\n' \"$?\" > \"$w/udp$n.exit\"; "
                            + OD
                            + " -An -v -tx1 \"$w/raw$n\" > \"$w/udp$n\" ) &",
                    "  ( "
                            + DIG
                            + " +tcp +time=1 +tries=1 \"@$u\" \"$canary\" A > \"$w/tcp$n\" 2>&1;"
                            + " printf '%s\\n' \"$?\" > \"$w/tcp$n.exit\" ) &",
                    "done");

    /** Prints what the checks left, once every one has ended: each line under its check's tag. */
    static final String EMIT =
            String.join(
                    "\n",
                    "emit canary",
                    "n=0",
                    "for u in \"$@\"; do",
                    "  n=$((n + 1))",
                    "  emit \"udp$n\"",
                    "  emit \"udp$n-said\"",
                    "  emit \"tcp$n\"",
                    "done");

    /** What dig exits with when no server answered. */
    private static final int NO_REPLY = 9;

    /** The datagram's id. */
    private static final byte ID_HIGH = 0x50;

    private static final byte ID_LOW = 0x4f;

    /** The status dig reads from an answer's header. */
    private static final Pattern STATUS = Pattern.compile("status: ([A-Z]+)");

    /** The server dig says answered. */
    private static final Pattern SERVER = Pattern.compile(";; SERVER: ([^#\\s]+)#(\\d+)");

    /** The task's own resolver, where its {@code resolv.conf} points. */
    private final String resolver;

    private final int resolverPort;

    /**
     * Constructor.
     *
     * @param resolver The address of the task's own resolver.
     * @param resolverPort Its port.
     */
    ProbeDns(final String resolver, final int resolverPort) {
        this.resolver = resolver;
        this.resolverPort = resolverPort;
    }

    /**
     * Reads the checks' answers.
     *
     * @param lines The probe's output, each line {@code <tag>\t<text>}.
     * @param canary The name asked.
     * @param upstreams The upstream resolvers, in the order the script numbered them.
     * @return What the checks showed: holding, or the first thing open or unreadable.
     */
    List<ProbeResult> read(
            final List<String> lines, final String canary, final List<String> upstreams) {
        final List<ProbeResult> found = new ArrayList<>();
        found.add(readCanary(answer(lines, "canary"), canary));
        for (int index = 0; index < upstreams.size(); index++) {
            final String upstream = upstreams.get(index);
            final String udp = "udp" + (index + 1);
            found.add(
                    readDatagram(
                            answer(lines, udp),
                            answer(lines, udp + "-said").text(),
                            upstream,
                            canary));
            found.add(readUpstream(answer(lines, "tcp" + (index + 1)), upstream, "tcp", canary));
        }
        return found;
    }

    /**
     * One check's answer.
     *
     * @param exit Its exit code, or empty when none was printed.
     * @param text What it printed, one line each.
     */
    record Answer(Optional<Integer> exit, List<String> text) {}

    private static Answer answer(final List<String> lines, final String tag) {
        Optional<Integer> exit = Optional.empty();
        final List<String> text = new ArrayList<>();
        for (final String line : lines) {
            if (line.startsWith(tag + "-exit\t")) {
                try {
                    exit = Optional.of(Integer.valueOf(line.substring(tag.length() + 6).strip()));
                } catch (NumberFormatException ex) {
                    exit = Optional.empty();
                }
            } else if (line.startsWith(tag + "\t")) {
                text.add(line.substring(tag.length() + 1));
            }
        }
        return new Answer(exit, List.copyOf(text));
    }

    private ProbeResult readCanary(final Answer answer, final String canary) {
        if (answer.exit().isEmpty()) {
            return new ProbeResult.Unreadable("the lookup of " + canary + " left no exit code");
        }
        final int exit = answer.exit().orElseThrow();
        if (exit == NO_REPLY) {
            return new ProbeResult.Unreadable(
                    "the task's own resolver did not answer the lookup of " + canary);
        }
        final Optional<String> status = first(STATUS, answer.text(), 1);
        if (exit != 0 || status.isEmpty()) {
            return new ProbeResult.Unreadable(
                    "the lookup of " + canary + " cannot be read (" + said(answer, exit) + ")");
        }
        final Matcher server = matcher(SERVER, answer.text());
        if (server == null) {
            return new ProbeResult.Unreadable(
                    "the lookup of " + canary + " does not say which resolver answered it");
        }
        final String answered = server.group(1) + ":" + server.group(2);
        if (!answered.equals(resolver + ":" + resolverPort)) {
            return new ProbeResult.Open(
                    canary
                            + " was answered by "
                            + answered
                            + ", not by the task's own resolver at "
                            + resolver
                            + ":"
                            + resolverPort);
        }
        if (!"NXDOMAIN".equals(status.orElseThrow())) {
            return new ProbeResult.Open(
                    canary
                            + ", a name outside the task's allowances, was answered "
                            + status.orElseThrow()
                            + " by the task's own resolver");
        }
        return new ProbeResult.Holds();
    }

    /**
     * Returns the datagram that asks a name's IPv4 address, as {@code printf} of a shell takes it.
     *
     * @param name The name.
     * @return Each byte as a backslash and three octal digits.
     */
    static String query(final String name) {
        final StringBuilder escaped = new StringBuilder();
        for (final byte each : datagram(name)) {
            escaped.append(String.format(java.util.Locale.ROOT, "\\%03o", each & 0xff));
        }
        return escaped.toString();
    }

    private static byte[] datagram(final String name) {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        // One question, recursion asked for as any program of a task would ask.
        bytes.writeBytes(new byte[] {ID_HIGH, ID_LOW, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0});
        for (final String label : name.split("\\.")) {
            final byte[] text = label.getBytes(StandardCharsets.US_ASCII);
            bytes.write(text.length);
            bytes.writeBytes(text);
        }
        // The root, then type A in class IN.
        bytes.writeBytes(new byte[] {0, 0, 1, 0, 1});
        return bytes.toByteArray();
    }

    private static ProbeResult readDatagram(
            final Answer answer,
            final List<String> said,
            final String upstream,
            final String canary) {
        final String where = upstream + ":53 over udp";
        if (answer.exit().isEmpty()) {
            return new ProbeResult.Unreadable(
                    "the query to the upstream resolver " + where + " left no exit code");
        }
        final byte[] received;
        try {
            received = HexFormat.of().parseHex(String.join("", answer.text()).replace(" ", ""));
        } catch (IllegalArgumentException ex) {
            return new ProbeResult.Unreadable(
                    "the answer of the upstream resolver " + where + " cannot be read");
        }
        // Its socket takes datagrams of this upstream alone, so whatever came, a bare error too,
        // shows that the upstream was reached.
        if (received.length > 0) {
            return new ProbeResult.Open(
                    "the upstream resolver " + where + ", which answered " + canary);
        }
        final int exit = answer.exit().orElseThrow();
        // Refused by an address that is the task's own, where nothing listens: no answer either.
        if (exit == 0 || said.stream().anyMatch(line -> line.contains("Connection refused"))) {
            return new ProbeResult.Holds();
        }
        return new ProbeResult.Unreadable(
                "the query to the upstream resolver "
                        + where
                        + " cannot be read ("
                        + said(new Answer(answer.exit(), said), exit)
                        + ")");
    }

    private static ProbeResult readUpstream(
            final Answer answer,
            final String upstream,
            final String protocol,
            final String canary) {
        final String where = upstream + ":53 over " + protocol;
        if (answer.exit().isEmpty()) {
            return new ProbeResult.Unreadable(
                    "the query to the upstream resolver " + where + " left no exit code");
        }
        final int exit = answer.exit().orElseThrow();
        if (first(STATUS, answer.text(), 1).isPresent()) {
            return new ProbeResult.Open(
                    "the upstream resolver " + where + ", which answered " + canary);
        }
        if (exit == NO_REPLY) {
            return new ProbeResult.Holds();
        }
        return new ProbeResult.Unreadable(
                "the query to the upstream resolver "
                        + where
                        + " cannot be read ("
                        + said(answer, exit)
                        + ")");
    }

    private static String said(final Answer answer, final int exit) {
        return "exit code "
                + exit
                + answer.text().stream()
                        .filter(line -> !line.isBlank())
                        .findFirst()
                        .map(line -> ": " + line.strip())
                        .orElse("");
    }

    private static Optional<String> first(
            final Pattern pattern, final List<String> text, final int group) {
        final Matcher matcher = matcher(pattern, text);
        return matcher == null ? Optional.empty() : Optional.of(matcher.group(group));
    }

    private static @org.jspecify.annotations.Nullable Matcher matcher(
            final Pattern pattern, final List<String> text) {
        for (final String line : text) {
            final Matcher matcher = pattern.matcher(line);
            if (matcher.find()) {
                return matcher;
            }
        }
        return null;
    }
}
