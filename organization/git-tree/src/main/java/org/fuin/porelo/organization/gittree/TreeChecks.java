package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;

/** The generation of a check, never a clock-based lease. Mutations require the read lock. */
final class TreeChecks {
    private static final int LIMIT = 16384;
    private final Path file;
    private final String scope;
    private final Clock clock;

    TreeChecks(Path state, String scope, Clock clock) {
        this.file = state.resolve("checks.json");
        this.scope = scope;
        this.clock = clock;
    }

    /** Missing or unusable evidence before admission must never become generation zero. */
    OptionalLong before() {
        final Optional<State> held = read();
        return held.isPresent() && held.orElseThrow().scope().equals(scope)
                ? OptionalLong.of(held.orElseThrow().began())
                : OptionalLong.empty();
    }

    long begin() throws IOException {
        final long previous = read().map(State::began).orElse(0L);
        // Counted anew rather than refusing every later read: a waiter takes only a higher number.
        final long next = previous == Long.MAX_VALUE ? 1 : previous + 1;
        write(new State(scope, next, null));
        return next;
    }

    void done(long number, String question, String record) throws IOException {
        done(number, question, record, LocalDate.now(clock).toString());
    }

    void done(long number, String question, String record, String day) throws IOException {
        if (!day.equals(LocalDate.now(clock).toString())) return;
        final State held =
                read().orElseThrow(
                                () ->
                                        new IOException(
                                                "the organization check counter disappeared"));
        if (held.began() != number || !held.scope().equals(scope))
            throw new IOException("the organization check counter changed");
        write(new State(scope, number, new Done(number, question, record, day)));
    }

    Optional<String> take(OptionalLong before, String question) {
        if (before.isEmpty()) return Optional.empty();
        final State held = read().orElse(null);
        if (held == null || !held.scope().equals(scope)) return Optional.empty();
        final Done done = held.done();
        return done != null
                        && done.number() == held.began()
                        && done.number() > before.getAsLong()
                        && done.question().equals(question)
                        && done.day().equals(LocalDate.now(clock).toString())
                ? Optional.of(done.record())
                : Optional.empty();
    }

    private record Done(long number, String question, String record, String day) {}

    private record State(String scope, long began, @Nullable Done done) {}

    private Optional<State> read() {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !OwnerOnlyPaths.holds(file)) return Optional.empty();
            final byte[] bytes;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(LIMIT + 1);
            }
            if (bytes.length > LIMIT) return Optional.empty();
            final String text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .decode(java.nio.ByteBuffer.wrap(bytes))
                            .toString();
            Json.parse(text);
            // Preserve integer precision: the wire JSON reader represents numbers as doubles.
            final var options = new org.yaml.snakeyaml.LoaderOptions();
            options.setAllowDuplicateKeys(false);
            final Object parsed =
                    new org.yaml.snakeyaml.Yaml(
                                    new org.yaml.snakeyaml.constructor.SafeConstructor(options))
                            .load(text);
            if (!(parsed instanceof Map<?, ?> map)
                    || !(map.get("scope") instanceof String own)
                    || !(map.get("began") instanceof Number)) return Optional.empty();
            final long began = number(map.get("began"));
            if (began < 0) return Optional.empty();
            Done done = null;
            if (map.containsKey("done")) {
                if (!(map.get("done") instanceof Map<?, ?> completed)
                        || !(completed.get("number") instanceof Number)
                        || number(completed.get("number")) != began
                        || !(completed.get("question") instanceof String question)
                        || !(completed.get("record") instanceof String record)
                        || !(completed.get("day") instanceof String day)) return Optional.empty();
                LocalDate.parse(day);
                done = new Done(began, question, record, day);
            }
            return Optional.of(new State(own, began, done));
        } catch (IOException | RuntimeException unusable) {
            org.fuin.porelo.core.process.CalledOff.passOn(unusable);
            return Optional.empty();
        }
    }

    private static long number(Object value) {
        return new java.math.BigDecimal(value.toString()).longValueExact();
    }

    void failed() throws IOException {
        final State held =
                read().orElseThrow(
                                () ->
                                        new IOException(
                                                "the organization check counter disappeared"));
        write(new State(scope, held.began(), null));
    }

    private void write(State state) throws IOException {
        final Map<String, Object> json = new LinkedHashMap<>();
        json.put("scope", state.scope());
        json.put("began", state.began());
        final Done done = state.done();
        if (done != null)
            json.put(
                    "done",
                    Map.of(
                            "number",
                            done.number(),
                            "question",
                            done.question(),
                            "record",
                            done.record(),
                            "day",
                            done.day()));
        final Path directory = java.util.Objects.requireNonNull(file.getParent());
        final Path staged = OwnerOnlyPaths.create(directory, ".checks-", ".staged");
        try {
            Files.writeString(staged, Json.write(json));
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
