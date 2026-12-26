package org.fuin.porelo.gate;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.AddressForm;
import org.fuin.porelo.core.project.BranchScheme;

/**
 * What git may be told about a source, a repository a task works on as one directory of its
 * checkout: its directory, address, branch and commit. Each comes from a client, a checkout's
 * history or what was kept, so each is judged here before a git command names it.
 */
public final class SourceInputs {

    /** Git's own options before the verb: no address can start a program as a transport. */
    static final List<String> OPTIONS = List.of("-c", "protocol.ext.allow=never");

    /** The longest directory taken, as most file systems limit a name. */
    private static final int MOST_DIRECTORY_BYTES = 255;

    /** The deepest directory a subtree is taken at. */
    private static final int MOST_COMPONENTS = 16;

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private SourceInputs() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** A value git is not told; its message says which and why, for a person. */
    public static final class NotAllowed extends GateException {

        private static final long serialVersionUID = 1L;

        NotAllowed(final String message) {
            super(message);
        }

        @Override
        public int exitCode() {
            return 64;
        }
    }

    /**
     * Returns a source's directory, one path component of its checkout.
     *
     * @param directory The directory.
     * @return It, as given.
     * @throws NotAllowed When it is empty, holds a slash, a blank at an end or a control character,
     *     begins with a dash or a dot, or is too long.
     */
    public static String directory(final String directory) {
        if (directory.isEmpty()
                || directory.startsWith("-")
                || directory.startsWith(".")
                || directory.indexOf('/') >= 0
                || directory.indexOf('\\') >= 0
                || !directory.equals(directory.strip())
                || hidden(directory)
                || directory.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        > MOST_DIRECTORY_BYTES) {
            throw new NotAllowed(
                    "'"
                            + shown(directory)
                            + "' is no directory a repository can be added as: it is one name,"
                            + " without a slash, that begins with neither a dash nor a dot");
        }
        return directory;
    }

    /**
     * Returns the directory of a subtree already in a checkout: one or several path components,
     * each as {@link #directory} takes it.
     *
     * @param prefix The directory, without a slash at its end.
     * @return It, as given.
     * @throws NotAllowed When a component is none a directory is taken as, or it is too deep.
     */
    public static String prefix(final String prefix) {
        final String[] components = prefix.split("/", -1);
        if (components.length > MOST_COMPONENTS) {
            throw new NotAllowed("'" + shown(prefix) + "' lies too deep for a subtree");
        }
        for (final String component : components) {
            directory(component);
        }
        return prefix;
    }

    /**
     * Tells whether one directory is another or lies in it, case ignored, as a file system may.
     *
     * @param one A directory {@link #prefix} takes.
     * @param other Another one.
     * @return Whether a file could be in both.
     */
    public static boolean overlap(final String one, final String other) {
        final String first = one.toLowerCase(Locale.ROOT) + "/";
        final String second = other.toLowerCase(Locale.ROOT) + "/";
        return first.startsWith(second) || second.startsWith(first);
    }

    /**
     * Returns the directories that more than one source would take, case ignored, as a file system
     * may.
     *
     * @param directories Every source's directory.
     * @return Those taken twice, in lower case.
     */
    public static Set<String> takenTwice(final List<String> directories) {
        final Set<String> seen = new HashSet<>();
        final Set<String> twice = new HashSet<>();
        for (final String each : directories) {
            final String folded = each.toLowerCase(Locale.ROOT);
            if (!seen.add(folded)) {
                twice.add(folded);
            }
        }
        return Set.copyOf(twice);
    }

    /**
     * Returns an address a source can be read from and pushed to.
     *
     * @param address An {@code https://} or {@code ssh://} address or {@code user@host:path}, or an
     *     absolute path on this machine.
     * @param local Whether a path on this machine is taken.
     * @return It, as given.
     * @throws NotAllowed When it has another form or holds a credential.
     */
    public static String address(final String address, final boolean local) {
        if (AddressForm.isRepository(address) || local && isLocal(address)) {
            return address;
        }
        final String said = AddressCredential.without(address);
        if (said == null) {
            throw new NotAllowed(
                    "the address may hold a password that cannot be told apart from the rest of it;"
                            + " correct the git remote it comes from and give the address without"
                            + " one");
        }
        throw new NotAllowed(
                "'"
                        + shown(said)
                        + "' is no address a repository can be at: an https or ssh address without a"
                        + " credential"
                        + (local ? ", or an absolute path on this machine" : ""));
    }

    /**
     * Tells whether an address is a path on this machine.
     *
     * @param address The address.
     * @return Whether it is an absolute path, without a step up and without a hidden character.
     */
    public static boolean isLocal(final String address) {
        return address.startsWith("/")
                && !hidden(address)
                && !List.of(address.split("/")).contains("..");
    }

    /**
     * Returns the full reference of a branch.
     *
     * @param branch The branch, without {@code refs/heads/}.
     * @return {@code refs/heads/<branch>}.
     * @throws NotAllowed When git takes no branch of that name.
     */
    public static String branch(final String branch) {
        if (hidden(branch) || !BranchScheme.refFormat(branch)) {
            throw new NotAllowed("'" + shown(branch) + "' is no name git takes for a branch");
        }
        return "refs/heads/" + branch;
    }

    /**
     * Returns a commit named in full.
     *
     * @param commit The commit.
     * @return It, as given.
     * @throws NotAllowed When it is not 40 or 64 lowercase hexadecimal digits.
     */
    public static String commit(final String commit) {
        if (!COMMIT.matcher(commit).matches()) {
            throw new NotAllowed("'" + shown(commit) + "' is no full commit id");
        }
        return commit;
    }

    /**
     * Returns what a git command at an address is told by its environment: the one protocol the
     * address has, so a redirect or a nested address reaches nothing else.
     *
     * @param address The address, judged by {@link #address}.
     * @return The variables.
     */
    static Map<String, String> environment(final String address) {
        final String protocol;
        if (isLocal(address)) {
            protocol = "file";
        } else {
            protocol = address.startsWith("https://") ? "https" : "ssh";
        }
        return Map.of("GIT_ALLOW_PROTOCOL", protocol, "GIT_TERMINAL_PROMPT", "0");
    }

    private static boolean hidden(final String value) {
        return value.codePoints()
                .anyMatch(
                        c ->
                                switch (Character.getType(c)) {
                                    case Character.CONTROL,
                                            Character.FORMAT,
                                            Character.SURROGATE,
                                            Character.LINE_SEPARATOR,
                                            Character.PARAGRAPH_SEPARATOR ->
                                            true;
                                    default -> false;
                                });
    }

    /**
     * Returns a value as words may show it, since they reach a terminal.
     *
     * @param value A directory, an address or a name nobody judged.
     * @return It, without what a terminal would act on.
     */
    public static String shown(final String value) {
        final String plain = value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]", "?");
        return plain.length() > 200 ? plain.substring(0, 200) + "..." : plain;
    }

    /**
     * Returns a value as one word of a command a person types: a name may hold a quote.
     *
     * @param value The value.
     * @return It, in single quotes, without control characters.
     */
    public static String word(final String value) {
        return "'" + shown(value).replace("'", "'\"'\"'") + "'";
    }
}
