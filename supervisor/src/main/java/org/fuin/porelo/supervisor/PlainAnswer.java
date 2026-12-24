package org.fuin.porelo.supervisor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The head of a server's answer to a {@link PlainRequest}, read whole before any of it is carried:
 * a server that changes to another protocol would have the connection carry more than the one
 * request that was decided on.
 */
final class PlainAnswer {

    private static final Pattern STATUS = Pattern.compile("HTTP/1\\.[01] [1-9][0-9]{2}(?: .*)?");

    private static final int STATUS_AT = "HTTP/1.1 ".length();

    private PlainAnswer() {}

    /**
     * Carries every head up to the final one and that one too, each once it is whole.
     *
     * @param in The server's bytes; what follows the final head is left in it.
     * @param out The client.
     * @throws Refusal If a head does not read, or the server changes the protocol; nothing of that
     *     head was carried.
     * @throws IOException If reading or writing failed.
     */
    static void heads(InputStream in, OutputStream out) throws IOException {
        while (true) {
            final byte[] head = head(in);
            if (head == null) {
                return;
            }
            final String status = checked(new String(head, StandardCharsets.ISO_8859_1));
            if (status.equals("101")) {
                throw new Refusal("the server changes to another protocol");
            }
            out.write(head);
            out.flush();
            if (!status.startsWith("1")) {
                return;
            }
        }
    }

    /** Reads up to the blank line, or returns {@code null} where the server ended before a head. */
    private static byte @Nullable [] head(InputStream in) throws IOException {
        final ByteArrayOutputStream head = new ByteArrayOutputStream();
        int line = 0;
        for (int read = in.read(); read >= 0; read = in.read()) {
            if (head.size() >= FirstBytes.LIMIT) {
                throw new Refusal(
                        "the head of the server's answer is larger than "
                                + FirstBytes.LIMIT / 1024
                                + " KiB");
            }
            head.write(read);
            if (read == '\n') {
                if (line == 0) {
                    return head.toByteArray();
                }
                line = 0;
            } else if (read != '\r') {
                // A lone CR is no part of an empty line's length; it is refused as a character.
                line++;
            }
        }
        if (head.size() == 0) {
            return null;
        }
        throw unread();
    }

    /** Returns the status of a head that reads the same to every reader. */
    private static String checked(String head) throws Refusal {
        final String[] lines = head.split("\r?\n", -1);
        if (!STATUS.matcher(lines[0]).matches()) {
            throw unread();
        }
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].chars().anyMatch(each -> each < ' ' && each != '\t')
                    || i > 0 && !lines[i].isEmpty() && lines[i].indexOf(':') < 1) {
                throw unread();
            }
        }
        return lines[0].substring(STATUS_AT, STATUS_AT + 3);
    }

    private static Refusal unread() {
        return new Refusal("the head of the server's answer does not read, or was cut off");
    }
}
