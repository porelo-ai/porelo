package org.fuin.porelo.app.account;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * Finds the credential a use of git or of a review needs, by what it states and never by a name:
 * the instance, the service and function, the holder and the account.
 *
 * <p>The answer is read from {@code credentials.yml} alone, with the vault shut, and no secret is
 * read. {@link CredentialRegistry#answer} decides; this class states the need for an address git
 * connects to, finds the instance that address belongs to, and knows which kinds a service takes.
 */
public final class NeedCredentials {

    /** The holder of every credential a person's own git or review use needs. */
    public static final Credential.Holder PERSON = new Credential.Holder("PERSON", null);

    /** The most a token file may hold, in bytes; anything longer is no token. */
    private static final int FILE_LIMIT = 64 * 1024;

    private final AccountContext context;

    private final Supplier<CredentialRegistry> registries;

    /**
     * The one place a credential a need picked passes a check before anything lends it, such as the
     * first-use confirmation of an account that could not be asked when it was declared. It returns
     * the credential to lend, or throws a refusal.
     */
    @FunctionalInterface
    public interface PickedCheck {

        /** Lets every credential through unchanged. */
        PickedCheck NONE = picked -> picked;

        /**
         * Checks a picked credential.
         *
         * @param picked The credential the need picked.
         * @return The credential to lend.
         */
        Credential check(Credential picked);
    }

    private final Supplier<List<ForgeAdapters.Described>> descriptionsSource;

    private PickedCheck pickedCheck = PickedCheck.NONE;

    /** Reads the organization's forge; {@link #forOrganization} puts one already read in place. */
    private Supplier<@Nullable OrganizationForge> organizationSource;

    private boolean organizationRead;

    private @Nullable OrganizationForge organization;

    /** The adapters' describes, read at most once for this object. */
    private @Nullable List<ForgeAdapters.Described> describedRows;

    /**
     * Sets the check every picked credential passes before it is returned.
     *
     * @param check The check.
     * @return This.
     */
    public NeedCredentials checkingPicked(final PickedCheck check) {
        this.pickedCheck = check;
        return this;
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    public NeedCredentials(final AccountContext context) {
        this(context, context::credentialRegistry);
    }

    /**
     * Constructor with the registry to read, for a caller that has read it.
     *
     * @param context The machine.
     * @param registries Where the credentials come from.
     */
    public NeedCredentials(
            final AccountContext context, final Supplier<CredentialRegistry> registries) {
        this(
                context,
                registries,
                () ->
                        ForgeAdapters.of(context)
                                .described(context.limits().machines(Duration.ofSeconds(10))));
    }

    /** Constructor with a snapshot source for installed adapter descriptions. */
    public NeedCredentials(
            final AccountContext context,
            final Supplier<CredentialRegistry> registries,
            final Supplier<List<ForgeAdapters.Described>> descriptionsSource) {
        this.context = context;
        this.registries = registries;
        this.descriptionsSource = descriptionsSource;
        this.organizationSource = () -> OrganizationForge.here(context);
    }

    /**
     * Finds with the organization's address and adapter as the caller read them, so that the
     * credential found is for the forge and the adapter the caller opens next.
     *
     * @param read What the caller read, or {@code null} for no organization.
     * @return This.
     */
    public NeedCredentials forOrganization(final @Nullable OrganizationForge read) {
        this.organizationSource = () -> read;
        this.organizationRead = false;
        return this;
    }

    /**
     * Returns the organization when an address is at its forge, from one reading of the settings
     * for this object.
     *
     * @throws CredentialRefusal When the settings do not read: they may name an adapter for it.
     */
    private @Nullable OrganizationForge organizationAt(final String url) {
        if (!organizationRead) {
            try {
                organization = organizationSource.get();
            } catch (org.fuin.porelo.organization.OrganizationQuestions.Refused ex) {
                throw new CredentialRefusal("INSTANCE_UNKNOWN", String.valueOf(ex.getMessage()));
            }
            organizationRead = true;
        }
        final OrganizationForge read = organization;
        return read != null && read.at(url) ? read : null;
    }

    /** Refuses to choose at the organization's forge between adapters its settings do not name. */
    private static CredentialRefusal unnamed(
            final OrganizationForge at, final List<String> adapters) {
        return new CredentialRefusal(
                "INSTANCE_AMBIGUOUS", String.valueOf(at.several(adapters).getMessage()));
    }

    /**
     * Returns the instance at the organization's forge whose program is started, by the adapter the
     * settings name.
     *
     * @return It, or {@code null} at another forge, or when no adapter is named and at most one
     *     fits.
     * @throws CredentialRefusal When several fit and none is named, or the one named is not
     *     installed or serves no review there.
     */
    private org.fuin.porelo.core.project.@Nullable ServiceInstance organizationInstance(
            final String url) {
        final OrganizationForge at = organizationAt(url);
        if (at == null) {
            return null;
        }
        final String named = at.adapter();
        if (named == null) {
            final AddressInstance.Found every =
                    AddressInstance.of(OrganizationForge.hosting(descriptions()), url);
            if (every.ambiguous()) {
                throw unnamed(at, every.candidates());
            }
            return null;
        }
        final AddressInstance.Found found =
                AddressInstance.of(
                        OrganizationForge.hosting(
                                descriptions().stream()
                                        .filter(each -> each.adapter().equals(named))
                                        .filter(each -> each.service("review").isPresent())
                                        .toList()),
                        url);
        if (!found.found()) {
            throw new CredentialRefusal(
                    "INSTANCE_UNKNOWN",
                    at.unserved(
                            "is not installed or describes no review service at "
                                    + at.address().forge()));
        }
        return new org.fuin.porelo.core.project.ServiceInstance(
                named, java.util.Objects.requireNonNull(found.address()), null);
    }

    /**
     * Returns the instance git needs a credential of at the organization's forge, by the adapter
     * its settings name. Porelo's own git connects, so the adapter need not be installed.
     */
    private Credential.Instance named(
            final String adapter, final OrganizationForge at, final String url) {
        final AddressInstance.Found found =
                AddressInstance.of(
                        OrganizationForge.hosting(
                                descriptions().stream()
                                        .filter(each -> each.adapter().equals(adapter))
                                        .toList()),
                        url);
        if (found.found()) {
            return instance(found);
        }
        final String path =
                url.replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://", "")
                        .replaceFirst("^[^/:]*(:[0-9]+/|[/:])", "");
        return new Credential.Instance(
                adapter, OrganizationForge.instance(at.address()), path.isEmpty() ? null : path);
    }

    private static Credential.Instance instance(final AddressInstance.Found found) {
        return new Credential.Instance(
                java.util.Objects.requireNonNull(found.adapter()),
                java.util.Objects.requireNonNull(found.address()),
                found.path() == null || found.path().isEmpty() ? null : found.path());
    }

    /**
     * Returns the credential git needs to reach an address, if one is declared for it.
     *
     * @param url The repository's address.
     * @param function {@code fetch} or {@code push}; {@code null} for a use that cannot say, which
     *     takes only a credential for the whole service.
     * @return The credential, or {@code null} when the address needs none or none answers it.
     * @throws CredentialRefusal When two answer equally or the address belongs to two instances.
     */
    public @Nullable Credential git(final String url, final @Nullable String function) {
        return git(url, function, false);
    }

    /**
     * Returns the credential git needs to reach an address, taking only one whose scope names the
     * function: an answer at the adapter's instance that does not, such as a record for the whole
     * instance, is skipped and Porelo's own git at the host is tried next, instead of the lookup
     * stopping at it.
     *
     * @param url The repository's address.
     * @param function The function the credential must name, such as {@code admin}.
     * @return The credential, or {@code null} when the address needs none or none names it.
     * @throws CredentialRefusal When two answer equally or the address belongs to two instances.
     */
    public @Nullable Credential gitNaming(final String url, final String function) {
        return git(url, function, true);
    }

    private @Nullable Credential git(
            final String url, final @Nullable String function, final boolean naming) {
        // Read once: a lookup answers from one snapshot of the credentials.
        final CredentialRegistry snapshot = registries.get();
        if (GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.NONE
                || !GitCredentialNames.namesOneHost(url)
                || snapshot.all().isEmpty()) {
            return null;
        }
        // The adapter that hosts git at the address answers first; a record of Porelo's own git
        // at the host answers too, so that two adapters covering any host, or one that covers it,
        // never hide a git record declared for the host itself. Last, where several adapters only
        // serve any host, the one a stored credential names.
        CredentialRefusal ambiguous = null;
        CredentialNeed need = null;
        try {
            need = gitNeed(url, function);
        } catch (CredentialRefusal refusal) {
            ambiguous = refusal;
        }
        if (need != null) {
            try {
                final Credential answer = snapshot.answer(need, gitKinds(url));
                if (!naming || names(answer, function)) {
                    return pickedCheck.check(answer);
                }
            } catch (NoCredential none) {
                // Tried next at Porelo's own git.
            }
        }
        final CredentialNeed own;
        try {
            own =
                    new CredentialNeed(
                            Credential.Instance.at("git", url),
                            "git",
                            function,
                            PERSON,
                            null,
                            null);
        } catch (CredentialException ex) {
            return null;
        }
        try {
            final Credential answer = snapshot.answer(own, gitKinds(url));
            if (naming && !names(answer, function)) {
                return null;
            }
            return pickedCheck.check(answer);
        } catch (NoCredential none) {
            if (ambiguous != null) {
                throw ambiguous;
            }
            final Credential recorded = recorded(url, function, naming, snapshot);
            return recorded == null ? null : pickedCheck.check(recorded);
        }
    }

    /**
     * Returns the credential stored for one of several adapters that only serve any host: which of
     * them the forge is, the person said when they stored it.
     *
     * @throws CredentialRefusal When credentials of two of them answer.
     */
    private @Nullable Credential recorded(
            final String url,
            final @Nullable String function,
            final boolean naming,
            final CredentialRegistry snapshot) {
        final List<AdapterDescription> all = descriptions();
        final AddressInstance.Found every = AddressInstance.of(OrganizationForge.hosting(all), url);
        if (!every.ambiguous()) {
            return null;
        }
        final Map<String, Credential> answers = new TreeMap<>();
        for (final String adapter : every.candidates()) {
            final AddressInstance.Found one =
                    AddressInstance.of(
                            OrganizationForge.hosting(
                                    all.stream()
                                            .filter(each -> each.adapter().equals(adapter))
                                            .toList()),
                            url);
            if (!one.found()) {
                continue;
            }
            try {
                final Credential answer =
                        snapshot.answer(
                                new CredentialNeed(
                                        instance(one), "git", function, PERSON, null, null),
                                gitKinds(url));
                if (!naming || names(answer, function)) {
                    answers.put(adapter, answer);
                }
            } catch (NoCredential none) {
                // The next adapter's may.
            }
        }
        if (answers.size() > 1) {
            throw new CredentialRefusal(
                    "INSTANCE_AMBIGUOUS",
                    "credentials of the adapters "
                            + String.join(" and ", answers.keySet())
                            + " both answer for "
                            + url);
        }
        return answers.isEmpty() ? null : answers.values().iterator().next();
    }

    private static boolean names(final Credential answer, final @Nullable String function) {
        final Credential.Scope scope = answer.exception();
        return scope != null
                && "git".equals(scope.service())
                && function != null
                && scope.functions().contains(function);
    }

    /**
     * States the need of a git use at an address.
     *
     * @param url The repository's address.
     * @param function {@code fetch}, {@code push} or {@code null}.
     * @return The need, or {@code null} for an address that names no instance.
     * @throws CredentialRefusal When two adapters cover the address equally.
     */
    public @Nullable CredentialNeed gitNeed(final String url, final @Nullable String function) {
        final Credential.Instance instance;
        try {
            instance = instanceOf(url);
        } catch (CredentialException ex) {
            if (ex instanceof CredentialRefusal refusal) {
                throw refusal;
            }
            return null;
        }
        return new CredentialNeed(instance, "git", function, PERSON, null, null);
    }

    /**
     * Names Porelo's own git at an address's host, which stands for an address no adapter claims.
     *
     * @param url An address with a host.
     * @return The instance.
     */
    public static Credential.Instance ownGit(final String url) {
        return Credential.Instance.at("git", url);
    }

    /**
     * Finds the instance an address belongs to: the one whose adapter's git addresses cover it, and
     * for an address none covers Porelo's own git at the address's host. Several adapters that only
     * serve any host do not claim an address whose host none of them names: it is Porelo's own git
     * there too, and only adapters naming the host can make it ambiguous. At the organization's
     * forge it is the adapter its settings name.
     */
    private Credential.Instance instanceOf(final String url) {
        final OrganizationForge at = organizationAt(url);
        final String named = at == null ? null : at.adapter();
        if (at != null && named != null) {
            return named(named, at, url);
        }
        final AddressInstance.Found found =
                AddressInstance.of(OrganizationForge.hosting(descriptions()), url);
        if (at != null && found.ambiguous()) {
            throw unnamed(at, found.candidates());
        }
        if (found.ambiguous()
                && !AddressInstance.of(
                                OrganizationForge.hosting(
                                        descriptions().stream()
                                                .map(NeedCredentials::namingHosts)
                                                .toList()),
                                url)
                        .ambiguous()) {
            return ownGit(url);
        }
        if (found.ambiguous()) {
            throw new CredentialRefusal(
                    "INSTANCE_AMBIGUOUS",
                    "the adapters "
                            + String.join(" and ", found.candidates())
                            + " both cover "
                            + url);
        }
        if (found.found()) {
            return instance(found);
        }
        return ownGit(url);
    }

    /** Describes every installed adapter once for this object, however many needs it answers. */
    private List<ForgeAdapters.Described> describedRows() {
        if (describedRows == null) {
            describedRows = descriptionsSource.get();
        }
        return describedRows;
    }

    /** The forge adapters' describes, which an address's instance is looked for among. */
    private List<AdapterDescription> descriptions() {
        return describedRows().stream()
                .filter(ForgeAdapters.Described::servesForge)
                .map(ForgeAdapters.Described::description)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    /** The kinds git takes at an address: a key over ssh, a token or a login over https. */
    public static Set<String> gitKinds(final String url) {
        return GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.KEY
                ? Set.of("ssh-key")
                : Set.of("token", "basic");
    }

    /**
     * Answers a need from the registry with the kinds a caller has decided the service takes.
     *
     * @param need What is needed.
     * @param kinds The kinds taken.
     * @return The credential.
     */
    public Credential answerKinds(final CredentialNeed need, final Set<String> kinds) {
        return pickedCheck.check(registries.get().answer(need, kinds));
    }

    /**
     * Answers a need from the registry.
     *
     * @param need What is needed.
     * @return The credential.
     * @throws CredentialRefusal Naming the need, as {@link CredentialRegistry#answer} does.
     */
    public Credential answer(final CredentialNeed need) {
        return pickedCheck.check(registries.get().answer(need, kindsTaken(need)));
    }

    /**
     * Answers a need from one credential a project file names by its id, refusing it when it does
     * not fit the need.
     *
     * @param id The credential's id.
     * @param need What is needed.
     * @return The credential.
     * @throws NoCredential When none has that id or it does not fit.
     */
    public Credential named(final String id, final CredentialNeed need) {
        return named(id, need, kindsTaken(need));
    }

    /**
     * Answers a need from one credential a project file names by its id, with the kinds a caller
     * has decided the service takes.
     *
     * @param id The credential's id.
     * @param need What is needed.
     * @param kinds The kinds taken.
     * @return The credential.
     * @throws NoCredential When none has that id or it does not fit.
     */
    public Credential named(final String id, final CredentialNeed need, final Set<String> kinds) {
        final List<Credential> one =
                registries.get().all().stream().filter(c -> c.id().equals(id)).toList();
        return pickedCheck.check(new CredentialRegistry(one).answer(need, kinds));
    }

    /**
     * Tells whether a credential with this id is declared, fitting or not.
     *
     * @param id The credential's id.
     * @return Whether the registry holds it.
     */
    public boolean holds(final String id) {
        return registries.get().all().stream().anyMatch(c -> c.id().equals(id));
    }

    /**
     * Describes the adapters from rows already read, for a test that installs none.
     *
     * @param rows The described adapters.
     * @return This.
     */
    NeedCredentials describedBy(final List<ForgeAdapters.Described> rows) {
        this.describedRows = rows;
        return this;
    }

    /**
     * Returns the kinds a service takes at the need's instance: git's by the address's scheme, any
     * other service's by its adapter's describe.
     */
    Set<String> kindsTaken(final CredentialNeed need) {
        if ("git".equals(need.service())) {
            return need.instance().address().startsWith("ssh://")
                    ? Set.of("ssh-key")
                    : Set.of("token", "basic", "ssh-key");
        }
        return describedRows().stream()
                .filter(row -> row.name().equals(need.instance().adapter()))
                .map(ForgeAdapters.Described::description)
                .filter(java.util.Objects::nonNull)
                .flatMap(d -> d.service(need.service()).stream())
                .flatMap(s -> s.credentialKinds().stream())
                .collect(java.util.stream.Collectors.toSet());
    }

    /**
     * Names the command that opens the vault the secrets are in, for a refusal to say.
     *
     * @return The command, as a person types it.
     */
    String unlockCommand() {
        return context.vault().unlockCommand();
    }

    /**
     * Reads a vault credential's secret, only as bound to the record's present fields. A token a
     * sign-in granted is renewed first when it is due, and the entry holds the token alone.
     *
     * @param credential The record.
     * @return The entry, or {@code null} when the vault is shut or empty of it, or the fields
     *     changed since it was stored.
     * @throws CredentialRefusal As {@link #secretOf(Credential,
     *     org.fuin.porelo.vault.VaultFile.Opener)}.
     */
    public org.fuin.porelo.vault.@Nullable VaultEntry secretOf(final Credential credential) {
        return context.opener().map(open -> secretOf(credential, open)).orElse(null);
    }

    /**
     * Reads a vault credential's secret with an opener already at hand, only as bound to the
     * record's present fields.
     *
     * @param credential The record.
     * @param opener Opens the vault.
     * @return The entry, or {@code null} when the vault holds none or the fields changed.
     * @throws CredentialRefusal Of a token a sign-in granted: {@code CREDENTIAL_ENDED} when the
     *     forge no longer honors it, {@code CREDENTIAL_UNAVAILABLE} when it is due, has ended and
     *     the forge could not be asked now. A caller turns it into its own named refusal.
     */
    public org.fuin.porelo.vault.@Nullable VaultEntry secretOf(
            final Credential credential, final org.fuin.porelo.vault.VaultFile.Opener opener) {
        if (credential.source() != Credential.Source.VAULT) {
            return null;
        }
        final org.fuin.porelo.vault.VaultEntry stored =
                VaultReading.entries(context.vault(), opener).get(credential.vaultName());
        if (stored == null) {
            return null;
        }
        final org.fuin.porelo.vault.VaultEntry released;
        try {
            released = CredentialSecrets.release(credential, stored);
        } catch (CredentialRefusal ex) {
            return null;
        }
        // A sign-in's token is renewed here, where every use reads it, and what leaves is the token
        // alone: the refresh token never does.
        try {
            return new CredentialRenewal(context).usable(credential, released, opener);
        } catch (org.fuin.porelo.core.credential.CredentialFieldsChanged ex) {
            // Replaced while it was read: the secret is another record's.
            return null;
        }
    }

    /**
     * Reads a credential's value from where its record says it lies: the vault, a variable or a
     * file. An agent holds no value to read.
     *
     * @param credential The record.
     * @param opener Opens the vault, or {@code null} to use the one already at hand.
     * @return The value, or {@code null} when it is not there: the vault is shut or holds none that
     *     fits the record's present fields, the variable is unset or the file does not read.
     */
    public @Nullable String value(
            final Credential credential,
            final org.fuin.porelo.vault.VaultFile.@Nullable Opener opener) {
        final String location = credential.location();
        final String value =
                switch (credential.source()) {
                    case VAULT -> {
                        final org.fuin.porelo.vault.VaultEntry entry =
                                opener == null
                                        ? secretOf(credential)
                                        : secretOf(credential, opener);
                        yield entry == null ? null : entry.value();
                    }
                    case ENVIRONMENT ->
                            location == null ? null : context.environment().apply(location);
                    case FILE -> {
                        try {
                            yield location == null
                                    ? null
                                    : readOnce(java.nio.file.Path.of(location));
                        } catch (RuntimeException ex) {
                            yield null;
                        }
                    }
                    case AGENT -> null;
                };
        return value == null || value.isBlank() ? null : value.strip();
    }

    /**
     * Reads a token file once: a regular file, not reached through a link, of a size a token has. A
     * FIFO is never opened, so one with no writer cannot hold the lease.
     */
    public static @Nullable String readOnce(final java.nio.file.Path file) {
        try {
            final java.nio.file.attribute.BasicFileAttributes attributes =
                    java.nio.file.Files.readAttributes(
                            file,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > FILE_LIMIT) {
                return null;
            }
            try (java.io.InputStream in = java.nio.file.Files.newInputStream(file)) {
                final byte[] bytes = in.readNBytes(FILE_LIMIT + 1);
                return bytes.length > FILE_LIMIT
                        ? null
                        : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (final java.io.IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Finds the credential a pull request is read or written with.
     *
     * <p>The instance is the one a project file names for the pull request's address, else the one
     * a credential names for it; two adapters at one address are refused by name, none is refused
     * as an unknown instance.
     *
     * @param pullRequest The pull request's address.
     * @param function {@code read}, {@code comment}, {@code thread-open}, {@code thread-resolve} or
     *     {@code open}.
     * @param named The instance the project file names for reviews, or {@code null}.
     * @return The credential that answers the need.
     * @throws CredentialRefusal Naming the need, or the instance when there is none or two.
     */
    public Credential review(
            final java.net.URI pullRequest,
            final String function,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance named) {
        final org.fuin.porelo.core.project.ServiceInstance instance =
                reviewInstance(pullRequest, named);
        final CredentialNeed need = reviewNeed(pullRequest, function, instance, null);
        return instance.credential() == null ? answer(need) : named(instance.credential(), need);
    }

    /**
     * Resolves a review instance from the project, the organization's settings at its own forge,
     * credential metadata, then installed describes.
     */
    public org.fuin.porelo.core.project.ServiceInstance reviewInstance(
            final java.net.URI address,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance named) {
        final String origin = origin(address);
        if (named != null
                && named.address().equalsIgnoreCase(origin)
                && agrees(named, address.toString())) {
            return named;
        }
        final org.fuin.porelo.core.project.@Nullable ServiceInstance central =
                organizationInstance(address.toString());
        if (central != null) {
            return central;
        }
        final org.fuin.porelo.core.project.@Nullable ServiceInstance recorded =
                credentialNamed(origin);
        if (recorded != null) {
            return recorded;
        }
        return describedReview(
                address.toString(), origin, "describe reviews at " + origin, "at " + origin, false);
    }

    /**
     * Resolves the instance of a forge's own address, for a call a token was selected for there:
     * from the organization's settings at its own forge, credential metadata, then installed
     * describes, where an adapter for any host takes it when it is the only one.
     *
     * @param address The forge's own address.
     * @return Its instance.
     * @throws CredentialRefusal When none or two describe one there.
     */
    public org.fuin.porelo.core.project.ServiceInstance forgeInstance(final java.net.URI address) {
        final String origin = origin(address);
        final org.fuin.porelo.core.project.@Nullable ServiceInstance central =
                organizationInstance(address.toString());
        if (central != null) {
            return central;
        }
        final org.fuin.porelo.core.project.@Nullable ServiceInstance named =
                credentialNamed(origin);
        return named != null
                ? named
                : describedReview(
                        address.toString(),
                        origin,
                        "describe reviews at " + origin,
                        "at " + origin,
                        true);
    }

    /**
     * Whether an instance a project file names may be taken: at the organization's forge only one
     * of the adapter its settings name, where they name one. A project file comes from the
     * repository, so it decides nothing the organization decided.
     */
    private boolean agrees(
            final org.fuin.porelo.core.project.ServiceInstance named, final String url) {
        final OrganizationForge at = organizationAt(url);
        return at == null || at.adapter() == null || named.adapter().equals(at.adapter());
    }

    /** The instance a review credential at the origin names, or {@code null} for none. */
    private org.fuin.porelo.core.project.@Nullable ServiceInstance credentialNamed(
            final String origin) {
        final java.util.Set<String> adapters = new java.util.TreeSet<>();
        for (final Credential credential : registries.get().all()) {
            if (!"git".equals(credential.instance().adapter())
                    && credential.instance().address().equalsIgnoreCase(origin)
                    && (credential.exception() == null
                            || "review".equals(credential.exception().service()))) {
                adapters.add(credential.instance().adapter());
            }
        }
        if (adapters.size() > 1) {
            throw new CredentialRefusal(
                    "INSTANCE_AMBIGUOUS",
                    "the adapters " + String.join(" and ", adapters) + " both name " + origin);
        }
        if (adapters.size() == 1) {
            return new org.fuin.porelo.core.project.ServiceInstance(
                    adapters.iterator().next(), origin, null);
        }
        return null;
    }

    /**
     * Finds a review instance among the installed describes whose forms name the address's host. A
     * form standing for any host never takes a host that nothing names, however many adapters
     * describe one: the refusal says which of them could serve an instance there, and how to name
     * it.
     *
     * @param address The address looked for.
     * @param origin Where an instance there would be, for the refusal's advice.
     * @param ambiguous What two adapters both do, for the refusal of that.
     * @param where Where no review service is described, for the refusal of that.
     * @param anyHost Whether a form for any host takes a host that nothing names.
     */
    private org.fuin.porelo.core.project.ServiceInstance describedReview(
            final String address,
            final String origin,
            final String ambiguous,
            final String where,
            final boolean anyHost) {
        final List<AdapterDescription> reviews =
                descriptions().stream().filter(each -> each.service("review").isPresent()).toList();
        final AddressInstance.Found found =
                AddressInstance.of(
                        OrganizationForge.hosting(
                                anyHost
                                        ? reviews
                                        : reviews.stream()
                                                .map(NeedCredentials::namingHosts)
                                                .toList()),
                        address);
        if (found.ambiguous()) {
            throw new CredentialRefusal(
                    "INSTANCE_AMBIGUOUS",
                    "the adapters "
                            + String.join(" and ", found.candidates())
                            + " both "
                            + ambiguous);
        }
        if (found.found()) {
            return new org.fuin.porelo.core.project.ServiceInstance(
                    java.util.Objects.requireNonNull(found.adapter()),
                    java.util.Objects.requireNonNull(found.address()),
                    null);
        }
        final List<String> could =
                AddressInstance.of(OrganizationForge.hosting(reviews), address).candidates();
        throw new CredentialRefusal(
                "INSTANCE_UNKNOWN",
                "no installed adapter describes a review service "
                        + where
                        + "; "
                        + (could.isEmpty()
                                ? "no project file or credential names an instance there"
                                : "no project file or credential names an instance there, which "
                                        + String.join(" or ", could)
                                        + " could serve: name it as the project file's review, or"
                                        + " declare a credential with --instance "
                                        + could.getFirst()
                                        + "@"
                                        + origin));
    }

    /** The describe with only its forms that name a host, none that stands for any host. */
    private static AdapterDescription namingHosts(final AdapterDescription description) {
        return new AdapterDescription(
                description.adapter(),
                description.services(),
                description.gitAddresses().stream()
                        .filter(form -> !form.contains(AddressInstance.ANY_HOST))
                        .toList());
    }

    /** Resolves the review instance of a repository, including an SSH git address. */
    public org.fuin.porelo.core.project.ServiceInstance reviewRepositoryInstance(
            final String upstream,
            final org.fuin.porelo.core.project.@Nullable ServiceInstance named) {
        if (named != null && agrees(named, upstream)) return named;
        final java.net.URI repository =
                java.net.URI.create(
                        upstream.contains("://")
                                ? upstream
                                : "ssh://" + upstream.replaceFirst(":", "/"));
        if (!"ssh".equalsIgnoreCase(repository.getScheme()))
            return reviewInstance(repository, null);
        final org.fuin.porelo.core.project.@Nullable ServiceInstance central =
                organizationInstance(upstream);
        if (central != null) return central;
        final List<org.fuin.porelo.core.project.ServiceInstance> recorded =
                registries.get().all().stream()
                        .filter(
                                each ->
                                        !"git".equals(each.instance().adapter())
                                                && (each.exception() == null
                                                        || "review"
                                                                .equals(each.exception().service()))
                                                && java.util.Objects.equals(
                                                        java.net
                                                                .URI
                                                                .create(each.instance().address())
                                                                .getHost(),
                                                        repository.getHost()))
                        .map(
                                each ->
                                        new org.fuin.porelo.core.project.ServiceInstance(
                                                each.instance().adapter(),
                                                each.instance().address(),
                                                null))
                        .distinct()
                        .toList();
        if (recorded.size() == 1) return recorded.getFirst();
        if (recorded.size() > 1)
            throw new CredentialRefusal(
                    "INSTANCE_AMBIGUOUS",
                    "the instances "
                            + recorded.stream()
                                    .map(each -> each.adapter() + "@" + each.address())
                                    .collect(java.util.stream.Collectors.joining(" and "))
                            + " both name the repository's host");
        return describedReview(
                upstream,
                repository.getHost() == null
                        ? upstream
                        : "https://"
                                + repository.getHost().toLowerCase(java.util.Locale.ROOT)
                                + "/",
                "cover the repository",
                "for the repository",
                false);
    }

    /** Maps the repository path onto its exact review origin, without a git suffix. */
    public static java.net.URI reviewAddress(
            final String upstream, final org.fuin.porelo.core.project.ServiceInstance instance) {
        final java.net.URI repository =
                java.net.URI.create(
                        upstream.contains("://")
                                ? upstream
                                : "ssh://" + upstream.replaceFirst(":", "/"));
        String path = repository.getRawPath();
        if (path == null) path = "";
        if (path.endsWith(".git")) path = path.substring(0, path.length() - 4);
        return java.net.URI.create(instance.address() + path.replaceFirst("^/", ""));
    }

    /** Returns the exact origin without credentials or repository path. */
    public static String origin(final java.net.URI address) {
        if (address.getHost() == null
                || address.getRawUserInfo() != null
                || address.getScheme() == null) {
            throw new CredentialRefusal("INSTANCE_UNKNOWN", "the address names no instance");
        }
        return address.getScheme().toLowerCase(java.util.Locale.ROOT)
                + "://"
                + address.getRawAuthority().toLowerCase(java.util.Locale.ROOT)
                + "/";
    }

    /** States a review need without discarding its origin, path, function or account. */
    public static CredentialNeed reviewNeed(
            final java.net.URI address,
            final String function,
            final org.fuin.porelo.core.project.ServiceInstance instance,
            final @Nullable String account) {
        if (!origin(address).equalsIgnoreCase(instance.address())) {
            throw new CredentialRefusal(
                    "INSTANCE_UNKNOWN", "the review address is outside " + instance.address());
        }
        final String path = address.getRawPath();
        return new CredentialNeed(
                new Credential.Instance(
                        instance.adapter(),
                        instance.address(),
                        path == null || path.length() < 2 ? null : path.substring(1)),
                "review",
                function,
                PERSON,
                account,
                null);
    }

    /** Whether a name belongs to a declared credential or to an old forge entry. */
    public static boolean isForgeCredential(final AccountContext context, final String name) {
        return name.startsWith("credential/")
                || name.equals("git.token")
                || name.equals("git.ssh")
                || name.equals("ssh.default")
                || name.startsWith("git.token.")
                || name.startsWith("git.ssh.")
                || name.startsWith("git.author.")
                || name.endsWith(".person")
                || name.endsWith(".central")
                || context.credentialRegistry().all().stream()
                        .anyMatch(record -> record.id().equals(name));
    }
}
