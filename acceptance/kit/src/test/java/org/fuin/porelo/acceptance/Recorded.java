package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;

/**
 * Answers recorded in the shape porelo's {@code --json} commands give, for the kit's readers to be
 * tested against without a machine; and the same answers with a field taken out.
 */
final class Recorded {

    private Recorded() {}

    /**
     * Reads a recorded answer.
     *
     * @param name Its file under {@code answers/}.
     * @return The answer, as a command printed it.
     */
    static String answer(String name) {
        try (InputStream in = Recorded.class.getResourceAsStream("answers/" + name)) {
            if (in == null) {
                throw new IllegalArgumentException("no recorded answer " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Reads a recorded answer with a field taken out wherever it stands.
     *
     * @param name Its file under {@code answers/}.
     * @param field The field's name.
     * @return The answer without it.
     */
    static String without(String name, String field) {
        final Object tree = Json.parseExact(answer(name));
        if (!remove(tree, field)) {
            throw new IllegalArgumentException(name + " holds no field " + field);
        }
        return Json.write(tree);
    }

    /**
     * Reads a recorded answer as a reader gets it.
     *
     * @param text The answer.
     * @return It, parsed.
     */
    static JsonAnswer parsed(String text) {
        return JsonAnswer.parse("recorded", text, shown -> shown);
    }

    private static boolean remove(Object tree, String field) {
        boolean removed = false;
        if (tree instanceof Map<?, ?> map) {
            if (map.containsKey(field)) {
                map.remove(field);
                removed = true;
            }
            for (final Object value : map.values()) {
                removed = value != null && remove(value, field) || removed;
            }
        } else if (tree instanceof List<?> list) {
            for (final Object value : list) {
                removed = value != null && remove(value, field) || removed;
            }
        }
        return removed;
    }
}
