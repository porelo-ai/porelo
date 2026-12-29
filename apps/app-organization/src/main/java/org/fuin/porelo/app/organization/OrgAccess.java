package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationException;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import org.fuin.porelo.organization.access.Refusals;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.comments.CommentType;
import org.yaml.snakeyaml.events.CommentEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Tag;

/** How a command of the organization reaches it: this machine's settings, and the first read. */
public final class OrgAccess {

    private static final String ADAPTER = "git";

    private OrgAccess() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * A store opened, who it asks, and the names of the credential entries they were lent.
     *
     * @param store The store.
     * @param identities Who says whose keys are whose.
     * @param entries The entries' names, never their values.
     */
    record Opened(KeptStore store, IdentitySource identities, Entries entries) {

        Opened(final KeptStore store, final IdentitySource identities) {
            this(store, identities, Entries.NONE);
        }
    }

    /** Names the credential entries a store and its identity directory were lent last. */
    interface Entries {

        /** Names nothing lent. */
        Entries NONE = () -> OrganizationAccess.NO_ENTRY;

        /**
         * Returns the name of the entry the store's fetch was lent.
         *
         * @return The name, or {@link OrganizationAccess#NO_ENTRY}.
         */
        String fetch();

        /**
         * Returns the name of the entry holding the forge token the identity directory was opened
         * with.
         *
         * @return The name, {@link OrganizationAccess#NO_ENTRY} for no token, or empty when the
         *     directory was not asked.
         */
        default Optional<String> forge() {
            return Optional.empty();
        }
    }

    /**
     * Says why a forge was not reached where ssh gave its reason: a person cannot get from "cannot
     * be reached" to an unknown host key, which stays their question to answer.
     *
     * @param unreached What was thrown, holding git's own words.
     * @param otherwise What to say for any other cause.
     * @param address The organization's address.
     * @return The refusal, {@code unknown-host-key} or {@code cannot-say}.
     */
    static Refused unreached(
            final Exception unreached, final String otherwise, final String address) {
        return String.valueOf(unreached.getMessage()).contains("Host key verification failed")
                ? new Refused(
                        Refused.UNKNOWN_HOST_KEY,
                        "the forge's ssh host key is not trusted on this machine: see what it"
                                + " offers with 'porelo credentials trust-host "
                                + HostKeys.nameOf(address)
                                + "'",
                        null)
                : new Refused(Refused.CANNOT_SAY, otherwise, null);
    }

    /**
     * Says why an organization nothing is known of yet was not read: as {@link #unreached}, and for
     * an https address that wants a credential, on a machine without a vault to keep one in, that
     * it takes the address for ssh.
     *
     * @param context The machine.
     * @param unreached What was thrown.
     * @param otherwise What to say for any other cause.
     * @param address The organization's address.
     * @return The refusal, {@code address-needs-ssh} or one of {@link #unreached}'s.
     */
    static Refused unread(
            final AccountContext context,
            final OrganizationUnreachable unreached,
            final String otherwise,
            final String address) {
        if (unreached.cause() != OrganizationUnreachable.Cause.KEY_REFUSED
                        && unreached.cause() != OrganizationUnreachable.Cause.NOT_ALLOWED
                || !address.startsWith("https://")
                || context.hasVault()) {
            return unreached(unreached, otherwise, address);
        }
        final String ssh = forSsh(address);
        return Refused.needingSsh(
                "the forge shows this repository to nobody without a login, and this machine has no"
                        + " vault to keep one in: use the repository's address for ssh"
                        + (ssh == null ? "" : ", " + ssh),
                ssh);
    }

    /**
     * Refuses an https address that wants a credential on a machine without a vault, asking only
     * for its branches: nothing this machine knows of its organization is touched. Whatever else
     * stands in the way is the caller's to say.
     *
     * @param context The machine.
     * @param address The address.
     * @throws Refused {@code address-needs-ssh}.
     */
    static void requireReadable(final AccountContext context, final String address)
            throws IOException {
        if (!address.startsWith("https://") || context.hasVault()) {
            return;
        }
        try {
            OrganizationKeeping.found()
                    .repositoryState(address, context.runner(), OrganizationAccess.lent(context));
        } catch (OrganizationUnreachable ex) {
            final Refused refused = unread(context, ex, "", address);
            if (Refused.ADDRESS_NEEDS_SSH.equals(refused.reason())) {
                throw refused;
            }
        } catch (Refused ex) {
            if (Refusals.GIT_MISSING.equals(ex.reason())) {
                throw ex;
            }
            // Not there: said once the person puts it in the other's place.
        } catch (CommandException ex) {
            // Not there, or no answer in time: said once the person puts it in the other's place.
        }
    }

    /** An https port says nothing of the port ssh listens on. */
    private static @Nullable String forSsh(final String address) {
        try {
            final ForgeAddress https = ForgeAddress.of(address);
            return https.port() == -1
                    ? "git@"
                            + https.forge().getHost()
                            + ":"
                            + https.organization()
                            + "/"
                            + https.repository()
                            + ".git"
                    : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Opens the store of an address; replaced by a test, which has no forge to ask. */
    @FunctionalInterface
    interface Opener {
        Opened open(AccountContext context, OrganizationForge organization);

        /**
         * Opens it with a token given for this one read, which is kept nowhere.
         *
         * @param token The token the forge is asked with.
         */
        default Opened open(
                final AccountContext context,
                final OrganizationForge organization,
                final String token) {
            throw new IllegalStateException("this opener takes no token");
        }

        /** Returns the opener that lends the token taken, to the organization it was asked for. */
        default Opener lending(final GivenToken given) {
            return (context, organization) -> {
                final String token = given.taken(organization);
                return token == null
                        ? open(context, organization)
                        : open(context, organization, token);
            };
        }
    }

    /** Opens the store as this machine does. */
    static final Opener REAL =
            new Opener() {
                @Override
                public Opened open(
                        final AccountContext context, final OrganizationForge organization) {
                    return real(context, organization);
                }

                @Override
                public Opened open(
                        final AccountContext context,
                        final OrganizationForge organization,
                        final String token) {
                    return real(context, organization, token);
                }
            };

    /**
     * Refuses a first read the forge was asked nothing in, since it had no token: the settings are
     * written once the organization is known to be its founder's.
     *
     * @param answers What was read.
     * @throws Refused {@code forge-token-needed} when the read waits for a token.
     */
    static void requireVouched(final OrganizationQuestions answers) {
        if (GivenToken.waitedFor(answers)) {
            throw new Refused(Refused.FORGE_TOKEN_NEEDED, GivenToken.NEEDED, null);
        }
    }

    /** The refusal of what takes a forge's token on a computer that has no vault to hold one. */
    static Refused withoutVault() {
        return new Refused(
                Refused.VAULT_SHUT,
                "this computer has no Porelo-Vault, and the forge token this needs is kept in one:"
                        + " run it where Porelo holds a vault, which 'porelo vault init' makes",
                null);
    }

    /**
     * What a read answered.
     *
     * @param answers The answers.
     * @param identities Who to ask about now, or {@code null} for a stale read, which reached
     *     nobody.
     * @param checkedAt The last complete check time, or null when unknown.
     */
    record Reading(
            OrganizationQuestions answers,
            @Nullable IdentitySource identities,
            @Nullable Instant checkedAt,
            @Nullable StaleWhy why) {

        Reading(
                OrganizationQuestions answers,
                @Nullable IdentitySource identities,
                @Nullable Instant checkedAt) {
            this(answers, identities, checkedAt, null);
        }

        Reading(OrganizationQuestions answers, @Nullable IdentitySource identities) {
            this(answers, identities, identities != null && answers.whole() ? Instant.now() : null);
        }

        boolean stale() {
            return identities == null;
        }

        void age(Map<String, @Nullable Object> answer) {
            answer.put("checked_at", checkedAt == null ? null : checkedAt.toString());
            answer.put(
                    "age_seconds",
                    checkedAt == null
                            ? null
                            : Math.max(0, Duration.between(checkedAt, Instant.now()).getSeconds()));
            answer.put("stale_why", stale() ? (why == null ? StaleWhy.KEPT : why).answer() : null);
        }
    }

    /**
     * Why an answer is the last state trusted rather than one checked now: a named cause, git's own
     * words where it wrote any, and when it was tried.
     *
     * @param cause {@code kept}, {@code incomplete}, {@code forge-token-needed}, {@code failed}, or
     *     a {@link OrganizationUnreachable.Cause}'s word.
     * @param said Git's own lines, never the forge's, or {@code null}.
     * @param at When the check was tried, or {@code null}.
     */
    record StaleWhy(String cause, @Nullable String said, @Nullable String at) {

        /** The kept state was shown, and a check runs after the answer. */
        static final StaleWhy KEPT = new StaleWhy("kept", null, null);

        /**
         * The check could not judge everything new; it says where it waits, in Porelo's own words.
         */
        static StaleWhy incomplete(final OrganizationQuestions answers) {
            return new StaleWhy(
                    GivenToken.waitedFor(answers) ? Refused.FORGE_TOKEN_NEEDED : "incomplete",
                    answers.waiting().map(OrganizationQuestions.Waiting::said).orElse(null),
                    Instant.now().toString());
        }

        /**
         * The check failed for a reason whose words are not shown, since they may quote a secret.
         */
        static StaleWhy failed() {
            return new StaleWhy("failed", null, Instant.now().toString());
        }

        static StaleWhy of(final OrganizationUnreachable unreachable) {
            return new StaleWhy(
                    unreachable.cause().word(), unreachable.said(), Instant.now().toString());
        }

        Map<String, @Nullable Object> answer() {
            final Map<String, @Nullable Object> answer = new java.util.LinkedHashMap<>();
            answer.put("cause", cause);
            answer.put("said", said);
            answer.put("at", at);
            return answer;
        }

        /**
         * Reads why the last display refresh failed, from its receipt; {@link #KEPT} unless it is
         * this organization's and tried after the kept check.
         */
        static StaleWhy lastRefresh(
                final AccountContext context,
                final String repository,
                final @Nullable Instant checkedAt) {
            final Path receipt = state(context).resolve(REFRESH_RECEIPT);
            try {
                if (!Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(receipt) > 16384) {
                    return KEPT;
                }
                final Object parsed =
                        org.fuin.porelo.contracts.base.Json.parse(Files.readString(receipt));
                if (parsed instanceof Map<?, ?> held
                        && repository.equals(held.get("repository"))
                        && (checkedAt == null ? "" : checkedAt.toString()).equals(held.get("after"))
                        && ("failed".equals(held.get("outcome"))
                                || "incomplete".equals(held.get("outcome")))
                        && held.get("cause") instanceof String cause) {
                    return new StaleWhy(
                            cause,
                            held.get("said") instanceof String said ? said : null,
                            held.get("attempted_at") instanceof String at ? at : null);
                }
                return KEPT;
            } catch (IOException | RuntimeException ex) {
                return KEPT;
            }
        }
    }

    /** The display refresh's receipt in the organization's state directory. */
    static final String REFRESH_RECEIPT = "refresh.json";

    /** Reads only for display; nothing authorizing an action may use this answer. */
    static Reading show(final AccountContext context, final Opener opener) throws IOException {
        // As stated: a kept answer needs no adapter, so none is started to find one that fits.
        final Optional<OrganizationForge> stated = OrganizationForge.stated(context);
        if (stated.isEmpty()) {
            return refresh(context, opener);
        }
        final OrganizationForge read = stated.orElseThrow();
        final String repository = read.repository();
        final Opened opened = opener.open(context, read);
        final Optional<KeptStore.Checked> last = opened.store().lastChecked();
        if (last.isEmpty()) {
            OrganizationKeeping.found().requirePrograms(context.runner());
            final OrganizationForge used = used(context, read);
            return fetched(
                    context,
                    repository,
                    used.equals(read) ? opened : opener.open(context, used),
                    true);
        }
        final KeptStore.Checked kept = last.orElseThrow();
        return new Reading(
                kept.answers(),
                null,
                kept.checkedAt(),
                StaleWhy.lastRefresh(context, repository, kept.checkedAt()));
    }

    /**
     * Reads the organization: fetched and walked, or, when the store cannot be reached, its last
     * trusted state, marked stale.
     *
     * @param context The machine.
     * @param opener How the store is opened.
     * @return What it answered.
     * @throws Refused When this machine has none, or nothing can be said.
     * @throws IOException When something unexpected happened.
     */
    static Reading read(final AccountContext context, final Opener opener) throws IOException {
        return read(context, opener, false);
    }

    /** A fresh replacement for a display; an incomplete walk never replaces its kept snapshot. */
    static Reading refresh(final AccountContext context, final Opener opener) throws IOException {
        return read(context, opener, true);
    }

    private static Reading read(
            final AccountContext context, final Opener opener, final boolean display)
            throws IOException {
        final OrganizationForge organization = required(context);
        final Opened opened = opener.open(context, organization);
        return fetched(context, organization.repository(), opened, display);
    }

    private static Reading fetched(
            final AccountContext context,
            final String repository,
            final Opened opened,
            final boolean display)
            throws IOException {
        try {
            final OrganizationQuestions answers =
                    display
                            ? opened.store()
                                    .refresh(
                                            opened.identities(),
                                            () ->
                                                    repository.equals(
                                                            repository(context).orElse(null)))
                                    .orElseThrow(
                                            () ->
                                                    new Refused(
                                                            Refused.MOVED_ON,
                                                            "the configured organization changed during the refresh; ask again",
                                                            null))
                            : opened.store().read(opened.identities());
            return new Reading(answers, opened.identities());
        } catch (OrganizationUnreachable ex) {
            final KeptStore.Checked last =
                    opened.store()
                            .lastChecked()
                            .orElseThrow(
                                    () ->
                                            unread(
                                                    context,
                                                    ex,
                                                    "the organization cannot be reached, and nothing is known of it yet",
                                                    repository));
            return new Reading(last.answers(), null, last.checkedAt(), StaleWhy.of(ex));
        } catch (OrganizationException | CommandException ex) {
            throw new Refused(Refused.REFUSED_STATE, String.valueOf(ex.getMessage()), null);
        }
    }

    /** Opens the store as this machine does, with the token it holds. */
    static Opened real(final AccountContext context, final OrganizationForge organization) {
        return real(context, organization, null);
    }

    /**
     * Opens the store as this machine does: the person's own credentials for the fetch, and the
     * forge its address names for who holds which key.
     *
     * @param context The machine.
     * @param organization The address and the forge's adapter, which the token is found for and the
     *     directory opened with: the settings are not read again.
     * @param given The token a person gave for this read, or {@code null} for the one this machine
     *     holds.
     * @return The store and who it asks.
     */
    private static Opened real(
            final AccountContext context,
            final OrganizationForge organization,
            final @Nullable String given) {
        final String repository = organization.repository();
        final ForgeAddress origin;
        try {
            origin = ForgeAddress.of(repository);
        } catch (IllegalArgumentException ex) {
            throw new Refused(
                    Refused.USAGE, "the organization's address in the settings is none", null);
        }
        final OrganizationAccess.Lending lending =
                OrganizationAccess.lent(
                        context,
                        context.environment().apply(OrganizationAccess.AGENT),
                        organization);
        final java.util.concurrent.atomic.AtomicReference<Optional<String>> forge =
                new java.util.concurrent.atomic.AtomicReference<>(Optional.empty());
        return new Opened(
                OrganizationKeeping.found()
                        .open(context.runner(), repository, lending, state(context)),
                lazy(
                        () -> {
                            final OrganizationAccess.ForgeToken token =
                                    given == null
                                            ? OrganizationAccess.forgeTokenNamed(
                                                    context, organization)
                                            : new OrganizationAccess.ForgeToken("given", given);
                            forge.set(
                                    Optional.of(
                                            token == null
                                                    ? OrganizationAccess.NO_ENTRY
                                                    : token.entry()));
                            return ForgeServices.directory(
                                    context,
                                    organization,
                                    origin,
                                    token == null ? null : token.token());
                        },
                        () -> {
                            if (given != null) return Optional.empty();
                            try {
                                if (!OrganizationForge.stated(context)
                                        .filter(organization::equals)
                                        .isPresent()) return Optional.empty();
                                final Optional<ForgeServices.DirectoryQuestion> named =
                                        ForgeServices.question(context, organization);
                                return question(
                                        named, java.util.Objects.requireNonNull(forge.get()));
                            } catch (IOException | RuntimeException ex) {
                                org.fuin.porelo.core.process.CalledOff.passOn(ex);
                                return Optional.empty();
                            }
                        }),
                new Entries() {
                    @Override
                    public String fetch() {
                        return lending.entry();
                    }

                    @Override
                    public Optional<String> forge() {
                        return java.util.Objects.requireNonNull(
                                forge.get(), "the forge entry starts empty, never null");
                    }
                });
    }

    /**
     * Wraps an identity source so it is made only when first asked.
     *
     * @param opening Makes the source.
     * @return The wrapper, answering as the source does.
     */
    static IdentitySource lazy(final java.util.function.Supplier<IdentitySource> opening) {
        return lazy(opening, Optional::empty);
    }

    /** A configured credential that was not actually lent cannot describe a shared check. */
    static Optional<String> question(
            Optional<ForgeServices.DirectoryQuestion> named, Optional<String> used) {
        if (named.isEmpty()
                || used.isPresent() && !used.orElseThrow().equals(named.orElseThrow().credential()))
            return Optional.empty();
        return Optional.of(named.orElseThrow().identity());
    }

    /** Names a source's inputs without constructing it. */
    static IdentitySource lazy(
            final java.util.function.Supplier<IdentitySource> opening,
            final java.util.function.Supplier<Optional<String>> question) {
        return new LazyIdentities(opening, question);
    }

    /** A kept display must not unlock credentials or construct a network client. */
    private static final class LazyIdentities implements IdentitySource {
        private final java.util.function.Supplier<IdentitySource> opening;
        private final java.util.function.Supplier<Optional<String>> question;
        private @Nullable IdentitySource opened;

        LazyIdentities(
                java.util.function.Supplier<IdentitySource> opening,
                java.util.function.Supplier<Optional<String>> question) {
            this.opening = opening;
            this.question = question;
        }

        @Override
        public Optional<String> question() {
            return question.get();
        }

        private synchronized IdentitySource get() {
            if (opened == null) opened = opening.get();
            return opened;
        }

        @Override
        public Optional<Keys> keys(String login) {
            return get().keys(login);
        }

        @Override
        public Optional<Keys> keys(String login, String fingerprint) {
            return get().keys(login, fingerprint);
        }

        @Override
        public Optional<Boolean> owns(String organization, String login) {
            return get().owns(organization, login);
        }

        @Override
        public synchronized Optional<String> cannotSay() {
            // Nothing asked yet, nothing to say: asking this must not open the source.
            return opened == null ? Optional.empty() : opened.cannotSay();
        }
    }

    /** Where the adapter keeps what the last read trusted. */
    private static Path state(final AccountContext context) {
        return context.paths().xdg().state().resolve("organization");
    }

    /**
     * Where this machine remembers what it accepted of projects' own files.
     *
     * @param context The machine.
     * @return The directory.
     */
    static Path projectFiles(final AccountContext context) {
        return context.paths().projects().projectFileMemory();
    }

    /**
     * Returns this machine's {@code organization.yml}, whole, for a host that is handed it unread.
     *
     * @param context The machine.
     * @return Its text.
     * @throws IOException When it cannot be read.
     */
    static String settings(final AccountContext context) throws IOException {
        return Files.readString(
                context.paths().xdg().config().resolve("organization.yml"), StandardCharsets.UTF_8);
    }

    /**
     * Returns an address settings may name. They are handed to hosts, and the address forms hold no
     * place for a password or token, so none travels with them.
     *
     * @param address The address a person named.
     * @return The address.
     * @throws Refused When it is none of the forms.
     */
    static String settable(final String address) {
        try {
            ForgeAddress.of(address);
        } catch (IllegalArgumentException ex) {
            throw new Refused(Refused.USAGE, "that address is none", null);
        }
        return address;
    }

    /**
     * Returns the organization at an address with its forge's adapter, before anything is asked or
     * written: the one a person names, the one the settings name for this address, or the one
     * installed adapter that fits.
     *
     * @param context The machine.
     * @param address The address, settable.
     * @param named The adapter a person names, or {@code null}.
     * @param held What the settings state, or {@code null}.
     * @return It, without an adapter when none installed fits.
     * @throws Refused {@code git-missing} when this computer has no Git, {@code
     *     several-forge-adapters} when several fit and none is named, {@code cannot-say} when the
     *     one the settings name cannot be used.
     */
    static OrganizationForge chosen(
            final AccountContext context,
            final String address,
            final @Nullable String named,
            final @Nullable OrganizationForge held) {
        OrganizationKeeping.found().requirePrograms(context.runner());
        if (named != null) {
            return OrganizationForge.naming(context, address, named);
        }
        final OrganizationForge asked =
                new OrganizationForge(
                        address,
                        held != null && held.repository().equals(address) ? held.adapter() : null);
        if (asked.adapter() != null && !asked.served(context)) {
            throw new Refused(
                    Refused.CANNOT_SAY,
                    unserved(asked) + ": install it, or name another with --forge-adapter NAME",
                    null);
        }
        try {
            return asked.settled(context);
        } catch (Refused ex) {
            throw ex.forgeAdapters().isEmpty()
                    ? ex
                    : asked.several(ex.forgeAdapters(), "name one with --forge-adapter NAME");
        }
    }

    /** Says that the adapter the settings name cannot be used, without what to do. */
    static String unserved(final OrganizationForge organization) {
        return "the forge adapter "
                + organization.adapter()
                + ", which the organization's settings name, is not installed or serves no forge at "
                + organization.address().forge();
    }

    /**
     * Returns the organization this machine's settings name with its forge's adapter, for a use
     * that asks the forge. Settings that name no adapter gain the one that fits.
     *
     * @param context The machine.
     * @return It, or empty when this machine has none.
     * @throws Refused {@code several-forge-adapters} when several adapters fit and none is named.
     * @throws IOException When the settings cannot be read.
     */
    static Optional<OrganizationForge> organization(final AccountContext context)
            throws IOException {
        final Optional<OrganizationForge> stated = OrganizationForge.stated(context);
        return stated.isEmpty() ? stated : Optional.of(used(context, stated.orElseThrow()));
    }

    /** Settles the adapter of the settings as they were read, and names it in them. */
    private static OrganizationForge used(
            final AccountContext context, final OrganizationForge stated) {
        final OrganizationForge settled = stated.settled(context);
        if (!settled.equals(stated)) {
            try {
                nameAdapter(context, settled);
            } catch (Refused | IOException ex) {
                // The adapter is known for this use; the next one finds and writes it again.
            }
        }
        return settled;
    }

    /**
     * Returns {@link #organization} for a command that needs one.
     *
     * @param context The machine.
     * @return It.
     * @throws Refused {@code no-organization} when this machine has none.
     * @throws IOException When the settings cannot be read.
     */
    static OrganizationForge required(final AccountContext context) throws IOException {
        OrganizationKeeping.found().requirePrograms(context.runner());
        return organization(context)
                .orElseThrow(
                        () ->
                                new Refused(
                                        Refused.NO_ORGANIZATION,
                                        "this machine has no organization: run porelo setup first",
                                        null));
    }

    /**
     * Adds the forge's adapter to this account's settings, unless they changed since they were
     * read: only settings that still state this address and no adapter gain it.
     *
     * @param context The machine.
     * @param found The address as it was read, and the adapter that fits it.
     * @throws IOException When the settings cannot be read or written.
     */
    static void nameAdapter(final AccountContext context, final OrganizationForge found)
            throws IOException {
        FileLocks.holding(
                OrganizationForge.settingsLock(context),
                () -> {
                    if (OrganizationForge.stated(context)
                            .filter(new OrganizationForge(found.repository(), null)::equals)
                            .isPresent()) {
                        settle(context, found);
                    }
                    return true;
                });
    }

    /**
     * Writes this machine's {@code organization.yml}, whole, so that no reader sees half of it.
     *
     * @param context The machine.
     * @param organization The address and the forge's adapter; without one, none stays named.
     * @throws IOException When it cannot be written.
     */
    public static void settle(final AccountContext context, final OrganizationForge organization)
            throws IOException {
        FileLocks.holding(
                OrganizationForge.settingsLock(context),
                () -> {
                    write(context, organization);
                    return true;
                });
    }

    /**
     * Refuses settings {@link #settle} could not write an organization into, writing nothing.
     *
     * @param context The machine.
     * @param organization The address and the forge's adapter.
     * @throws Refused {@code usage} when their text cannot take it.
     * @throws IOException When they cannot be read.
     */
    static void requireSettleable(
            final AccountContext context, final OrganizationForge organization) throws IOException {
        settled(OrganizationForge.file(context), organization);
    }

    private static String settled(final Path file, final OrganizationForge organization)
            throws IOException {
        return settled(
                Files.exists(file, LinkOption.NOFOLLOW_LINKS)
                        ? Files.readString(file, StandardCharsets.UTF_8)
                        : "",
                organization);
    }

    private static void write(final AccountContext context, final OrganizationForge organization)
            throws IOException {
        final Path file = OrganizationForge.file(context);
        final String written = settled(file, organization);
        Files.createDirectories(file.getParent());
        final Path temporary = Files.createTempFile(file.getParent(), "organization", ".yml");
        try {
            Files.writeString(temporary, written, StandardCharsets.UTF_8);
            Files.move(
                    temporary,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static String settled(final String original, final OrganizationForge organization) {
        final String written;
        try {
            final Node composed = TolerantComposer.compose(original);
            final MappingNode root;
            if (composed == null || Tag.COMMENT.equals(composed.getTag())) {
                root = mapping();
                if (composed != null) {
                    root.setBlockComments(composed.getBlockComments());
                }
            } else {
                root = mapping(composed);
            }
            put(root, "adapter", scalar(ADAPTER));
            final Node settings = value(root, "settings");
            final MappingNode own =
                    settings == null
                            ? mapping()
                            : new MappingNode(
                                    Tag.MAP,
                                    new ArrayList<>(mapping(settings).getValue()),
                                    ((MappingNode) settings).getFlowStyle());
            put(own, "repository", scalar(organization.repository()));
            if (organization.adapter() == null) {
                // Whatever is named there is another forge's.
                own.getValue()
                        .removeIf(
                                each ->
                                        each.getKeyNode() instanceof ScalarNode key
                                                && OrganizationForge.FORGE_ADAPTER.equals(
                                                        key.getValue()));
            } else {
                put(own, OrganizationForge.FORGE_ADAPTER, scalar(organization.adapter()));
            }
            put(root, "settings", own);
            final DumperOptions options = new DumperOptions();
            options.setProcessComments(true);
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            final StringWriter output = new StringWriter();
            new Yaml(options).serialize(root, output);
            written = output.toString();
        } catch (RuntimeException ex) {
            // Parser messages quote the person's file, which may hold private text.
            throw new Refused(
                    Refused.USAGE,
                    "organization.yml cannot be updated: correct its YAML mappings first",
                    null);
        }
        if (!comments(original).equals(comments(written))) {
            throw new Refused(
                    Refused.USAGE,
                    "organization.yml cannot be updated without losing comments: expand commented"
                            + " YAML aliases and take a comment off forge_adapter first",
                    null);
        }
        return written;
    }

    private static List<String> comments(final String text) {
        final LoaderOptions options = new LoaderOptions();
        options.setProcessComments(true);
        final List<String> comments = new ArrayList<>();
        for (final Event event : new Yaml(options).parse(new StringReader(text))) {
            if (event instanceof CommentEvent comment
                    && comment.getCommentType() != CommentType.BLANK_LINE) {
                comments.add(comment.getValue());
            }
        }
        return comments;
    }

    private static MappingNode mapping() {
        return new MappingNode(Tag.MAP, new ArrayList<>(), DumperOptions.FlowStyle.BLOCK);
    }

    private static MappingNode mapping(final Node node) {
        if (!(node instanceof MappingNode mapping) || !Tag.MAP.equals(node.getTag())) {
            throw new IllegalArgumentException("Expected a mapping");
        }
        final var keys = new HashSet<String>();
        for (final NodeTuple tuple : mapping.getValue()) {
            if (!(tuple.getKeyNode() instanceof ScalarNode key)
                    || !Tag.STR.equals(key.getTag())
                    || !keys.add(key.getValue())) {
                throw new IllegalArgumentException("Expected distinct string keys");
            }
        }
        return mapping;
    }

    private static @Nullable Node value(final MappingNode mapping, final String name) {
        for (final NodeTuple tuple : mapping.getValue()) {
            if (((ScalarNode) tuple.getKeyNode()).getValue().equals(name)) {
                return tuple.getValueNode();
            }
        }
        return null;
    }

    private static ScalarNode scalar(final String value) {
        return new ScalarNode(Tag.STR, value, null, null, DumperOptions.ScalarStyle.PLAIN);
    }

    private static void put(final MappingNode mapping, final String name, final Node replacement) {
        final List<NodeTuple> entries = mapping.getValue();
        for (int index = 0; index < entries.size(); index++) {
            final NodeTuple tuple = entries.get(index);
            if (((ScalarNode) tuple.getKeyNode()).getValue().equals(name)) {
                final Node previous = tuple.getValueNode();
                replacement.setBlockComments(previous.getBlockComments());
                replacement.setInLineComments(previous.getInLineComments());
                replacement.setEndComments(previous.getEndComments());
                entries.set(index, new NodeTuple(tuple.getKeyNode(), replacement));
                return;
            }
        }
        entries.add(new NodeTuple(scalar(name), replacement));
    }

    /**
     * Returns a project repository's address as this person reaches it: over ssh when this
     * machine's organization is named over ssh and the project's repository is on that same forge,
     * as filed otherwise. Over https Porelo lends only a forge token, which a person who reaches
     * the organization by key alone does not keep.
     *
     * @param context The machine.
     * @param filed The address the organization files for the project.
     * @return The address to clone and push.
     * @throws IOException If organization.yml cannot be read.
     */
    static String reached(final AccountContext context, final String filed) throws IOException {
        final Optional<String> organization = repository(context);
        return organization.isEmpty() ? filed : reached(organization.orElseThrow(), filed);
    }

    /**
     * Returns a project repository's address in the organization's own form, for its forge.
     *
     * @param organization The organization's address, as organization.yml names it.
     * @param filed The address the organization files for the project.
     * @return It as {@link OrganizationAccess#reached} gives it.
     */
    static String reached(final String organization, final String filed) {
        return OrganizationAccess.reached(organization, filed);
    }

    /**
     * Reads the address this machine's settings name.
     *
     * @param context The machine.
     * @return The address, or empty when this machine has no organization.
     * @throws Refused When the settings name another adapter, no forge repository address, or do
     *     not read.
     * @throws IOException When they cannot be read.
     */
    public static Optional<String> repository(final AccountContext context) throws IOException {
        return OrganizationForge.stated(context).map(OrganizationForge::repository);
    }

    /**
     * Returns the login of this machine's person, as their own card says.
     *
     * @param context The machine.
     * @return The login, or empty when this machine holds no card.
     * @throws IOException When it cannot be read.
     */
    static Optional<String> ownLogin(final AccountContext context) throws IOException {
        final Path card = context.paths().xdg().config().resolve("identity/card");
        if (!Files.isRegularFile(card, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                    PersonCard.read(Files.readString(card, StandardCharsets.UTF_8), "own card")
                            .login());
        } catch (CardException ex) {
            return Optional.empty();
        }
    }

    /**
     * Returns the projects registered on this machine alone: name and file.
     *
     * @param context The machine.
     * @return Them, sorted by name, without {@code default}.
     */
    static Map<String, String> localProjects(final AccountContext context) {
        final Map<String, String> local =
                new TreeMap<>(
                        new ProjectRegistry(context.paths().projects().projectRegistry()).all());
        for (final String written : ProjectSource.writtenNames(context)) {
            local.putIfAbsent(
                    written, context.paths().projects().defaultProjectFile(written).toString());
        }
        local.remove(DefaultProject.NAME);
        return local;
    }
}
