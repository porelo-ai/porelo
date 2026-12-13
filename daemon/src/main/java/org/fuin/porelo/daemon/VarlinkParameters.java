package org.fuin.porelo.daemon;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * Reads the typed parameters of a daemon call: the one place a method's text, number, flag and list
 * parameters are taken from the map a caller sent.
 */
final class VarlinkParameters {

    private VarlinkParameters() {}

    /**
     * Returns a list of strings a call carried, empty when it carried none.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return The values, never {@code null}.
     */
    static List<String> strings(Map<String, Object> parameters, String name) {
        return org.fuin.porelo.app.base.RequestFields.strings(parameters, name);
    }

    /**
     * Reads an optional string parameter as {@code null} rather than as the empty string.
     *
     * @param parameters The call's parameters.
     * @param name Parameter to read.
     * @return Its value, or {@code null} when it was not given.
     */
    static @org.jspecify.annotations.Nullable String empty(
            Map<String, Object> parameters, String name) {
        return org.fuin.porelo.app.base.RequestFields.empty(parameters, name);
    }

    static String text(Map<String, Object> parameters, String name) {
        return org.fuin.porelo.app.base.RequestFields.text(parameters, name);
    }

    /**
     * Reads a parameter that becomes an argument of another program - a URL, an upstream, a host -
     * refusing one that would be read there as an option.
     *
     * <p>git and ssh-keyscan take these as positional arguments, and a value starting with a dash
     * is an option to them: {@code --upload-pack=...} is a command git runs.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or "" when absent.
     * @throws VarlinkException {@code InvalidParameter} for a value that starts with a dash.
     */
    static String address(Map<String, Object> parameters, String name) {
        try {
            return org.fuin.porelo.app.base.RequestFields.address(parameters, name);
        } catch (final org.fuin.porelo.app.base.BadRequest ex) {
            throw TypedMethods.invalid(ex);
        }
    }

    /**
     * Reads a boolean parameter, treating anything else as false.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or {@code false}.
     */
    /**
     * Reads an optional string parameter, answering {@code null} when it was not given.
     *
     * <p>Distinct from {@link #text}, which answers "". Here the difference carries meaning: no
     * agent named means "the only one installed", while an empty name is a name nothing matches.
     *
     * @param parameters What the call carried.
     * @param name Parameter to read.
     * @return Its value, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    static String absent(Map<String, Object> parameters, String name) {
        return org.fuin.porelo.app.base.RequestFields.absent(parameters, name);
    }

    static boolean flag(Map<String, Object> parameters, String name) {
        return org.fuin.porelo.app.base.RequestFields.flag(parameters, name);
    }
}
