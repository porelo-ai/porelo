package org.fuin.porelo.supervisor;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * A task's journal of what it did at MCP servers outside of Porelo, {@value #FILE} in its state
 * folder: one JSON line for each list of tools it was given and each call it made. It holds the
 * names of servers and tools and the size of a call's arguments, never an argument, a result or a
 * token.
 */
public final class McpJournal {

    /** The file's name in the task's durable record. */
    public static final String FILE = "mcp-calls.jsonl";

    private final Path file;

    private final Clock clock;

    private final Consumer<String> log;

    /**
     * Creates the journal; the file is made with its first line, its folder never: a line written
     * late would bring a removed task's record back, which keeps its name taken.
     *
     * @param file The file.
     * @param clock Gives each line its time.
     * @param log Hears of a line that could not be written.
     */
    public McpJournal(final Path file, final Clock clock, final Consumer<String> log) {
        this.file = file;
        this.clock = clock;
        this.log = log;
    }

    /** Writes a list of tools, or a page of one. */
    void list(final String server, final McpMemory.Page page) {
        final Map<String, Object> line = line(server, "list");
        line.put("tools", page.tools());
        line.put("digest", page.digest());
        line.put("complete", page.complete());
        if (page.tooLarge()) {
            line.put("too_large_to_compare", true);
        }
        final McpMemory.Changes changes = page.changes();
        if (changes != null && !changes.none()) {
            line.put("new", changes.added());
            line.put("changed", changes.changed());
            line.put("gone", changes.gone());
        }
        if (page.digests() != null) {
            line.put("digests", page.digests());
        }
        append(line);
    }

    /** Writes a call and what became of it. */
    void call(
            final String server,
            final String tool,
            final int bytes,
            final String outcome,
            final @Nullable Number code) {
        final Map<String, Object> line = line(server, "call");
        line.put("tool", tool);
        line.put("argument_bytes", bytes);
        line.put("outcome", outcome);
        if (code != null) {
            line.put("code", code);
        }
        append(line);
    }

    /** Writes that a request of the task other than a call of a tool was refused. */
    void refused(final String server, final String method, final int code) {
        final Map<String, Object> line = line(server, "request");
        line.put("method", method);
        line.put("outcome", "refused");
        line.put("code", code);
        append(line);
    }

    /** Writes that the gateway's own answer to a request of the server did not arrive. */
    void undelivered(final String server, final String method, final @Nullable Number code) {
        final Map<String, Object> line = line(server, "answer");
        line.put("method", method);
        line.put("outcome", "not delivered");
        if (code != null) {
            line.put("code", code);
        }
        append(line);
    }

    /**
     * Reads each tool's digest in the last list written of a server, for a gateway started again.
     *
     * @param server The server.
     * @return The digests by tool, empty when there is none to read.
     */
    Map<String, String> digests(final String server) {
        final Map<String, String> last = new TreeMap<>();
        for (final Map<?, ?> line : lines(file)) {
            if (server.equals(line.get("server"))
                    && line.get("digests") instanceof Map<?, ?> digests) {
                last.clear();
                digests.forEach(
                        (tool, digest) -> last.put(String.valueOf(tool), String.valueOf(digest)));
            }
        }
        return last;
    }

    /**
     * Returns which tools of which server changed while the task ran, from its journal.
     *
     * @param file The journal, which need not exist.
     * @return By server, each tool with what became of it last: {@code new}, {@code changed} or
     *     {@code gone}.
     */
    public static Map<String, Map<String, String>> changes(final Path file) {
        final Map<String, Map<String, String>> servers = new LinkedHashMap<>();
        for (final Map<?, ?> line : lines(file)) {
            for (final String kind : List.of("new", "changed", "gone")) {
                if (line.get("server") instanceof String server
                        && line.get(kind) instanceof List<?> tools) {
                    tools.forEach(
                            tool ->
                                    servers.computeIfAbsent(server, each -> new TreeMap<>())
                                            .put(String.valueOf(tool), kind));
                }
            }
        }
        return servers;
    }

    /**
     * The lines that name a list's tools; a line that cannot be read, such as a cut one, is none.
     */
    private static List<Map<?, ?>> lines(final Path file) {
        final List<Map<?, ?>> lines = new java.util.ArrayList<>();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return lines;
        }
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String text;
            while ((text = reader.readLine()) != null) {
                if (!text.contains("\"digests\"")) {
                    continue;
                }
                try {
                    if (Json.parse(text) instanceof Map<?, ?> line) {
                        lines.add(line);
                    }
                } catch (final RuntimeException ex) {
                    // A line cut by a killed gateway; the others still say what they say.
                }
            }
        } catch (final IOException ex) {
            return List.of();
        }
        return lines;
    }

    private Map<String, Object> line(final String server, final String event) {
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("time", clock.instant().toString());
        line.put("server", server);
        line.put("event", event);
        return line;
    }

    private synchronized void append(final Map<String, Object> line) {
        try {
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                Files.createFile(
                        file,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
            }
            // The newline first too: a gateway killed in the middle of a line spoils only its own.
            Files.writeString(
                    file,
                    (endsMidLine() ? "\n" : "") + Json.write(line) + "\n",
                    StandardOpenOption.APPEND,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (final IOException | RuntimeException ex) {
            log.accept("mcp journal -> a line could not be written to " + file);
        }
    }

    private boolean endsMidLine() throws IOException {
        final long size = Files.size(file);
        if (size == 0) {
            return false;
        }
        try (var channel = java.nio.channels.FileChannel.open(file, StandardOpenOption.READ)) {
            final var last = java.nio.ByteBuffer.allocate(1);
            return channel.read(last, size - 1) == 1 && last.get(0) != '\n';
        }
    }
}
