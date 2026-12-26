package org.fuin.porelo.app.account;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The organization's address and the adapter of its forge, read from {@code organization.yml} as
 * one value. Whoever looks for a token and then opens the forge passes this value on: read a second
 * time in between, the settings could name another adapter, and the token would go to it.
 *
 * @param repository The organization's address.
 * @param adapter The adapter of the forge there, or {@code null} when the settings name none.
 */
public record OrganizationForge(String repository, @Nullable String adapter) {

    /** The settings' key that names the adapter, beside {@code repository}. */
    public static final String FORGE_ADAPTER = "forge_adapter";

    private static final String KEPT_BY = "git";

    private static final String NAME = "[a-z][a-z0-9-]{0,62}";

    private static final Duration DESCRIBE_WAIT = Duration.ofSeconds(10);

    /**
     * Reads what this machine's settings state, starting no adapter and writing nothing.
     *
     * @param context The machine.
     * @return It, or empty when this machine has no organization.
     * @throws Refused {@code usage} when the settings do not read or name no forge repository.
     * @throws IOException When they cannot be read.
     */
    public static Optional<OrganizationForge> stated(final AccountContext context)
            throws IOException {
        final Path file = file(context);
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                ? Optional.of(
                        read(
                                Files.readString(file, StandardCharsets.UTF_8),
                                "organization.yml",
                                false))
                : Optional.empty();
    }

    /**
     * Returns where this machine's settings are.
     *
     * @param context The machine.
     * @return The file, there or not.
     */
    public static Path file(final AccountContext context) {
        return context.paths().xdg().config().resolve("organization.yml");
    }

    /**
     * The lock every change of the settings holds, and of the card kept beside them: neither may
     * replace what the other just wrote.
     *
     * @param context The machine.
     * @return The lock's file.
     */
    public static Path settingsLock(final AccountContext context) {
        return context.paths().xdg().config().resolve("organization.lock");
    }

    /**
     * Reads what this machine's settings state, for a choice of an adapter.
     *
     * @param context The machine.
     * @return It, or {@code null} when this machine has no organization.
     * @throws Refused When the settings do not read: nothing says then which adapter is meant.
     */
    public static @Nullable OrganizationForge here(final AccountContext context) {
        try {
            return stated(context).orElse(null);
        } catch (IOException ex) {
            throw new Refused(Refused.CANNOT_SAY, "organization.yml cannot be read", null);
        }
    }

    /**
     * Reads settings.
     *
     * @param text The settings.
     * @param named What the words call them.
     * @param alone Whether they may hold nothing but the address and the adapters.
     * @return The address and the adapter.
     * @throws Refused {@code usage}, whose words quote nothing of the settings.
     */
    public static OrganizationForge read(
            final String text, final String named, final boolean alone) {
        final Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        } catch (RuntimeException ex) {
            // The parser's own message quotes the line.
            throw usage(named + " does not read");
        }
        if (!(loaded instanceof Map<?, ?> top)
                || !KEPT_BY.equals(top.get("adapter"))
                || !(top.get("settings") instanceof Map<?, ?> own)
                || !(own.get("repository") instanceof String repository)) {
            throw usage(named + " names no adapter this Porelo has");
        }
        if (alone
                && !(top.keySet().equals(Set.of("adapter", "settings"))
                        && Set.of("repository", FORGE_ADAPTER).containsAll(own.keySet()))) {
            throw usage(named + " names something other than the adapters and the address");
        }
        try {
            ForgeAddress.of(repository);
        } catch (IllegalArgumentException ex) {
            // Its words quote nothing of the address, which may hold a token.
            throw usage(named + " names no forge repository address: " + ex.getMessage());
        }
        final Object adapter = own.get(FORGE_ADAPTER);
        if (adapter != null && !(adapter instanceof String name && name.matches(NAME))) {
            throw usage(named + " names no forge adapter as " + FORGE_ADAPTER);
        }
        return new OrganizationForge(repository, (String) adapter);
    }

    /**
     * Returns this with its adapter: the one named, else the one installed adapter that fits the
     * address. It writes nothing.
     *
     * @param context The machine.
     * @return It, still without an adapter when none installed fits.
     * @throws Refused {@code several-forge-adapters} when several fit, naming them.
     */
    public OrganizationForge settled(final AccountContext context) {
        if (adapter != null) {
            return this;
        }
        final AddressInstance.Found found =
                AddressInstance.of(hosting(installed(context)), repository);
        if (found.ambiguous()) {
            throw several(found.candidates());
        }
        return found.found() ? new OrganizationForge(repository, found.adapter()) : this;
    }

    /**
     * Returns the organization at an address with the adapter a person names for its forge, which
     * must be installed and have a form that covers the address.
     *
     * @param context The machine.
     * @param repository The address.
     * @param adapter The adapter's name.
     * @return It.
     * @throws Refused {@code usage} when the adapter is none for the address.
     */
    public static OrganizationForge naming(
            final AccountContext context, final String repository, final String adapter) {
        final List<AdapterDescription> named =
                installed(context).stream().filter(each -> each.adapter().equals(adapter)).toList();
        if (named.isEmpty()) {
            throw usage("--forge-adapter names no forge adapter installed here");
        }
        if (!AddressInstance.of(hosting(named), repository).found()) {
            throw usage(
                    "the forge adapter "
                            + adapter
                            + " serves no forge at "
                            + ForgeAddress.of(repository).forge());
        }
        return new OrganizationForge(repository, adapter);
    }

    /**
     * Tells whether the adapter named here is installed and has a form that covers the address.
     *
     * @param context The machine.
     * @return Whether it is; {@code false} when none is named.
     * @throws Refused When the installed adapters cannot be listed.
     */
    public boolean served(final AccountContext context) {
        return AddressInstance.of(
                        hosting(
                                installed(context).stream()
                                        .filter(each -> each.adapter().equals(adapter))
                                        .toList()),
                        repository)
                .found();
    }

    /**
     * Returns the installed adapters that fit the address, whichever is named here.
     *
     * @param context The machine.
     * @return Their names.
     * @throws Refused When the installed adapters cannot be listed.
     */
    public List<String> fitting(final AccountContext context) {
        return AddressInstance.of(hosting(installed(context)), repository).candidates();
    }

    /**
     * Says that the adapter named here cannot serve the forge, and what a person does then.
     *
     * @param why Why it cannot, after its name.
     * @return The words.
     */
    public String unserved(final String why) {
        return "the forge adapter "
                + adapter
                + ", which the organization's settings name, "
                + why
                + ": install it, or name another with porelo setup --organization "
                + repository
                + " --forge-adapter NAME";
    }

    /**
     * Returns the organization's address in its parts.
     *
     * @return Them.
     */
    public ForgeAddress address() {
        return ForgeAddress.of(repository);
    }

    /**
     * Tells whether an address is at the organization's forge: the same web origin, or git over ssh
     * on its host, whose port says nothing of the web's.
     *
     * @param url Any address, in a form git or a forge writes.
     * @return Whether it is.
     */
    public boolean at(final String url) {
        final URI other;
        try {
            other =
                    URI.create(
                            url.contains("://")
                                    ? url
                                    : "ssh://" + url.strip().replaceFirst(":", "/"));
        } catch (IllegalArgumentException ex) {
            return false;
        }
        final URI forge = address().forge();
        if (other.getHost() == null || !other.getHost().equalsIgnoreCase(forge.getHost())) {
            return false;
        }
        final String scheme = String.valueOf(other.getScheme()).toLowerCase(Locale.ROOT);
        return "ssh".equals(scheme)
                || "https".equals(scheme)
                        && other.getRawUserInfo() == null
                        && webPort(other) == webPort(forge);
    }

    private static int webPort(final URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }

    /**
     * Returns the adapter named for an address: the organization's own at its forge, none at any
     * other, where nobody named one.
     *
     * @param organization The organization, or {@code null} when this machine has none.
     * @param url The address.
     * @return The adapter's name, or {@code null}.
     */
    public static @Nullable String adapterAt(
            final @Nullable OrganizationForge organization, final String url) {
        return organization != null && organization.at(url) ? organization.adapter() : null;
    }

    /**
     * Refuses to choose between adapters at the organization's forge, for settings that name none.
     *
     * @param adapters The adapters that fit.
     * @return The refusal, with the command that names one.
     */
    public Refused several(final List<String> adapters) {
        return several(
                adapters,
                "name one with porelo setup --organization "
                        + repository
                        + " --forge-adapter NAME");
    }

    /**
     * Refuses to choose between adapters at the organization's forge.
     *
     * @param adapters The adapters that fit.
     * @param next What the person does, where this is said.
     * @return The refusal.
     */
    public Refused several(final List<String> adapters, final String next) {
        return new Refused(
                "several installed forge adapters fit "
                        + address().forge()
                        + " ("
                        + String.join(", ", adapters)
                        + "): "
                        + next,
                adapters);
    }

    /**
     * Returns the instance address of the organization's forge: its https origin, host and port.
     *
     * @param address The organization's address.
     * @return {@code https://<host>[:<port>]/}, in lower case.
     */
    public static String instance(final ForgeAddress address) {
        final URI forge = address.forge();
        // https means 443 when it names no port: one instance, written one way.
        return "https://"
                + forge.getHost().toLowerCase(java.util.Locale.ROOT)
                + (forge.getPort() == -1 || forge.getPort() == 443 ? "" : ":" + forge.getPort())
                + "/";
    }

    private static List<AdapterDescription> installed(final AccountContext context) {
        try {
            return described(ForgeAdapters.of(context).described(DESCRIBE_WAIT));
        } catch (BuildReaderException ex) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    "the installed forge adapters could not be listed: " + ex.getMessage(),
                    null);
        }
    }

    /** What the installed forge adapters among these describe, Porelo's own left out. */
    public static List<AdapterDescription> described(final List<ForgeAdapters.Described> every) {
        return every.stream()
                .filter(each -> !each.builtIn() && each.servesForge())
                .map(ForgeAdapters.Described::description)
                .filter(Objects::nonNull)
                .toList();
    }

    /** Each adapter's git address forms, as AddressInstance reads them. */
    public static List<AddressInstance.Hosting> hosting(final List<AdapterDescription> described) {
        return described.stream()
                .map(each -> new AddressInstance.Hosting(each.adapter(), each.gitAddresses()))
                .toList();
    }

    private static Refused usage(final String words) {
        return new Refused(Refused.USAGE, words, null);
    }
}
