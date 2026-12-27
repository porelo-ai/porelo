package org.fuin.porelo.app.account;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;

/**
 * The names the repositories of the project {@value #PROJECT} have on this machine, read from its
 * record alone, and the one a further checkout would get.
 */
public final class DefaultNames {

    /** The project's name, fixed and reserved. */
    public static final String PROJECT = "default";

    /** The most characters of a repository's name. */
    private static final int LENGTH = 63;

    private final Path record;

    /**
     * Constructor.
     *
     * @param state Where this account keeps Porelo's state.
     */
    public DefaultNames(final Path state) {
        this.record = state.resolve(PROJECT).resolve("repositories.json");
    }

    /**
     * One repository as it is recorded.
     *
     * @param name Its name.
     * @param upstream Where its history comes from and approved work goes.
     * @param fields All that is recorded of it.
     */
    public record Recorded(String name, String upstream, Map<?, ?> fields) {}

    /**
     * Returns the file the repositories are recorded in.
     *
     * @return It, whether or not it is there.
     */
    public Path record() {
        return record;
    }

    /**
     * Returns the repositories recorded, in the order they were added.
     *
     * @return Those with a name and an upstream; empty before the first.
     */
    public List<Recorded> recorded() {
        if (!Files.isRegularFile(record)) {
            return List.of();
        }
        try {
            final List<Recorded> all = new ArrayList<>();
            if (Json.parse(Files.readString(record, StandardCharsets.UTF_8))
                    instanceof List<?> listed) {
                for (final Object each : listed) {
                    if (each instanceof Map<?, ?> fields
                            && fields.get("name") instanceof String name
                            && fields.get("upstream") instanceof String upstream) {
                        all.add(new Recorded(name, upstream, fields));
                    }
                }
            }
            return List.copyOf(all);
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException(
                    "the repositories of '"
                            + PROJECT
                            + "' cannot be read from "
                            + record
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
    }

    /**
     * Tells whether a recorded repository can stand in the project's file.
     *
     * @param name Its name.
     * @param upstream Its upstream.
     * @return Whether both are what the file's reader takes.
     */
    public static boolean fits(final String name, final String upstream) {
        if (!name.matches(Repository.NAME_PATTERN) || PROJECT.equals(name)) {
            return false;
        }
        try {
            Repository.refuseAsOption(upstream, "upstream");
            return !upstream.isBlank();
        } catch (ProjectException ex) {
            return false;
        }
    }

    /**
     * Tells whether a password in either address cannot be told apart, so neither may be shown.
     *
     * @param upstream The upstream.
     * @param remote The checkout's own remote.
     * @return Whether it cannot.
     */
    static boolean unclear(final String upstream, final String remote) {
        return AddressCredential.of(upstream) == AddressCredential.UNCLEAR
                || AddressCredential.of(remote) == AddressCredential.UNCLEAR;
    }

    /**
     * Returns the name a checkout has in it, or the one a start from it would add it under: its
     * directory's, spelled as a repository name, the next free one when another has it.
     *
     * @param checkout The checkout's top directory, as a start in it records it.
     * @return The name.
     * @throws UnclearAddress When the repository it is recorded as keeps an address whose password
     *     cannot be told apart.
     */
    public String nameFor(final String checkout) {
        final Set<String> names = new HashSet<>();
        final List<Recorded> all = recorded();
        for (final Recorded each : all) {
            if (!fits(each.name(), each.upstream())) {
                continue;
            }
            final boolean same =
                    RepositoryAddress.same(each.upstream(), checkout)
                            // One that passes another checkout's work on to this path is not its.
                            && (!(each.fields().get("checkout") instanceof String from)
                                    || from.isEmpty()
                                    || RepositoryAddress.same(from, checkout));
            if (unclear(
                    each.upstream(),
                    each.fields().get("remote") instanceof String remote ? remote : "")) {
                if (same) {
                    throw UnclearAddress.kept(PROJECT, each.name());
                }
                continue;
            }
            // Of two with one name the first alone is used.
            if (names.add(each.name()) && same) {
                return each.name();
            }
        }
        return unused(
                RepositoryAddress.nameOf(checkout), all.stream().map(Recorded::name).toList());
    }

    /**
     * Returns a name no repository has: the one wanted, or with the next free number.
     *
     * @param wanted The name wanted.
     * @param taken The names there are.
     * @return The name.
     */
    public static String unused(final String wanted, final Collection<String> taken) {
        String candidate = wanted;
        for (int number = 2; candidate.equals(PROJECT) || taken.contains(candidate); number++) {
            candidate = numbered(wanted, number);
        }
        return candidate;
    }

    /** A name with its number, the name cut so both fit in a repository name's length. */
    private static String numbered(final String wanted, final int number) {
        final String suffix = "-" + number;
        final String base =
                wanted.substring(0, Math.min(wanted.length(), LENGTH - suffix.length()))
                        // A cut may leave a '.' or '-' the number would follow, which no name
                        // holds.
                        .replaceAll("[.-]+$", "");
        return base + suffix;
    }
}
