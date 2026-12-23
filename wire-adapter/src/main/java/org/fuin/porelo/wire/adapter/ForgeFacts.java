package org.fuin.porelo.wire.adapter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What only a forge's adapter knows of its forge, which Porelo shows and uses without knowing the
 * forge.
 *
 * @param ciPaths Where CI definitions sit; empty for none. An entry ending in "/" is a directory
 *     from the repository's root, any other entry a file name matched in every directory.
 * @param apiAliases Web hosts and the API hosts answering for them; empty for none.
 * @param revocationHints Where a token is revoked; {@code null} for none.
 * @param keySettingsPage The path below the forge's address of its SSH key page; {@code null} for
 *     none.
 * @param knownHosts Hosts beyond the git addresses, with their labels; empty for none.
 * @param accountKeysPage The path below the forge's address of an account's public keys, with
 *     {@code <login>}; {@code null} for none.
 * @param deployKeysPage The path below the forge's address of a repository's deploy keys, with
 *     {@code <owner>} and {@code <repository>}; {@code null} for none.
 * @param pullRequestRef The ref a pull request's head is fetched by, with {@code <number>}; {@code
 *     null} for none.
 * @param gitUserName The user name git sends with a token whose credential states none; {@code
 *     null} for none.
 * @param displayName The name of the forge's product to show; {@code null} for none.
 */
public record ForgeFacts(
        List<String> ciPaths,
        List<ApiAlias> apiAliases,
        @Nullable RevocationHints revocationHints,
        @Nullable String keySettingsPage,
        List<KnownHost> knownHosts,
        @Nullable String accountKeysPage,
        @Nullable String deployKeysPage,
        @Nullable String pullRequestRef,
        @Nullable String gitUserName,
        @Nullable String displayName) {

    /** No fact declared. */
    public static final ForgeFacts NONE =
            new ForgeFacts(
                    List.of(), List.of(), null, null, List.of(), null, null, null, null, null);

    private static final int MOST_CI_PATHS = 64;
    private static final int MOST_PATH = 256;
    private static final int MOST_ALIASES = 16;
    private static final int MOST_PREFIXES = 16;
    private static final int MOST_PHRASE = 200;
    private static final int MOST_KNOWN_HOSTS = 32;
    private static final int MOST_HOST = 253;
    private static final int MOST_LABEL = 64;
    private static final int MOST_USER_NAME = 256;

    private static final String LOGIN = "<login>";
    private static final String OWNER = "<owner>";
    private static final String REPOSITORY = "<repository>";
    private static final String NUMBER = "<number>";

    /** A lower-case DNS name of at least two labels. */
    private static final Pattern HOST =
            Pattern.compile(
                    "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+");

    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9_-]{1,16}");
    private static final Pattern WHITESPACE_OR_CONTROL =
            Pattern.compile("[\\s\\p{Z}\\p{Cc}\\p{Cf}]");
    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");

    /** Printable ASCII but a colon, which ends the user name in a Basic credential. */
    private static final Pattern USER_NAME = Pattern.compile("[!-9;-~]+");

    /** One name in a forge's path. */
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_.-]{1,256}");

    /** What git takes in a ref and no more, so that it is never read as a refspec or an option. */
    private static final Pattern REF = Pattern.compile("refs(/[A-Za-z0-9_][A-Za-z0-9_.-]*)+");

    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}\\p{Cf}]");

    /**
     * Copies the lists.
     *
     * @param ciPaths The CI paths.
     * @param apiAliases The API aliases.
     * @param revocationHints The revocation hints, or {@code null}.
     * @param keySettingsPage The key settings page, or {@code null}.
     * @param knownHosts The known hosts.
     * @param accountKeysPage The page of an account's keys, or {@code null}.
     * @param deployKeysPage The page of a repository's deploy keys, or {@code null}.
     * @param pullRequestRef The ref of a pull request's head, or {@code null}.
     * @param gitUserName The user name for a token, or {@code null}.
     * @param displayName The name to show, or {@code null}.
     */
    public ForgeFacts {
        ciPaths = List.copyOf(ciPaths);
        apiAliases = List.copyOf(apiAliases);
        knownHosts = List.copyOf(knownHosts);
    }

    /**
     * Tells whether no fact is declared.
     *
     * @return Whether this holds nothing.
     */
    public boolean isNone() {
        return ciPaths.isEmpty()
                && apiAliases.isEmpty()
                && revocationHints == null
                && keySettingsPage == null
                && knownHosts.isEmpty()
                && accountKeysPage == null
                && deployKeysPage == null
                && pullRequestRef == null
                && gitUserName == null
                && displayName == null;
    }

    /**
     * Fills in the page of an account's public keys.
     *
     * @param login The account's login.
     * @return The path below the forge's address, or empty when none is declared.
     * @throws IllegalArgumentException When the login cannot stand in a path.
     */
    public Optional<String> accountKeysPage(final String login) {
        return Optional.ofNullable(accountKeysPage)
                .map(page -> page.replace(LOGIN, segment(login, "login")));
    }

    /**
     * Fills in the page of a repository's deploy keys.
     *
     * @param owner The repository's owner.
     * @param repository The repository's name.
     * @return The path below the forge's address, or empty when none is declared.
     * @throws IllegalArgumentException When one of the two cannot stand in a path.
     */
    public Optional<String> deployKeysPage(final String owner, final String repository) {
        final String checkedOwner = segment(owner, "owner");
        final String checkedRepository = segment(repository, "repository");
        return Optional.ofNullable(deployKeysPage)
                .map(
                        page ->
                                page.replace(OWNER, checkedOwner)
                                        .replace(REPOSITORY, checkedRepository));
    }

    /**
     * Fills in the ref a pull request's head is fetched by.
     *
     * @param number The pull request's number.
     * @return The ref, or empty when none is declared.
     * @throws IllegalArgumentException When the number is not positive.
     */
    public Optional<String> pullRequestRef(final long number) {
        if (number < 1) {
            throw new IllegalArgumentException("a pull request's number is positive");
        }
        return Optional.ofNullable(pullRequestRef)
                .map(ref -> ref.replace(NUMBER, Long.toString(number)));
    }

    /** One segment of a path, which can end neither the segment nor the path. */
    private static String segment(final String value, final String what) {
        if (!SEGMENT.matcher(value).matches() || value.equals(".") || value.equals("..")) {
            throw new IllegalArgumentException("the " + what + " cannot stand in a path");
        }
        return value;
    }

    /**
     * A web host and the API host that answers for it.
     *
     * @param web The web host, a lower-case DNS name.
     * @param api The API host, a lower-case DNS name other than {@code web}.
     */
    public record ApiAlias(String web, String api) {

        /**
         * Requires both hosts.
         *
         * @param web The web host.
         * @param api The API host.
         */
        public ApiAlias {
            Objects.requireNonNull(web, "web");
            Objects.requireNonNull(api, "api");
        }
    }

    /**
     * Where a person revokes a token this forge issued.
     *
     * @param byClientPrefix The phrase for a client id starting with each key; empty for none.
     * @param fallback The phrase for any other client id (on the wire: {@code default}); {@code
     *     null} for none.
     */
    public record RevocationHints(Map<String, String> byClientPrefix, @Nullable String fallback) {

        /**
         * Copies the map, keeping its order.
         *
         * @param byClientPrefix The phrases by prefix.
         * @param fallback The phrase for any other client id, or {@code null}.
         */
        public RevocationHints {
            byClientPrefix = Collections.unmodifiableMap(new LinkedHashMap<>(byClientPrefix));
        }

        /**
         * Chooses the phrase for a client id.
         *
         * @param clientId The client id, or {@code null} when none is known.
         * @return The longest matching prefix's phrase, else the fallback, else empty.
         */
        public Optional<String> phrase(final @Nullable String clientId) {
            String chosen = null;
            int length = -1;
            if (clientId != null) {
                for (final Map.Entry<String, String> entry : byClientPrefix.entrySet()) {
                    if (clientId.startsWith(entry.getKey()) && entry.getKey().length() > length) {
                        chosen = entry.getValue();
                        length = entry.getKey().length();
                    }
                }
            }
            return Optional.ofNullable(chosen != null ? chosen : fallback);
        }
    }

    /**
     * A host of the forge beyond its git addresses and the label Porelo shows for it.
     *
     * @param host The host, a lower-case DNS name.
     * @param label The label, 1 to 64 characters.
     */
    public record KnownHost(String host, String label) {

        /**
         * Requires both parts.
         *
         * @param host The host.
         * @param label The label.
         */
        public KnownHost {
            Objects.requireNonNull(host, "host");
            Objects.requireNonNull(label, "label");
        }
    }

    /**
     * Checks the facts' shape.
     *
     * @param adapter The adapter's name, for the refusal.
     * @return These facts.
     * @throws AdapterRefused {@link AdapterRefused.Reason#DESCRIBE_MALFORMED}, naming the adapter
     *     and the member.
     */
    ForgeFacts checked(final String adapter) {
        checkCiPaths(adapter);
        checkAliases(adapter);
        checkRevocation(adapter);
        checkKeyPage(adapter);
        checkKnownHosts(adapter);
        checkPage(adapter, "accountKeysPage", accountKeysPage, List.of(LOGIN));
        checkPage(adapter, "deployKeysPage", deployKeysPage, List.of(OWNER, REPOSITORY));
        checkRef(adapter);
        checkNames(adapter);
        return this;
    }

    private void checkCiPaths(final String adapter) {
        if (ciPaths.size() > MOST_CI_PATHS) {
            throw malformed(adapter, "ciPaths", "holds more than " + MOST_CI_PATHS + " entries");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final String path : ciPaths) {
            if (!seen.add(path)) {
                throw malformed(adapter, "ciPaths", "names an entry twice");
            }
            if (path.isEmpty()
                    || path.length() > MOST_PATH
                    || WHITESPACE_OR_CONTROL.matcher(path).find()
                    || path.indexOf('\\') >= 0
                    || path.startsWith("/")
                    || hasDotSegment(path)) {
                throw malformed(adapter, "ciPaths", "holds an entry that is no relative path");
            }
            if (!path.endsWith("/") && path.indexOf('/') >= 0) {
                throw malformed(adapter, "ciPaths", "holds a file name with a directory in it");
            }
        }
    }

    private void checkAliases(final String adapter) {
        if (apiAliases.size() > MOST_ALIASES) {
            throw malformed(adapter, "apiAliases", "holds more than " + MOST_ALIASES + " entries");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final ApiAlias alias : apiAliases) {
            if (!isHost(alias.web()) || !isHost(alias.api())) {
                throw malformed(adapter, "apiAliases", "holds a host that is no DNS name");
            }
            if (alias.web().equals(alias.api())) {
                throw malformed(adapter, "apiAliases", "holds an alias of a host to itself");
            }
            if (!seen.add(alias.web())) {
                throw malformed(adapter, "apiAliases", "names a web host twice");
            }
        }
    }

    private void checkRevocation(final String adapter) {
        if (revocationHints == null) {
            return;
        }
        if (revocationHints.byClientPrefix().isEmpty() && revocationHints.fallback() == null) {
            throw malformed(adapter, "revocationHints", "gives neither a prefix nor a default");
        }
        if (revocationHints.byClientPrefix().size() > MOST_PREFIXES) {
            throw malformed(
                    adapter, "revocationHints", "holds more than " + MOST_PREFIXES + " prefixes");
        }
        for (final Map.Entry<String, String> entry : revocationHints.byClientPrefix().entrySet()) {
            if (!PREFIX.matcher(entry.getKey()).matches()) {
                throw malformed(adapter, "revocationHints", "holds a prefix that is no prefix");
            }
            checkPhrase(adapter, entry.getValue());
        }
        if (revocationHints.fallback() != null) {
            checkPhrase(adapter, revocationHints.fallback());
        }
    }

    private static void checkPhrase(final String adapter, final String phrase) {
        if (phrase.isEmpty() || phrase.length() > MOST_PHRASE || CONTROL.matcher(phrase).find()) {
            throw malformed(adapter, "revocationHints", "holds a phrase that is not allowed");
        }
    }

    private void checkKeyPage(final String adapter) {
        checkPage(adapter, "keySettingsPage", keySettingsPage, List.of());
    }

    /** Checks a page below the forge's address that holds each of these placeholders once. */
    private static void checkPage(
            final String adapter,
            final String member,
            final @Nullable String page,
            final List<String> placeholders) {
        if (page == null) {
            return;
        }
        if (page.isEmpty()
                || page.length() > MOST_PATH
                || page.startsWith("/")
                || SCHEME.matcher(page).find()
                || page.indexOf('?') >= 0
                || page.indexOf('#') >= 0
                || page.indexOf('\\') >= 0
                || WHITESPACE_OR_CONTROL.matcher(page).find()
                || hasDotSegment(page)) {
            throw malformed(adapter, member, "is no relative path");
        }
        if (!placeholders.isEmpty()) {
            filled(adapter, member, page, placeholders);
        }
    }

    private void checkRef(final String adapter) {
        final String ref = pullRequestRef;
        if (ref == null) {
            return;
        }
        final String filled = filled(adapter, "pullRequestRef", ref, List.of(NUMBER));
        if (ref.length() > MOST_PATH
                || !REF.matcher(filled).matches()
                || filled.contains("..")
                || filled.endsWith(".")
                || filled.contains("./")
                || filled.endsWith(".lock")
                || filled.contains(".lock/")) {
            throw malformed(adapter, "pullRequestRef", "is no ref below refs/");
        }
    }

    /** Fills each placeholder with a digit and refuses one that is missing, twice or unknown. */
    private static String filled(
            final String adapter,
            final String member,
            final String text,
            final List<String> placeholders) {
        String filled = text;
        for (final String placeholder : placeholders) {
            final int at = filled.indexOf(placeholder);
            if (at < 0 || filled.indexOf(placeholder, at + 1) >= 0) {
                throw malformed(adapter, member, "does not hold each placeholder once");
            }
            filled = filled.replace(placeholder, "1");
        }
        if (filled.indexOf('<') >= 0 || filled.indexOf('>') >= 0) {
            throw malformed(adapter, member, "holds an unknown placeholder");
        }
        return filled;
    }

    private void checkNames(final String adapter) {
        if (gitUserName != null
                && (gitUserName.length() > MOST_USER_NAME
                        || !USER_NAME.matcher(gitUserName).matches())) {
            throw malformed(adapter, "gitUserName", "is no user name");
        }
        if (displayName != null
                && (displayName.isBlank()
                        || displayName.length() > MOST_LABEL
                        || CONTROL.matcher(displayName).find())) {
            throw malformed(adapter, "displayName", "is no name to show");
        }
    }

    private void checkKnownHosts(final String adapter) {
        if (knownHosts.size() > MOST_KNOWN_HOSTS) {
            throw malformed(
                    adapter, "knownHosts", "holds more than " + MOST_KNOWN_HOSTS + " entries");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final KnownHost known : knownHosts) {
            if (!isHost(known.host())) {
                throw malformed(adapter, "knownHosts", "holds a host that is no DNS name");
            }
            if (known.label().isEmpty()
                    || known.label().length() > MOST_LABEL
                    || CONTROL.matcher(known.label()).find()) {
                throw malformed(adapter, "knownHosts", "holds a label that is not allowed");
            }
            if (!seen.add(known.host())) {
                throw malformed(adapter, "knownHosts", "names a host twice");
            }
        }
    }

    private static boolean isHost(final String host) {
        return host.length() <= MOST_HOST && HOST.matcher(host).matches();
    }

    /** A path with a {@code .} or {@code ..} segment, or an empty one but a trailing slash's. */
    private static boolean hasDotSegment(final String path) {
        for (final String segment : path.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return true;
            }
        }
        return false;
    }

    /** Refuses a member of the facts. */
    static AdapterRefused malformed(final String adapter, final String member, final String what) {
        return new AdapterRefused(
                AdapterRefused.Reason.DESCRIBE_MALFORMED,
                "The adapter " + adapter + " gives " + member + " that " + what);
    }
}
