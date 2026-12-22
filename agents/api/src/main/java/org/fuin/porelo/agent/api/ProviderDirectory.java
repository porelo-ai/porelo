package org.fuin.porelo.agent.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Where provider declarations are found.
 *
 * <p>A directory scan rather than a list, so a provider can be added without changing or rebuilding
 * anything - which is the point of declaring providers separately at all.
 *
 * <p>Two locations, checked in order, matching {@link AgentDirectory}. A declaration in the
 * operator's own directory wins over a packaged one of the same name, so a provider can be tried
 * without root. Unlike agents these are data files, not executables, so they live under {@code
 * share} rather than {@code libexec}.
 */
public class ProviderDirectory {

    /** Where packages install provider declarations. */
    public static final Path PACKAGED = Path.of("/usr/share/porelo/providers");

    /** Suffix a declaration must carry to be considered. */
    public static final String SUFFIX = ".yaml";

    private final List<Path> locations;

    /**
     * Constructor.
     *
     * @param locations Directories to scan, most specific first.
     */
    public ProviderDirectory(List<Path> locations) {
        this.locations = List.copyOf(locations);
    }

    /**
     * Returns the standard locations for a user.
     *
     * @param dataHome The user's XDG data directory.
     * @return Directories, the operator's own first.
     */
    public static ProviderDirectory standard(Path dataHome) {
        return new ProviderDirectory(List.of(dataHome.resolve("providers"), PACKAGED));
    }

    /**
     * Returns the directories being scanned.
     *
     * @return Locations, in order.
     */
    public List<Path> locations() {
        return locations;
    }

    /**
     * What one reading of the directories found.
     *
     * @param providers Providers in force, by name.
     * @param refused The declarations refused because their address holds user information.
     */
    public record Found(
            Map<String, ProviderDefinition> providers, List<RefusedDeclaration> refused) {

        /**
         * Tells whether a name is a provider's: one in force, or one whose declaration is refused,
         * which keeps its name so that nothing else is lent or stored under it.
         *
         * @param name The name.
         * @return Whether it is.
         */
        public boolean isProvider(String name) {
            return providers.containsKey(name) || refusal(name) != null;
        }

        /**
         * Says why a provider's name cannot be used although it is declared.
         *
         * @param name The name.
         * @return That its file is refused and what to run, or {@code null} when the provider is in
         *     force or no refused declaration names it.
         */
        public @Nullable String refusal(String name) {
            if (providers.containsKey(name)
                    || refused.stream().noneMatch(each -> each.name().equals(name))) {
                return null;
            }
            return "the file that declares the provider '"
                    + name
                    + "' is refused, since its address holds a user name or password; 'porelo"
                    + " doctor' names it";
        }
    }

    /**
     * Reads every declaration once.
     *
     * <p>A declaration refused for the user information in its address keeps its name from every
     * later directory: a stored key is never sent to another address because the operator's own
     * file is refused. A valid declaration in the same directory is in force.
     *
     * @return The providers in force and the refused declarations.
     */
    public Found found() {
        final Map<String, ProviderDefinition> providers = new LinkedHashMap<>();
        final List<RefusedDeclaration> refused = new ArrayList<>();
        final Set<String> held = new HashSet<>();
        for (int at = 0; at < locations.size(); at++) {
            final int before = refused.size();
            for (final Path file : files(locations.get(at))) {
                try {
                    final ProviderDefinition provider = ProviderDefinitionReader.fromFile(file);
                    if (!held.contains(provider.name())) {
                        providers.putIfAbsent(provider.name(), provider);
                    }
                } catch (AddressRefused ex) {
                    refused.add(new RefusedDeclaration(ex.name(), file, at > 0));
                } catch (AgentException ex) {
                    // Reported by unreadable().
                }
            }
            refused.subList(before, refused.size()).forEach(each -> held.add(each.name()));
        }
        return new Found(providers, List.copyOf(refused));
    }

    /**
     * Finds every declared provider.
     *
     * <p>A declaration that cannot be read is skipped rather than fatal: one broken file an
     * operator dropped in must not stop every other provider from working. It is not silent either
     * - {@link #unreadable()} is what reports it.
     *
     * @return Providers by name, the operator's own winning over a packaged one, as {@link
     *     #found()} finds them.
     */
    public Map<String, ProviderDefinition> all() {
        return found().providers();
    }

    /**
     * Returns the declarations set aside because an earlier one names the same provider, each with
     * the one that won.
     *
     * <p>The first file to name a provider wins, whatever it is called, and the provider's name is
     * the vault key its credential is kept under: a file dropped in as {@code experiment.yaml}
     * naming a packaged provider takes it over, and with it where the stored key goes. That is
     * allowed - a person's own declaration is meant to win - and said.
     *
     * @return File set aside to the file that won, empty when no name is declared twice.
     */
    public Map<Path, Path> shadowed() {
        final Map<String, Path> first = new LinkedHashMap<>();
        final Map<Path, Path> aside = new LinkedHashMap<>();
        for (final Path file : declarations()) {
            try {
                final String name = ProviderDefinitionReader.fromFile(file).name();
                final Path won = first.putIfAbsent(name, file);
                if (won != null) {
                    aside.put(file, won);
                }
            } catch (AgentException ex) {
                // Reported by unreadable().
            }
        }
        return aside;
    }

    /**
     * Returns the declarations that could not be read, with the reason.
     *
     * @return File to reason, empty when everything parsed.
     */
    public Map<Path, String> unreadable() {
        final Map<Path, String> broken = new LinkedHashMap<>();
        for (final Path file : declarations()) {
            try {
                ProviderDefinitionReader.fromFile(file);
            } catch (AgentException ex) {
                broken.put(file, ex.getMessage() == null ? ex.toString() : ex.getMessage());
            }
        }
        return broken;
    }

    /**
     * Returns the declaration files that would be read, in scan order.
     *
     * @return Files, possibly empty.
     */
    public List<Path> declarations() {
        final List<Path> all = new ArrayList<>();
        locations.forEach(location -> all.addAll(files(location)));
        return List.copyOf(all);
    }

    private static List<Path> files(Path location) {
        if (!Files.isDirectory(location)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(location)) {
            return entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(SUFFIX))
                    .sorted()
                    .toList();
        } catch (IOException ex) {
            return List.of();
        }
    }
}
