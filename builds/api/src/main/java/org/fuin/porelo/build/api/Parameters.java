package org.fuin.porelo.build.api;

import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/** Reads a forge service call's parameters, refusing a missing or misshapen one by its name. */
final class Parameters {

    private static final String INVALID = "org.varlink.service.InvalidParameter";

    private Parameters() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the call's API and lent token.
     *
     * @param parameters The call's parameters.
     * @return Them.
     * @throws VarlinkException {@code InvalidParameter} naming the token when none was lent.
     */
    static ForgeAccess access(final Map<String, Object> parameters) {
        try {
            return new ForgeAccess(text(parameters.get("api")), text(parameters.get("token")));
        } catch (IllegalArgumentException ex) {
            throw invalid("token");
        }
    }

    /**
     * Returns the instance's address a call of the directory, administration or review list, close
     * and fork functions names, which is never empty.
     *
     * @param parameters The call's parameters.
     * @return It, not blank.
     * @throws VarlinkException {@code InvalidParameter} naming it when it is missing or blank.
     */
    static String api(final Map<String, Object> parameters) {
        return required(parameters, "api");
    }

    /**
     * Returns the call's API, which is never empty, and the token lent.
     *
     * @param parameters The call's parameters.
     * @return Them.
     * @throws VarlinkException {@code InvalidParameter} naming the API when it is missing or blank,
     *     or the token when none was lent.
     */
    static ForgeAccess accessAt(final Map<String, Object> parameters) {
        final String api = api(parameters);
        try {
            return new ForgeAccess(api, text(parameters.get("token")));
        } catch (IllegalArgumentException ex) {
            throw invalid("token");
        }
    }

    /**
     * Returns the call's API, which is never empty, and the token lent, if any.
     *
     * @param parameters The call's parameters.
     * @return Them; the token {@code null} when none was lent.
     * @throws VarlinkException {@code InvalidParameter} naming the API when it is missing or blank,
     *     or the token when it is given blank.
     */
    static OptionalAccess optionalAccess(final Map<String, Object> parameters) {
        return new OptionalAccess(api(parameters), optional(parameters, "token"));
    }

    /**
     * Returns a text the call must give.
     *
     * @param parameters The call's parameters.
     * @param name The parameter's name.
     * @return It, not blank.
     * @throws VarlinkException {@code InvalidParameter} naming it when it is missing or blank.
     */
    static String required(final Map<String, Object> parameters, final String name) {
        final String value = text(parameters.get(name));
        if (value.isBlank()) {
            throw invalid(name);
        }
        return value;
    }

    /**
     * Returns a text the call may leave out, but not give blank: absent and blank never mean the
     * same.
     *
     * @param parameters The call's parameters.
     * @param name The parameter's name.
     * @return It, or {@code null} when absent.
     * @throws VarlinkException {@code InvalidParameter} naming it when it is given blank.
     */
    static @Nullable String optional(final Map<String, Object> parameters, final String name) {
        final Object value = parameters.get(name);
        if (value == null) {
            return null;
        }
        final String given = String.valueOf(value);
        if (given.isBlank()) {
            throw invalid(name);
        }
        return given;
    }

    /**
     * Returns a boolean the call must give.
     *
     * @param parameters The call's parameters.
     * @param name The parameter's name.
     * @return It.
     * @throws VarlinkException {@code InvalidParameter} naming it when it is missing or no boolean.
     */
    static boolean flag(final Map<String, Object> parameters, final String name) {
        if (!(parameters.get(name) instanceof Boolean value)) {
            throw invalid(name);
        }
        return value.booleanValue();
    }

    /**
     * Returns one of an enum's constants the call must name, by its lower case name.
     *
     * @param <E> The enum.
     * @param parameters The call's parameters.
     * @param name The parameter's name.
     * @param type The enum's class.
     * @return The constant.
     * @throws VarlinkException {@code InvalidParameter} naming it when it is missing or none of
     *     them.
     */
    static <E extends Enum<E>> E choice(
            final Map<String, Object> parameters, final String name, final Class<E> type) {
        final String given = text(parameters.get(name));
        for (final E constant : type.getEnumConstants()) {
            if (constant.name().toLowerCase(Locale.ROOT).equals(given)) {
                return constant;
            }
        }
        throw invalid(name);
    }

    /**
     * Returns a parameter as text.
     *
     * @param value The parameter, or {@code null}.
     * @return Its text; "" when absent.
     */
    static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static VarlinkException invalid(final String name) {
        return new VarlinkException(INVALID, Map.of("parameter", name));
    }
}
