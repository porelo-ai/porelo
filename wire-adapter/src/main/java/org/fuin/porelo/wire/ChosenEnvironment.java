package org.fuin.porelo.wire;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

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

    private static final String ADDRESS = "OTEL_EXPORTER_OTLP_ENDPOINT";

    private static final String OFF = "OTEL_SDK_DISABLED";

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

    /** What passes on Windows beside {@link #PASSED}: where the account's own files lie. */
    private static final List<String> PASSED_ON_WINDOWS =
            List.of("APPDATA", "LOCALAPPDATA", "TEMP");

    /**
     * The telemetry settings that pass too: where the collector is, and whether telemetry is off.
     * Never a header setting, which may hold a key.
     */
    public static final List<String> TELEMETRY = List.of(ADDRESS, OFF);

    private static final @Nullable CollectorRule RULE =
            ServiceLoader.load(CollectorRule.class).findFirst().orElse(null);

    static final String NO_RULE =
            ADDRESS
                    + " is not handed to started programs: this program brings no CollectorRule to"
                    + " judge it";

    /** Said once in a process: every start asks. */
    static final AtomicBoolean SAID = new AtomicBoolean();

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
        return base(caller, HostSystem.current());
    }

    /** Takes the system, for a test. */
    static Map<String, String> base(final Map<String, String> caller, final HostSystem system) {
        final Map<String, String> base = new LinkedHashMap<>();
        for (final String name : PASSED) {
            final String value = passed(caller, name, system);
            if (value != null) {
                base.put(name, value);
            }
        }
        if (system == HostSystem.WINDOWS) {
            for (final String name : PASSED_ON_WINDOWS) {
                final String value = passed(caller, name, system);
                if (value != null) {
                    base.put(name, value);
                }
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
     * Reads a variable, on Windows whatever the case of its name: the path is {@code Path} there.
     */
    private static @Nullable String passed(
            final Map<String, String> caller, final String name, final HostSystem system) {
        if (system != HostSystem.WINDOWS) {
            return caller.get(name);
        }
        for (final Map.Entry<String, String> each : caller.entrySet()) {
            if (each.getKey().equalsIgnoreCase(name)) {
                return each.getValue();
            }
        }
        return null;
    }

    /**
     * Returns the telemetry settings alone, for a program that gets nothing else. An address the
     * running program's {@link CollectorRule} refuses is left out, since it may hold a key, and
     * telemetry is switched off in its place: without it the started program would send to the
     * default address. A program that brings no rule hands on no address either, and says so once:
     * a forgotten rule costs a trace, never a key.
     *
     * @param caller The caller's environment.
     * @return Those of {@link #TELEMETRY} to hand on, a blank one left out.
     */
    public static Map<String, String> telemetry(final Map<String, String> caller) {
        return telemetry(caller, RULE);
    }

    static Map<String, String> telemetry(
            final Map<String, String> caller, final @Nullable CollectorRule rule) {
        final Map<String, String> settings = new LinkedHashMap<>();
        for (final String name : TELEMETRY) {
            final String value = caller.get(name);
            if (value != null && !value.isBlank()) {
                settings.put(name, value);
            }
        }
        if (settings.containsKey(ADDRESS) && (rule == null || rule.collector(settings) == null)) {
            if (rule == null && SAID.compareAndSet(false, true)) {
                System.err.println(NO_RULE);
            }
            settings.remove(ADDRESS);
            settings.put(OFF, "true");
        }
        return settings;
    }

    /**
     * Tells whether a variable is one of telemetry's, which Porelo alone sets for a program it
     * starts: with one an adapter chose, its telemetry would go where the adapter says.
     *
     * @param name The variable's name.
     * @return Whether it is.
     */
    public static boolean ofTelemetry(final String name) {
        return name.startsWith("OTEL_") || name.equals("TRACEPARENT") || name.equals("TRACESTATE");
    }

    /**
     * Puts the telemetry settings to hand on in place of those in a whole environment: a started
     * program gets no other setting of the collector, such as a header, since each may hold a key.
     *
     * @param environment The environment of a program to start, changed in place.
     */
    public static void handOnTelemetry(final Map<String, String> environment) {
        final Map<String, String> settings = telemetry(environment);
        environment
                .keySet()
                .removeIf(name -> name.startsWith("OTEL_EXPORTER_OTLP_") || name.equals(OFF));
        environment.putAll(settings);
    }
}
