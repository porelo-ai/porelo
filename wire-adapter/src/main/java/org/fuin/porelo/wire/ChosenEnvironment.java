package org.fuin.porelo.wire;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The environment a helper, a transport or an adapter's describe starts from: chosen, never the
 * caller's whole one.
 *
 * <p><strong>What the caller had does not decide what they do.</strong> Inherited, a {@code
 * PORELO_}-prefixed switch in the shell that started Porelo could turn off the filter's checks or a
 * transport's certificate checks; an outer agent's session variables reached them too. They get
 * what a process needs to find its tools, its home and its account's user services, and nothing
 * else.
 */
public final class ChosenEnvironment {

    /**
     * What passes from the caller: the search path, who and where the account is, its language, its
     * user bus.
     */
    public static final List<String> PASSED =
            List.of(
                    "PATH",
                    "HOME",
                    "USER",
                    "LOGNAME",
                    "SHELL",
                    "LANG",
                    "LANGUAGE",
                    "LC_ALL",
                    "LC_CTYPE",
                    "LC_MESSAGES",
                    "TZ",
                    "TMPDIR",
                    "XDG_CONFIG_HOME",
                    "XDG_DATA_HOME",
                    "XDG_STATE_HOME",
                    "XDG_CACHE_HOME",
                    "XDG_RUNTIME_DIR",
                    "DBUS_SESSION_BUS_ADDRESS");

    /**
     * The telemetry settings that pass too: where the collector is, and whether telemetry is off.
     * Never a header setting, which may hold a key.
     */
    public static final List<String> TELEMETRY =
            List.of("OTEL_EXPORTER_OTLP_ENDPOINT", "OTEL_SDK_DISABLED");

    /** What a process gets as its locale when the caller has none. */
    public static final String LOCALE = "C.UTF-8";

    private ChosenEnvironment() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns what passes from an environment.
     *
     * <p><strong>A UTF-8 locale where the caller has none.</strong> Java reads a program's
     * arguments and file names by the locale, and in the C locale that is ASCII: a transport
     * enrolled with a name holding an umlaut read it back with a question mark. porelod gets its
     * locale from the user manager, which may have none. A locale the caller sets, even {@code C},
     * passes unchanged.
     *
     * @param caller The caller's environment.
     * @return Only the variables that pass, and {@code LANG} where no locale did.
     */
    public static Map<String, String> base(final Map<String, String> caller) {
        final Map<String, String> base = new LinkedHashMap<>();
        for (final String name : PASSED) {
            final String value = caller.get(name);
            if (value != null) {
                base.put(name, value);
            }
        }
        if (Stream.of("LANG", "LC_ALL", "LC_CTYPE")
                .map(base::get)
                .allMatch(value -> value == null || value.isEmpty())) {
            base.put("LANG", LOCALE);
        }
        base.putAll(telemetry(caller));
        return base;
    }

    /**
     * Returns the telemetry settings alone, for a program that gets nothing else.
     *
     * @param caller The caller's environment.
     * @return Those of {@link #TELEMETRY} it has, a blank one left out.
     */
    public static Map<String, String> telemetry(final Map<String, String> caller) {
        final Map<String, String> settings = new LinkedHashMap<>();
        for (final String name : TELEMETRY) {
            final String value = caller.get(name);
            if (value != null && !value.isBlank()) {
                settings.put(name, value);
            }
        }
        return settings;
    }
}
