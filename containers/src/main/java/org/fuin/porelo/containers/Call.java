package org.fuin.porelo.containers;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.contracts.base.StrictJson;
import org.fuin.porelo.supervisor.HttpHead;
import org.jspecify.annotations.Nullable;

/** One request, its path and its query decoded once, and its body read when it is asked for. */
final class Call {

    /** The newest version of the API that is spoken here. */
    static final String VERSION = "1.44";

    /** The oldest one. */
    static final String OLDEST = "1.24";

    private static final int NEWEST_MINOR = 44;

    private static final int OLDEST_MINOR = 24;

    private static final int LARGEST_BODY = 1 << 20;

    private static final Pattern VERSIONED = Pattern.compile("v([0-9]{1,3})\\.([0-9]{1,3})");

    private final HttpHead head;

    private final Connection connection;

    private final Runnable arrived;

    private final List<String> path;

    private final Map<String, String> query;

    private boolean dropping;

    /**
     * Constructor.
     *
     * @param head The request's head.
     * @param connection The connection, positioned after the head.
     * @param arrived Told once the whole request is there.
     * @throws Refused When the target can be read in more than one way.
     */
    Call(final HttpHead head, final Connection connection, final Runnable arrived) {
        this.head = head;
        this.connection = connection;
        this.arrived = arrived;
        final String target = head.target();
        if (!target.startsWith("/") || target.indexOf('#') >= 0) {
            throw new Refused(400, "the request's target is no path");
        }
        final int mark = target.indexOf('?');
        this.path = path(mark < 0 ? target : target.substring(0, mark));
        this.query = query(mark < 0 ? "" : target.substring(mark + 1));
    }

    private static List<String> path(final String raw) {
        final List<String> path = new ArrayList<>();
        for (final String each : raw.substring(1).split("/", -1)) {
            path.add(decoded(each));
        }
        final Matcher version = VERSIONED.matcher(path.getFirst());
        if (version.matches()) {
            final int minor = Integer.parseInt(version.group(2));
            if (!"1".equals(version.group(1)) || minor > NEWEST_MINOR || minor < OLDEST_MINOR) {
                throw new Refused(
                        400,
                        "the API version "
                                + path.getFirst().substring(1)
                                + " is not spoken here, only "
                                + OLDEST
                                + " to "
                                + VERSION);
            }
            path.removeFirst();
        }
        return List.copyOf(path);
    }

    private static Map<String, String> query(final String raw) {
        final Map<String, String> query = new LinkedHashMap<>();
        if (raw.isEmpty()) {
            return query;
        }
        for (final String each : raw.split("&", -1)) {
            final int equals = each.indexOf('=');
            final String name = decoded(form(equals < 0 ? each : each.substring(0, equals)));
            final String value = equals < 0 ? "" : decoded(form(each.substring(equals + 1)));
            if (query.put(name, value) != null) {
                throw new Refused(400, "the parameter " + StrictObject.shown(name) + " is twice");
            }
        }
        return query;
    }

    /** In a query a plus is a space. */
    private static String form(final String raw) {
        return raw.replace("+", "%20");
    }

    private static String decoded(final String raw) {
        final byte[] from = raw.getBytes(StandardCharsets.ISO_8859_1);
        final ByteBuffer bytes = ByteBuffer.allocate(from.length);
        for (int i = 0; i < from.length; i++) {
            if (from[i] != '%') {
                bytes.put(from[i]);
                continue;
            }
            final boolean whole = i + 2 < from.length;
            final int high = whole ? Character.digit(from[i + 1], 16) : -1;
            final int low = whole ? Character.digit(from[i + 2], 16) : -1;
            if (high < 0 || low < 0) {
                throw new Refused(400, "the request's target is not encoded as one");
            }
            bytes.put((byte) (high * 16 + low));
            i += 2;
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(bytes.flip()).toString();
        } catch (CharacterCodingException ex) {
            throw new Refused(400, "the request's target is not UTF-8");
        }
        if (text.chars().anyMatch(Character::isISOControl)) {
            throw new Refused(400, "the request's target holds a control character");
        }
        return text;
    }

    String method() {
        return head.method();
    }

    List<String> path() {
        return path;
    }

    Map<String, String> query() {
        return query;
    }

    /** What the call is, for a message: its method and its path, without its query. */
    String named() {
        return method() + " /" + StrictObject.shown(String.join("/", path));
    }

    String text(final String name) {
        return query.getOrDefault(name, "");
    }

    boolean flag(final String name) {
        return switch (text(name)) {
            case "", "0", "false", "False" -> false;
            case "1", "true", "True" -> true;
            default ->
                    throw new Refused(400, "the parameter " + name + " is neither true nor false");
        };
    }

    /** Tells whether the client asks to go on with a plain stream on this connection. */
    boolean upgrade() {
        return "tcp".equalsIgnoreCase(head.value("Upgrade"));
    }

    private byte[] body() throws IOException {
        final byte[] body = head.strictBody(connection.in(), LARGEST_BODY);
        arrived.run();
        return body;
    }

    /**
     * Reads the body as it comes, for a call whose body is large. From then on the call itself
     * watches that something arrives, and gives up with {@link #giveUp}.
     */
    BodyStream stream() throws IOException {
        final BodyStream body = new BodyStream(head, connection.in());
        arrived.run();
        return body;
    }

    /** Closes the connection of a client that sends nothing more. */
    void giveUp() {
        connection.close();
    }

    StrictObject json() throws IOException {
        return StrictObject.parse(body());
    }

    /** Reads the body of a call that has none to say, and refuses one that says something. */
    void nothing() throws IOException {
        final byte[] body = body();
        if (body.length == 0) {
            return;
        }
        final @Nullable Object said;
        try {
            said = StrictJson.parse(body);
        } catch (JsonException ex) {
            throw new Refused(400, "this call takes no body");
        }
        if (!StrictObject.empty(said)) {
            throw new Refused(400, "this call takes no body");
        }
    }

    /**
     * Reads what the client still sends and drops it: once a stream has begun, nothing on this
     * connection is a request any more.
     *
     * @param gone Told when the client has gone away, as {@link Connection#drop} has it.
     * @param endMeansGone As there.
     */
    void drop(final Runnable gone, final boolean endMeansGone) {
        dropping = true;
        connection.drop(gone, endMeansGone);
    }

    boolean dropping() {
        return dropping;
    }
}
