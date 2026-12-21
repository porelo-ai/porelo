package org.fuin.porelo.gate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Reads and writes the pkt-line framing of a git push request and the answers to it. */
final class PktLine {

    private PktLine() {}

    /** A git object name, SHA-1 or SHA-256. */
    private static final java.util.regex.Pattern OBJECT =
            java.util.regex.Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * Reads the refs a {@code receive-pack} request would update, from the commands at its start.
     *
     * <p>Each command is a pkt-line {@code <old> <new> <ref>}, the first followed by a NUL and the
     * capabilities, up to a flush packet; the pack follows. A {@code shallow} line may come first.
     * Anything else - a push certificate, a line that is not three fields - is refused rather than
     * guessed at.
     *
     * @param request The request body.
     * @return The refs, in the order named.
     * @throws GateException If the commands cannot be read.
     */
    static List<String> updatedRefs(byte[] request) {
        return commands(request).stream().map(each -> each[2]).toList();
    }

    /**
     * Reads the commands at a {@code receive-pack} request's start, each as {@code {old, new,
     * ref}}.
     *
     * @param request The request body.
     * @return The commands, in the order named.
     * @throws GateException If they cannot be read.
     */
    static List<String[]> commands(byte[] request) {
        final List<String[]> refs = new java.util.ArrayList<>();
        int at = 0;
        while (true) {
            if (at + 4 > request.length) {
                throw new GateException("a push whose commands end before their flush is refused");
            }
            final int length;
            try {
                length =
                        Integer.parseInt(new String(request, at, 4, StandardCharsets.US_ASCII), 16);
            } catch (NumberFormatException ex) {
                throw new GateException("a push whose commands cannot be read is refused", ex);
            }
            if (length == 0) {
                return List.copyOf(refs);
            }
            if (length < 4 || at + length > request.length) {
                throw new GateException("a push whose commands cannot be read is refused");
            }
            String line = new String(request, at + 4, length - 4, StandardCharsets.UTF_8);
            at += length;
            final int nul = line.indexOf('\0');
            if (nul >= 0) {
                line = line.substring(0, nul);
            }
            // Only the line end, as receive-pack takes it: trimmed as Java trims, a name ending in
            // U+3000 compared equal to the task's own ref while git made a second ref of it.
            if (line.endsWith("\n")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.startsWith("shallow ")) {
                continue;
            }
            final String[] fields = line.split(" ");
            if (fields.length != 3
                    || !OBJECT.matcher(fields[0]).matches()
                    || !OBJECT.matcher(fields[1]).matches()) {
                // Each side reaches git's arguments when the push is judged or put back.
                throw new GateException(
                        "a push command that is not '<old> <new> <ref>' is refused: " + line);
            }
            refs.add(fields);
        }
    }

    /**
     * Returns where, in a {@code receive-pack} request's commands, each command naming exactly one
     * ref begins that name: so it can be renamed in place to a name of the same length.
     *
     * @param request The request's start, holding its commands up to their flush.
     * @param ref The ref.
     * @return The byte offsets of each command's name that is {@code ref}, in order.
     * @throws GateException If the commands cannot be read.
     */
    static List<Integer> nameOffsets(final byte[] request, final String ref) {
        // Read as commands() reads them, so a line it refuses never gets this far.
        commands(request);
        final List<Integer> offsets = new java.util.ArrayList<>();
        final byte[] wanted = ref.getBytes(StandardCharsets.UTF_8);
        int at = 0;
        while (true) {
            final int length =
                    Integer.parseInt(new String(request, at, 4, StandardCharsets.US_ASCII), 16);
            if (length == 0) {
                return List.copyOf(offsets);
            }
            final int start = at + 4;
            final int end = at + length;
            at = end;
            if (startsWith(request, start, end, "shallow ")) {
                continue;
            }
            // '<old> <new> <ref>': the name starts after the second space.
            int name = start;
            for (int spaces = 0; spaces < 2; name++) {
                if (request[name] == ' ') {
                    spaces++;
                }
            }
            final int after = name + wanted.length;
            if (after <= end
                    && java.util.Arrays.equals(request, name, after, wanted, 0, wanted.length)
                    && (after == end || request[after] == '\0' || request[after] == '\n')) {
                offsets.add(name);
            }
        }
    }

    private static boolean startsWith(
            final byte[] data, final int start, final int end, final String prefix) {
        final byte[] wanted = prefix.getBytes(StandardCharsets.US_ASCII);
        return start + wanted.length <= end
                && java.util.Arrays.equals(
                        data, start, start + wanted.length, wanted, 0, wanted.length);
    }

    /**
     * Splits pkt-lines into their payloads, skipping flush and delimiter packets; stops at the
     * first that cannot be read.
     */
    static List<byte[]> packetLines(final byte[] data) {
        final List<byte[]> lines = new java.util.ArrayList<>();
        int at = 0;
        while (at + 4 <= data.length) {
            final int length;
            try {
                length = Integer.parseInt(new String(data, at, 4, StandardCharsets.US_ASCII), 16);
            } catch (NumberFormatException ex) {
                break;
            }
            if (length < 4) {
                at += 4;
                continue;
            }
            if (at + length > data.length) {
                break;
            }
            lines.add(java.util.Arrays.copyOfRange(data, at + 4, at + length));
            at += length;
        }
        return lines;
    }

    /**
     * Answers a push this gate takes none of, as {@code receive-pack} would answer one its hook
     * declined.
     *
     * <p>Every ref is refused - nothing of the push is written - with the reason git shows beside
     * each, and a line saying how to push instead, which git prints as {@code remote:} when the
     * client asked for a side band.
     *
     * @param refs What the push named.
     * @param where The ref this gate takes.
     * @param capabilities What the client asked for.
     * @return The response body.
     */
    static byte[] rejection(List<String> refs, String where, List<String> capabilities) {
        return answer(
                refs,
                "this task's work goes to " + where + " only",
                "this task's work goes to "
                        + where
                        + ": push with 'git push porelo', naming no branch, or 'git push porelo HEAD:"
                        + where
                        + "'",
                capabilities);
    }

    /**
     * Answers a push this gate refused for a reason of its own, with that reason beside each ref.
     *
     * @param refs What the push named.
     * @param reason Why, as git shows it.
     * @param capabilities What the client asked for.
     * @return The response body.
     */
    static byte[] refusal(List<String> refs, String reason, List<String> capabilities) {
        return answer(refs, reason, reason, capabilities);
    }

    static byte[] answer(
            List<String> refs, String reason, String remark, List<String> capabilities) {
        final ByteArrayOutputStream status = new ByteArrayOutputStream();
        status.writeBytes(packetLine("unpack ok\n"));
        for (final String each : refs) {
            status.writeBytes(packetLine("ng " + each + " " + reason + "\n"));
        }
        status.writeBytes("0000".getBytes(StandardCharsets.US_ASCII));
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        if (capabilities.contains("side-band-64k") || capabilities.contains("side-band")) {
            body.writeBytes(packetLine("\u0002" + remark + "\n"));
            body.writeBytes(packetLine("\u0001" + status.toString(StandardCharsets.ISO_8859_1)));
            body.writeBytes("0000".getBytes(StandardCharsets.US_ASCII));
        } else {
            body.writeBytes(status.toByteArray());
        }
        return body.toByteArray();
    }

    /**
     * Reads the capabilities a push asked for: after the NUL of its first command.
     *
     * @param request The request body.
     * @return The capabilities, empty when none are named.
     */
    static List<String> capabilities(byte[] request) {
        if (request.length < 4) {
            return List.of();
        }
        final int length;
        try {
            length = Integer.parseInt(new String(request, 0, 4, StandardCharsets.US_ASCII), 16);
        } catch (NumberFormatException ex) {
            return List.of();
        }
        if (length < 4 || length > request.length) {
            return List.of();
        }
        final String line = new String(request, 4, length - 4, StandardCharsets.UTF_8);
        final int nul = line.indexOf('\0');
        return nul < 0 ? List.of() : List.of(line.substring(nul + 1).strip().split(" "));
    }

    /**
     * Wraps text in a git pkt-line: a four-digit hex length that includes itself.
     *
     * @param text The line.
     * @return Encoded bytes.
     */
    static byte[] packetLine(String text) {
        final byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        final String length = String.format("%04x", payload.length + 4);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(length.getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(payload);
        return out.toByteArray();
    }
}
