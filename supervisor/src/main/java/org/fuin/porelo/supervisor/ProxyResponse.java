package org.fuin.porelo.supervisor;

import static org.fuin.porelo.supervisor.ProxyRequest.forwardable;
import static org.fuin.porelo.supervisor.VaultProxy.BODY_LIMIT;
import static org.fuin.porelo.supervisor.VaultProxy.EVENT_FIELDS;
import static org.fuin.porelo.supervisor.VaultProxy.PEEK;
import static org.fuin.porelo.supervisor.VaultProxy.UNDERSTOOD_TYPES;
import static org.fuin.porelo.supervisor.VaultProxy.WHOLE_LIMIT;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Judges and streams upstream answers, withholding credentials before any offending bytes cross.
 */
final class ProxyResponse {
    /** The UTF-8 byte order mark, which may open a body before its text. */
    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private final java.util.function.Consumer<String> log;

    /** Whether a field named as a token's is withheld, whatever its value. */
    private final boolean named;

    ProxyResponse(java.util.function.Consumer<String> log) {
        this(log, true);
    }

    /**
     * Creates it.
     *
     * @param log Hears of each answer withheld.
     * @param named Whether a field named as a token's is withheld. Not for an MCP server, whose
     *     schemas name such fields; {@link McpExchange} looks for the key itself.
     */
    ProxyResponse(final java.util.function.Consumer<String> log, final boolean named) {
        this.log = log;
        this.named = named;
    }

    /**
     * The answer to a withheld body. The same request is withheld again and a client retries a 5xx
     * or a 403 (measured with an agent CLI 0.163.0: 30 requests for a 502, 6 for a 403, 1 for a
     * 400), so it is a 400 - unless the provider itself failed for now, which a client is right to
     * back off from and retry.
     */
    private static byte[] withheld(final int upstream, final String message) {
        final boolean forNow = upstream >= 500 || upstream == 429;
        return HttpHead.response(
                forNow ? 502 : 400,
                forNow ? "Bad Gateway" : "Bad Request",
                error("api_error", message));
    }

    /**
     * Returns an error answer in the provider's vocabulary, with a message that may carry text from
     * elsewhere.
     *
     * @param type The error's type.
     * @param message What to say; quoted as JSON, so whatever it carries cannot break the answer.
     * @return The answer's body.
     */
    static String error(final String type, final String message) {
        final Map<String, Object> inner = new java.util.LinkedHashMap<>();
        inner.put("type", type);
        inner.put("message", message);
        final Map<String, Object> outer = new java.util.LinkedHashMap<>();
        outer.put("type", "error");
        outer.put("error", inner);
        return org.fuin.porelo.contracts.base.Json.write(outer);
    }

    /**
     * Reads a request for a token grant, in its target's query and in its whole body, decoded.
     *
     * <p>The query was not read, a compressed body was read to its first 8 KiB and forwarded whole,
     * and a coding this did not know was scanned as raw bytes and forwarded: three ways to send a
     * grant past the refusal. Each is closed - a body is decoded in full up to the limit a body
     * has, and what cannot be read is refused rather than forwarded.
     *
     * <p>For a body read whole, a model request: the same reading a streamed body has, run over the
     * bytes in hand, bound by {@link #WHOLE_LIMIT}.
     *
     * @param target The request target, with its query.
     * @param body The request body, as it came.
     * @param coding Its {@code Content-Encoding}, or {@code null}.
     * @return What it is.
     */
    static Reading assess(final String target, final byte[] body, final @Nullable String coding) {
        final Reading head = assess(target, body.length, coding);
        if (head != Reading.CLEAN) {
            return head;
        }
        try (ScannedBody read =
                new ScannedBody(
                        new java.io.ByteArrayInputStream(body),
                        body.length,
                        coding(coding),
                        WHOLE_LIMIT,
                        WHOLE_LIMIT)) {
            read.transferTo(OutputStream.nullOutputStream());
            return Reading.CLEAN;
        } catch (final ScannedBody.Refused refused) {
            return refused.reading();
        } catch (final IOException ex) {
            return Reading.UNREADABLE;
        }
    }

    /**
     * Reads what a request says before its body: a grant in its query, a coding the broker does not
     * read, or a declared length past {@link #BODY_LIMIT}.
     *
     * @param target The request target, with its query.
     * @param length The declared length, or {@code -1} for chunks.
     * @param coding Its {@code Content-Encoding}, or {@code null}.
     * @return What it is, so far.
     */
    static Reading assess(final String target, final long length, final @Nullable String coding) {
        final int query = target.indexOf('?');
        if (query >= 0 && GrantScan.names(target.substring(query + 1))) {
            return Reading.MINTS;
        }
        final List<String> codings = codings(coding);
        if (codings.size() > 1
                || codings.size() == 1
                        && !List.of("gzip", "x-gzip", "deflate", "zstd").contains(codings.get(0))) {
            return Reading.UNSUPPORTED;
        }
        return length > BODY_LIMIT ? Reading.TOO_LARGE : Reading.CLEAN;
    }

    /** The codings a {@code Content-Encoding} names, lower case, without {@code identity}. */
    private static List<String> codings(final @Nullable String coding) {
        final List<String> codings = new java.util.ArrayList<>();
        if (coding != null) {
            for (final String each : coding.split(",")) {
                final String name = each.strip().toLowerCase(Locale.ROOT);
                if (!name.isEmpty() && !name.equals("identity")) {
                    codings.add(name);
                }
            }
        }
        return codings;
    }

    /** The one coding a body has, once {@link #assess} let it through, or {@code null}. */
    static @Nullable String coding(final @Nullable String coding) {
        final List<String> codings = codings(coding);
        return codings.isEmpty() ? null : codings.get(0);
    }

    /**
     * Reads the start of an answer, so it can be judged before any of it is handed over.
     *
     * <p>Bounded and then streamed: a completion arrives as a long stream of events, and buffering
     * all of it to look at the first line would make every answer wait for its last byte. A
     * credential response is small and says what it is within the first bytes.
     *
     * @param body The upstream body.
     * @return What was read, which is all there was when the answer is shorter than the bound.
     * @throws IOException If the stream fails.
     */
    private static byte[] peek(InputStream body) throws IOException {
        final byte[] buffer = new byte[PEEK];
        int filled = 0;
        // Waits for the first bytes and then takes only what has already arrived. It waited for all
        // PEEK of them: an MCP server that sends one small event and then waits - a notification, a
        // progress event - reached the agent only once 8 KiB had piled up or the server closed
        // (measured: 3 s held for a 3 s pause). Whatever comes after is scanned chunk by chunk
        // below, so a credential later in the answer still never crosses.
        while (filled < PEEK) {
            final int read = body.read(buffer, filled, PEEK - filled);
            if (read < 0) {
                break;
            }
            filled += read;
            if (body.available() <= 0) {
                break;
            }
        }
        return java.util.Arrays.copyOf(buffer, filled);
    }

    /**
     * Says why an answer cannot be checked for a credential, or {@code null} when it can.
     *
     * <p>Two cases, and both are blindness rather than suspicion. A body in any content coding but
     * {@code identity} reaches the scan as compressed bytes, in which a member name is simply not
     * present to be found. A media type outside {@link #UNDERSTOOD_TYPES} may frame a credential in
     * a way the scan does not look for at all.
     *
     * <p>An answer with no body is not refused: there is nothing in it to carry a credential, and
     * refusing one would break every {@code 204} and every redirect. That is decided on the bytes
     * that actually arrived rather than on a declared length - a chunked answer declares none, and
     * an empty one would have been refused for saying nothing about a body it does not have.
     *
     * <p>An answer that declares no type is read by its first bytes: a provider answers an agent
     * turn so. A body that opens as neither JSON nor events stays refused; one that opens as events
     * is held to {@link EventFraming} as it streams, since its opening says nothing about the rest.
     *
     * @param response The upstream answer.
     * @param first The body's first bytes, read before judging.
     * @return What makes it unreadable, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    private static String whyUnreadable(HttpResponse<InputStream> response, byte[] first) {
        final String coding =
                response.headers()
                        .firstValue("content-encoding")
                        .map(value -> value.trim().toLowerCase(Locale.ROOT))
                        .orElse("identity");
        if (!"identity".equals(coding)) {
            return "content-encoding " + coding;
        }
        if (first.length == 0) {
            return null;
        }
        final String media = media(response);
        if (media.isEmpty()) {
            return startsAsJsonOrEvents(first) ? null : "no content-type";
        }
        return UNDERSTOOD_TYPES.contains(media) ? null : "content-type " + media;
    }

    /** The declared media type without its parameters, empty when none is declared. */
    private static String media(HttpResponse<InputStream> response) {
        final String type = response.headers().firstValue("content-type").orElse("");
        return type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Says whether a body opens as JSON or as server-sent events, the two framings the scan reads.
     *
     * @param first The body's first bytes.
     * @return Whether the first text after a byte order mark and whitespace is an object, an array
     *     or an event field.
     */
    static boolean startsAsJsonOrEvents(final byte[] first) {
        final int at = opening(first);
        if (at >= first.length) {
            return false;
        }
        return opensAsJson(first, at) || opensAsEvents(first, at);
    }

    /**
     * Says whether the text opens a JSON object whose first member is quoted or an array of
     * objects, arrays or strings: "[tokens]", an INI section, and "{access_token: x}", YAML, open
     * neither.
     */
    private static boolean opensAsJson(final byte[] first, final int at) {
        if (at >= first.length || first[at] != '{' && first[at] != '[') {
            return false;
        }
        final int next = meaningAfter(first, at + 1);
        return next < first.length
                && (first[at] == '{' ? "\"}" : "{[\"]").indexOf(first[next]) >= 0;
    }

    /** Where the next byte that is not JSON whitespace is, or the length when there is none. */
    private static int meaningAfter(final byte[] first, final int from) {
        int next = from;
        while (next < first.length
                && (first[next] == ' '
                        || first[next] == '\t'
                        || first[next] == '\n'
                        || first[next] == '\r')) {
            next++;
        }
        return next;
    }

    static boolean opensAsEvents(final byte[] first) {
        return opensAsEvents(first, opening(first));
    }

    static boolean opensAsEvents(final byte[] first, final int at) {
        return EVENT_FIELDS.stream().anyMatch(field -> opensWith(first, at, field));
    }

    /**
     * Says whether too few bytes have arrived to tell the opening, so that more must be read before
     * judging: whitespace alone, part of a byte order mark, or part of an event field.
     */
    static boolean undecided(final byte[] first) {
        if (first.length < BOM.length
                && java.util.Arrays.equals(first, java.util.Arrays.copyOf(BOM, first.length))) {
            return true;
        }
        final int at = opening(first);
        if (at >= first.length) {
            return true;
        }
        if ((first[at] == '{' || first[at] == '[') && meaningAfter(first, at + 1) >= first.length) {
            return true;
        }
        final int left = first.length - at;
        return EVENT_FIELDS.stream()
                .anyMatch(
                        field ->
                                left < field.length()
                                        && opensWith(first, at, field.substring(0, left)));
    }

    /** Where the text starts after a byte order mark and JSON whitespace. */
    private static int opening(final byte[] first) {
        int at =
                first.length >= BOM.length
                                && java.util.Arrays.equals(
                                        java.util.Arrays.copyOf(first, BOM.length), BOM)
                        ? BOM.length
                        : 0;
        while (at < first.length
                && (first[at] == ' '
                        || first[at] == '\t'
                        || first[at] == '\n'
                        || first[at] == '\r')) {
            at++;
        }
        return at;
    }

    private static boolean opensWith(final byte[] first, final int at, final String field) {
        if (first.length - at < field.length()) {
            return false;
        }
        for (int each = 0; each < field.length(); each++) {
            if (first[at + each] != field.charAt(each)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads on until an untyped body's opening can be told, within the peek's bound: a first read
     * of only "ev" or a newline would otherwise withhold a stream of events.
     */
    private static byte[] decided(final InputStream body, final byte[] first) throws IOException {
        byte[] read = first;
        while (read.length < PEEK && undecided(read)) {
            final byte[] more = new byte[PEEK - read.length];
            final int got = body.read(more);
            if (got < 0) {
                break;
            }
            final byte[] joined = java.util.Arrays.copyOf(read, read.length + got);
            System.arraycopy(more, 0, joined, read.length, got);
            read = joined;
        }
        return read;
    }

    /**
     * Streams the provider's answer back without buffering it.
     *
     * <p>Streaming rather than collecting, because a completion arrives as server-sent events over
     * a response that stays open: buffering it would hold the whole answer and deliver it at the
     * end, which reads to a user as the agent having hung.
     */
    void writeResponse(
            OutputStream out,
            HttpResponse<InputStream> response,
            @Nullable UsageObservation observation)
            throws IOException {

        final InputStream upstreamBody = response.body();
        final boolean untyped = media(response).isEmpty();
        final CredentialScan scan = named ? new CredentialScan() : null;
        if (observation != null) {
            observation.start(media(response).equals("text/event-stream"), response.statusCode());
            observation.headers(response.headers().map());
        }
        final byte[] peeked;
        try {
            peeked = peek(upstreamBody);
        } catch (McpExchange.Refused refused) {
            // Its first event: nothing went on yet, so the task still gets an answer.
            upstreamBody.close();
            out.write(refused.answer());
            out.flush();
            return;
        }
        final byte[] first = untyped && peeked.length > 0 ? decided(upstreamBody, peeked) : peeked;
        if (observation != null)
            observation.start(
                    media(response).equals("text/event-stream")
                            || untyped && first.length > 0 && opensAsEvents(first, opening(first)),
                    response.statusCode());
        final String framed = whyUnreadable(response, first);
        final EventFraming framing =
                framed == null && untyped && first.length > 0 && !opensAsJson(first, opening(first))
                        ? new EventFraming()
                        : null;
        String unreadable = framed;
        byte[] judged = first;
        boolean ended = false;
        if (framing != null) {
            // Read on until the framing has passed something, so a refusal is still a status:
            // a first read of "data: " alone would otherwise send the headers before the value.
            final java.io.ByteArrayOutputStream passed = new java.io.ByteArrayOutputStream();
            try {
                passed.writeBytes(framing.pass(first, first.length));
                int total = first.length;
                final byte[] more = new byte[PEEK];
                while (passed.size() == 0 && !ended && total < PEEK) {
                    final int got = upstreamBody.read(more, 0, PEEK - total);
                    if (got < 0) {
                        passed.writeBytes(framing.end());
                        ended = true;
                    } else {
                        total += got;
                        passed.writeBytes(framing.pass(more, got));
                    }
                }
            } catch (EventFraming.Refused refused) {
                unreadable = "no content-type, and not events of JSON: " + refused.getMessage();
            }
            judged = passed.toByteArray();
        }
        final String upstream = "upstream " + response.statusCode();
        if (unreadable != null) {
            upstreamBody.close();
            if (observation != null) observation.withheld();
            log.accept("answer withheld: its framing could not be checked");
            out.write(
                    withheld(
                            response.statusCode(),
                            "porelo: the provider answered in a form this proxy cannot check for"
                                    + " credentials ("
                                    + upstream
                                    + ", "
                                    + unreadable
                                    + "), so nothing was passed on"));
            out.flush();
            return;
        }
        if (seen(scan, judged, judged.length)) {
            // The one exchange whose answer is itself a credential. Measured with a stub provider:
            // the container received access_token and refresh_token verbatim, which is the single
            // thing the phantom token exists to prevent. What the provider did upstream cannot be
            // undone from here - it may already have rotated - so this stops the answer rather than
            // the act, and says so plainly.
            upstreamBody.close();
            if (observation != null) observation.withheld();
            log.accept("answer withheld: it carried a credential");
            out.write(
                    withheld(
                            response.statusCode(),
                            "porelo: the provider answered with a credential, which this"
                                    + " container may not have ("
                                    + upstream
                                    + "); nothing was passed on"));
            out.flush();
            return;
        }

        final StringBuilder head =
                new StringBuilder("HTTP/1.1 ").append(response.statusCode()).append(" \r\n");
        response.headers()
                .map()
                .forEach(
                        (name, values) -> {
                            if (!forwardable(name)) {
                                return;
                            }
                            for (final String value : values) {
                                head.append(name).append(": ").append(value).append("\r\n");
                            }
                        });
        // Chunked, because the length is not known until the stream ends.
        head.append("Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n");
        if (observation != null) observation.agent();
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();

        try (InputStream body = upstreamBody) {
            if (observation != null) observation.accept(judged, judged.length);
            chunk(out, judged, judged.length);
            if (observation != null) observation.provider();
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = body.read(buffer)) != -1) {
                if (read == 0) {
                    continue;
                }
                final byte[] passed = framing == null ? buffer : cutOff(framing, buffer, read);
                final int length = framing == null ? read : passed.length;
                if (seen(scan, passed, length)) {
                    // The headers have already gone, so there is no status left to answer with: the
                    // only thing that still withholds the credential is to stop writing and drop
                    // the connection. The agent sees a truncated answer, which is what a failure
                    // looks like, and the credential does not cross.
                    //
                    // Scanning only the first few thousand bytes and streaming the rest unread was
                    // the earlier shape, and a credential after that point reached the container. A
                    // partial check on a stream is not a check.
                    log.accept("answer cut off: it carried a credential after the first bytes");
                    out.flush();
                    throw new IOException(
                            "The provider's answer carried a credential"
                                    + " partway through; nothing further was passed on");
                }
                if (observation != null) {
                    observation.accept(passed, length);
                    observation.agent();
                }
                chunk(out, passed, length);
                if (observation != null) observation.provider();
            }
            if (framing != null && !ended) {
                final byte[] tail = cutOff(framing, null, 0);
                if (seen(scan, tail, tail.length)) {
                    log.accept("answer cut off: it carried a credential after the first bytes");
                    out.flush();
                    throw new IOException(
                            "The provider's answer carried a credential"
                                    + " partway through; nothing further was passed on");
                }
                if (observation != null) {
                    observation.accept(tail, tail.length);
                    observation.agent();
                }
                chunk(out, tail, tail.length);
                if (observation != null) observation.provider();
            }
        }
        // Before the last chunk: an agent that closes on reading it had the whole answer.
        if (observation != null) observation.finish(true);
        out.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static boolean seen(
            final @Nullable CredentialScan scan, final byte[] data, final int length) {
        return scan != null && scan.sees(data, length);
    }

    /**
     * Writes one chunk of the answer, flushed, or streamed events arrive in batches and the agent
     * looks slower than it is; nothing at all when there is nothing to pass on.
     */
    private static void chunk(final OutputStream out, final byte[] data, final int length)
            throws IOException {
        if (length == 0) {
            return;
        }
        out.write((Integer.toHexString(length) + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(data, 0, length);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Passes the next read through the framing, or ends it when {@code read} is null; untyped
     * events that stop being events of JSON are cut off, as a credential is once the headers went.
     */
    private byte[] cutOff(
            final EventFraming framing, final byte @Nullable [] read, final int length)
            throws IOException {
        try {
            return read == null ? framing.end() : framing.pass(read, length);
        } catch (EventFraming.Refused refused) {
            log.accept("answer cut off: untyped events stopped being events of JSON");
            throw new IOException(
                    "The provider's untyped answer stopped being events of JSON partway through ("
                            + refused.getMessage()
                            + "); nothing further was passed on",
                    refused);
        }
    }

    /** What a request is, read for a token grant. */
    enum Reading {

        /** Nothing in it asks for a token: it goes on. */
        CLEAN,

        /** It asks the provider for a token: refused. */
        MINTS,

        /**
         * Its body is coded in a way the broker does not read, or in more than one: refused, never
         * forwarded unread.
         */
        UNSUPPORTED,

        /** Its body says it is coded and does not decode: refused. */
        UNREADABLE,

        /** Its body, as sent or unpacked, passes the body limit: refused. */
        TOO_LARGE,

        /** Its body breaks its own framing, or ends before it says it does: refused. */
        BROKEN
    }
}
