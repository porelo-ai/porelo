package org.fuin.porelo.app.model;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.ForgeReadKeys;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.forge.AdapterForgeDirectory;
import org.fuin.porelo.organization.forge.AdapterForgeReadKeys;
import org.fuin.porelo.organization.forge.ForgeAdapter;
import org.fuin.porelo.organization.forge.InstalledForgeAdapter;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The central forge's directory and a host's read keys, asked through the forge adapter installed
 * on this machine that covers the forge's address: found as a repository's address finds its
 * instance, never by the forge's name.
 *
 * <p>A forge no installed adapter covers is asked of nothing: a directory answers "no answer" and a
 * read key refuses and says so, never a silent success.
 */
public final class ForgeServices {

    /** How long one adapter may take to describe itself while the one for an address is sought. */
    private static final Duration DESCRIBE_WAIT = Duration.ofSeconds(10);

    private ForgeServices() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses a forge's address that is not an https one, or plain http to this machine alone, or
     * that carries credentials, a query or a fragment: a token is lent only to a forge reached
     * safely.
     *
     * @param forge The forge's address.
     * @throws IllegalArgumentException When it is none a token may go to.
     */
    public static void requireSecure(final URI forge) {
        final String host = forge.getHost();
        final String scheme = forge.getScheme();
        final boolean secure =
                "https".equals(scheme)
                        || "http".equals(scheme)
                                && ("127.0.0.1".equals(host) || "[::1]".equals(host));
        if (!secure
                || host == null
                || forge.getRawUserInfo() != null
                || forge.getRawQuery() != null
                || forge.getRawFragment() != null) {
            throw new IllegalArgumentException(
                    "'"
                            + RegistryText.printable(forge.toString())
                            + "' is not an https address of a forge (plain http only to"
                            + " 127.0.0.1 or [::1])");
        }
    }

    /** The adapter that covers a forge, and the instance's address it names. */
    private record Covering(ForgeAdapter adapter, String api) {}

    /**
     * Returns the directory of the forge an organization's address names.
     *
     * @param context The machine.
     * @param origin The organization's address.
     * @param token The token ownership and reach are asked with, or {@code null} for none.
     * @return The directory.
     */
    public static ForgeDirectory directory(
            final PoreloContext context, final ForgeAddress origin, final @Nullable String token) {
        requireSecure(origin.forge());
        final Optional<Covering> covering = covering(context, origin.url());
        return covering.<ForgeDirectory>map(
                        each -> new AdapterForgeDirectory(each.adapter(), each.api(), token))
                .orElseGet(
                        () ->
                                new AdapterForgeDirectory(
                                        new MissingForgeAdapter(origin.forge()),
                                        origin.forge().toString(),
                                        token));
    }

    /**
     * Returns the read keys of the repository an ssh address names.
     *
     * @param context The machine.
     * @param address The repository's ssh address.
     * @param token The token, lent to the adapter for each call.
     * @return The read keys.
     * @throws IllegalArgumentException When the address is no repository's.
     * @throws Refused {@code cannot-say} when no installed adapter covers the forge.
     */
    public static ForgeReadKeys readKeys(
            final PoreloContext context, final String address, final String token) {
        final URI forge = ForgeAddress.of(address).forge();
        requireSecure(forge);
        return AdapterForgeReadKeys.ofAddress(required(context, forge, address), address, token);
    }

    /**
     * Returns the read keys of one repository named by its owner and name.
     *
     * @param context The machine.
     * @param forge The forge's address.
     * @param owner The repository's owner.
     * @param name The repository's name, without {@code .git}.
     * @param token The token, lent to the adapter for each call.
     * @return The read keys.
     * @throws IllegalArgumentException When a name is none a forge takes.
     * @throws Refused {@code cannot-say} when no installed adapter covers the forge.
     */
    public static ForgeReadKeys readKeys(
            final PoreloContext context,
            final URI forge,
            final String owner,
            final String name,
            final String token) {
        requireSecure(forge);
        return AdapterForgeReadKeys.of(
                required(context, forge, forge + "/" + owner + "/" + name),
                forge,
                owner,
                name,
                token);
    }

    /**
     * Tells whether an installed forge adapter covers a repository's address.
     *
     * @param context The machine.
     * @param repository The repository's address.
     * @return Whether one does; {@code false} as well where the adapters cannot be listed.
     */
    static boolean covers(final PoreloContext context, final String repository) {
        try {
            return covering(context, repository).isPresent();
        } catch (final Refused ex) {
            return false;
        }
    }

    private static ForgeAdapter required(
            final PoreloContext context, final URI forge, final String repository) {
        return covering(context, repository)
                .map(Covering::adapter)
                .orElseThrow(
                        () ->
                                new Refused(
                                        Refused.CANNOT_SAY,
                                        "no installed forge adapter covers " + forge.getHost(),
                                        null));
    }

    /**
     * Finds the adapter whose address forms cover the repository itself, as a project file's
     * repository finds its instance. An adapter that covers it more specifically than another but
     * serves no directory is a refusal, never a reason to lend the token to the other.
     */
    private static Optional<Covering> covering(
            final PoreloContext context, final String repository) {
        final ForgeAdapters adapters = ForgeAdapters.of(context);
        final List<org.fuin.porelo.wire.adapter.AdapterDescription> described;
        try {
            described =
                    adapters.described(DESCRIBE_WAIT).stream()
                            .filter(
                                    each ->
                                            !each.builtIn()
                                                    && each.servesForge()
                                                    && each.description() != null)
                            .map(each -> java.util.Objects.requireNonNull(each.description()))
                            .toList();
        } catch (BuildReaderException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the installed forge adapters could not be listed: " + ex.getMessage(),
                    null);
        }
        final AddressInstance.Found found = AddressInstance.of(hosting(described), repository);
        if (!found.found()) {
            return Optional.empty();
        }
        final String name = java.util.Objects.requireNonNull(found.adapter());
        final String api = java.util.Objects.requireNonNull(found.address());
        final boolean serves =
                described.stream()
                        .anyMatch(
                                each ->
                                        each.adapter().equals(name)
                                                && each.service("directory").isPresent());
        if (!serves) {
            return Optional.empty();
        }
        final Path sockets = context.paths().xdg().runtime().resolve("porelo");
        try {
            Directories.create(sockets);
            return Optional.of(
                    new Covering(
                            new InstalledForgeAdapter(
                                    adapters.catalog(),
                                    name,
                                    sockets,
                                    context.limits(),
                                    each -> covers(each, repository, name, api)),
                            api));
        } catch (BuildReaderException | IOException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the socket directory " + sockets + " cannot be made: " + ex.getMessage(),
                    null);
        }
    }

    /** Each adapter's git address forms, as AddressInstance reads them. */
    private static List<AddressInstance.Hosting> hosting(
            final List<org.fuin.porelo.wire.adapter.AdapterDescription> described) {
        return described.stream()
                .map(each -> new AddressInstance.Hosting(each.adapter(), each.gitAddresses()))
                .toList();
    }

    /** Whether the describe the adapter gave at its start still covers the repository as chosen. */
    private static boolean covers(
            final org.fuin.porelo.wire.adapter.AdapterDescription description,
            final String repository,
            final String name,
            final String api) {
        final AddressInstance.Found again =
                AddressInstance.of(hosting(List.of(description)), repository);
        return again.found() && name.equals(again.adapter()) && api.equals(again.address());
    }

    /** What stands for the adapter of a forge none covers: every question fails at once. */
    private record MissingForgeAdapter(URI forge) implements ForgeAdapter {

        @Override
        public <T> T directory(final Function<InstalledDirectoryReader, T> ask) {
            throw missing();
        }

        @Override
        public <T> T review(final Function<InstalledReviewReader, T> ask) {
            throw missing();
        }

        @Override
        public <T> T admin(final Function<InstalledAdminWriter, T> ask) {
            throw missing();
        }

        private BuildReaderException missing() {
            return new BuildReaderException("no installed forge adapter covers " + forge.getHost());
        }
    }
}
