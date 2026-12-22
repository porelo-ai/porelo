package org.fuin.porelo.agent.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.jspecify.annotations.Nullable;

/**
 * An agent's JSON configuration file, read once into one of four states; the values it holds stay
 * with the caller, never in a message.
 *
 * @param path Where it is.
 * @param state What was found there.
 * @param root The object it holds for {@link State#OBJECT}, its top level unmodifiable; empty
 *     otherwise.
 */
public record ConfigJsonFile(Path path, State state, Map<?, ?> root) {

    /** What a read found. */
    public enum State {

        /** No file is there. */
        ABSENT,

        /** A file is there and cannot be read. */
        UNREADABLE,

        /** The file was read and holds no JSON object. */
        BROKEN,

        /** The file holds a JSON object. */
        OBJECT
    }

    /** Reads a file's text; a missing file throws {@link NoSuchFileException}. */
    @FunctionalInterface
    public interface Reader {

        /** The most bytes {@link #FOLLOWING} reads: far more than any configuration holds. */
        int FOLLOWING_LIMIT = 1024 * 1024;

        /**
         * Reads a file as UTF-8, following a link as the agent itself would; what the link leads to
         * is read as {@link #bounded(int)} reads, at most {@link #FOLLOWING_LIMIT} bytes of a
         * regular file and never waiting on a pipe.
         */
        Reader FOLLOWING = path -> bounded(FOLLOWING_LIMIT).read(path.toRealPath());

        /**
         * Returns a file's text.
         *
         * @param path The file.
         * @return Its text.
         * @throws NoSuchFileException When no file is there.
         * @throws IOException When it cannot be read.
         */
        String read(Path path) throws IOException;

        /**
         * Returns a reader that reads only a regular file of at most {@code limit} bytes, never
         * following a link, as {@link BoundedFiles#readRegular(Path, int)} does; anything else
         * cannot be read.
         *
         * @param limit The most bytes a file may hold.
         * @return The reader.
         */
        static Reader bounded(final int limit) {
            return path -> {
                final BoundedFiles.Content content = BoundedFiles.readRegular(path, limit);
                return switch (content.outcome()) {
                    case ABSENT -> throw new NoSuchFileException(path.toString());
                    case READ -> new String(content.bytes(), StandardCharsets.UTF_8);
                    case LINK, NOT_REGULAR, TOO_LARGE, UNREADABLE ->
                            throw new IOException("Not a readable regular file: " + path);
                };
            };
        }
    }

    /**
     * Creates the state of a file read once.
     *
     * @param path Where it is.
     * @param state What was found there.
     * @param root The object it holds for {@link State#OBJECT}; empty otherwise.
     */
    public ConfigJsonFile {
        if (state != State.OBJECT && !root.isEmpty()) {
            throw new IllegalArgumentException("Only a file holding an object has values");
        }
        // A copy, so the values read cannot change behind the record; JSON allows a null value.
        root = Collections.unmodifiableMap(new LinkedHashMap<Object, @Nullable Object>(root));
    }

    /**
     * Reads a file, following a link as the agent itself would.
     *
     * @param path The file.
     * @return What was found.
     */
    public static ConfigJsonFile read(final Path path) {
        return read(Reader.FOLLOWING, path);
    }

    /**
     * Reads a file with the reader given; a byte order mark at its start is dropped.
     *
     * @param reader How the file is read.
     * @param path The file.
     * @return What was found.
     */
    public static ConfigJsonFile read(final Reader reader, final Path path) {
        final String content;
        try {
            content = reader.read(path);
        } catch (NoSuchFileException ex) {
            return new ConfigJsonFile(path, State.ABSENT, Map.of());
        } catch (IOException | SecurityException ex) {
            return new ConfigJsonFile(path, State.UNREADABLE, Map.of());
        }
        final String text = content.startsWith("﻿") ? content.substring(1) : content;
        try {
            return Json.parse(text) instanceof Map<?, ?> map
                    ? new ConfigJsonFile(path, State.OBJECT, map)
                    : new ConfigJsonFile(path, State.BROKEN, Map.of());
        } catch (JsonException ex) {
            return new ConfigJsonFile(path, State.BROKEN, Map.of());
        }
    }

    /**
     * Returns a value of the object's top level.
     *
     * @param key The key.
     * @return The value, or {@code null} when the key is not there or the file holds no object.
     */
    public @Nullable Object get(final String key) {
        return root.get(key);
    }
}
