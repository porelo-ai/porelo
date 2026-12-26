package org.fuin.porelo.containers;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A container's variables by the way each reaches podman.
 *
 * @param plain Those a line of a file carries as they are.
 * @param secrets Those a line would change, which a podman secret carries.
 */
record Variables(Map<String, String> plain, Map<String, byte[]> secrets) {

    /** Podman reads a file of variables by lines of less than 64 KiB. */
    private static final int LONGEST_LINE = 60_000;

    /** The most one podman secret holds. */
    private static final int LARGEST_SECRET = 512_000;

    /** Each is a call of podman, and the task's end waits for a create that has begun. */
    static final int MOST_SECRETS = 32;

    /**
     * Sorts the variables of a request.
     *
     * @param asked The variables, by name.
     * @return Each by its way.
     * @throws Refused When one is larger than podman can carry, or too many need a secret.
     */
    static Variables of(final Map<String, String> asked) {
        final Map<String, String> plain = new LinkedHashMap<>();
        final Map<String, byte[]> secrets = new LinkedHashMap<>();
        asked.forEach(
                (name, value) -> {
                    final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    if (bytes.length >= LARGEST_SECRET) {
                        throw new Refused(400, "the variable " + name + " is too large");
                    }
                    if (value.indexOf('\n') >= 0
                            || value.indexOf('\r') >= 0
                            || name.length() + bytes.length >= LONGEST_LINE) {
                        secrets.put(name, bytes);
                    } else {
                        plain.put(name, value);
                    }
                });
        if (secrets.size() > MOST_SECRETS) {
            throw new Refused(
                    400,
                    "a container takes at most "
                            + MOST_SECRETS
                            + " variables of several lines or of more than "
                            + LONGEST_LINE
                            + " characters, not "
                            + secrets.size());
        }
        return new Variables(plain, secrets);
    }

    /** Without a value, which may be a secret. */
    @Override
    public String toString() {
        return "Variables[plain=" + plain.keySet() + ", secrets=" + secrets.keySet() + "]";
    }
}
