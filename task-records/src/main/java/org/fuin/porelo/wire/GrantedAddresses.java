package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Which address a task was let through to, and the name it was reached by.
 *
 * <p><strong>Written at the one moment both are known.</strong> The clearance watcher sees a
 * blocked packet, looks the address up to a name, and lets it through; from then on the firewall
 * holds an address and nothing holds the pair. Taking a grant back needs it - a name has to become
 * the addresses to remove - and re-resolving the name later was rejected for a specific reason: a
 * CDN, GeoDNS or plain round-robin answers Porelo and the container differently, and the addresses
 * that differ are precisely the ones a withdrawal would leave open.
 *
 * <p>Kept beside the granted names in the task's own state directory. Writes and removals share
 * {@link GrantedNames#LOCK} with grant changes and firewall writes. A successful withdrawal removes
 * its covered records so they describe only addresses that may still be allowed.
 */
public final class GrantedAddresses {

    /** Name of the file in a task's state directory. */
    public static final String FILE = "granted-addresses";

    private GrantedAddresses() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Records that a name was reached at an address.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param name Host name the grant was made for.
     * @param address Address the container was answered with.
     * @throws IOException If it cannot be written.
     */
    public static void add(Path stateDirectory, String name, String address) throws IOException {
        Files.writeString(
                stateDirectory.resolve(FILE),
                name.strip() + "\t" + address.strip() + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /**
     * Returns every address recorded for one name.
     *
     * @param stateDirectory Where the task keeps its files.
     * @param name Host name.
     * @return Addresses, without duplicates, in the order they were recorded.
     */
    public static List<String> forName(Path stateDirectory, String name) {
        final String wanted = name.strip();
        final Set<String> found = new LinkedHashSet<>();
        for (final String[] pair : all(stateDirectory)) {
            if (pair[0].equals(wanted)) {
                found.add(pair[1]);
            }
        }
        return List.copyOf(found);
    }

    /**
     * Returns the addresses a withdrawal of a grant takes out of the firewall: those recorded under
     * the grant or any of its subdomains, except an address also recorded under a name a remaining
     * grant covers, which stays reachable under that grant.
     *
     * @param stateDirectory The task's state directory.
     * @param grant The withdrawn grant.
     * @param remaining The grants that stay; a granted subdomain of the withdrawn one among them.
     * @return Distinct addresses in their recorded order.
     */
    public static List<String> forCovered(
            Path stateDirectory, String grant, Collection<String> remaining) {
        final List<String[]> pairs = all(stateDirectory);
        final Predicate<String> kept = GrantedNames.coveredByAny(remaining);
        final Set<String> stillGranted = new HashSet<>();
        for (final String[] pair : pairs) {
            if (kept.test(pair[0])) {
                stillGranted.add(pair[1]);
            }
        }
        final Predicate<String> withdrawn = GrantedNames.coveredBy(grant);
        final Set<String> found = new LinkedHashSet<>();
        for (final String[] pair : pairs) {
            if (withdrawn.test(pair[0]) && !stillGranted.contains(pair[1])) {
                found.add(pair[1]);
            }
        }
        return List.copyOf(found);
    }

    /**
     * Removes the records of the grant and its subdomains once their addresses are out of the
     * firewall, under {@link GrantedNames#LOCK}; a record of a name a remaining grant covers stays.
     *
     * <p>Replaced whole: a crash leaves the records as they were or as they are meant to be, never
     * none, since a record lost is an address no withdrawal takes out.
     *
     * @param stateDirectory The task's state directory.
     * @param grant The withdrawn grant.
     * @param remaining The grants that stay.
     * @throws IOException The records could not be rewritten.
     */
    public static void removeCovered(
            Path stateDirectory, String grant, Collection<String> remaining) throws IOException {
        final Path file = stateDirectory.resolve(FILE);
        if (!Files.exists(file)) {
            return;
        }
        final Predicate<String> withdrawn = GrantedNames.coveredBy(grant);
        final Predicate<String> kept = GrantedNames.coveredByAny(remaining);
        final StringBuilder content = new StringBuilder();
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            final String name = line.split("\t", 2)[0];
            if (!withdrawn.test(name) || kept.test(name)) {
                content.append(line).append(System.lineSeparator());
            }
        }
        GrantedNames.replace(file, content.toString());
    }

    /**
     * Returns every recorded pair.
     *
     * @param stateDirectory Where the task keeps its files.
     * @return Name and address per entry, empty when nothing was recorded.
     */
    public static List<String[]> all(Path stateDirectory) {
        final Path file = stateDirectory.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        final List<String[]> pairs = new ArrayList<>();
        try {
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final String[] parts = line.split("\t", 2);
                if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                    pairs.add(new String[] {parts[0].strip(), parts[1].strip()});
                }
            }
        } catch (IOException ex) {
            // An unreadable record costs a withdrawal its addresses, and the withdrawal says so.
            // Failing the whole call would leave the name resolving as well, which is worse.
            return List.of();
        }
        return List.copyOf(pairs);
    }
}
