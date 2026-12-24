package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.telemetry.AttributeKeys;
import org.junit.jupiter.api.Test;

/**
 * Holds every key a span or a measure is given to the agreed list. Harm guarded: the library drops
 * a key that is not on it without a word, so what somebody relies on is never recorded.
 *
 * <p>A source scan, since no recorded span can show a key that was dropped. It reads the classes
 * that use the telemetry library, and a constant by its value in the same class.
 */
class TelemetryKeysTest {

    private static final Pattern USES =
            Pattern.compile("import org\\.fuin\\.porelo\\.telemetry\\.|RunningTelemetry\\b");

    /** What a key is given to; {@code detail} is an observed request's. */
    private static final Pattern GIVEN =
            Pattern.compile("\\b(?:put|detail)\\(\\s*(\"[^\"]*\"|[A-Z][A-Z_0-9]*)\\s*,");

    /** What a span or a measure is named in, so a map of anything else is left alone. */
    private static final Pattern RECEIVER =
            Pattern.compile("(?:\\bspan\\(?\\)?|\\bmeasured|\\bsaid|\\bcurrent\\(\\))\\s*\\.\\s*$");

    @Test
    void everyKeyGivenToASpanOrAMeasureIsOnTheAgreedList() throws IOException {
        final List<String> found = new ArrayList<>();
        final List<String> unlisted = new ArrayList<>();
        for (final Path file : RepositoryFiles.of(RepositoryFiles.root())) {
            final String path = file.toString().replace('\\', '/');
            if (!path.endsWith(".java") || !path.contains("/src/main/java/")) {
                continue;
            }
            for (final String key : keys(Files.readString(resolved(file)))) {
                found.add(key);
                if (!AttributeKeys.ALL.contains(key)) {
                    unlisted.add(path + ": " + key);
                }
            }
        }

        assertThat(found)
                .as("the scan finds the keys there are")
                .contains("porelo.command", "porelo.task", "process.exit.code", "rpc.method");
        assertThat(unlisted).isEmpty();
    }

    @Test
    void anUnlistedKeyIsFoundAsALiteralAndAsAConstant() {
        final String planted =
                """
                import org.fuin.porelo.telemetry.Span;
                class Planted {
                    private static final String KEY = "planted.constant";
                    void a(Span span) { span.put("planted.literal", 1); measured.put(KEY, 2); }
                    void put(String key, String value) { span.put(key, value); }
                    void b() { put("planted.helper", ""); environment.put("PLANTED", ""); }
                }
                """;

        assertThat(keys(planted))
                .containsExactlyInAnyOrder("planted.literal", "planted.constant", "planted.helper");
        assertThat(keys("class Other { void a() { span.put(\"planted\", 1); } }"))
                .as("a class without telemetry")
                .isEmpty();
    }

    private static Path resolved(final Path file) {
        return file.isAbsolute() ? file : RepositoryFiles.root().resolve(file);
    }

    private static List<String> keys(final String source) {
        if (!USES.matcher(source).find()) {
            return List.of();
        }
        final String code = JavaSource.withoutComments(source);
        final List<String> keys = new ArrayList<>();
        final Matcher given = GIVEN.matcher(code);
        while (given.find()) {
            final String before = code.substring(Math.max(0, given.start() - 40), given.start());
            // A bare put is the class's own helper, which hands its key to a span.
            final boolean own = !before.stripTrailing().endsWith(".");
            if (!own && !RECEIVER.matcher(before).find()) {
                continue;
            }
            final String key = given.group(1);
            keys.add(key.startsWith("\"") ? key.substring(1, key.length() - 1) : value(code, key));
        }
        return keys;
    }

    /** A constant's value, or its name where the class does not define it: never on the list. */
    private static String value(final String code, final String constant) {
        final Matcher defined =
                Pattern.compile("\\bString " + constant + "\\s*=\\s*\"([^\"]*)\"").matcher(code);
        return defined.find() ? defined.group(1) : constant;
    }
}
