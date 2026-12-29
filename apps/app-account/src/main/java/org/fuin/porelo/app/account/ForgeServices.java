package org.fuin.porelo.app.account;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.process.AdapterCalls;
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

    /** A directory's nonsecret question and the credential entry its configuration names. */
    public record DirectoryQuestion(String identity, String credential) {}

    /**
     * Names a configured directory from the installed adapters' descriptions and the readable
     * credential registry. It does not open the vault, and asks an adapter for nothing but its
     * description. Unknown routing disables sharing.
     *
     * @param context The machine.
     * @param organization The settings already read.
     * @return The question, when every input can be named without a secret.
     */
    public static Optional<DirectoryQuestion> question(
            AccountContext context, OrganizationForge organization) {
        final String adapter = organization.adapter();
        if (adapter == null) return Optional.empty();
        // Asked here though no lock is held yet: in a command of its own nobody has asked before,
        // and the check needs the same answers, which this process keeps.
        final List<ForgeAdapters.Described> installed =
                ForgeAdapters.of(context).described(DESCRIBE_WAIT);
        final org.fuin.porelo.wire.adapter.AdapterDescription description =
                OrganizationForge.described(installed).stream()
                        .filter(each -> each.adapter().equals(adapter))
                        .findFirst()
                        .orElse(null);
        if (description == null || description.service("directory").isEmpty())
            return Optional.empty();
        final AddressInstance.Found found =
                AddressInstance.of(
                        OrganizationForge.hosting(List.of(description)), organization.repository());
        final String api = found.address();
        if (api == null || found.ambiguous()) return Optional.empty();
        final CredentialRegistry registry = context.credentialRegistry();
        final NeedCredentials needs =
                new NeedCredentials(context, () -> registry, () -> installed)
                        .forOrganization(organization);
        final ForgeAddress origin = organization.address();
        final String url = origin.url().replaceAll("/+$", "");
        final String https =
                origin.forge()
                        + "/"
                        + origin.organization()
                        + "/"
                        + url.substring(url.lastIndexOf('/') + 1);
        final var token = needs.git(https, "fetch");
        // As the fetch itself asks: a use that cannot name its function.
        final var fetch = needs.git(organization.repository(), null);
        final String entry = token == null ? OrganizationAccess.NO_ENTRY : token.id();
        return Optional.of(
                new DirectoryQuestion(
                        org.fuin.porelo.contracts.base.Json.write(
                                // Lists, for one order in every process: they compare a digest.
                                List.of(
                                        organization.repository(),
                                        adapter,
                                        api,
                                        named(token),
                                        named(fetch))),
                        entry));
    }

    /** A record without its secret, so one declared again under the same id is another. */
    private static List<String> named(
            final org.fuin.porelo.core.credential.@Nullable Credential credential) {
        return credential == null
                ? List.of()
                : List.of(
                        credential.id(),
                        credential.kind(),
                        String.valueOf(credential.source()),
                        String.valueOf(credential.location()),
                        String.valueOf(credential.account()));
    }

    /**
     * Returns the directory of the forge an organization's address names.
     *
     * @param context The machine.
     * @param organization The organization, whose forge its named adapter serves, or {@code null}.
     * @param origin The organization's address.
     * @param token The token ownership and reach are asked with, or {@code null} for none.
     * @return The directory.
     * @throws Refused When several adapters fit the organization's forge and none is named, or the
     *     one named cannot serve it.
     */
    public static ForgeDirectory directory(
            final AccountContext context,
            final @Nullable OrganizationForge organization,
            final ForgeAddress origin,
            final @Nullable String token) {
        requireSecure(origin.forge());
        final Optional<Covering> covering = covering(context, organization, origin.url());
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
     * Returns the read keys of the organization's repository, which an ssh address names.
     *
     * @param context The machine.
     * @param organization The organization.
     * @param token The token, lent to the adapter for each call.
     * @return The read keys.
     * @throws IllegalArgumentException When the address is no repository's.
     * @throws Refused {@code cannot-say} when no installed adapter covers the forge.
     */
    public static ForgeReadKeys readKeys(
            final AccountContext context,
            final OrganizationForge organization,
            final String token) {
        final String address = organization.repository();
        final URI forge = organization.address().forge();
        requireSecure(forge);
        return AdapterForgeReadKeys.ofAddress(
                required(context, organization, forge, address), address, token);
    }

    /**
     * Returns the read keys of one repository named by its owner and name.
     *
     * @param context The machine.
     * @param organization The organization, whose forge its named adapter serves.
     * @param forge The forge's address.
     * @param owner The repository's owner.
     * @param name The repository's name, without {@code .git}.
     * @param token The token, lent to the adapter for each call.
     * @return The read keys.
     * @throws IllegalArgumentException When a name is none a forge takes.
     * @throws Refused {@code cannot-say} when no installed adapter covers the forge.
     */
    public static ForgeReadKeys readKeys(
            final AccountContext context,
            final OrganizationForge organization,
            final URI forge,
            final String owner,
            final String name,
            final String token) {
        requireSecure(forge);
        return AdapterForgeReadKeys.of(
                required(context, organization, forge, forge + "/" + owner + "/" + name),
                forge,
                owner,
                name,
                token);
    }

    /**
     * Tells whether an installed forge adapter covers a repository's address: at the organization's
     * forge the one its settings name.
     *
     * @param context The machine.
     * @param repository The repository's address.
     * @return Whether one does; {@code false} as well where the adapters cannot be listed.
     */
    public static boolean covers(final AccountContext context, final String repository) {
        try {
            return covering(context, OrganizationForge.here(context), repository).isPresent();
        } catch (final Refused ex) {
            org.fuin.porelo.core.process.CalledOff.passOn(ex);
            return false;
        }
    }

    /**
     * The directory service of each installed forge adapter at an instance a credential names, from
     * one reading of what is installed.
     */
    public static final class Installed {

        private final AccountContext context;

        private final ForgeAdapters adapters;

        private final @Nullable OrganizationForge organization;

        private final List<ForgeAdapters.Described> every;

        private final List<ForgeAdapters.Described> described;

        private Installed(
                final AccountContext context,
                final ForgeAdapters adapters,
                final @Nullable OrganizationForge organization,
                final List<ForgeAdapters.Described> every) {
            this.context = context;
            this.organization = organization;
            this.adapters = adapters;
            this.every = List.copyOf(every);
            this.described =
                    every.stream().filter(each -> !each.builtIn() && each.servesForge()).toList();
        }

        /**
         * Returns the installed forge adapters, a refused one among them.
         *
         * @return Them, without Porelo's own.
         */
        public List<ForgeAdapters.Described> adapters() {
            return described;
        }

        /**
         * Tells whether an adapter is on this machine, whatever it serves: Porelo's own ones are.
         *
         * @param adapter The adapter's name.
         * @return Whether it is.
         */
        public boolean present(final String adapter) {
            return every.stream().anyMatch(each -> each.name().equals(adapter));
        }

        /**
         * Finds credentials by this one reading of what is installed, so that nothing is described
         * again for it.
         *
         * @param registry The declared credentials.
         * @return What finds and reads them.
         */
        public NeedCredentials needs(final CredentialRegistry registry) {
            return new NeedCredentials(context, () -> registry, () -> every)
                    .forOrganization(organization);
        }

        /**
         * Tells whether an adapter is the one to ask at an instance: no other covers it more
         * specifically. The credential names the adapter, so one that covers it equally is no
         * reason to refuse. At the organization's forge it is the one the settings name.
         *
         * @param adapter The adapter's name.
         * @param instance The instance's address.
         * @return Whether a token for the instance may go to it.
         */
        public boolean covers(final String adapter, final String instance) {
            final String named = OrganizationForge.adapterAt(organization, instance);
            if (named != null && !named.equals(adapter)) {
                return false;
            }
            return covering(
                    described.stream()
                            .map(ForgeAdapters.Described::description)
                            .filter(java.util.Objects::nonNull)
                            .filter(each -> named == null || named.equals(each.adapter()))
                            .toList(),
                    adapter,
                    instance);
        }

        private static boolean covering(
                final List<org.fuin.porelo.wire.adapter.AdapterDescription> among,
                final String adapter,
                final String instance) {
            // Any repository there: what is asked is of the instance, not of one repository.
            final String any = instance + "owner/name";
            final AddressInstance.Found all =
                    AddressInstance.of(OrganizationForge.hosting(among), any);
            final AddressInstance.Found own =
                    AddressInstance.of(
                            OrganizationForge.hosting(
                                    among.stream()
                                            .filter(each -> each.adapter().equals(adapter))
                                            .toList()),
                            any);
            return all.candidates().contains(adapter) && instance.equals(own.address());
        }

        /**
         * Starts an adapter for its directory service and asks it.
         *
         * @param <T> What is answered.
         * @param adapter The adapter's name.
         * @param instance The instance's address, which {@link #covers} says is its own.
         * @param ask What is asked; the adapter is ended after it.
         * @return The answer.
         * @throws BuildReaderException When it cannot be started, or no longer covers the instance.
         */
        public <T> T ask(
                final String adapter,
                final String instance,
                final Function<InstalledDirectoryReader, T> ask) {
            final Path sockets = context.paths().xdg().runtime().resolve("porelo");
            try {
                Directories.create(sockets);
            } catch (IOException ex) {
                throw new BuildReaderException("the socket directory cannot be made", ex);
            }
            return new InstalledForgeAdapter(
                            adapters.catalog(),
                            adapter,
                            sockets,
                            context.limits(),
                            each -> covering(List.of(each), adapter, instance),
                            HostForgeReviewLending.forReview(context),
                            AdapterCalls.to(adapter))
                    .directory(ask);
        }
    }

    /**
     * Returns the directory services of the forge adapters installed now.
     *
     * @param context The machine.
     * @return Them.
     * @throws BuildReaderException When the installed adapters cannot be listed, or the
     *     organization's settings do not say which one serves its forge.
     */
    public static Installed directories(final AccountContext context) {
        final ForgeAdapters adapters = ForgeAdapters.of(context);
        final OrganizationForge organization;
        try {
            organization = OrganizationForge.here(context);
        } catch (final Refused ex) {
            throw new BuildReaderException(String.valueOf(ex.getMessage()), ex);
        }
        return new Installed(context, adapters, organization, adapters.described(DESCRIBE_WAIT));
    }

    private static ForgeAdapter required(
            final AccountContext context,
            final OrganizationForge organization,
            final URI forge,
            final String repository) {
        return covering(context, organization, repository)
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
     * serves no directory is a refusal, never a reason to lend the token to the other. At the
     * organization's forge the adapter it names is the only one looked at, and one that cannot
     * serve it is refused by name.
     */
    private static Optional<Covering> covering(
            final AccountContext context,
            final @Nullable OrganizationForge organization,
            final String repository) {
        final ForgeAdapters adapters = ForgeAdapters.of(context);
        final String named = OrganizationForge.adapterAt(organization, repository);
        final List<org.fuin.porelo.wire.adapter.AdapterDescription> described;
        try {
            described =
                    OrganizationForge.described(adapters.described(DESCRIBE_WAIT)).stream()
                            .filter(each -> named == null || named.equals(each.adapter()))
                            .toList();
        } catch (BuildReaderException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the installed forge adapters could not be listed: " + ex.getMessage(),
                    null);
        }
        final AddressInstance.Found found =
                AddressInstance.of(OrganizationForge.hosting(described), repository);
        if (organization != null && organization.at(repository) && found.ambiguous()) {
            throw organization.several(found.candidates());
        }
        if (organization != null && named != null && !found.found()) {
            throw cannotServe(
                    organization,
                    described.isEmpty()
                            ? "is not installed or does not describe itself"
                            : "has no address form for that forge");
        }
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
        if (organization != null && named != null && !serves) {
            throw cannotServe(organization, "serves no directory");
        }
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
                                    each -> covers(each, repository, name, api),
                                    HostForgeReviewLending.forReview(context),
                                    AdapterCalls.to(name)),
                            api));
        } catch (BuildReaderException | IOException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the socket directory " + sockets + " cannot be made: " + ex.getMessage(),
                    null);
        }
    }

    private static Refused cannotServe(final OrganizationForge organization, final String why) {
        return new Refused(Refused.CANNOT_SAY, organization.unserved(why), null);
    }

    /** Whether the describe the adapter gave at its start still covers the repository as chosen. */
    private static boolean covers(
            final org.fuin.porelo.wire.adapter.AdapterDescription description,
            final String repository,
            final String name,
            final String api) {
        final AddressInstance.Found again =
                AddressInstance.of(OrganizationForge.hosting(List.of(description)), repository);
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
