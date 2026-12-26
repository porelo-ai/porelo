package org.fuin.porelo.app.account;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;

/**
 * What the installed adapters declare of their forges, read from the describes Porelo already
 * holds: CI paths, API aliases, where a token is revoked, where a key is added, where keys are
 * listed and which hosts belong to a forge. Porelo knows none of it by itself; with no adapter
 * declaring a fact, the answer is nothing.
 */
public final class ForgeFactsView {

    /** The git address form that stands for the https address of any instance's host. */
    private static final String ANY_HOST_HTTPS = "https://<host>";

    private static final Duration WAIT = Duration.ofSeconds(10);

    /** A view of no adapter. */
    public static final ForgeFactsView NONE = new ForgeFactsView(List.of());

    private final List<AdapterDescription> adapters;

    private final List<String> unavailable;

    private ForgeFactsView(final List<AdapterDescription> adapters) {
        this(adapters, List.of());
    }

    private ForgeFactsView(
            final List<AdapterDescription> adapters, final List<String> unavailable) {
        this.adapters = List.copyOf(adapters);
        this.unavailable = List.copyOf(unavailable);
    }

    /**
     * Says, one line each, which forge adapters gave no usable describe and what is missing for it.
     *
     * @return The lines, empty when every adapter answered.
     */
    public List<String> warnings() {
        final List<String> lines = new ArrayList<>();
        for (final String name : unavailable) {
            lines.add(
                    "the adapter "
                            + name
                            + " is refused or did not answer, so the CI files it names are not"
                            + " ranked in this review");
        }
        return lines;
    }

    /**
     * Names the forge adapters that were installed but gave no usable describe, refused or too
     * slow: whatever they declare is missing from this view, which a place that decides by it says.
     *
     * @return Their names, in order.
     */
    public List<String> unavailable() {
        return unavailable;
    }

    /**
     * Views what some adapters describe, in the order given.
     *
     * @param adapters The usable adapters' describes.
     * @return The view.
     */
    public static ForgeFactsView of(final List<AdapterDescription> adapters) {
        return new ForgeFactsView(adapters);
    }

    /**
     * Reads the describes of the adapters installed for this machine's account.
     *
     * @param context The machine.
     * @return The view.
     * @throws org.fuin.porelo.build.api.BuildReaderException When the adapter directories cannot be
     *     read.
     */
    public static ForgeFactsView of(final AccountContext context) {
        final List<AdapterDescription> usable = new ArrayList<>();
        final List<String> lost = new ArrayList<>();
        for (final ForgeAdapters.Described each : ForgeAdapters.of(context).described(WAIT)) {
            if (each.builtIn()) {
                continue;
            }
            if (each.description() == null || each.refused() != null) {
                lost.add(each.name());
            } else if (each.servesForge()) {
                usable.add(each.description());
            }
        }
        return new ForgeFactsView(usable, lost);
    }

    private record Kept(ForgeFactsView view, long at) {}

    private static final java.util.Map<List<java.nio.file.Path>, Kept> KEPT =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final long KEPT_NANOS = Duration.ofSeconds(30).toNanos();

    /**
     * Reads the describes as {@link #of(AccountContext)} does, but keeps them for thirty seconds
     * per set of adapter directories, so a process that answers many calls starts no adapter for
     * each one.
     *
     * @param context The machine.
     * @return The view, possibly read up to thirty seconds ago.
     */
    public static ForgeFactsView reused(final AccountContext context) {
        final List<java.nio.file.Path> roots = context.paths().adapterRoots();
        final long now = System.nanoTime();
        final Kept kept = KEPT.get(roots);
        if (kept != null && now - kept.at() < KEPT_NANOS) {
            return kept.view();
        }
        final ForgeFactsView read = of(context);
        KEPT.put(roots, new Kept(read, now));
        return read;
    }

    /**
     * Reads the describes as {@link #of(AccountContext)} does, but takes an unreadable adapter
     * directory as no adapter, for a place that only shows a fact and never decides by it.
     *
     * @param context The machine.
     * @return The view.
     */
    public static ForgeFactsView shown(final AccountContext context) {
        try {
            return of(context);
        } catch (RuntimeException ex) {
            return NONE;
        }
    }

    /**
     * Returns the CI paths every adapter declares, each once.
     *
     * @return The paths.
     */
    public List<String> ciPaths() {
        final Set<String> paths = new LinkedHashSet<>();
        for (final AdapterDescription each : adapters) {
            paths.addAll(each.facts().ciPaths());
        }
        return List.copyOf(paths);
    }

    /**
     * Returns the CI paths every adapter declares joined with those the project names under its
     * reviews, each once.
     *
     * @param reviews The project's review instance, or {@code null} when it names none.
     * @return The paths.
     */
    public List<String> ciPaths(
            final org.fuin.porelo.core.project.@Nullable ServiceInstance reviews) {
        final Set<String> paths = new LinkedHashSet<>(ciPaths());
        if (reviews != null) {
            paths.addAll(reviews.ciPaths());
        }
        return List.copyOf(paths);
    }

    /**
     * Says why an API at another host than a builds instance's is refused: the token that reads the
     * builds is lent to the instance's host alone, unless an installed adapter declares the API's
     * host to answer for it, as an exact pair.
     *
     * @param address The instance's address.
     * @param api The API's address, or empty.
     * @param adapter The builds adapter of the instance: only its own describe may declare an
     *     alias, since the token is lent to it alone.
     * @return The refusal, or {@code null} when the API is acceptable.
     */
    public @Nullable String apiElsewhere(
            final String address, final String api, final String adapter) {
        final List<java.util.Map.Entry<String, String>> pairs = new ArrayList<>();
        for (final AdapterDescription each : adapters) {
            if (!each.adapter().equals(adapter)) {
                continue;
            }
            for (final ForgeFacts.ApiAlias alias : each.facts().apiAliases()) {
                pairs.add(java.util.Map.entry(alias.web(), alias.api()));
            }
        }
        return org.fuin.porelo.core.project.Builds.apiElsewhere(address, api, pairs);
    }

    /**
     * Tells whether an adapter's forge owns a host: it equals, or lies below, a host of the
     * adapter's git addresses or known hosts.
     *
     * @param host The host, as written in an address.
     * @return Whether one does.
     */
    public boolean isForgeHost(final String host) {
        return adapterFor(host).isPresent();
    }

    /**
     * Returns the label an adapter gives a host.
     *
     * @param host The host.
     * @return The label of the known host that equals it or that it lies below; empty when none.
     */
    public Optional<String> label(final String host) {
        final String lower = host.toLowerCase(Locale.ROOT);
        for (final AdapterDescription each : adapters) {
            for (final ForgeFacts.KnownHost known : each.facts().knownHosts()) {
                if (within(lower, known.host())) {
                    return Optional.of(known.label());
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Returns where a token of the forge that owns a host is revoked.
     *
     * @param host The host of the token's address.
     * @param clientId The client id of the authorization, or {@code null} when none is known.
     * @return The phrase; empty when no adapter owning the host declares one.
     */
    public Optional<String> revocation(final String host, final @Nullable String clientId) {
        return factsAdapterFor(host)
                .map(AdapterDescription::facts)
                .map(ForgeFacts::revocationHints)
                .flatMap(hints -> hints.phrase(clientId));
    }

    /**
     * Returns the URL where a person adds an SSH key to the forge at an address.
     *
     * @param address The forge's address, {@code https://host[:port]/}.
     * @return The page below that address; empty when no adapter owning its host declares one.
     */
    public Optional<String> keyPage(final String address) {
        return page(address, facts -> Optional.ofNullable(facts.keySettingsPage()));
    }

    /**
     * Returns the URL where the forge at an address publishes an account's public keys.
     *
     * @param address The forge's address, {@code https://host[:port]/}.
     * @param login The account's login.
     * @return The page below that address; empty when no adapter owning its host declares one, or
     *     the login cannot stand in it.
     */
    public Optional<String> accountKeysPage(final String address, final String login) {
        return page(address, facts -> facts.accountKeysPage(login));
    }

    /**
     * Returns the URL where a repository's deploy keys are kept at the forge at an address.
     *
     * @param address The forge's address, {@code https://host[:port]/}.
     * @param owner The repository's owner.
     * @param repository The repository's name.
     * @return The page below that address; empty when no adapter owning its host declares one, or
     *     the owner or the name cannot stand in it.
     */
    public Optional<String> deployKeysPage(
            final String address, final String owner, final String repository) {
        return page(address, facts -> facts.deployKeysPage(owner, repository));
    }

    /**
     * Returns the user name git sends with a token of an adapter's forge whose credential states
     * none.
     *
     * @param adapter The adapter's name.
     * @return The user name; empty when no such adapter is usable here or it declares none.
     */
    public Optional<String> gitUserName(final String adapter) {
        return adapters.stream()
                .filter(each -> each.adapter().equals(adapter))
                .findFirst()
                .map(each -> each.facts().gitUserName());
    }

    private Optional<String> page(
            final String address, final Function<ForgeFacts, Optional<String>> declared) {
        final String host = hostOf(address);
        if (host == null) {
            return Optional.empty();
        }
        try {
            return factsAdapterFor(host)
                    .map(AdapterDescription::facts)
                    .flatMap(declared)
                    .map(page -> (address.endsWith("/") ? address : address + "/") + page);
        } catch (IllegalArgumentException ex) {
            // A name that cannot stand in the page's address has no page.
            return Optional.empty();
        }
    }

    /**
     * Returns the name to show for the forge at an address: that of the one adapter whose git
     * address names this very host. A forge an adapter serves at any host, or on any port of this
     * machine, is the owner's own and is shown by its address.
     *
     * @param address The instance's address, {@code https://host[:port]/}.
     * @return The name, or {@code null} when no adapter names the host or it gives no name.
     */
    public @Nullable String displayName(final String address) {
        final List<AddressInstance.Hosting> naming =
                adapters.stream()
                        .map(
                                each ->
                                        new AddressInstance.Hosting(
                                                each.adapter(),
                                                each.gitAddresses().stream()
                                                        .filter(form -> form.indexOf('<') < 0)
                                                        .toList()))
                        .toList();
        // Any repository there: what is asked is whose instance it is.
        final AddressInstance.Found found =
                AddressInstance.of(
                        naming, (address.endsWith("/") ? address : address + "/") + "owner/name");
        return adapters.stream()
                .filter(each -> each.adapter().equals(found.adapter()))
                .flatMap(each -> java.util.stream.Stream.ofNullable(each.facts().displayName()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Finds the adapter that names a host, or a host above it, in its git addresses or known hosts.
     */
    private Optional<AdapterDescription> adapterFor(final String host) {
        final String lower = host.toLowerCase(Locale.ROOT);
        for (final AdapterDescription each : adapters) {
            for (final String address : each.gitAddresses()) {
                final String own = hostOf(address);
                if (own != null && within(lower, own)) {
                    return Optional.of(each);
                }
            }
            for (final ForgeFacts.KnownHost known : each.facts().knownHosts()) {
                if (within(lower, known.host())) {
                    return Optional.of(each);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Finds the adapter whose facts apply to a host: one that names it first, then one whose https
     * git address stands for any instance's host, as an address is matched named first, any-host
     * after.
     */
    private Optional<AdapterDescription> factsAdapterFor(final String host) {
        final Optional<AdapterDescription> named = adapterFor(host);
        if (named.isPresent()) {
            return named;
        }
        for (final AdapterDescription each : adapters) {
            for (final String address : each.gitAddresses()) {
                if (address.startsWith(ANY_HOST_HTTPS)) {
                    return Optional.of(each);
                }
            }
        }
        return Optional.empty();
    }

    private static boolean within(final String host, final String forge) {
        return host.equals(forge) || host.endsWith("." + forge);
    }

    /**
     * Returns the host of an address.
     *
     * @param address An address with a scheme.
     * @return The lower-case host; {@code null} when it names none, as a git address form standing
     *     for any instance's host does not.
     */
    public static @Nullable String hostOf(final String address) {
        try {
            // A form for any port of its host still names that host.
            final String host =
                    URI.create(
                                    address.replace(
                                            ":"
                                                    + org.fuin.porelo.core.project.AddressInstance
                                                            .ANY_PORT,
                                            ""))
                            .getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
