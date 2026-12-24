package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Names somebody granted to a task while it was running.
 *
 * <p>A project declares what its tasks may reach before they start. This is the other thing: an
 * agent an hour into a run needs a host nobody thought of, and somebody decides that this run may
 * have it. The grant belongs to the run - it is not in the project file, and the next task will ask
 * again - which is why it lives in the task's own directory and dies with it.
 *
 * <p>Changes to grants, withdrawals and their sequence are ordered by {@link #LOCK}, held by the
 * caller in the task's existing state directory, together with the firewall and address records.
 *
 * <p>This file only says which names are <em>allowed to resolve and be reached</em>. Making that
 * true is two other things: a line in the resolver's servers file, and the clearance watcher
 * letting the first connection through instead of asking about it.
 */
public final class GrantedNames {

    /** Name of the file in a task's state directory. */
    public static final String FILE = "granted";

    /** Lock shared by the daemon and watcher in the task's state directory. */
    public static final String LOCK = "egress-grants.lock";

    /** Per-task ordering of withdrawals and questions, independent of the wall clock. */
    public static final String SEQUENCE = "granted-sequence";

    /** Withdrawal records in the task state, kept with the sequence on resume. */
    public static final String WITHDRAWALS = "granted-withdrawals";

    private record Withdrawal(String name, long sequence) {}

    private GrantedNames() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Records that a name was granted to this run.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param name Host name, as it was granted.
     * @throws IOException If it cannot be written. Never swallowed: a grant nobody wrote down is a
     *     host the watcher will still ask about, which reads as the grant having been ignored.
     */
    public static void add(Path stateDirectory, String name) throws IOException {
        Files.writeString(
                stateDirectory.resolve(FILE),
                name.strip() + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /**
     * Takes a name back out of the grants.
     *
     * <p>Exact, never by suffix: {@link #covers} lets a grant for {@code example.com} answer for
     * {@code api.example.com}, but removing the parent must not silently remove a child somebody
     * granted separately and still means.
     *
     * <p>The file is rewritten because a grant still in it is one the watcher honors, and replaced
     * whole, so a crash leaves the grants as they were or as they are meant to be, never none.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param name Host name to withdraw.
     * @return {@code true} if it was there.
     * @throws IOException If the file cannot be rewritten.
     */
    public static boolean remove(Path stateDirectory, String name) throws IOException {
        final Path file = stateDirectory.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        final String wanted = name.strip();
        final List<String> kept = new java.util.ArrayList<>();
        boolean found = false;
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.strip().equals(wanted)) {
                found = true;
            } else if (!line.isBlank()) {
                kept.add(line.strip());
            }
        }
        if (found) {
            replace(
                    file,
                    kept.isEmpty()
                            ? ""
                            : String.join(System.lineSeparator(), kept) + System.lineSeparator());
        }
        return found;
    }

    /**
     * Returns the names granted to this run, in the order they were granted.
     *
     * @param stateDirectory Where the task keeps its files.
     * @return The names, without duplicates, empty when nothing was granted.
     */
    public static List<String> all(Path stateDirectory) {
        final Path file = stateDirectory.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            final Set<String> names = new LinkedHashSet<>();
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final String name = line.strip();
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
            return List.copyOf(names);
        } catch (IOException ex) {
            // An unreadable file costs the grants, and the watcher goes back to asking - which is
            // the safe direction to fail in.
            return List.of();
        }
    }

    /**
     * Tells whether a name is covered by the grants a task has.
     *
     * <p>A grant covers what is under it, because that is what the resolver does with it: dnsmasq
     * matches {@code server=/example.com/} for {@code cdn.example.com} too. A rule here that was
     * stricter than the resolver's would leave a name resolving and then blocked, which is the one
     * combination the whole design exists to avoid.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param name Name to check, as the resolver logged it.
     * @return {@code true} when a grant covers it.
     */
    public static boolean covers(Path stateDirectory, String name) {
        return all(stateDirectory).stream().anyMatch(grant -> coveredBy(grant).test(name));
    }

    /**
     * Matches a grant itself and its subdomains, using the resolver's suffix rule.
     *
     * @param grant The granted name.
     * @return The name predicate.
     */
    public static java.util.function.Predicate<String> coveredBy(String grant) {
        final String covering = plain(grant);
        return name -> {
            final String wanted = plain(name);
            return wanted.equals(covering) || wanted.endsWith("." + covering);
        };
    }

    /**
     * Matches a name that any of the grants covers, using the resolver's suffix rule.
     *
     * @param grants The granted names.
     * @return The name predicate; it matches nothing when there are no grants.
     */
    public static java.util.function.Predicate<String> coveredByAny(
            java.util.Collection<String> grants) {
        final List<java.util.function.Predicate<String>> each =
                grants.stream().map(GrantedNames::coveredBy).toList();
        return name -> each.stream().anyMatch(covering -> covering.test(name));
    }

    /**
     * Reads the task's sequence while the caller holds {@link #LOCK}.
     *
     * @param stateDirectory The task's existing state directory.
     * @return Zero before any withdrawal, otherwise its last sequence.
     * @throws IOException The counter is unreadable or invalid.
     */
    public static long sequence(Path stateDirectory) throws IOException {
        try {
            final long value =
                    Long.parseLong(Files.readString(stateDirectory.resolve(SEQUENCE)).strip());
            if (value < 0) {
                throw new IOException("negative grant sequence");
            }
            return value;
        } catch (java.nio.file.NoSuchFileException ex) {
            return 0;
        } catch (NumberFormatException ex) {
            throw new IOException("invalid grant sequence", ex);
        }
    }

    /**
     * Records an actual withdrawal before removing its grant, under {@link #LOCK}.
     *
     * @param stateDirectory The task's existing state directory.
     * @param name The grant whose addresses have been withdrawn.
     * @throws IOException The sequence or record could not be written.
     */
    public static void withdraw(Path stateDirectory, String name) throws IOException {
        final long next = Math.incrementExact(sequence(stateDirectory));
        replace(stateDirectory.resolve(SEQUENCE), Long.toString(next) + "\n");
        final List<Withdrawal> withdrawals = new java.util.ArrayList<>(withdrawals(stateDirectory));
        withdrawals.removeIf(withdrawal -> plain(withdrawal.name()).equals(plain(name)));
        withdrawals.add(new Withdrawal(name.strip(), next));
        writeWithdrawals(stateDirectory, withdrawals);
    }

    /**
     * Clears an earlier withdrawal of this exact name after widening, under {@link #LOCK}.
     *
     * <p>A record of a parent stays when only a subdomain is widened again; {@link #withdrawnAfter}
     * answers no for a name a grant without a withdrawal record covers, which the widened subdomain
     * is.
     *
     * @param stateDirectory The task's existing state directory.
     * @param name The grant just widened.
     * @throws IOException Reading or rewriting the records failed.
     */
    public static void supersede(Path stateDirectory, String name) throws IOException {
        final List<Withdrawal> withdrawals = new java.util.ArrayList<>(withdrawals(stateDirectory));
        if (withdrawals.removeIf(withdrawal -> plain(withdrawal.name()).equals(plain(name)))) {
            writeWithdrawals(stateDirectory, withdrawals);
        }
    }

    /**
     * Tells whether a withdrawal covering a name came after a question raised at a sequence, under
     * {@link #LOCK}.
     *
     * <p>A name a grant still covers was not withdrawn, whatever a withdrawal of its parent says:
     * withdrawing {@code example.com} leaves {@code api.example.com} granted when it was granted on
     * its own. A grant that has a withdrawal record of its own is not counted; it is one whose
     * withdrawal stopped between the record and its removal, and the next question asks again.
     *
     * @param stateDirectory The task's existing state directory.
     * @param name The question's name.
     * @param raised The sequence read before asking.
     * @return Whether an unsuperseded withdrawal came after the question and no remaining grant
     *     covers the name.
     * @throws IOException The records are unreadable or invalid.
     */
    public static boolean withdrawnAfter(Path stateDirectory, String name, long raised)
            throws IOException {
        final List<Withdrawal> withdrawals = withdrawals(stateDirectory);
        final boolean after =
                withdrawals.stream()
                        .anyMatch(
                                withdrawal ->
                                        withdrawal.sequence() > raised
                                                && coveredBy(withdrawal.name()).test(name));
        if (!after) {
            return false;
        }
        final Set<String> recorded = new java.util.HashSet<>();
        for (final Withdrawal withdrawal : withdrawals) {
            recorded.add(plain(withdrawal.name()));
        }
        final List<String> remaining =
                all(stateDirectory).stream()
                        .filter(grant -> !recorded.contains(plain(grant)))
                        .toList();
        return !coveredByAny(remaining).test(name);
    }

    /**
     * Returns the names whose last change is a withdrawal, which no later widening superseded.
     *
     * <p>Read without {@link #LOCK}: the records are replaced whole. A name that is both here and
     * among {@link #all} is withdrawn, since a withdrawal is recorded before its grant is removed.
     *
     * @param stateDirectory The task's state directory.
     * @return The names, empty when nothing was withdrawn.
     * @throws IOException The records are unreadable or invalid.
     */
    public static List<String> withdrawn(Path stateDirectory) throws IOException {
        return withdrawals(stateDirectory).stream().map(Withdrawal::name).toList();
    }

    /** The one form names are compared in: in lower case, and without a last dot. */
    private static String plain(String name) {
        final String lower = name.strip().toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
    }

    private static List<Withdrawal> withdrawals(Path stateDirectory) throws IOException {
        final List<String> lines;
        try {
            lines = Files.readAllLines(stateDirectory.resolve(WITHDRAWALS), StandardCharsets.UTF_8);
        } catch (java.nio.file.NoSuchFileException ex) {
            return List.of();
        }
        final List<Withdrawal> withdrawals = new java.util.ArrayList<>();
        for (final String line : lines) {
            final String[] pair = line.split("\t", -1);
            if (pair.length != 2 || pair[0].isBlank()) {
                throw new IOException("invalid grant withdrawal record");
            }
            try {
                final long sequence = Long.parseLong(pair[1]);
                if (sequence <= 0) {
                    throw new IOException("invalid grant withdrawal sequence");
                }
                withdrawals.add(new Withdrawal(pair[0], sequence));
            } catch (NumberFormatException ex) {
                throw new IOException("invalid grant withdrawal sequence", ex);
            }
        }
        return withdrawals;
    }

    private static void writeWithdrawals(Path stateDirectory, List<Withdrawal> withdrawals)
            throws IOException {
        final StringBuilder content = new StringBuilder();
        for (final Withdrawal withdrawal : withdrawals) {
            content.append(withdrawal.name())
                    .append('\t')
                    .append(withdrawal.sequence())
                    .append('\n');
        }
        replace(stateDirectory.resolve(WITHDRAWALS), content.toString());
    }

    /**
     * Replaces a file whole through a sibling and an atomic move: a crash leaves the old content or
     * the new one, never an emptied file.
     *
     * @param file The file to replace.
     * @param content Its new content.
     * @throws IOException Writing or moving failed.
     */
    static void replace(Path file, String content) throws IOException {
        final Path pending = file.resolveSibling(file.getFileName() + ".new");
        Files.writeString(pending, content, StandardCharsets.UTF_8);
        Files.move(
                pending,
                file,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
