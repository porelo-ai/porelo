package org.fuin.porelo.wire.varlink;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The daemon's contract, {@code org.fuin.porelo.Tasks1}, as porelo-tasks-contract carries it: the
 * parts in the order the list beside them names, put together into the one interface description
 * the daemon serves. A client outside porelo reads it here and gets the daemon's own text.
 *
 * <p>Each part but the header and the common part holds the methods of one function, named beside
 * it in the list. A client that needs one method relies on its function, which every method of the
 * contract belongs to exactly once.
 */
public final class TasksContract {

    /** The interface's name. */
    public static final String INTERFACE = "org.fuin.porelo.Tasks1";

    private static final String FOLDER = "varlink/" + INTERFACE + "/";

    /** A function's name: a word in upper camel case. */
    private static final Pattern FUNCTION = Pattern.compile("[A-Z][A-Za-z]{1,63}");

    /** A method declared at the start of a line. */
    private static final Pattern METHOD = Pattern.compile("(?m)^method\\s+([A-Za-z0-9]+)\\s*\\(");

    private TasksContract() {}

    /**
     * The interface description, put together from its parts.
     *
     * @return The IDL.
     * @throws IllegalStateException When a part or the list is not on the class path.
     */
    public static String description() {
        return description(classLoader());
    }

    /**
     * The parts in the order they are served, the header first.
     *
     * @return The parts' names, without {@code .varlink}.
     * @throws IllegalStateException When the list is not on the class path.
     */
    public static List<String> parts() {
        return parts(classLoader());
    }

    /**
     * The functions of the contract, each with its methods, in the order the parts are served.
     *
     * @return Each function's name, such as {@code TaskControl}, with the methods its part
     *     declares.
     * @throws IllegalStateException When the list or a part is not on the class path, two parts
     *     name one function, or a part that names no function declares a method.
     */
    public static Map<String, List<String>> functions() {
        return functions(classLoader());
    }

    static Map<String, List<String>> functions(final ClassLoader loader) {
        final Map<String, List<String>> functions = new LinkedHashMap<>();
        for (final String[] entry : entries(loader)) {
            final List<String> methods = new ArrayList<>();
            final Matcher method = METHOD.matcher(read(loader, FOLDER + entry[0] + ".varlink"));
            while (method.find()) {
                methods.add(method.group(1));
            }
            if (entry.length == 1) {
                if (!methods.isEmpty()) {
                    // A method no function holds would be one a client cannot rely on by name.
                    throw new IllegalStateException(
                            "The part '"
                                    + entry[0]
                                    + "' declares methods but names no function: /"
                                    + FOLDER
                                    + "parts");
                }
                continue;
            }
            if (functions.put(entry[1], List.copyOf(methods)) != null) {
                throw new IllegalStateException(
                        "The interface's parts name the function '"
                                + entry[1]
                                + "' twice: /"
                                + FOLDER
                                + "parts");
            }
        }
        return java.util.Collections.unmodifiableMap(functions);
    }

    /** Each part that names a function, with that function, in the list's order. */
    static Map<String, String> functionsOfParts() {
        return functionsOfParts(classLoader());
    }

    static Map<String, String> functionsOfParts(final ClassLoader loader) {
        final Map<String, String> functions = new LinkedHashMap<>();
        for (final String[] entry : entries(loader)) {
            if (entry.length == 2) {
                functions.put(entry[0], entry[1]);
            }
        }
        return java.util.Collections.unmodifiableMap(functions);
    }

    static String description(final ClassLoader loader) {
        final StringBuilder description = new StringBuilder();
        for (final String part : parts(loader)) {
            final String text = read(loader, FOLDER + part + ".varlink");
            description.append(text);
            if (!text.endsWith("\n")) {
                // Else the next part's first line would join this part's last.
                description.append('\n');
            }
        }
        return description.toString();
    }

    static List<String> parts(final ClassLoader loader) {
        return entries(loader).stream().map(entry -> entry[0]).toList();
    }

    /** The list's lines: each a part's name, and the function beside it where it names one. */
    private static List<String[]> entries(final ClassLoader loader) {
        final List<String[]> entries = new ArrayList<>();
        final List<String> parts = new ArrayList<>();
        for (final String line : read(loader, FOLDER + "parts").lines().toList()) {
            final int comment = line.indexOf('#');
            final String text = (comment < 0 ? line : line.substring(0, comment)).strip();
            if (text.isEmpty()) {
                continue;
            }
            final String[] entry = text.split("\\s+");
            if (entry.length > 2 || entry.length == 2 && !FUNCTION.matcher(entry[1]).matches()) {
                throw new IllegalStateException(
                        "The interface's parts hold a line that is no part and function: '"
                                + text
                                + "' in /"
                                + FOLDER
                                + "parts");
            }
            if (parts.contains(entry[0])) {
                throw new IllegalStateException(
                        "The interface's parts name '"
                                + entry[0]
                                + "' twice: /"
                                + FOLDER
                                + "parts");
            }
            parts.add(entry[0]);
            entries.add(entry);
        }
        return List.copyOf(entries);
    }

    private static String read(final ClassLoader loader, final String name) {
        // The first copy on the class path is the one a reader gets; a second, from an older
        // porelo-wire that still carries the parts or a stale copy in a module's classes, would be
        // served without anybody seeing which.
        try {
            final Enumeration<URL> copies = loader.getResources(name);
            if (copies.hasMoreElements()) {
                final URL first = copies.nextElement();
                if (copies.hasMoreElements()) {
                    throw new IllegalStateException(
                            "The interface description is on the class path more than once: /"
                                    + name
                                    + " in "
                                    + first
                                    + " and "
                                    + copies.nextElement());
                }
            }
        } catch (final IOException ex) {
            throw new IllegalStateException("Cannot read the interface description: /" + name, ex);
        }
        try (InputStream in = loader.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException(
                        "The interface description is not on the class path: /" + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException ex) {
            throw new IllegalStateException("Cannot read the interface description: /" + name, ex);
        }
    }

    private static ClassLoader classLoader() {
        final ClassLoader loader = TasksContract.class.getClassLoader();
        return loader == null ? ClassLoader.getSystemClassLoader() : loader;
    }
}
